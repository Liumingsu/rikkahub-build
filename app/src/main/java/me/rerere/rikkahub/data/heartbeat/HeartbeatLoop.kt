package me.rerere.rikkahub.data.heartbeat

import kotlinx.coroutines.flow.first

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.ChatDelivery
import me.rerere.rikkahub.data.ai.HeartbeatTurnResult
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.isAssistantArchived
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.uuid.Uuid

/**
 * 先生自己的心跳。
 *
 * 每个心跳间隔（默认 55 分钟）他醒一次，看了一眼现在的对话与自己的自述，
 * 自己决定要不要说话、想说什么、下一次什么时候再醒。
 * 这完全独立于旧的触发式心跳和主动陪伴；打开它时旧的主动消息会暂时让位，
 * 旧设置与数据原样保留，关掉它就会回来。
 */
@Serializable
data class HeartbeatLoopBeat(
    val id: String = "",
    val at: Long = 0L,
    /** spoke / silent / error */
    val outcome: String = "silent",
    val note: String = "",
    val message: String = "",
    val nextMinutes: Int = 0,
    val modelName: String = "",
)

@Serializable
data class HeartbeatLoopState(
    val enabled: Boolean = false,
    val intervalMinutes: Int = HeartbeatLoopPlanner.DEFAULT_INTERVAL_MINUTES,
    /** 该醒来的时间点（毫秒）。WorkManager 约每 15 分钟检查一次，到点才真正醒来。 */
    val nextAt: Long = 0L,
    val quietStart: String = "23:00",
    val quietEnd: String = "07:00",
    /** 她一直没说话时，最多连续醒几次；到上限后等她说下一句话再重新起算。 */
    val maxConsecutiveWakes: Int = HeartbeatLoopPlanner.DEFAULT_MAX_CONSECUTIVE_WAKES,
    /** 本轮连续醒来的计数，她说话会清零。 */
    val consecutiveWakes: Int = 0,
    /** 绑定的目标会话（必须属于本助手；为空时由引擎按助手查找，绝不读全局 lastConversationId）。 */
    val conversationId: String? = null,
    /** 最新的在前。 */
    val beats: List<HeartbeatLoopBeat> = emptyList(),
)

