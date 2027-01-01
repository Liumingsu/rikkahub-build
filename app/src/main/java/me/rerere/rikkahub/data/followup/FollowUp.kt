package me.rerere.rikkahub.data.followup

import android.content.Context
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.schedule.FutureInstructionStore
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.random.Random

/**
 * 主动跟进：把「还没结果、以后再回来问」的事记成待续清单。
 *
 * 默认关闭。提醒只是把一条 Notice 投回原会话，真正的发问和查证由先生自己那一轮完成；
 * 自动跟进受全局主动消息闸门约束，手动「现在跟进一次」不受开关、时间和间隔限制。
 */
@Serializable
enum class FollowUpStatus {
    PENDING,
    DONE,
    CANCELLED,
    STOPPED,
}

@Serializable
data class FollowUpItem(
    val id: String = "",
    val title: String = "",
    val question: String = "",
    val quote: String = "",
    val conversationId: String = "",
    val createdAt: Long = 0L,
    val nextDueAt: Long = 0L,
    val attempts: Int = 0,
    val lastAskedAt: Long = 0L,
    val status: FollowUpStatus = FollowUpStatus.PENDING,
    val closedAt: Long = 0L,
    val closeNote: String = "",
    val lastError: String = "",
)

@Serializable
data class FollowUpState(
    val enabled: Boolean = false,
    val items: List<FollowUpItem> = emptyList(),
    /** 最近一次自动跟进（包括被全局闸门挡下而顺延的那晚）的 yyyy-MM-dd。 */
    val lastAutoDay: String = "",
    val lastRunAt: Long = 0L,
    val schemaVersion: Int = 1,
)

internal object FollowUpCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun decode(text: String): FollowUpState = json.decodeFromString(FollowUpState.serializer(), text)

    fun encode(state: FollowUpState): String = json.encodeToString(FollowUpState.serializer(), state)
}

/**
 * 纯时间/状态逻辑，不碰 Android 存储或 WorkManager，方便单测。
 */
object FollowUpPlanner {
    const val MAX_ATTEMPTS = 3

