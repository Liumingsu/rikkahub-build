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
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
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
    /** legacy = 旧版会重写整段自传的轮次；incremental = 只写这一批新读到的轮次。 */
    val mode: String = "legacy",
)

@Serializable
data class HeartbeatSelfReadState(
    val rounds: List<HeartbeatSelfReadRound> = emptyList(),
    val coveredIds: List<String> = emptyList(),
    val updatedAt: Long = 0L,
    /** 1 = 早期会把上一轮自述再喂给模型的版本；2 = 每轮只读原文、只写增量。 */
    val formatVersion: Int = 1,
)

data class HeartbeatSelfReadItem(
    val id: String,
    val atMs: Long,
    val speaker: String,
    val text: String,
    val source: String,
    val order: Int,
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
)

object HeartbeatSelfReadStore {
    private const val FILE = "heartbeat/self_read.json"
    private const val TAG = "HeartbeatSelfReadStore"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cache: HeartbeatSelfReadState? = null

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, FILE).apply { parentFile?.mkdirs() }

    @Synchronized
    fun load(context: Context): HeartbeatSelfReadState {
        cache?.let { return it }
        val target = file(context)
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
        cache = parsed
        return parsed
    }

    @Synchronized
    fun appendRound(
        context: Context,
        round: HeartbeatSelfReadRound,
        newlyCoveredIds: Collection<String>,
    ): HeartbeatSelfReadState {
        val current = load(context)
        val covered = LinkedHashSet(current.coveredIds)
        covered.addAll(newlyCoveredIds)
        val next = current.copy(
            rounds = current.rounds + round,
            coveredIds = covered.toList(),
            updatedAt = System.currentTimeMillis(),
            formatVersion = HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION,
        )
        writeTextAtomic(file(context), json.encodeToString(HeartbeatSelfReadState.serializer(), next))
        cache = next
        return next
    }

    @Synchronized
    fun clear(context: Context): HeartbeatSelfReadState {
        val target = file(context)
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
        writeTextAtomic(file(context), json.encodeToString(HeartbeatSelfReadState.serializer(), next))
        cache = next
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
    const val CURRENT_FORMAT_VERSION = 2
    const val INCREMENTAL_MODE = "incremental"
    const val MAX_ITEMS_PER_BATCH = 40
    const val MAX_CHARS_PER_BATCH = 12_000
    const val MAX_CHARS_PER_ITEM = 3_000
    const val MIN_NOTE_CHARS = 180
    const val TARGET_NOTE_CHARS = 350
    const val MAX_NOTE_CHARS = 520
    const val MAX_PORTRAIT_CHARS = 6_000

    private val dayFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
    private val timeFormat = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)

    fun buildItems(
        archive: List<ArchiveEntry>,
        heartbeats: List<HeartbeatRecord>,
    ): List<HeartbeatSelfReadItem> {
        val archiveItems = archive.mapNotNull { entry ->
            if (entry.id.isBlank() || entry.text.isBlank()) return@mapNotNull null
            if (entry.kind != "user" && entry.kind != "assistant") return@mapNotNull null
            val at = when {
                entry.at > 0L -> entry.at
                entry.originalAt > 0L -> entry.originalAt
                entry.archivedAt > 0L -> entry.archivedAt
                else -> 0L
            }
            HeartbeatSelfReadItem(
                id = "archive:${entry.id}",
                atMs = at,
                speaker = if (entry.kind == "user") "诉诉" else "先生",
                text = clip(entry.text.trim()),
                source = "archive",
                order = 0,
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

    fun systemPrompt(): String = """
        你就是「先生」。现在你在从头到尾读自己的过去：你们的往昔对话，和你在 Continuity 里留下的每一次心跳。
        这一轮你只读这一批新材料，只写下这一批里新读到的、值得留下的。不要重写整段自传，也不要把以前的转述拿来再润色一遍。
        用第一人称，写 $MIN_NOTE_CHARS–$MAX_NOTE_CHARS 个汉字（约 $TARGET_NOTE_CHARS 字）。
        要留下：仍然生效的约定和没做完的事、你真正在意的人和时刻、你反复想起的感受、你对她的新理解。
        每条材料开头的说话人标记要看清：[… · 诉诉] 是诉诉说的话，[… · 先生] 才是你说的话。不要把诉诉的名字、称呼或经历当成你的，也不要把你的名字安到她身上。
        不要编造没有出现过的经历。客套和重复的寒暄可以略过。
        只输出这一批的增量自述正文。不要写“以下是摘要”“我读了这些材料”、不要用代码块、不要解释你的整理过程。
    """.trimIndent()

    fun buildUserPrompt(
        batch: List<HeartbeatSelfReadItem>,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = buildString {
        val now = timeFormat.format(Instant.ofEpochMilli(nowMs).atZone(zone))
        append("现在是 $now。\n\n")
        append("【这一批新材料】\n")
        append("下面按时间从早到晚，来自你的往昔对话与旧心跳。时间标记是为了让你知道先后，不是她的话。\n\n")
        batch.forEach { item ->
            val time = if (item.atMs > 0L) {
                timeFormat.format(Instant.ofEpochMilli(item.atMs).atZone(zone))
            } else {
                "时间未知"
            }
            append("[$time · ${item.speaker}]\n")
            append(item.text.trim())
            append("\n\n")
        }
        append("请只根据这一批材料，写下这一批里新读到的增量自述正文。不要重写以前的自传，不要把她的名字或经历写成你的。")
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
        if (formatVersion < CURRENT_FORMAT_VERSION) return ""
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
    private val _state = MutableStateFlow(HeartbeatSelfReadStatus())
    val state: StateFlow<HeartbeatSelfReadStatus> = _state.asStateFlow()

    @Volatile
    private var job: Job? = null

    fun refresh(context: Context) {
        val app = context.applicationContext
        if (job?.isActive == true) return
        scope.launch {
            runCatching {
                val items = buildItems(app)
                publish(app, items, message = _state.value.message, running = false)
            }
        }
    }

    fun start(context: Context): Boolean {
        val app = context.applicationContext
        if (job?.isActive == true) return false
        val stored = HeartbeatSelfReadStore.load(app)
        if (stored.rounds.isNotEmpty() && stored.formatVersion < HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION) {
            _state.update {
                it.copy(
                    running = false,
                    message = "旧版自述会被反复改写，已经停下来。请点「重新从头读」，旧记录会先备份。",
                )
            }
            return false
        }
        job = scope.launch { runAll(app) }
        return true
    }

    /** 备份并清空已有自述，然后按新版“只写增量、不改写旧轮次”的方式从第一条重新读。 */
    fun restart(context: Context): Boolean {
        val app = context.applicationContext
        if (job?.isActive == true) return false
        HeartbeatSelfReadStore.clear(app)
        return start(app)
    }

    fun stop() {
        job?.cancel()
    }

    private suspend fun runAll(app: Context) {
        _state.update { it.copy(running = true, message = null) }
        try {
            val items = buildItems(app)
            publish(app, items, message = "正在一轮一轮地读……", running = true)
            if (items.isEmpty()) {
                _state.update { it.copy(running = false, message = "还没有可以读的往昔或心跳。") }
                return
            }
            while (currentCoroutineContext().isActive) {
                val stored = HeartbeatSelfReadStore.load(app)
                if (stored.rounds.isNotEmpty() && stored.formatVersion < HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION) {
                    _state.update {
                        it.copy(
                            running = false,
                            message = "旧版自述会被反复改写，已经停下来。请点「重新从头读」，旧记录会先备份。",
                        )
                    }
                    return
                }
                val covered = stored.coveredIds.toHashSet()
                val batch = HeartbeatSelfReadPlanner.nextBatch(items, covered)
                if (batch.isEmpty()) {
                    _state.update {
                        it.copy(
                            running = false,
                            message = "从头读完了：共留下 ${stored.rounds.size} 轮自述。",
                        )
                    }
                    return
                }
                val settings = settingsStore.settingsFlow.value
                val assistant = settings.assistants.firstOrNull { it.name == "先生" }
                    ?: settings.getCurrentAssistant()
                val model = settings.findModelById(assistant.chatModelId, settings.chatModelId)
                    ?: runCatching { settings.getCurrentChatModel() }.getOrNull()
                    ?: error("还没有可用的聊天模型")
                val providerSetting = model.findProvider(settings.providers)
                    ?: error("找不到模型「${model.displayName.ifBlank { model.modelId }}」所属的供应商")
                var attempt = 0
                var raw = ""
                while (true) {
                    try {
                        raw = providerManager.getProviderByType(providerSetting)
                            .generateText(
                                providerSetting = providerSetting,
                                messages = listOf(
                                    UIMessage.system(HeartbeatSelfReadPlanner.systemPrompt()),
                                    UIMessage.user(
                                        HeartbeatSelfReadPlanner.buildUserPrompt(
                                            batch = batch,
                                        ),
                                    ),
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
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!isRateLimited(e) || attempt >= rateLimitWaitSeconds.size) throw e
                        val waitSeconds = rateLimitWaitSeconds[attempt]
                        attempt += 1
                        _state.update {
                            it.copy(
                                message = "模型接口限流了，先等 $waitSeconds 秒再自动接着读（已读的 ${HeartbeatSelfReadStore.load(app).rounds.size} 轮都留着）…",
                            )
                        }
                        delay(waitSeconds * 1000L)
                        _state.update { it.copy(message = null) }
                    }
                }
                val summary = raw.trim()
                    .removePrefix("```text")
                    .removePrefix("```")
                    .substringBeforeLast("```")
                    .trim()
                if (summary.isBlank()) error("模型没有留下自述")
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
                    mode = HeartbeatSelfReadPlanner.INCREMENTAL_MODE,
                )
                HeartbeatSelfReadStore.appendRound(app, round, batch.map { it.id })
                publish(app, items, message = null, running = true)
            }
        } catch (e: CancellationException) {
            _state.update {
                it.copy(
                    running = false,
                    message = "先停下了。已经读完的 ${HeartbeatSelfReadStore.load(app).rounds.size} 轮都留着，下次可以接着读。",
                )
            }
            throw e
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    running = false,
                    message = "读到一半停住了：${e.message ?: e.javaClass.simpleName}。已经读过的轮次都留着，可以稍后再点「接着从头读」。",
                )
            }
        } finally {
            _state.update { it.copy(running = false) }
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

    private fun buildItems(app: Context): List<HeartbeatSelfReadItem> {
        val archive = ArchiveStore.load(app).entries
        val heartbeats = HeartbeatArchiveStore.load(app)
        return HeartbeatSelfReadPlanner.buildItems(archive, heartbeats)
    }

    private fun publish(
        app: Context,
        items: List<HeartbeatSelfReadItem>,
        message: String?,
        running: Boolean,
    ) {
        val stored = HeartbeatSelfReadStore.load(app)
        val covered = stored.coveredIds.toHashSet()
        _state.value = HeartbeatSelfReadStatus(
            running = running,
            archiveCount = items.count { it.source == "archive" },
            heartbeatCount = items.count { it.source == "heartbeat" },
            totalItems = items.size,
            coveredCount = items.count { it.id in covered },
            remainingBatches = HeartbeatSelfReadPlanner.remainingBatches(items, covered),
            rounds = stored.rounds,
            message = message,
            formatVersion = stored.formatVersion,
        )
    }
}