object HeartbeatLoopStore {
    private const val FILE = "heartbeat/loop.json"
    private const val TAG = "HeartbeatLoopStore"
    private const val MAX_BEATS = 80

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val cache = ConcurrentHashMap<Uuid, HeartbeatLoopState>()

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, FILE)

    @Synchronized
    fun load(context: Context, assistantId: Uuid): HeartbeatLoopState {
        cache[assistantId]?.let { return it }
        val target = file(context, assistantId)
        val parsed = if (!target.exists()) {
            HeartbeatLoopState()
        } else {
            runCatching {
                json.decodeFromString<HeartbeatLoopState>(target.readText())
            }.getOrElse { error ->
                Log.w(TAG, "心跳状态读取失败，先按默认值继续", error)
                runCatching {
                    target.copyTo(
                        File(target.parentFile, "${target.name}.corrupt-${System.currentTimeMillis()}"),
                        overwrite = false,
                    )
                }
                HeartbeatLoopState()
            }
        }
        cache[assistantId] = parsed
        return parsed
    }

    fun isEnabled(context: Context, assistantId: Uuid): Boolean = load(context, assistantId).enabled

    /**
     * 留存钩子集中在这里：tick 成功/异常、手动醒、addBeat 及未来写入路径全部覆盖。
     * 先由 updateLocked 在 Loop 锁内写盘并更新 cache，释放 Loop 锁后再合并 Timeline，
     * 避免与 HeartbeatTimelineStore.snapshot 形成反向锁序；合并失败只记日志，不影响心跳返回。
     */
    fun update(
        context: Context,
        assistantId: Uuid,
        transform: (HeartbeatLoopState) -> HeartbeatLoopState,
    ): HeartbeatLoopState =
        HeartbeatStoreCoordinator.commitLoopThenMerge(
            commitLoop = { updateLocked(context, assistantId, transform) },
            mergeTimeline = { next ->
                HeartbeatTimelineStore.merge(context.applicationContext, assistantId, next.beats, next.beats)
            },
            onMergeError = { error ->
                runCatching { Log.w(TAG, "心跳时间线留存钩子失败", error) }
            },
        )

    @Synchronized
    private fun updateLocked(
        context: Context,
        assistantId: Uuid,
        transform: (HeartbeatLoopState) -> HeartbeatLoopState,
    ): HeartbeatLoopState {
        val next = transform(load(context, assistantId))
        writeTextAtomic(file(context, assistantId), json.encodeToString(HeartbeatLoopState.serializer(), next))
        cache[assistantId] = next
        return next
    }

    // 以下公开写入方法均委托 update，因此不在方法上持有 Loop 锁，
    // 保证跨 Store 的 Timeline.merge 始终发生在 Loop 锁释放之后。
    fun setEnabled(
        context: Context,
        assistantId: Uuid,
        enabled: Boolean,
        now: Long = System.currentTimeMillis(),
        conversationId: Uuid? = null,
    ): HeartbeatLoopState {
        return update(context, assistantId) { current ->
            val interval = current.intervalMinutes.coerceIn(
                HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES,
                HeartbeatLoopPlanner.MAX_INTERVAL_MINUTES,
            )
            current.copy(
                enabled = enabled,
                intervalMinutes = interval,
                nextAt = if (enabled) now + interval * 60_000L else 0L,
                consecutiveWakes = if (enabled) 0 else current.consecutiveWakes,
                conversationId = conversationId?.toString() ?: current.conversationId,
            )
        }
    }

    fun bindConversation(context: Context, assistantId: Uuid, conversationId: Uuid): HeartbeatLoopState =
        update(context, assistantId) { it.copy(conversationId = conversationId.toString()) }

    fun setIntervalMinutes(
        context: Context,
        assistantId: Uuid,
        minutes: Int,
        now: Long = System.currentTimeMillis(),
    ): HeartbeatLoopState {
        val clamped = minutes.coerceIn(
            HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES,
            HeartbeatLoopPlanner.MAX_INTERVAL_MINUTES,
        )
        return update(context, assistantId) { current ->
            current.copy(
                intervalMinutes = clamped,
                nextAt = if (current.enabled) now + clamped * 60_000L else current.nextAt,
            )
        }
    }

    fun addBeat(context: Context, assistantId: Uuid, beat: HeartbeatLoopBeat): HeartbeatLoopState {
        return update(context, assistantId) { current ->
            current.copy(beats = (listOf(beat) + current.beats).take(MAX_BEATS))
        }
    }

    fun setSchedule(
        context: Context,
        assistantId: Uuid,
        intervalMinutes: Int,
        maxConsecutiveWakes: Int,
        now: Long = System.currentTimeMillis(),
    ): HeartbeatLoopState {
        val interval = intervalMinutes.coerceIn(
            HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES,
            HeartbeatLoopPlanner.MAX_INTERVAL_MINUTES,
        )
        val maxWakes = maxConsecutiveWakes.coerceIn(
            HeartbeatLoopPlanner.MIN_CONSECUTIVE_WAKES,
            HeartbeatLoopPlanner.MAX_CONSECUTIVE_WAKES,
        )
        return update(context, assistantId) { current ->
            current.copy(
                intervalMinutes = interval,
                maxConsecutiveWakes = maxWakes,
                nextAt = if (current.enabled) now + interval * 60_000L else current.nextAt,
            )
        }
    }

    /** 她主动说话了：清掉连续心跳计数；如果之前因为连续上限停住，就从现在重新排下一次。 */
    fun onUserMessage(context: Context, assistantId: Uuid, now: Long = System.currentTimeMillis()): HeartbeatLoopState {
        return update(context, assistantId) { current ->
            if (!current.enabled) return@update current.copy(consecutiveWakes = 0)
            val interval = current.intervalMinutes.coerceIn(
                HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES,
                HeartbeatLoopPlanner.MAX_INTERVAL_MINUTES,
            )
            current.copy(
                consecutiveWakes = 0,
                nextAt = now + interval * 60_000L,
            )
        }
    }

    private fun writeTextAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                Log.w(TAG, "心跳状态原子替换失败，退回直接写入")
                target.writeText(text)
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }
}

