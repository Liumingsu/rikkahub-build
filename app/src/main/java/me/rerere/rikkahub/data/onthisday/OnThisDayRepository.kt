package me.rerere.rikkahub.data.onthisday

import android.database.sqlite.SQLiteBlobTooBigException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity
import me.rerere.rikkahub.utils.JsonInstant
import java.time.LocalDate

/**
 * 「那年今日」里的一条候选：往年同月同日的某条 user/assistant 文本消息。
 */
data class OnThisDayEntry(
    val messageId: String,
    val role: MessageRole,
    val text: String,
    val year: Int,
    val month: Int,
    val day: Int,
    val time: String,
    val createdAtIso: String,
) {
    val isFromUser: Boolean get() = role == MessageRole.USER
    val speakerLabel: String get() = if (isFromUser) "她" else "先生"
    val dateLabel: String get() = "${year} 年 ${month} 月 ${day} 日"
}

/**
 * 只读查询往年同月同日的对话。卡片和这个仓库都不改任何数据。
 */
object OnThisDayRepository {
    private const val MAX_PER_YEAR = 2

    // 进程内缓存当天的结果：从其他页面回到首页时先显示上次结果，避免卡片先消失再出现。
    @Volatile
    private var cachedDateKey: String? = null

    @Volatile
    private var cachedEntries: List<OnThisDayEntry>? = null

    /** 同步读上一次成功结果；日期对不上就返回 null。 */
    fun peek(today: LocalDate): List<OnThisDayEntry>? =
        if (cachedDateKey == today.toString()) cachedEntries else null

    /**
     * 查询今天（本地日期）往年同月同日的消息。
     * 失败直接抛出，由调用方静默处理（不显示卡片，不弹错误）。
     * 查询和 JSON 解码都可能很重，全部放到 IO 线程，别卡首页。
     */
    suspend fun load(dao: MessageNodeDAO, today: LocalDate): List<OnThisDayEntry> =
        withContext(Dispatchers.IO) {
            val month = today.monthValue.twoDigits()
            val day = today.dayOfMonth.twoDigits()
            // messages 里的 createdAt 形如 "createdAt":"2024-12-15T10:30"（LocalDateTime 的 ISO 字符串）。
            // 先按日期片段粗筛节点（年份用 4 个 _ 匹配），再解码、只取当前选中分支做精确判断。
            val pattern = "%\"createdAt\":\"____-$month-$day" + "T%"
            val nodes = ArrayList<MessageNodeEntity>()
            var offset = 0
            val pageSize = 64
            while (true) {
                val page = try {
                    dao.getNodesContaining(pattern, pageSize, offset)
                } catch (e: SQLiteBlobTooBigException) {
                    // 和 ConversationRepository 的取法一致：这一页有超大消息就跳过，别让整次查询失败
                    offset += pageSize
                    continue
                } catch (e: CancellationException) {
                    throw e
                }
                if (page.isEmpty()) break
                nodes.addAll(page)
                offset += page.size
            }
            val entries = buildEntries(nodes, today.year, today.monthValue, today.dayOfMonth)
            cachedDateKey = today.toString()
            cachedEntries = entries
            entries
        }

    internal fun buildEntries(
        nodes: List<MessageNodeEntity>,
        todayYear: Int,
        todayMonth: Int,
        todayDay: Int,
    ): List<OnThisDayEntry> {
        val candidates = ArrayList<OnThisDayEntry>()
        nodes.forEach { node ->
            val messages = runCatching {
                JsonInstant.decodeFromString<List<UIMessage>>(node.messages)
            }.getOrNull() ?: return@forEach
            // 只取节点当前选中的分支，重新生成留下的旧分支不算
            val selected = messages.getOrNull(node.selectIndex) ?: return@forEach
            if (selected.role != MessageRole.USER && selected.role != MessageRole.ASSISTANT) {
                return@forEach
            }
            if (selected.isContextCheckpoint) return@forEach
            val text = selected.toText().trim()
            if (text.isEmpty()) return@forEach
            val createdAt = selected.createdAt.toString()
            val year = createdAt.yearPart() ?: return@forEach
            val month = createdAt.monthPart() ?: return@forEach
            val day = createdAt.dayPart() ?: return@forEach
            if (month != todayMonth || day != todayDay || year >= todayYear) return@forEach
            candidates += OnThisDayEntry(
                messageId = selected.id.toString(),
                role = selected.role,
                text = text,
                year = year,
                month = month,
                day = day,
                time = createdAt.timePart(),
                createdAtIso = createdAt,
            )
        }

        // 每年最多 2 条：优先各取一条她的话和先生的话，不够再用同年最新的补足。
        // 年份倒序（最近的一年在前），同一年内按时间倒序。
        return candidates
            .groupBy { it.year }
            .entries
            .sortedByDescending { it.key }
            .flatMap { (_, inYear) ->
                val picked = ArrayList<OnThisDayEntry>(MAX_PER_YEAR)
                inYear.filter { it.role == MessageRole.USER }
                    .maxByOrNull { it.createdAtIso }
                    ?.let(picked::add)
                inYear.filter { it.role == MessageRole.ASSISTANT }
                    .maxByOrNull { it.createdAtIso }
                    ?.let(picked::add)
                if (picked.size < MAX_PER_YEAR) {
                    inYear.sortedByDescending { it.createdAtIso }
                        .filter { candidate -> picked.none { it.messageId == candidate.messageId } }
                        .take(MAX_PER_YEAR - picked.size)
                        .forEach(picked::add)
                }
                picked.sortedByDescending { it.createdAtIso }
            }
    }

    private fun Int.twoDigits(): String = if (this < 10) "0$this" else "$this"

    // createdAt 是 kotlinx.datetime.LocalDateTime 的 ISO 字符串（如 2024-12-15T10:30）。
    // 只按字符串前 16 位取年月日时分，避免依赖 LocalDateTime 各版本不同的字段访问器。
    private fun String.yearPart(): Int? =
        takeIf { length >= 10 && this[4] == '-' && this[7] == '-' }
            ?.substring(0, 4)?.toIntOrNull()

    private fun String.monthPart(): Int? =
        takeIf { length >= 10 && this[4] == '-' && this[7] == '-' }
            ?.substring(5, 7)?.toIntOrNull()

    private fun String.dayPart(): Int? =
        takeIf { length >= 10 && this[4] == '-' && this[7] == '-' }
            ?.substring(8, 10)?.toIntOrNull()

    private fun String.timePart(): String =
        if (length >= 16 && this[10] == 'T') substring(11, 16) else ""
}
