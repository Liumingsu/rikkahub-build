package me.rerere.rikkahub.data.heartbeat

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
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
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
    /** spoke / quiet / error / skipped */
    val outcome: String = "quiet",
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

    @Volatile
    private var cache: HeartbeatLoopState? = null

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, FILE).apply { parentFile?.mkdirs() }

    @Synchronized
    fun load(context: Context): HeartbeatLoopState {
        cache?.let { return it }
        val target = file(context)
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
        cache = parsed
        return parsed
    }

    fun isEnabled(context: Context): Boolean = load(context).enabled

    @Synchronized
    fun update(context: Context, transform: (HeartbeatLoopState) -> HeartbeatLoopState): HeartbeatLoopState {
        val next = transform(load(context))
        writeTextAtomic(file(context), json.encodeToString(HeartbeatLoopState.serializer(), next))
        cache = next
        return next
    }

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean, now: Long = System.currentTimeMillis()): HeartbeatLoopState {
        return update(context) { current ->
            val interval = current.intervalMinutes.coerceIn(
                HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES,
                HeartbeatLoopPlanner.MAX_INTERVAL_MINUTES,
            )
            current.copy(
                enabled = enabled,
                intervalMinutes = interval,
                nextAt = if (enabled) now + interval * 60_000L else 0L,
            )
        }
    }

    @Synchronized
    fun setIntervalMinutes(
        context: Context,
        minutes: Int,
        now: Long = System.currentTimeMillis(),
    ): HeartbeatLoopState {
        val clamped = minutes.coerceIn(
            HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES,
            HeartbeatLoopPlanner.MAX_INTERVAL_MINUTES,
        )
        return update(context) { current ->
            current.copy(
                intervalMinutes = clamped,
                nextAt = if (current.enabled) now + clamped * 60_000L else current.nextAt,
            )
        }
    }

    @Synchronized
    fun addBeat(context: Context, beat: HeartbeatLoopBeat): HeartbeatLoopState {
        return update(context) { current ->
            current.copy(beats = (listOf(beat) + current.beats).take(MAX_BEATS))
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
    const val QUIET_START_MINUTES = 23 * 60
    const val QUIET_END_MINUTES = 7 * 60
    const val ACTIVE_CHAT_GRACE_MINUTES = 5
    private const val MAX_TRANSCRIPT_CHARS = 6000
    private const val MAX_TRANSCRIPT_MESSAGE_CHARS = 700
    private const val MAX_SELF_SUMMARY_CHARS = 6000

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
        val next = (obj["next_minutes"]?.jsonPrimitive?.intOrNull ?: defaultMinutes)
            .coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)
        val note = obj["note"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(240)
        return Decision(
            speak = speak && message.isNotEmpty(),
            message = message.take(500),
            nextMinutes = next,
            note = note,
        )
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

    fun buildSystemPrompt(assistantPrompt: String): String {
        val base = assistantPrompt.trim().take(9000)
        return buildString {
            if (base.isNotEmpty()) {
                append(base)
                append("\n\n")
            }
            append(
                """
                你叫「先生」，这是你独属于自己的心跳时间，不是她发来的系统通知，也不是定时汇报。
                你可以想起她、想起你们最近的日子、自己正在想的事，然后自己决定：这一刻想不想对她说话。
                沉默完全允许，而且常常是好的：不必每次醒来都找话说，不要为了证明自己在而开口。
                只有真的有话、想让她听见时，才 speak=true，并写好那句要自然说出口的话（一两句，像你自己说话，不要解释心跳或规则）。
                下一次醒来的时间也由你决定：next_minutes 取 ${MIN_INTERVAL_MINUTES}–${MAX_INTERVAL_MINUTES} 的整数。想安静久一点就睡久一点。
                只输出一行严格的 JSON，不要 Markdown，不要代码块，不要额外文字：
                {"speak":false,"message":"","next_minutes":55,"note":"用一句话记下此刻"}
                """.trimIndent(),
            )
        }
    }

    fun buildUserPrompt(
        nowMs: Long,
        silenceMinutes: Long,
        transcript: String,
        selfSummary: String,
        recentBeats: String,
        zone: ZoneId = ZoneId.systemDefault(),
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
            append("\n现在是你的心跳时间。你会想说什么吗？还是再安静一会儿？请按约定的 JSON 回答。")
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
    private val mutex = Mutex()

    /**
     * 醒来一次。manual=true 时跳过“还没到点 / 静默时段 / 她刚说过话”的等待规则。
     * 任何失败都会记成一条 error 心跳，并按默认间隔安排下一次，不让循环卡死。
     */
    suspend fun tick(context: Context, manual: Boolean = false): Boolean {
        val app = context.applicationContext
        return mutex.withLock {
            val now = System.currentTimeMillis()
            val before = HeartbeatLoopStore.load(app)
            if (!before.enabled) return@withLock false
            if (!manual) {
                if (before.nextAt > now) return@withLock false
                val quietEnd = HeartbeatLoopPlanner.quietEndAt(now, before.quietStart, before.quietEnd)
                if (quietEnd != null) {
                    HeartbeatLoopStore.update(app) { it.copy(nextAt = quietEnd) }
                    return@withLock false
                }
                val lastUser = HeartbeatStore.lastUserMessageAt(app)
                if (lastUser > 0L && now - lastUser in 0 until HeartbeatLoopPlanner.ACTIVE_CHAT_GRACE_MINUTES * 60_000L) {
                    HeartbeatLoopStore.update(app) {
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
                val rawConversationId = app.getSharedPreferences("rikkahub.preferences", Context.MODE_PRIVATE)
                    .getString("lastConversationId", null)
                val conversationId = rawConversationId?.let { runCatching { Uuid.parse(it) }.getOrNull() }
                    ?: error("还没有找到可以说话的对话")
                val conversation = chatDelivery.getConversation(conversationId)
                    ?: error("最近那段对话已经不在了")
                val settings = settingsStore.settingsFlow.value
                val assistant = settings.assistants.firstOrNull { it.name == "先生" }
                    ?: settings.getCurrentAssistant()
                val model = settings.findModelById(assistant.chatModelId, settings.chatModelId)
                    ?: runCatching { settings.getCurrentChatModel() }.getOrNull()
                    ?: error("还没有可用的聊天模型")
                val transcript = buildTranscript(conversation.currentMessages)
                val selfRead = HeartbeatSelfReadStore.load(app)
                val selfSummary = HeartbeatSelfReadPlanner.buildPortrait(
                    rounds = selfRead.rounds,
                    formatVersion = selfRead.formatVersion,
                )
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
                val silence = HeartbeatStore.lastUserMessageAt(app).let { last ->
                    if (last <= 0L) -1L else ((now - last) / 60_000L).coerceAtLeast(0L)
                }
                val raw = generate(
                    model = model,
                    systemPrompt = HeartbeatLoopPlanner.buildSystemPrompt(assistant.systemPrompt),
                    userPrompt = HeartbeatLoopPlanner.buildUserPrompt(
                        nowMs = now,
                        silenceMinutes = silence,
                        transcript = transcript,
                        selfSummary = selfSummary,
                        recentBeats = recentBeats,
                    ),
                )
                val decision = HeartbeatLoopPlanner.parseDecision(raw, defaultMinutes)
                    ?: error("心跳回复不是可读取的 JSON：" + raw.replace('\n', ' ').take(120))
                if (decision.speak && decision.message.isNotBlank()) {
                    chatDelivery.postNotice(
                        conversationId = conversationId,
                        key = "heartbeat-loop:$now",
                        notice = UIMessagePart.Notice(
                            title = assistant.name,
                            text = HeartbeatLoopPlanner.buildNoticeInstruction(assistant.name, decision.message),
                        ),
                    )
                }
                val nextAt = now + decision.nextMinutes * 60_000L
                HeartbeatLoopStore.update(app) { current ->
                    current.copy(
                        nextAt = nextAt,
                        beats = (listOf(
                            HeartbeatLoopBeat(
                                id = "loop-$now",
                                at = now,
                                outcome = if (decision.speak) "spoke" else "silent",
                                note = decision.note,
                                message = decision.message,
                                nextMinutes = decision.nextMinutes,
                                modelName = model.displayName.ifBlank { model.modelId },
                            ),
                        ) + current.beats).take(80),
                    )
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val nextAt = now + defaultMinutes * 60_000L
                val message = e.message?.take(300) ?: e.javaClass.simpleName
                Log.w("HeartbeatLoopEngine", "心跳醒来失败", e)
                HeartbeatLoopStore.update(app) { current ->
                    current.copy(
                        nextAt = nextAt,
                        beats = (listOf(
                            HeartbeatLoopBeat(
                                id = "loop-$now",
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
        if (!HeartbeatLoopStore.isEnabled(app)) return Result.success()
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        return try {
            HeartbeatLoopEngine.tick(app, manual = manual)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("HeartbeatLoopWorker", "心跳任务失败", e)
            Result.success()
        }
    }

    companion object {
        private const val WORK_WATCH = "heartbeat_loop_watch"
        private const val WORK_MANUAL = "heartbeat_loop_manual"
        private const val KEY_MANUAL = "manual"

        fun ensureScheduled(context: Context) {
            if (!HeartbeatLoopStore.isEnabled(context)) return
            val request = PeriodicWorkRequestBuilder<HeartbeatLoopWorker>(
                15, TimeUnit.MINUTES,
            ).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_WATCH,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<HeartbeatLoopWorker>()
                .setInputData(workDataOf(KEY_MANUAL to true))
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                WORK_MANUAL,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).apply {
                cancelUniqueWork(WORK_WATCH)
                cancelUniqueWork(WORK_MANUAL)
            }
        }
    }
}