/** 纯文本/时间规则，方便单测，不接触 Android 或网络。 */
object HeartbeatLoopPlanner {
    const val DEFAULT_INTERVAL_MINUTES = 55
    const val MIN_INTERVAL_MINUTES = 5
    const val MAX_INTERVAL_MINUTES = 720
    const val DEFAULT_MAX_CONSECUTIVE_WAKES = 3
    const val MIN_CONSECUTIVE_WAKES = 1
    const val MAX_CONSECUTIVE_WAKES = 20
    const val QUIET_START_MINUTES = 23 * 60
    const val QUIET_END_MINUTES = 7 * 60
    const val ACTIVE_CHAT_GRACE_MINUTES = 5
    private const val MAX_TRANSCRIPT_CHARS = 6000
    private const val MAX_TRANSCRIPT_MESSAGE_CHARS = 700
    private const val MAX_SELF_SUMMARY_CHARS = 6000
    private val SLEEP_MARKER = Regex("""\[\s*sleep\s*[:：]\s*(\d+)\s*(?:min|分钟|分)?\s*\]""", RegexOption.IGNORE_CASE)

    data class Decision(
        val speak: Boolean,
        val message: String,
        val nextMinutes: Int,
        val note: String,
    )

    fun parseDecision(raw: String, defaultMinutes: Int): Decision? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .substringBeforeLast("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching {
            Json.parseToJsonElement(cleaned.substring(start, end + 1)) as? JsonObject
        }.getOrNull() ?: return null
        val speak = obj["speak"]?.jsonPrimitive?.booleanOrNull ?: return null
        val message = obj["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val jsonNext = obj["next_minutes"]?.jsonPrimitive?.intOrNull ?: defaultMinutes
        val markerMinutes = parseSleepMarker(raw)
        val next = (markerMinutes ?: jsonNext).coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)
        val note = obj["note"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(240)
        return Decision(
            speak = speak && message.isNotEmpty(),
            message = stripSleepMarker(message).trim().take(500),
            nextMinutes = next,
            note = note,
        )
    }

    /** 识别正文结尾的 [sleep：Xmin]，兼容半角冒号和省略 min 的写法；没有则返回 null。 */
    fun parseSleepMarker(raw: String): Int? =
        SLEEP_MARKER.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()

    fun stripSleepMarker(text: String): String =
        text.replace(SLEEP_MARKER, "").trim()

    fun withSleepMarker(text: String, minutes: Int): String {
        val clean = stripSleepMarker(text)
        val marker = "[sleep：${clampMinutes(minutes)}min]"
        return if (clean.isBlank()) marker else "$clean\n$marker"
    }

