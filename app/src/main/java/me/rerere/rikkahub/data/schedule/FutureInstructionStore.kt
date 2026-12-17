package me.rerere.rikkahub.data.schedule

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 一条「给未来的指令」的状态。 */
@Serializable
enum class FutureInstructionStatus {
    /** 等着到点。 */
    PENDING,

    /** 已经到点触发过（不管最后走的是对话、通知还是失败）。 */
    FIRED,

    /** 用户取消了。 */
    CANCELLED,
}

/** 到点以后实际走了哪条路。 */
@Serializable
enum class FutureInstructionDelivery {
    NONE,
    CHAT,
    NOTIFICATION,
    FAILED,
}

/**
 * 一条定时指令：到 [triggerAt] 这个时刻，把 [instruction] 这句话交给助手。
 *
 * - [conversationId] 为空时，优先写进最近一次聊天的会话（和心跳同一套规则）。
 * - 时间一律存绝对毫秒（系统时区换算在入口处做完），避免跨时区/改时区后漂移。
 */
@Serializable
data class FutureInstruction(
    val id: String = Uuid.random().toString(),
    val title: String = "",
    val instruction: String,
    val triggerAt: Long,
    val conversationId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val status: FutureInstructionStatus = FutureInstructionStatus.PENDING,
    val firedAt: Long? = null,
    val delivery: FutureInstructionDelivery = FutureInstructionDelivery.NONE,
)

@Serializable
data class FutureInstructionState(
    val items: List<FutureInstruction> = emptyList(),
)

/**
 * 定时指令的本地存档：filesDir/future_instruction/state.json。
 *
 * 缺失或损坏都当空的，不崩；损坏的旧文件先另存一份（最多留最近两份）再回落空状态，
 * 不直接覆盖原文件。写入走「同目录 .tmp + 原子替换」。不改数据库表结构。
 */
object FutureInstructionStore {
    private const val DIR_NAME = "future_instruction"
    private const val FILE_NAME = "state.json"
    const val MAX_ITEMS = 200
    const val MAX_INSTRUCTION_LENGTH = 500
    const val MAX_TITLE_LENGTH = 40

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val timeFormats = listOf(
        "yyyy-MM-dd HH:mm",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd'T'HH:mm",
        "yyyy-MM-dd'T'HH:mm:ss",
    )

