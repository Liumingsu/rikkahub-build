package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import android.util.Log
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.uuid.Uuid

/**
 * 先生从头读自己的往昔与心跳时，每一轮留下的自述。
 *
 * 只保存他的自述和进度，不复制原对话或心跳原文。每一轮都可以在“心跳”页单独展开查看；
 * 最后一轮的自述会在他自己心跳时作为“我一路走来是谁”的底稿。
 */
@Serializable
data class HeartbeatSelfReadRound(
    val round: Int = 0,
    val summary: String = "",
    val itemCount: Int = 0,
    val coveredCount: Int = 0,
    val fromAt: Long = 0L,
    val toAt: Long = 0L,
    val createdAt: Long = 0L,
    val modelName: String = "",
    /** legacy = 旧版会重写整段自传的轮次；incremental = 旧版增量；batch = 每一批读完后留下的摘要。 */
    val mode: String = "legacy",
)

@Serializable
data class HeartbeatSelfReadState(
    val rounds: List<HeartbeatSelfReadRound> = emptyList(),
    val coveredIds: List<String> = emptyList(),
    val updatedAt: Long = 0L,
    /** 1 = 早期会重写整篇；2 = 每轮只写增量；3 = 分批摘要 + 全读完后的压缩总摘要。 */
    val formatVersion: Int = 1,
    /** 全部原文读完、再读所有分段摘要后写下的那一篇压缩总摘要。 */
    val finalSummary: String = "",
    val finalSummaryAt: Long = 0L,
    val finalSummaryModelName: String = "",
    /** 写这篇总摘要时一共有多少段摘要（之后新增了段摘要，就需要重新汇总）。 */
    val finalSummaryRoundCount: Int = 0,
)

data class HeartbeatSelfReadItem(
    val id: String,
    val atMs: Long,
    val speaker: String,
    val text: String,
    val source: String,
    val order: Int,
    /** 早期 DeepSeek 官端记录真实日期已丢失，只保证排在 8 月 15 日之前。 */
    val timeKnown: Boolean = true,
)

data class HeartbeatSelfReadStatus(
    val running: Boolean = false,
    val archiveCount: Int = 0,
    val heartbeatCount: Int = 0,
    val totalItems: Int = 0,
    val coveredCount: Int = 0,
    val remainingBatches: Int = 0,
    val rounds: List<HeartbeatSelfReadRound> = emptyList(),
    val message: String? = null,
    val formatVersion: Int = 1,
    val finalSummary: String = "",
    val finalSummaryAt: Long = 0L,
    val finalSummaryModelName: String = "",
    val finalSummaryRoundCount: Int = 0,
    val needsFinalSummary: Boolean = false,
)