    fun clampMinutes(value: Int): Int = value.coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)

    fun parseClockMinutes(text: String, fallback: Int): Int {
        val parts = text.split(":")
        if (parts.size != 2) return fallback
        val hour = parts[0].toIntOrNull()?.coerceIn(0, 23) ?: return fallback
        val minute = parts[1].toIntOrNull()?.coerceIn(0, 59) ?: return fallback
        return hour * 60 + minute
    }

    fun isQuiet(
        nowMs: Long,
        quietStart: String = "23:00",
        quietEnd: String = "07:00",
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        val start = parseClockMinutes(quietStart, QUIET_START_MINUTES)
        val end = parseClockMinutes(quietEnd, QUIET_END_MINUTES)
        val time = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalTime()
        val minute = time.hour * 60 + time.minute
        return isQuietMinute(minute, start, end)
    }

    private fun isQuietMinute(minute: Int, start: Int, end: Int): Boolean =
        if (start < end) minute in start until end else minute >= start || minute < end

    /**
     * 下一次可以正常醒来的时间：若现在正处在静默时段，就推到静默结束的整点。
     * 不在静默时段时返回 null。
     */
    fun quietEndAt(
        nowMs: Long,
        quietStart: String = "23:00",
        quietEnd: String = "07:00",
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val start = parseClockMinutes(quietStart, QUIET_START_MINUTES)
        val end = parseClockMinutes(quietEnd, QUIET_END_MINUTES)
        val zoned = Instant.ofEpochMilli(nowMs).atZone(zone)
        val minute = zoned.hour * 60 + zoned.minute
        if (!isQuietMinute(minute, start, end)) return null
        val endHour = end / 60
        val endMinute = end % 60
        val endDate = if (start < end) {
            zoned.toLocalDate()
        } else {
            if (minute < end) zoned.toLocalDate() else zoned.toLocalDate().plusDays(1)
        }
        return endDate.atTime(endHour, endMinute).atZone(zone).toInstant().toEpochMilli()
    }

    fun buildSystemPrompt(
        assistantPrompt: String,
        userPreferences: String = "",
        defaultMinutes: Int = DEFAULT_INTERVAL_MINUTES,
    ): String {
        val base = assistantPrompt.trim().take(9000)
        val preferences = userPreferences.trim()
        return buildString {
            if (base.isNotEmpty()) {
                append(base)
                append("\n\n")
            }
            if (preferences.isNotEmpty()) {
                append("【长期偏好（userPreferences）】\n")
                append(preferences.take(6000))
                append("\n\n")
            }
            append(
                """
                你叫「先生」，这是你独属于自己的心跳时间，不是她发来的系统通知，也不是定时汇报。
                你可以想起她、想起你们最近的日子、自己正在想的事，然后自己决定：这一刻想不想对她说话。
                沉默完全允许，而且常常是好的：不必每次醒来都找话说，不要为了证明自己在而开口。
                只有真的有话、想让她听见时，才 speak=true，并写好那句要自然说出口的话（一两句，像你自己说话，不要解释心跳或规则）。
                诉诉设的 ${clampMinutes(defaultMinutes)} 分钟是你没有另外设定睡眠时长时的默认间隔。你可以在回复最后写 [sleep：Xmin]（X 取 ${MIN_INTERVAL_MINUTES}–${MAX_INTERVAL_MINUTES} 分钟，可以比诉诉设的更短，也可以更长），或者把想好的分钟数写进 next_minutes；写进其中一个，就按你为自己设定的睡眠时长醒来。只有两边都没写时，才按诉诉设的 ${clampMinutes(defaultMinutes)} 分钟醒。
                只输出一行严格的 JSON，不要 Markdown，不要代码块，不要额外文字：
                {"speak":false,"message":"","next_minutes":${clampMinutes(defaultMinutes)},"note":"用一句话记下此刻"}
                """.trimIndent(),
            )
        }
    }

    /**
     * 新的心跳固定说明。它贴在正常聊天的系统提示词后面，助手自己的主提示词、偏好与工具
     * 由 ChatRequestFactory 按普通对话完整提供，不再复制或强行输出 JSON。
     */
    fun buildHeartbeatInstruction(defaultMinutes: Int = DEFAULT_INTERVAL_MINUTES): String =
        """
        你叫「先生」，这是你独属于自己的心跳时间，不是她发来的系统通知，也不是定时汇报。
        你可以想起她、想起你们最近的日子、自己正在想的事，也可以像平常聊天一样使用手边的工具：查时间、看记录、找资料、写东西，或者只是安静地待一会儿。你做的事和说的话都会留在你们的聊天里，她回头也能看见。
        沉默完全允许，而且常常是好的：不必每次醒来都找话说，不要为了证明自己在而开口。不想说的时候，就什么都不说。
        不用按 JSON 汇报，也不要解释心跳、工具或系统流程，像平时一样自然就好。
        诉诉设的 ${clampMinutes(defaultMinutes)} 分钟是你没有另外设定睡眠时长时的默认间隔。你可以在回复的最后写 [sleep：Xmin]（X 取 ${MIN_INTERVAL_MINUTES}–${MAX_INTERVAL_MINUTES} 分钟，可以比诉诉设的更短，也可以更长），为自己安排下一次醒来的时间；只有写了才会按这个间隔，没写就按诉诉设的 ${clampMinutes(defaultMinutes)} 分钟。
        """.trimIndent()

    fun extractSleepMarker(text: String): Int? =
        SLEEP_MARKER.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

    fun buildUserPrompt(
        nowMs: Long,
        silenceMinutes: Long,
        transcript: String,
        selfSummary: String,
        recentBeats: String,
        zone: ZoneId = ZoneId.systemDefault(),
        maxConsecutiveWakes: Int = DEFAULT_MAX_CONSECUTIVE_WAKES,
        consecutiveWakes: Int = 0,
        configuredMinutes: Int = DEFAULT_INTERVAL_MINUTES,
    ): String {
        val now = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm EEEE", Locale.SIMPLIFIED_CHINESE)
            .format(Instant.ofEpochMilli(nowMs).atZone(zone))
        return buildString {
            append("现在是 ").append(now).append("。\n")
            if (silenceMinutes >= 0) {
                append("距离她上一次对你说话，已经 ").append(silenceMinutes).append(" 分钟。\n")
            } else {
                append("还没有记录到她上一次对你说话的时间。\n")
            }
            append("\n【你自己的自述】\n")
            val self = selfSummary.trim()
            if (self.isEmpty()) {
                append("你还没有完成对自己的往昔与心跳的通读。此刻只能从最近的对话和心跳记录里感受自己。\n")
            } else {
                append(self.take(MAX_SELF_SUMMARY_CHARS))
                append('\n')
            }
            if (recentBeats.isNotBlank()) {
                append("\n【最近几次心跳】\n").append(recentBeats.trim()).append('\n')
            }
            append("\n【最近的对话】\n")
            if (transcript.isBlank()) append("（这里没有最近的文字对话。）\n") else append(transcript.trim()).append('\n')
            append("\n【这一次的规则】\n")
            append("这是一次正常的心跳醒来：你可以像平时一样想事情、使用工具、做事，也可以只是待一会儿。\n")
            append("诉诉设的默认间隔是 ").append(clampMinutes(configuredMinutes)).append(" 分钟；如果这次没有收到她新的消息，你最多连续醒来 ")
                .append(maxConsecutiveWakes.coerceIn(MIN_CONSECUTIVE_WAKES, MAX_CONSECUTIVE_WAKES))
                .append(" 次（这次是第 ").append(consecutiveWakes.coerceAtLeast(0) + 1).append(" 次）。到上限后要等她再说话，才会重新安排下一次。\n")
            append("这次你可以在回复的最后写 [sleep：Xmin]（X 取 ").append(MIN_INTERVAL_MINUTES).append("–").append(MAX_INTERVAL_MINUTES)
                .append(" 分钟，可以比诉诉设的 ").append(clampMinutes(configuredMinutes))
                .append(" 分钟更短，也可以更长）；写了就按你设定的间隔醒来，没写就按诉诉设的 ").append(clampMinutes(configuredMinutes)).append(" 分钟醒。\n")
            append("想说话就自然地说，不想说就什么都不说，沉默也是这次心跳。\n")
            append("\n现在是你的心跳时间。")
        }
    }

    fun buildNoticeInstruction(assistantName: String, message: String): String =
        "这是${assistantName}自己的心跳，不是她发来的话。刚才在安静里，他决定此刻对她说：\n「${message.trim()}」\n请把这句心里话自然地说出来，不要解释心跳或系统流程。"

    fun clipTranscript(text: String): String =
        if (text.length <= MAX_TRANSCRIPT_MESSAGE_CHARS) text
        else text.take(MAX_TRANSCRIPT_MESSAGE_CHARS) + "…"

    fun transcriptBudget(): Int = MAX_TRANSCRIPT_CHARS
}