    private val WINDOW_START = LocalTime.of(9, 0)
    private val WINDOW_END = LocalTime.of(22, 0)
    private val DEFAULT_TIME = LocalTime.of(10, 0)
    private val DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun dayKey(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().toString()

    fun formatDateTime(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(ms).atZone(zone).format(DISPLAY)

    private fun at(date: LocalDate, time: LocalTime, zone: ZoneId): Long =
        date.atTime(time).atZone(zone).toInstant().toEpochMilli()

    /** 某天 09:00–22:00 里的随机一刻（左闭右开）。 */
    fun nextWindowOn(date: LocalDate, zone: ZoneId = ZoneId.systemDefault(), random: Random = Random.Default): Long {
        val start = at(date, WINDOW_START, zone)
        val end = at(date, WINDOW_END, zone)
        return random.nextLong(start, end)
    }

    /** 不指定时间时，默认下一次是明天 10:00 左右。 */
    fun defaultDueAt(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val date = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().plusDays(1)
        return at(date, DEFAULT_TIME, zone)
    }

    /**
     * 解析用户或先生给的时间；空白 = 明天 10:00。显式时间必须晚于现在至少一分钟，
     * 免得刚记下就弹回来。
     */
    fun parseDueTime(raw: String?, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return defaultDueAt(nowMillis, zone)
        val parsed = FutureInstructionStore.parseTriggerTime(text, zone) ?: return null
        return parsed.takeIf { it > nowMillis + 60_000L }
    }

    /** 全局闸门挡下后，顺延到下一个自动窗口。 */
    fun nextAutoWindowAfter(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault(), random: Random = Random.Default): Long {
        val date = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val todayStart = at(date, WINDOW_START, zone)
        val day = if (nowMillis < todayStart) date else date.plusDays(1)
        return nextWindowOn(day, zone, random)
    }

    fun nextRetryAt(
        nowMillis: Long,
        attemptsAfter: Int,
        zone: ZoneId = ZoneId.systemDefault(),
        random: Random = Random.Default,
    ): Long {
        val date = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val days = if (attemptsAfter <= 1) 1L else 2L
        return nextWindowOn(date.plusDays(days), zone, random)
    }

    fun pending(items: List<FollowUpItem>): List<FollowUpItem> =
        items.filter { it.status == FollowUpStatus.PENDING }

    fun pickDue(items: List<FollowUpItem>, nowMillis: Long): FollowUpItem? =
        pending(items).filter { it.nextDueAt > 0L && it.nextDueAt <= nowMillis }.minByOrNull { it.nextDueAt }

    fun pickAnyPending(items: List<FollowUpItem>): FollowUpItem? =
        pending(items).filter { it.nextDueAt > 0L }.minByOrNull { it.nextDueAt }

    /** 自动模式下一次该醒的时间；没有开关或没有待续时返回 null。 */
    fun nextAutoRunAt(
        state: FollowUpState,
        nowMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        random: Random = Random.Default,
    ): Long? {
        if (!state.enabled) return null
        val pending = pending(state.items).filter { it.nextDueAt > 0L }
        if (pending.isEmpty()) return null
        val earliest = pending.minOf { it.nextDueAt }
        val date = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val todayKey = date.toString()
        if (state.lastAutoDay == todayKey) {
            val endOfToday = at(date.plusDays(1), LocalTime.MIDNIGHT, zone)
            return if (earliest < endOfToday) {
                nextWindowOn(date.plusDays(1), zone, random)
            } else {
                earliest
            }
        }
        return maxOf(earliest, nowMillis)
    }

    fun advanceAfterDelivered(
        item: FollowUpItem,
        nowMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        random: Random = Random.Default,
    ): FollowUpItem {
        val attempts = item.attempts + 1
        val stopped = attempts >= MAX_ATTEMPTS
        return item.copy(
            attempts = attempts,
            lastAskedAt = nowMillis,
            lastError = "",
            nextDueAt = if (stopped) 0L else nextRetryAt(nowMillis, attempts, zone, random),
            status = if (stopped) FollowUpStatus.STOPPED else FollowUpStatus.PENDING,
            closedAt = if (stopped) nowMillis else 0L,
            closeNote = if (stopped) "已经回来问过三次，先停在这里" else "",
        )
    }

    fun advanceAfterFailed(
        item: FollowUpItem,
        nowMillis: Long,
        error: String,
        zone: ZoneId = ZoneId.systemDefault(),
        random: Random = Random.Default,
    ): FollowUpItem {
        val attempts = item.attempts + 1
        val stopped = attempts >= MAX_ATTEMPTS
        return item.copy(
            attempts = attempts,
            lastAskedAt = nowMillis,
            lastError = error.take(200),
            nextDueAt = if (stopped) 0L else nextRetryAt(nowMillis, attempts, zone, random),
            status = if (stopped) FollowUpStatus.STOPPED else FollowUpStatus.PENDING,
            closedAt = if (stopped) nowMillis else 0L,
            closeNote = if (stopped) "试了几次都没能回来问，先停在这里" else "",
        )
    }

    fun stopNow(item: FollowUpItem, nowMillis: Long, note: String, error: String = ""): FollowUpItem =
        item.copy(
            status = FollowUpStatus.STOPPED,
            nextDueAt = 0L,
            closedAt = nowMillis,
            closeNote = note,
            lastError = error.take(200),
        )

    fun normalizeTitle(raw: String?, question: String): String {
        val cleaned = raw.orEmpty().trim().replace(Regex("\\s+"), " ").take(40)
        if (cleaned.isNotBlank()) return cleaned
        val oneLine = question.trim().replace(Regex("\\s+"), " ")
        if (oneLine.isBlank()) return "待续的一件事"
        return if (oneLine.length <= 28) oneLine else oneLine.take(28) + "…"
    }
}

object FollowUpStore {
    const val MAX_ITEMS = 100
    const val MAX_QUESTION_LENGTH = 800
    const val MAX_QUOTE_LENGTH = 500

    private const val DIR = "follow_up"
    private const val FILE_NAME = "state.json"
    private val lock = Any()

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "$DIR/$FILE_NAME")

    private fun loadFile(f: File): FollowUpState {
        if (!f.exists()) return FollowUpState()
        return runCatching { FollowUpCodec.decode(f.readText()) }.getOrElse {
            runCatching {
                val backup = File(f.parentFile, "${f.name}.bad-${System.currentTimeMillis()}")
                f.copyTo(backup, overwrite = false)
                f.parentFile?.listFiles()
                    ?.filter { it.name.startsWith("${f.name}.bad-") }
                    ?.sortedByDescending { it.name }
                    ?.drop(2)
                    ?.forEach { it.delete() }
            }
            FollowUpState()
        }
    }

    private fun saveFile(f: File, state: FollowUpState) {
        f.parentFile?.mkdirs()
        val text = FollowUpCodec.encode(state)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            try {
                Files.move(
                    tmp.toPath(),
                    f.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Throwable) {
                f.writeText(text)
                tmp.delete()
            }
        }
    }

    private fun mutate(
        context: Context,
        assistantId: Uuid,
        transform: (FollowUpState) -> FollowUpState,
    ): FollowUpState =
        synchronized(lock) {
            val f = file(context, assistantId)
            val next = transform(loadFile(f))
            saveFile(f, next)
            next
        }

    fun load(context: Context, assistantId: Uuid): FollowUpState = synchronized(lock) { loadFile(file(context, assistantId)) }

    fun isEnabled(context: Context, assistantId: Uuid): Boolean = load(context, assistantId).enabled

    fun setEnabled(context: Context,
        assistantId: Uuid, enabled: Boolean): FollowUpState =
        mutate(context, assistantId) { it.copy(enabled = enabled) }

    fun add(
        context: Context,
        assistantId: Uuid,
        question: String,
        quote: String,
        title: String,
        conversationId: String,
        dueAt: Long,
        now: Long = System.currentTimeMillis(),
    ): FollowUpItem? {
        val cleanQuestion = question.trim().take(MAX_QUESTION_LENGTH)
        val cleanQuote = quote.trim().take(MAX_QUOTE_LENGTH)
        val cleanConversation = conversationId.trim()
        if (cleanQuestion.isBlank() || cleanConversation.isBlank() || dueAt <= now) return null
        var created: FollowUpItem? = null
        mutate(context, assistantId) { state ->
            if (state.items.count { it.status == FollowUpStatus.PENDING } >= MAX_ITEMS) return@mutate state
            val item = FollowUpItem(
                id = UUID.randomUUID().toString(),
                title = FollowUpPlanner.normalizeTitle(title, cleanQuestion),
                question = cleanQuestion,
                quote = cleanQuote,
                conversationId = cleanConversation,
                createdAt = now,
                nextDueAt = dueAt,
            )
            created = item
            state.copy(items = state.items + item)
        }
        return created
    }

    private fun updateItem(
        context: Context,
        assistantId: Uuid,
        id: String,
        transform: (FollowUpItem) -> FollowUpItem,
    ): FollowUpItem? {
        var changed: FollowUpItem? = null
        mutate(context, assistantId) { state ->
            val index = state.items.indexOfFirst { it.id == id }
            if (index < 0) return@mutate state
            val next = transform(state.items[index])
            changed = next
            state.copy(items = state.items.toMutableList().also { it[index] = next })
        }
        return changed
    }

    fun pending(context: Context, assistantId: Uuid): List<FollowUpItem> =
        FollowUpPlanner.pending(load(context, assistantId).items).sortedBy { it.nextDueAt }

    fun complete(context: Context,
        assistantId: Uuid, id: String, note: String, now: Long = System.currentTimeMillis()): FollowUpItem? =
        updateItem(context, assistantId, id) { item ->
            if (item.status != FollowUpStatus.PENDING) return@updateItem item
            item.copy(
                status = FollowUpStatus.DONE,
                closedAt = now,
                nextDueAt = 0L,
                closeNote = note.trim().take(300),
                lastError = "",
            )
        }

    fun cancel(context: Context,
        assistantId: Uuid, id: String, reason: String, now: Long = System.currentTimeMillis()): FollowUpItem? =
        updateItem(context, assistantId, id) { item ->
            if (item.status != FollowUpStatus.PENDING) return@updateItem item
            item.copy(
                status = FollowUpStatus.CANCELLED,
                closedAt = now,
                nextDueAt = 0L,
                closeNote = reason.trim().take(300).ifBlank { "这次先不用再提了" },
                lastError = "",
            )
        }

    fun recordDelivered(
        context: Context,
        assistantId: Uuid,
        id: String,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        random: Random = Random.Default,
    ): FollowUpItem? = updateItem(context, assistantId, id) { item ->
        if (item.status != FollowUpStatus.PENDING) item
        else FollowUpPlanner.advanceAfterDelivered(item, now, zone, random)
    }

    fun recordFailed(
        context: Context,
        assistantId: Uuid,
        id: String,
        now: Long,
        error: String,
        zone: ZoneId = ZoneId.systemDefault(),
        random: Random = Random.Default,
    ): FollowUpItem? = updateItem(context, assistantId, id) { item ->
        if (item.status != FollowUpStatus.PENDING) item
        else FollowUpPlanner.advanceAfterFailed(item, now, error, zone, random)
    }

    fun stop(
        context: Context,
        assistantId: Uuid,
        id: String,
        now: Long,
        note: String,
        error: String = "",
    ): FollowUpItem? = updateItem(context, assistantId, id) { item ->
        if (item.status != FollowUpStatus.PENDING) item
        else FollowUpPlanner.stopNow(item, now, note, error)
    }

    fun defer(context: Context,
        assistantId: Uuid, id: String, nextDueAt: Long, reason: String): FollowUpItem? =
        updateItem(context, assistantId, id) { item ->
            if (item.status != FollowUpStatus.PENDING) return@updateItem item
            item.copy(
                nextDueAt = nextDueAt,
                lastError = "这次先不打扰：${reason.take(120)}；已顺延".take(200),
            )
        }

    fun markAutoAttempt(
        context: Context,
        assistantId: Uuid,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): FollowUpState = mutate(context, assistantId) {
        it.copy(lastAutoDay = FollowUpPlanner.dayKey(now, zone), lastRunAt = now)
    }
}