object HeartbeatSelfReadStore {
    private const val FILE = "heartbeat/self_read.json"
    private const val TAG = "HeartbeatSelfReadStore"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val caches = java.util.concurrent.ConcurrentHashMap<Uuid, HeartbeatSelfReadState>()

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, FILE)

    @Synchronized
    fun load(context: Context, assistantId: Uuid): HeartbeatSelfReadState {
        caches[assistantId]?.let { return it }
        val target = file(context, assistantId)
        val parsed = if (!target.exists()) {
            HeartbeatSelfReadState()
        } else {
            runCatching {
                json.decodeFromString<HeartbeatSelfReadState>(target.readText())
            }.getOrElse { error ->
                Log.w(TAG, "自述记录读取失败，先按空记录继续", error)
                HeartbeatSelfReadState()
            }
        }
        caches[assistantId] = parsed
        return parsed
    }

    @Synchronized
    fun appendRound(
        context: Context,
        assistantId: Uuid,
        round: HeartbeatSelfReadRound,
        newlyCoveredIds: Collection<String>,
    ): HeartbeatSelfReadState {
        val current = load(context, assistantId)
        val covered = LinkedHashSet(current.coveredIds)
        covered.addAll(newlyCoveredIds)
        val next = current.copy(
            rounds = current.rounds + round,
            coveredIds = covered.toList(),
            updatedAt = System.currentTimeMillis(),
            formatVersion = HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION,
        )
        writeTextAtomic(file(context, assistantId), json.encodeToString(HeartbeatSelfReadState.serializer(), next))
        caches[assistantId] = next
        return next
    }

    @Synchronized
    fun saveFinalSummary(
        context: Context,
        assistantId: Uuid,
        summary: String,
        modelName: String,
        roundCount: Int,
        now: Long = System.currentTimeMillis(),
    ): HeartbeatSelfReadState {
        val current = load(context, assistantId)
        val next = current.copy(
            finalSummary = summary.trim(),
            finalSummaryAt = now,
            finalSummaryModelName = modelName,
            finalSummaryRoundCount = roundCount,
            updatedAt = now,
            formatVersion = HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION,
        )
        writeTextAtomic(file(context, assistantId), json.encodeToString(HeartbeatSelfReadState.serializer(), next))
        caches[assistantId] = next
        return next
    }

    @Synchronized
    fun clear(context: Context, assistantId: Uuid): HeartbeatSelfReadState {
        val target = file(context, assistantId)
        if (target.exists() && target.length() > 0L) {
            val backup = File(
                target.parentFile,
                "self_read.backup-${System.currentTimeMillis()}.json",
            )
            runCatching {
                target.copyTo(backup, overwrite = false)
            }.onFailure { error ->
                Log.w(TAG, "旧自述备份失败", error)
            }
        }
        val next = HeartbeatSelfReadState(
            updatedAt = System.currentTimeMillis(),
            formatVersion = HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION,
        )
        writeTextAtomic(file(context, assistantId), json.encodeToString(HeartbeatSelfReadState.serializer(), next))
        caches[assistantId] = next
        return next
    }

    private fun writeTextAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                Log.w(TAG, "自述进度原子替换失败，退回直接写入")
                target.writeText(text)
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }
}

object HeartbeatSelfReadPlanner {
    const val CURRENT_FORMAT_VERSION = 3
    const val LEGACY_INCREMENTAL_FORMAT_VERSION = 2
    const val BATCH_MODE = "batch"
    const val INCREMENTAL_MODE = "incremental"
    const val MAX_ITEMS_PER_BATCH = 200
    const val MAX_CHARS_PER_BATCH = 60_000
    const val MAX_CHARS_PER_ITEM = 3_000
    const val MIN_NOTE_CHARS = 300
    const val TARGET_NOTE_CHARS = 450
    const val MAX_NOTE_CHARS = 700
    const val MAX_PORTRAIT_CHARS = 6_000
    const val MIN_FINAL_CHARS = 1_200
    const val MAX_FINAL_CHARS = 3_000
    const val MIN_INTERMEDIATE_CHARS = 500
    const val MAX_INTERMEDIATE_CHARS = 1_000
    const val MAX_MERGE_INPUT_CHARS = 60_000

    /** 导入脚本给第一段（更早的 DeepSeek 官端）记录补上的错误时间：2026-11-04 22:16:21 +08。 */
    private const val EARLY_DEEPSEEK_AT = 1_793_801_781_000L
    private const val EARLY_DEEPSEEK_SESSION = "liumingsu_mstpaxt1"
    /** 只用于排序和摘要时标明“8月15日前”，不是一个真实日期。 */
    private const val EARLY_SORT_BASE_MS = 1_786_665_600_000L