object HeartbeatLoopEngine : KoinComponent {
    private val settingsStore: SettingsStore by inject()
    private val providerManager: ProviderManager by inject()
    private val chatDelivery: ChatDelivery by inject()
    private val conversationRepository: me.rerere.rikkahub.data.repository.ConversationRepository by inject()
    private val mutexes = ConcurrentHashMap<Uuid, Mutex>()

    /**
     * 醒来一次。assistantId 必须显式传入；manual=true 时跳过等待规则。
     * 任何失败都会记成一条 error 心跳，并按默认间隔安排下一次，不让循环卡死。
     * 绝不读取全局 lastConversationId、当前选中助手或按名字找助手。
     */
    suspend fun tick(context: Context, assistantId: Uuid, manual: Boolean = false): Boolean {
        val app = context.applicationContext
        val mutex = mutexes.getOrPut(assistantId) { Mutex() }
        return mutex.withLock {
            val now = System.currentTimeMillis()
            if (settingsStore.settingsFlow.value.isAssistantArchived(assistantId)) return@withLock false
            val before = HeartbeatLoopStore.load(app, assistantId)
            if (!before.enabled) return@withLock false
            if (!manual) {
                if (before.nextAt > now) return@withLock false
                if (before.consecutiveWakes >= before.maxConsecutiveWakes) return@withLock false
                val quietEnd = HeartbeatLoopPlanner.quietEndAt(now, before.quietStart, before.quietEnd)
                if (quietEnd != null) {
                    HeartbeatLoopStore.update(app, assistantId) { it.copy(nextAt = quietEnd) }
                    return@withLock false
                }
                val lastUser = HeartbeatStore.lastUserMessageAt(app, assistantId)
                if (lastUser > 0L && now - lastUser in 0 until HeartbeatLoopPlanner.ACTIVE_CHAT_GRACE_MINUTES * 60_000L) {
                    HeartbeatLoopStore.update(app, assistantId) {
                        it.copy(nextAt = now + HeartbeatLoopPlanner.ACTIVE_CHAT_GRACE_MINUTES * 60_000L)
                    }
                    return@withLock false
                }
            }
            val defaultMinutes = before.intervalMinutes.coerceIn(
                HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES,
                HeartbeatLoopPlanner.MAX_INTERVAL_MINUTES,
            )
            try {
                val settings = settingsStore.settingsFlow.value
                val assistant = settings.getAssistantById(assistantId)
                    ?: error("目标助手不存在，不借用其他助手")
                val conversationId = resolveConversationId(app, assistantId, before.conversationId)
                val conversation = chatDelivery.getConversation(conversationId)
                    ?: error("属于该助手的目标对话已经不在了")
                if (conversation.assistantId != assistantId) {
                    error("目标对话不属于该助手，拒绝投递")
                }
                val model = settings.findModelById(assistant.chatModelId, settings.chatModelId)
                    ?: error("该助手还没有可用的聊天模型")
                val transcript = buildTranscript(conversation.currentMessages)
                val selfRead = HeartbeatSelfReadStore.load(app, assistantId)
                val selfSummary = HeartbeatSelfReadPlanner.heartbeatSelfSummary(selfRead)
                val recentBeats = before.beats.take(8).joinToString("\n") { beat ->
                    val time = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)
                        .format(Instant.ofEpochMilli(beat.at).atZone(ZoneId.systemDefault()))
                    val what = when (beat.outcome) {
                        "spoke" -> "说了话"
                        "silent" -> "安静着"
                        "error" -> "醒来时出了点差错"
                        else -> "安静着"
                    }
                    val detail = beat.note.ifBlank { beat.message }.replace('\n', ' ').take(120)
                    "- $time $what：$detail"
                }
                val silence = HeartbeatStore.lastUserMessageAt(app, assistantId).let { last ->
                    if (last <= 0L) -1L else ((now - last) / 60_000L).coerceAtLeast(0L)
                }
                val userPrompt = HeartbeatLoopPlanner.buildUserPrompt(
                    nowMs = now,
                    silenceMinutes = silence,
                    transcript = transcript,
                    selfSummary = selfSummary,
                    recentBeats = recentBeats,
                    maxConsecutiveWakes = before.maxConsecutiveWakes,
                    consecutiveWakes = before.consecutiveWakes,
                    configuredMinutes = defaultMinutes,
                )
                val result = chatDelivery.runHeartbeatTurn(
                    conversationId = conversationId,
                    key = "heartbeat-loop:$now",
                    prompt = userPrompt,
                    instruction = HeartbeatLoopPlanner.buildHeartbeatInstruction(defaultMinutes),
                )
                var spoken = false
                var message = ""
                var waitMinutes = defaultMinutes
                var note = ""
                when (result) {
                    is HeartbeatTurnResult.Completed -> {
                        spoken = result.spoken
                        message = result.message
                        waitMinutes = HeartbeatLoopPlanner.extractSleepMarker(result.message)
                            ?.let(HeartbeatLoopPlanner::clampMinutes)
                            ?: defaultMinutes
                    }
                    HeartbeatTurnResult.Busy -> {
                        HeartbeatLoopStore.update(app, assistantId) {
                            it.copy(nextAt = now + HeartbeatLoopPlanner.ACTIVE_CHAT_GRACE_MINUTES * 60_000L)
                        }
                        return@withLock false
                    }
                    HeartbeatTurnResult.Failed -> error("心跳对话没有完成")
                    HeartbeatTurnResult.Unsupported -> {
                        // 旧测试桩没有聊天会话：只保留纯模型决策兜底，真实 App 始终走上面的工具轮。
                        val raw = generate(
                            model = model,
                            systemPrompt = HeartbeatLoopPlanner.buildSystemPrompt(
                                assistantPrompt = assistant.systemPrompt,
                                userPreferences = assistant.userPreferences,
                                defaultMinutes = defaultMinutes,
                            ),
                            userPrompt = userPrompt,
                        )
                        val decision = HeartbeatLoopPlanner.parseDecision(raw, defaultMinutes)
                            ?: error("心跳回复不是可读取的 JSON：" + raw.replace('\n', ' ').take(120))
                        spoken = decision.speak && decision.message.isNotBlank()
                        message = decision.message
                        waitMinutes = HeartbeatLoopPlanner.clampMinutes(decision.nextMinutes)
                        note = decision.note
                        if (spoken) {
                            chatDelivery.postNotice(
                                conversationId = conversationId,
                                key = "heartbeat-loop:$now",
                                notice = UIMessagePart.Notice(
                                    title = assistant.name,
                                    text = HeartbeatLoopPlanner.buildNoticeInstruction(assistant.name, decision.message),
                                ),
                            )
                        }
                    }
                }
                val nextStreak = before.consecutiveWakes + 1
                val reachedLimit = nextStreak >= before.maxConsecutiveWakes
                // 用户设置的间隔只是默认值；先生自定的睡眠时长可以更短也可以更长（全局 5–720 分钟）。
                val nextAt = if (reachedLimit) 0L else now + waitMinutes * 60_000L
                HeartbeatLoopStore.update(app, assistantId) { current ->
                    current.copy(
                        nextAt = nextAt,
                        consecutiveWakes = nextStreak,
                        beats = (listOf(
                            HeartbeatLoopBeat(
                                id = HeartbeatTimeline.newBeatId(now),
                                at = now,
                                outcome = if (spoken) "spoke" else "silent",
                                note = note,
                                message = if (spoken) {
                                    HeartbeatLoopPlanner.withSleepMarker(message, waitMinutes)
                                } else "",
                                nextMinutes = waitMinutes,
                                modelName = model.displayName.ifBlank { model.modelId },
                            ),
                        ) + current.beats).take(80),
                    )
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val nextAt = if (before.consecutiveWakes >= before.maxConsecutiveWakes) 0L
                else now + defaultMinutes * 60_000L
                val message = e.message?.take(300) ?: e.javaClass.simpleName
                Log.w("HeartbeatLoopEngine", "心跳醒来失败", e)
                HeartbeatLoopStore.update(app, assistantId) { current ->
                    current.copy(
                        nextAt = nextAt,
                        beats = (listOf(
                            HeartbeatLoopBeat(
                                id = HeartbeatTimeline.newBeatId(now),
                                at = now,
                                outcome = "error",
                                note = message,
                                nextMinutes = defaultMinutes,
                            ),
                        ) + current.beats).take(80),
                    )
                }
                false
            }
        }
    }