    private val dateOnlyRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "$DIR_NAME/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context): FutureInstructionState {
        val f = file(context)
        if (!f.exists()) return FutureInstructionState()
        return runCatching {
            json.decodeFromString<FutureInstructionState>(f.readText())
        }.getOrElse {
            // 坏档先另存一份（最多留最近两份），再回落为空；旧文件不直接盖掉
            runCatching {
                val bad = File(f.parentFile, "state.json.bad-${System.currentTimeMillis()}")
                f.copyTo(bad, overwrite = true)
                f.parentFile?.listFiles { child -> child.name.startsWith("state.json.bad-") }
                    ?.sortedByDescending { it.name }
                    ?.drop(2)
                    ?.forEach { old -> old.delete() }
            }
            FutureInstructionState()
        }
    }

    @Synchronized
    fun save(context: Context, state: FutureInstructionState) {
        runCatching {
            val target = file(context)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(json.encodeToString(state))
            val moved = runCatching {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.isSuccess
            if (!moved) {
                if (!tmp.renameTo(target)) {
                    target.delete()
                    tmp.renameTo(target)
                }
            }
        }
    }

    /** 全部记录（含已触发、已取消），顺序是写入顺序。 */
    fun all(context: Context): List<FutureInstruction> = load(context).items

    fun get(context: Context, id: String): FutureInstruction? =
        load(context).items.firstOrNull { it.id == id }

    /** 还没到点的（按时间从早到晚）。 */
    fun pending(context: Context): List<FutureInstruction> =
        load(context).items
            .filter { it.status == FutureInstructionStatus.PENDING }
            .sortedBy { it.triggerAt }

    /** 校验一条新指令；合法返回 null，否则返回给用户看的中文原因。 */
    fun validate(instruction: String, triggerAt: Long, now: Long = System.currentTimeMillis()): String? {
        val text = instruction.trim()
        return when {
            text.isEmpty() -> "指令内容不能为空"
            text.length > MAX_INSTRUCTION_LENGTH -> "指令太长了，最多 $MAX_INSTRUCTION_LENGTH 个字"
            triggerAt <= now + 1_000L -> "这个时间已经过去了，请选一个晚一点的时间"
            else -> null
        }
    }

    /**
     * 新建一条指令并挂上 WorkManager。校验不过返回 null，不写盘。
     * 需要错误文案时先调 [validate]。
     */
    @Synchronized
    fun create(
        context: Context,
        instruction: String,
        triggerAt: Long,
        title: String = "",
        conversationId: String? = null,
    ): FutureInstruction? {
        if (validate(instruction, triggerAt) != null) return null
        val item = FutureInstruction(
            title = title.trim().take(MAX_TITLE_LENGTH),
            instruction = instruction.trim(),
            triggerAt = triggerAt,
            conversationId = conversationId?.trim()?.takeIf { it.isNotEmpty() },
        )
        val state = load(context)
        save(context, state.copy(items = prune(state.items + item)))
        FutureInstructionWorker.schedule(context, item)
        return item
    }

    /** 取消一条还没触发的指令：标记 CANCELLED 并撤掉 WorkManager 里的工作。 */
    @Synchronized
    fun cancel(context: Context, id: String): Boolean {
        val state = load(context)
        var changed = false
        val updated = state.items.map { item ->
            if (item.id == id && item.status == FutureInstructionStatus.PENDING) {
                changed = true
                item.copy(status = FutureInstructionStatus.CANCELLED)
            } else {
                item
            }
        }
        if (changed) save(context, state.copy(items = updated))
        FutureInstructionWorker.cancel(context, id)
        return changed
    }

    /**
     * 到点认领：只有 PENDING 能变成 FIRED 并拿到这一条；重复/迟到的 worker 拿不到，避免同一条触发两次。
     */
    @Synchronized
    fun claim(context: Context, id: String): FutureInstruction? {
        val state = load(context)
        val hit = state.items.firstOrNull { it.id == id } ?: return null
        if (hit.status != FutureInstructionStatus.PENDING) return null
        val claimed = hit.copy(
            status = FutureInstructionStatus.FIRED,
            firedAt = System.currentTimeMillis(),
        )
        save(context, state.copy(items = state.items.map { if (it.id == id) claimed else it }))
        return claimed
    }

    /** 记下到点后实际走了哪条路。 */
    @Synchronized
    fun setDelivery(context: Context, id: String, delivery: FutureInstructionDelivery) {
        val state = load(context)
        val updated = state.items.map { if (it.id == id) it.copy(delivery = delivery) else it }
        if (updated != state.items) save(context, state.copy(items = updated))
    }

    /** 记录太多时先丢旧的已结束记录，尽量保住还没到点的。 */
    private fun prune(items: List<FutureInstruction>): List<FutureInstruction> {
        if (items.size <= MAX_ITEMS) return items
        val done = items
            .filter { it.status != FutureInstructionStatus.PENDING }
            .sortedBy { it.createdAt }
        val dropCount = (items.size - MAX_ITEMS).coerceAtMost(done.size)
        val dropIds = done.take(dropCount).map { it.id }.toSet()
        val left = items.filterNot { it.id in dropIds }
        return if (left.size <= MAX_ITEMS) {
            left
        } else {
            left.sortedByDescending { it.createdAt }.take(MAX_ITEMS).sortedBy { it.createdAt }
        }
    }

    /**
     * 解析时间：
     * - 以毫秒时间戳（大于 1e11 的数字，防止把年份当时间戳）
     * - ISO-8601 带时区（如 2026-12-17T09:00:00+08:00 / ...Z）
     * - 「yyyy-MM-dd HH:mm」「yyyy-MM-dd HH:mm:ss」「yyyy-MM-ddTHH:mm[:ss]」（本地时区）
     * - 只写「yyyy-MM-dd」按当天 09:00 算
     * 解析失败返回 null。
     */
    fun parseTriggerTime(raw: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.takeIf { it > 100_000_000_000L }?.let { return it }
        runCatching { return OffsetDateTime.parse(text).toInstant().toEpochMilli() }
        runCatching { return Instant.parse(text).toEpochMilli() }
        if (dateOnlyRegex.matches(text)) {
            return runCatching {
                LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE)
                    .atTime(LocalTime.of(9, 0))
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            }.getOrNull()
        }
        for (pattern in timeFormats) {
            val parsed = runCatching {
                LocalDateTime.parse(text, DateTimeFormatter.ofPattern(pattern))
            }.getOrNull()
            if (parsed != null) return parsed.atZone(zone).toInstant().toEpochMilli()
        }
        return null
    }

    /** 给人看的绝对时间：「yyyy-MM-dd HH:mm」（本地时区）。 */
    fun formatTrigger(triggerAt: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(triggerAt)
            .atZone(zone)
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

    fun statusLabel(status: FutureInstructionStatus): String = when (status) {
        FutureInstructionStatus.PENDING -> "等触发"
        FutureInstructionStatus.FIRED -> "已触发"
        FutureInstructionStatus.CANCELLED -> "已取消"
    }

    fun deliveryLabel(delivery: FutureInstructionDelivery): String = when (delivery) {
        FutureInstructionDelivery.NONE -> "未触发"
        FutureInstructionDelivery.CHAT -> "已写进对话"
        FutureInstructionDelivery.NOTIFICATION -> "已发通知"
        FutureInstructionDelivery.FAILED -> "对话和通知都没走通"
    }
}