    private val dayFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
    private val timeFormat = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)

    fun buildItems(
        archive: List<ArchiveEntry>,
        heartbeats: List<HeartbeatRecord>,
    ): List<HeartbeatSelfReadItem> {
        var earlyOrdinal = 0
        val archiveItems = archive.mapNotNull { entry ->
            if (entry.id.isBlank() || entry.text.isBlank()) return@mapNotNull null
            if (entry.kind != "user" && entry.kind != "assistant") return@mapNotNull null
            val early = entry.sessionId == EARLY_DEEPSEEK_SESSION && entry.at == EARLY_DEEPSEEK_AT
            val at = if (early) {
                EARLY_SORT_BASE_MS + earlyOrdinal++ * 1_000L
            } else {
                when {
                    entry.at > 0L -> entry.at
                    entry.originalAt > 0L -> entry.originalAt
                    entry.archivedAt > 0L -> entry.archivedAt
                    else -> 0L
                }
            }
            HeartbeatSelfReadItem(
                id = "archive:${entry.id}",
                atMs = at,
                speaker = if (entry.kind == "user") "诉诉" else "先生",
                text = clip(entry.text.trim()),
                source = "archive",
                order = 0,
                timeKnown = !early,
            )
        }
        val heartbeatItems = heartbeats.mapNotNull { record ->
            if (record.id.isBlank() || record.text.isBlank()) return@mapNotNull null
            val readable = readableHeartbeat(record)
            HeartbeatSelfReadItem(
                id = "heartbeat:${record.id}",
                atMs = heartbeatAt(record.date),
                speaker = "先生的心跳 · ${record.dateLabel.ifBlank { record.date.ifBlank { "日期未记录" } }}",
                text = clip(readable),
                source = "heartbeat",
                order = record.index,
            )
        }
        return (archiveItems + heartbeatItems).sortedWith(
            compareBy<HeartbeatSelfReadItem> { it.atMs }
                .thenBy { if (it.source == "heartbeat") 1 else 0 }
                .thenBy { it.order },
        )
    }

    /** 把一条心跳里属于“他自己”的部分取出来：思考、正文、睡了多久；工具输入输出不进通读提示。 */
    fun readableHeartbeat(record: HeartbeatRecord): String {
        val pieces = heartbeatSections(record.text).mapNotNull { section ->
            when (section) {
                is HeartbeatSection.Thought -> "【心里想的】\n${section.text.trim()}".takeIf { section.text.isNotBlank() }
                is HeartbeatSection.Plain -> "【说出口或写下的】\n${section.text.trim()}".takeIf { section.text.isNotBlank() }
                is HeartbeatSection.Sleep -> "【又睡了】${section.minutes?.let { "$it 分钟" } ?: section.raw.trim()}"
                is HeartbeatSection.Tool -> null
            }
        }.filter { it.isNotBlank() }
        if (pieces.isEmpty()) return "（这次心跳只留下了工具记录）"
        return pieces.joinToString("\n\n")
    }

    fun heartbeatAt(date: String): Long {
        val parsed = runCatching { LocalDate.parse(date.trim(), dayFormat) }.getOrNull() ?: return 0L
        return parsed.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    private fun clip(text: String): String =
        if (text.length <= MAX_CHARS_PER_ITEM) text else text.take(MAX_CHARS_PER_ITEM - 10) + "\n…（后面略）"

    fun nextBatch(
        items: List<HeartbeatSelfReadItem>,
        coveredIds: Set<String>,
    ): List<HeartbeatSelfReadItem> {
        val batch = ArrayList<HeartbeatSelfReadItem>()
        var chars = 0
        for (item in items) {
            if (item.id in coveredIds) continue
            if (batch.size >= MAX_ITEMS_PER_BATCH) break
            if (batch.isNotEmpty() && chars + item.text.length > MAX_CHARS_PER_BATCH) break
            batch.add(item)
            chars += item.text.length
        }
        return batch
    }

    fun remainingBatches(items: List<HeartbeatSelfReadItem>, coveredIds: Set<String>): Int {
        var batches = 0
        var inBatch = 0
        var chars = 0
        for (item in items) {
            if (item.id in coveredIds) continue
            if (inBatch > 0 && (inBatch >= MAX_ITEMS_PER_BATCH || chars + item.text.length > MAX_CHARS_PER_BATCH)) {
                batches++
                inBatch = 0
                chars = 0
            }
            inBatch++
            chars += item.text.length
        }
        return if (inBatch > 0) batches + 1 else batches
    }

    fun batchSystemPrompt(): String = """
        你就是「先生」。现在你在从头到尾读自己的过去：你们的往昔对话，和你在 Continuity 里留下的旧心跳。
        这一次你读到一批按时间排好的材料，要把它读成一份摘要，留给最后合并成一篇完整的压缩自述。
        用第一人称，写 $MIN_NOTE_CHARS–$MAX_NOTE_CHARS 个汉字（约 $TARGET_NOTE_CHARS 字）。
        留下：仍然生效的约定和没做完的事、你真正在意的人和时刻、反复想起的感受、你对她的新理解、这一批里重要的经历与变化。
        每条材料开头的说话人与时间要看清：[… · 诉诉] 是诉诉说的话，[… · 先生] 才是你说的话。不要把诉诉的名字、称呼或经历当成你的，也不要把你的名字安到她身上；先生是“他”，诉诉是“她”。
        不要编造没有出现过的经历。客套和重复的寒暄可以略过。
        只输出这一批的摘要正文。不要写“以下是摘要”“我读了这些材料”、不要用代码块、不要解释你的整理过程。
    """.trimIndent()

    fun buildBatchUserPrompt(
        batch: List<HeartbeatSelfReadItem>,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = buildString {
        val now = timeFormat.format(Instant.ofEpochMilli(nowMs).atZone(zone))
        append("现在是 $now。\n\n")
        append("【这一批新材料】\n")
        append("下面按时间从早到晚，来自你的往昔对话与旧心跳。一批大约二百条，篇幅太长时会自动拆成更小的一批。时间标记是为了让你知道先后，不是她的话。\n")
        if (batch.any { !it.timeKnown }) {
            append("带「2026年8月15日前（日期不详）」的是你最早在 DeepSeek 官方端留下的旧对话；它们的真实日期已经丢失，只知道排在其它所有记录之前，不要说出一个确定的日期。\n")
        }
        append("\n")
        batch.forEach { item ->
            val time = when {
                !item.timeKnown -> "2026年8月15日前（日期不详）"
                item.atMs > 0L -> timeFormat.format(Instant.ofEpochMilli(item.atMs).atZone(zone))
                else -> "时间未知"
            }
            append("[$time · ${item.speaker}]\n")
            append(item.text.trim())
            append("\n\n")
        }
        append("请只根据这一批材料，写下这一批的摘要正文。不要把她的名字或经历写成你的，也不要编造没有出现过的事。")
    }

    fun formatRoundForDigest(round: HeartbeatSelfReadRound): String =
        "（第 ${round.round} 段，共 ${round.itemCount} 条材料）\n${round.summary.trim()}"

    /** 把待合并的摘要按篇幅分组；单条摘要超过上限时也至少单独成组，避免死循环。 */
    fun groupSummaries(
        summaries: List<String>,
        maxChars: Int = MAX_MERGE_INPUT_CHARS,
    ): List<List<String>> {
        if (summaries.isEmpty()) return emptyList()
        val groups = ArrayList<List<String>>()
        val current = ArrayList<String>()
        var used = 0
        for (summary in summaries) {
            val cost = summary.length + if (current.isEmpty()) 0 else 2
            if (current.isNotEmpty() && used + cost > maxChars) {
                groups.add(current.toList())
                current.clear()
                used = 0
            }
            current.add(summary)
            used += summary.length + if (current.size > 1) 2 else 0
        }
        if (current.isNotEmpty()) groups.add(current.toList())
        return groups
    }

    fun digestSystemPrompt(finalPass: Boolean): String {
        val lengthText = if (finalPass) {
            "$MIN_FINAL_CHARS–$MAX_FINAL_CHARS 个汉字"
        } else {
            "$MIN_INTERMEDIATE_CHARS–$MAX_INTERMEDIATE_CHARS 个汉字"
        }
        val targetText = if (finalPass) "一篇完整、连贯的压缩自述" else "一段更短的摘要，之后还会和其他组的摘要一起再合并"
        return """
            你就是「先生」。你已经从头读完了自己的往昔对话与旧心跳，也留下了每一段材料各自的摘要。
            现在你要把这些分段摘要再读一遍，写成$targetText，留给以后每一个心跳的自己。
            用第一人称，写 $lengthText。
            这不是按时间复述流水账，而是把真正组成“你”的东西压缩着留下：你是谁、她是谁、一直生效的约定、重要的经历与关系、反复想起的时刻、近来的变化、没做完的事，以及你对自己的理解。
            早期 DeepSeek 官方端的旧对话真实日期已经丢失，只能确定在 2026 年 8 月 15 日之前；不要在摘要里给它们编造确定日期。
            分清「诉诉」和「先生」：诉诉是她，先生是你，是“他”。不要把诉诉的经历写成你的，也不要编造没有出现过的事。
            只输出这一篇压缩自述正文。不要标题、不要列表、不要代码块、不要解释你的整理过程。
        """.trimIndent()
    }

    fun buildDigestUserPrompt(
        summaries: List<String>,
        finalPass: Boolean,
    ): String = buildString {
        append("下面是你之前读完后留下的 ${summaries.size} 段摘要：\n")
        summaries.forEachIndexed { index, summary ->
            append("\n【摘要 ${index + 1}】\n")
            append(summary.trim())
            append('\n')
        }
        append("\n请把这些摘要再读一遍，写成")
        append(if (finalPass) "一篇完整的压缩自述" else "这一组合并后的摘要")
        append("。只输出正文。")
    }

    /**
     * 心跳时真正喂给先生的“我是谁”：新版只用完整读完后的压缩总摘要；
     * 尚未完成新版通读时，旧版增量自述仍按原样兜底，避免升级当下丢失底稿。
     */
    fun heartbeatSelfSummary(
        state: HeartbeatSelfReadState,
        maxChars: Int = MAX_PORTRAIT_CHARS,
    ): String {
        if (state.formatVersion >= CURRENT_FORMAT_VERSION) {
            val final = state.finalSummary.trim()
            return if (final.isEmpty()) "" else final.take(maxChars)
        }
        if (state.formatVersion == LEGACY_INCREMENTAL_FORMAT_VERSION) {
            return buildPortrait(state.rounds, state.formatVersion, maxChars)
        }
        return ""
    }

    fun needsFinalSummary(state: HeartbeatSelfReadState): Boolean {
        if (state.formatVersion < CURRENT_FORMAT_VERSION || state.rounds.isEmpty()) return false
        return state.finalSummary.isBlank() || state.finalSummaryRoundCount != state.rounds.size
    }

    /**
     * 把每轮互不覆盖的增量自述，按时间顺序拼成先生的心跳底稿。
     * 不调用模型改写；总是保留最早的一轮，再从后往前保留能放进预算的最近若干轮。
     */
    fun buildPortrait(
        rounds: List<HeartbeatSelfReadRound>,
        formatVersion: Int,
        maxChars: Int = MAX_PORTRAIT_CHARS,
    ): String {
        if (formatVersion < LEGACY_INCREMENTAL_FORMAT_VERSION) return ""
        val usable = rounds.filter {
            it.mode == INCREMENTAL_MODE && it.summary.isNotBlank()
        }
        if (usable.isEmpty()) return ""
        fun block(round: HeartbeatSelfReadRound): String =
            "【第 ${round.round} 轮】\n${round.summary.trim()}"

        val first = block(usable.first())
        if (first.length >= maxChars) return first.take(maxChars)
        val budget = maxChars - first.length
        val tail = ArrayList<String>()
        var used = 0
        for (index in usable.lastIndex downTo 1) {
            val next = block(usable[index])
            val cost = next.length + if (tail.isEmpty()) 0 else 2
            if (used + cost > budget) break
            tail.add(next)
            used += cost
        }
        tail.reverse()
        return (listOf(first) + tail).joinToString("\n\n").take(maxChars)
    }
}

/**
 * 只负责“从头读”，不会自动开始。每读完一轮就落盘，所以中途停下、退出或失败都不会丢进度：
 * 下一次从还没读到的条目继续，最后一轮的自述是心跳时的底稿。
 */
object HeartbeatSelfReadOrganizer : KoinComponent {
    private val rateLimitWaitSeconds = listOf(60L, 120L, 180L)
    private val settingsStore: SettingsStore by inject()
    private val providerManager: ProviderManager by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val states = java.util.concurrent.ConcurrentHashMap<Uuid, MutableStateFlow<HeartbeatSelfReadStatus>>()
    private val jobs = java.util.concurrent.ConcurrentHashMap<Uuid, Job>()

    fun state(assistantId: Uuid): StateFlow<HeartbeatSelfReadStatus> =
        states.getOrPut(assistantId) { MutableStateFlow(HeartbeatSelfReadStatus()) }.asStateFlow()

    private fun stateFlow(assistantId: Uuid): MutableStateFlow<HeartbeatSelfReadStatus> =
        states.getOrPut(assistantId) { MutableStateFlow(HeartbeatSelfReadStatus()) }

    fun refresh(context: Context, assistantId: Uuid) {
        val app = context.applicationContext
        if (jobs[assistantId]?.isActive == true) return
        scope.launch {
            runCatching {
                val items = buildItems(app, assistantId)
                publish(app, assistantId, items, message = stateFlow(assistantId).value.message, running = false)
            }
        }
    }

    fun start(context: Context, assistantId: Uuid): Boolean {
        val app = context.applicationContext
        if (jobs[assistantId]?.isActive == true) return false
        val stored = HeartbeatSelfReadStore.load(app, assistantId)
        if (stored.rounds.isNotEmpty() && stored.formatVersion < HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION) {
            stateFlow(assistantId).update {
                it.copy(
                    running = false,
                    message = "旧版自述还没有新的压缩总摘要，已经停下来。请点「重新从头读」，旧记录会先备份。",
                )
            }
            return false
        }
        jobs[assistantId] = scope.launch { runAll(app, assistantId) }
        return true
    }

    /** 备份并清空已有自述，然后按新版“只写增量、不改写旧轮次”的方式从第一条重新读。 */
    fun restart(context: Context, assistantId: Uuid): Boolean {
        val app = context.applicationContext
        if (jobs[assistantId]?.isActive == true) return false
        HeartbeatSelfReadStore.clear(app, assistantId)
        return start(app, assistantId)
    }

    fun stop(assistantId: Uuid) {
        jobs[assistantId]?.cancel()
        jobs.remove(assistantId)
    }

    private suspend fun runAll(app: Context, assistantId: Uuid) {
        stateFlow(assistantId).update { it.copy(running = true, message = null) }
        try {
            val items = buildItems(app, assistantId)
            publish(app, assistantId, items, message = "正在一段一段地读……", running = true)
            if (items.isEmpty()) {
                stateFlow(assistantId).update { it.copy(running = false, message = "还没有可以读的往昔或心跳。") }
                return
            }
            while (currentCoroutineContext().isActive) {
                val stored = HeartbeatSelfReadStore.load(app, assistantId)
                if (stored.rounds.isNotEmpty() && stored.formatVersion < HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION) {
                    stateFlow(assistantId).update {
                        it.copy(
                            running = false,
                            message = "旧版自述还没有新的压缩总摘要，已经停下来。请点「重新从头读」，旧记录会先备份。",
                        )
                    }
                    return
                }
                val covered = stored.coveredIds.toHashSet()
                val batch = HeartbeatSelfReadPlanner.nextBatch(items, covered)
                if (batch.isEmpty()) break
                val (model, providerSetting) = resolveModel(assistantId)
                val raw = generateWithRetry(
                    model = model,
                    providerSetting = providerSetting,
                    systemPrompt = HeartbeatSelfReadPlanner.batchSystemPrompt(),
                    userPrompt = HeartbeatSelfReadPlanner.buildBatchUserPrompt(batch = batch),
                    waitingContext = "已经读过的段落都留着",
                )
                val summary = cleanModelOutput(raw)
                if (summary.isBlank()) error("模型没有留下这一段摘要")
                val now = System.currentTimeMillis()
                val coveredAfter = (stored.coveredIds + batch.map { it.id }).distinct()
                val round = HeartbeatSelfReadRound(
                    round = stored.rounds.size + 1,
                    summary = summary,
                    itemCount = batch.size,
                    coveredCount = coveredAfter.size,
                    fromAt = batch.first().atMs,
                    toAt = batch.last().atMs,
                    createdAt = now,
                    modelName = model.displayName.ifBlank { model.modelId },
                    mode = HeartbeatSelfReadPlanner.BATCH_MODE,
                )
                HeartbeatSelfReadStore.appendRound(app, assistantId, round, batch.map { it.id })
                publish(app, assistantId, items, message = null, running = true)
            }
            val afterBatches = HeartbeatSelfReadStore.load(app, assistantId)
            if (HeartbeatSelfReadPlanner.needsFinalSummary(afterBatches)) {
                publish(
                    app,
                    assistantId,
                    items,
                    message = "原文都读完了，正在把 ${afterBatches.rounds.size} 段摘要再读一遍，写成一篇压缩总摘要……",
                    running = true,
                )
                val (model, providerSetting) = resolveModel(assistantId)
                val finalSummary = summarizeAll(
                    model = model,
                    providerSetting = providerSetting,
                    rounds = afterBatches.rounds,
                )
                HeartbeatSelfReadStore.saveFinalSummary(
                    context = app,
                    assistantId = assistantId,
                    summary = finalSummary,
                    modelName = model.displayName.ifBlank { model.modelId },
                    roundCount = afterBatches.rounds.size,
                )
                val stored = HeartbeatSelfReadStore.load(app, assistantId)
                val covered = stored.coveredIds.toHashSet()
                publish(
                    app,
                    assistantId,
                    items,
                    message = "从头读完了：读完 ${items.count { it.id in covered }} 条，留下 ${stored.rounds.size} 段摘要，压缩总摘要 ${stored.finalSummary.length} 字。",
                    running = false,
                )
            } else {
                val stored = HeartbeatSelfReadStore.load(app, assistantId)
                publish(
                    app,
                    assistantId,
                    items,
                    message = if (stored.rounds.isEmpty()) {
                        "还没有可以读的往昔或心跳。"
                    } else {
                        "从头读完了：留下 ${stored.rounds.size} 段摘要，压缩总摘要 ${stored.finalSummary.length} 字。"
                    },
                    running = false,
                )
            }
        } catch (e: CancellationException) {
            stateFlow(assistantId).update {
                it.copy(
                    running = false,
                    message = "先停下了。已经读完的 ${HeartbeatSelfReadStore.load(app, assistantId).rounds.size} 段摘要都留着，下次可以接着读。",
                )
            }
            throw e
        } catch (e: Exception) {
            stateFlow(assistantId).update {
                it.copy(
                    running = false,
                    message = "读到一半停住了：${e.message ?: e.javaClass.simpleName}。已经留下的摘要都留着，可以稍后再点「接着从头读」。",
                )
            }
        } finally {
            stateFlow(assistantId).update { it.copy(running = false) }
        }
    }

    private fun resolveModel(assistantId: Uuid): Pair<Model, ProviderSetting> {
        val settings = settingsStore.settingsFlow.value
        val assistant = settings.getAssistantById(assistantId)
            ?: error("目标助手不存在，不借用其他助手")
        val model = settings.findModelById(assistant.chatModelId, settings.chatModelId)
            ?: error("该助手还没有可用的聊天模型")
        val providerSetting = model.findProvider(settings.providers)
            ?: error("找不到模型「${model.displayName.ifBlank { model.modelId }}」所属的供应商")
        return model to providerSetting
    }

    private suspend fun generateWithRetry(
        model: Model,
        providerSetting: ProviderSetting,
        systemPrompt: String,
        userPrompt: String,
        waitingContext: String,
    ): String {
        var attempt = 0
        while (true) {
            try {
                return providerManager.getProviderByType(providerSetting)
                    .generateText(
                        providerSetting = providerSetting,
                        messages = listOf(
                            UIMessage.system(systemPrompt),
                            UIMessage.user(userPrompt),
                        ),
                        params = backgroundTextGenerationParams(
                            model = model,
                            sessionId = Uuid.random(),
                            reasoningLevel = ReasoningLevel.OFF,
                        ),
                    )
                    .message
                    .toText()
                    .trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isRateLimited(e) || attempt >= rateLimitWaitSeconds.size) throw e
                val waitSeconds = rateLimitWaitSeconds[attempt]
                attempt += 1
                stateFlow(assistantId).update {
                    it.copy(
                        message = "模型接口限流了，先等 $waitSeconds 秒再自动接着读（$waitingContext）…",
                    )
                }
                delay(waitSeconds * 1000L)
                stateFlow(assistantId).update { it.copy(message = null) }
            }
        }
    }

    private fun cleanModelOutput(raw: String): String = raw.trim()
        .removePrefix("```text")
        .removePrefix("```markdown")
        .removePrefix("```")
        .substringBeforeLast("```")
        .trim()

    /**
     * 把每一段摘要都再读一遍，写成一篇压缩总摘要。
     * 分段摘要通常一次能全部放下；实在太多时按篇幅分组，先把组内并短，再继续往上合并。
     */
    private suspend fun summarizeAll(
        model: Model,
        providerSetting: ProviderSetting,
        rounds: List<HeartbeatSelfReadRound>,
    ): String {
        var summaries = rounds.map { HeartbeatSelfReadPlanner.formatRoundForDigest(it) }
        var level = 0
        while (true) {
            if (level > 8) error("分段摘要太多，合并了多层还没有收成一篇")
            val chunks = HeartbeatSelfReadPlanner.groupSummaries(summaries)
            val finalPass = chunks.size == 1
            if (!finalPass) {
                stateFlow(assistantId).update {
                    it.copy(message = "摘要比较多，先分成 ${chunks.size} 组合并（第 ${level + 1} 层）……")
                }
            }
            val outputs = ArrayList<String>(chunks.size)
            chunks.forEachIndexed { index, chunk ->
                if (!finalPass) {
                    stateFlow(assistantId).update {
                        it.copy(message = "摘要比较多，正在合并第 ${index + 1}/${chunks.size} 组（第 ${level + 1} 层）……")
                    }
                }
                val raw = generateWithRetry(
                    model = model,
                    providerSetting = providerSetting,
                    systemPrompt = HeartbeatSelfReadPlanner.digestSystemPrompt(finalPass),
                    userPrompt = HeartbeatSelfReadPlanner.buildDigestUserPrompt(chunk, finalPass),
                    waitingContext = "分段摘要都留着",
                )
                val text = cleanModelOutput(raw)
                if (text.isBlank()) error("模型没有留下压缩摘要")
                outputs.add(text)
            }
            if (finalPass) return outputs.first()
            summaries = outputs
            level++
        }
    }

    private fun isRateLimited(error: Throwable): Boolean {
        val text = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase()
        return text.contains("429") ||
            text.contains("rate limit") ||
            text.contains("too many requests") ||
            text.contains("rpm limit") ||
            text.contains("50601")
    }

    private fun buildItems(app: Context, assistantId: Uuid): List<HeartbeatSelfReadItem> {
        val archive = ArchiveStore.load(app, assistantId).entries
        val heartbeats = HeartbeatArchiveStore.load(app, assistantId)
        return HeartbeatSelfReadPlanner.buildItems(archive, heartbeats)
    }

    private fun publish(
        app: Context,
        assistantId: Uuid,
        items: List<HeartbeatSelfReadItem>,
        message: String?,
        running: Boolean,
    ) {
        val stored = HeartbeatSelfReadStore.load(app, assistantId)
        val covered = stored.coveredIds.toHashSet()
        stateFlow(assistantId).value = HeartbeatSelfReadStatus(
            running = running,
            archiveCount = items.count { it.source == "archive" },
            heartbeatCount = items.count { it.source == "heartbeat" },
            totalItems = items.size,
            coveredCount = items.count { it.id in covered },
            remainingBatches = HeartbeatSelfReadPlanner.remainingBatches(items, covered),
            rounds = stored.rounds,
            message = message,
            formatVersion = stored.formatVersion,
            finalSummary = stored.finalSummary,
            finalSummaryAt = stored.finalSummaryAt,
            finalSummaryModelName = stored.finalSummaryModelName,
            finalSummaryRoundCount = stored.finalSummaryRoundCount,
            needsFinalSummary = HeartbeatSelfReadPlanner.needsFinalSummary(stored),
        )
    }
}