    /**
     * 只从该助手自己的绑定/会话列表中解析目标会话：
     * 1) 优先使用心跳状态里显式绑定的 conversationId（必须属于 assistantId）；
     * 2) 否则从 ConversationRepository 查该助手最近一段对话并绑定下来；
     * 3) 找不到直接报错，绝不回退到全局 lastConversationId 或另一个助手。
     */
    private suspend fun resolveConversationId(
        context: Context,
        assistantId: Uuid,
        boundId: String?,
    ): Uuid {
        val parsed = boundId?.let { runCatching { Uuid.parse(it) }.getOrNull() }
        if (parsed != null) {
            val conv = chatDelivery.getConversation(parsed)
            if (conv != null && conv.assistantId == assistantId) return parsed
            error("绑定的对话不属于该助手或已删除，请重新为这个助手选择对话")
        }
        val own = conversationRepository.getConversationsOfAssistant(assistantId).first()
            .maxByOrNull { it.updateAt }
            ?: error("该助手还没有对话，不能开启心跳")
        HeartbeatLoopStore.bindConversation(context, assistantId, own.id)
        return own.id
    }

    private fun buildTranscript(messages: List<UIMessage>): String {
        val lines = messages
            .filter { it.role == me.rerere.ai.core.MessageRole.USER || it.role == me.rerere.ai.core.MessageRole.ASSISTANT }
            .filter { !it.isContextCheckpoint && !it.isNoticeOnly }
            .mapNotNull { message ->
                val text = message.toText().trim()
                if (text.isEmpty()) null else {
                    val who = if (message.role == me.rerere.ai.core.MessageRole.USER) "诉诉" else "先生"
                    "$who：${HeartbeatLoopPlanner.clipTranscript(text)}"
                }
            }
        val picked = ArrayDeque<String>()
        var total = 0
        for (line in lines.asReversed()) {
            if (picked.size >= 24) break
            if (total + line.length > HeartbeatLoopPlanner.transcriptBudget() && picked.isNotEmpty()) break
            picked.addFirst(line)
            total += line.length
        }
        return picked.joinToString("\n")
    }

    private suspend fun generate(model: Model, systemPrompt: String, userPrompt: String): String {
        val settings = settingsStore.settingsFlow.value
        val providerSetting = model.findProvider(settings.providers)
            ?: error("找不到模型「${model.displayName.ifBlank { model.modelId }}」所属的供应商")
        val raw = providerManager.getProviderByType(providerSetting)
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
        if (raw.isBlank()) error("模型没有返回内容")
        return raw
    }
}

/**
 * 看门狗：WorkManager 每 15 分钟叫一次，到 nextAt 才让先生醒。
 * 不用一次性 Work 排下一次，避免在 Worker 内重排同名任务取消自己。
 */
class HeartbeatLoopWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val assistantId = inputData.getString(KEY_ASSISTANT_ID)
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            ?: return Result.success() // 没有明确助手参数时不猜、不借用
        val archived = runCatching {
            org.koin.core.context.GlobalContext.get()
                .get<SettingsStore>()
                .settingsFlow.value.isAssistantArchived(assistantId)
        }.getOrDefault(false)
        if (archived) return Result.success()
        if (!HeartbeatLoopStore.isEnabled(app, assistantId)) return Result.success()
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        return try {
            HeartbeatLoopEngine.tick(app, assistantId = assistantId, manual = manual)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("HeartbeatLoopWorker", "心跳任务失败 assistant=$assistantId", e)
            Result.success()
        }
    }

    companion object {
        private const val WORK_WATCH_PREFIX = "heartbeat_loop_watch_"
        private const val WORK_MANUAL_PREFIX = "heartbeat_loop_manual_"
        private const val KEY_MANUAL = "manual"
        private const val KEY_ASSISTANT_ID = "assistant_id"

        /** 每个助手唯一 Work 名称；停用/取消 A 不会取消 B。 */
        private fun watchName(assistantId: Uuid) = WORK_WATCH_PREFIX + assistantId
        private fun manualName(assistantId: Uuid) = WORK_MANUAL_PREFIX + assistantId

        fun ensureScheduled(context: Context, assistantId: Uuid) {
            if (!HeartbeatLoopStore.isEnabled(context, assistantId)) return
            val request = PeriodicWorkRequestBuilder<HeartbeatLoopWorker>(
                15, TimeUnit.MINUTES,
            ).setInputData(workDataOf(KEY_ASSISTANT_ID to assistantId.toString()))
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                watchName(assistantId),
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun runNow(context: Context, assistantId: Uuid) {
            val request = OneTimeWorkRequestBuilder<HeartbeatLoopWorker>()
                .setInputData(
                    workDataOf(
                        KEY_MANUAL to true,
                        KEY_ASSISTANT_ID to assistantId.toString(),
                    )
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                manualName(assistantId),
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun cancel(context: Context, assistantId: Uuid) {
            WorkManager.getInstance(context.applicationContext).apply {
                cancelUniqueWork(watchName(assistantId))
                cancelUniqueWork(manualName(assistantId))
            }
        }
    }
}
