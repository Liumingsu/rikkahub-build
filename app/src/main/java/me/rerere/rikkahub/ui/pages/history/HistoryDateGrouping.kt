package me.rerere.rikkahub.ui.pages.history

import me.rerere.rikkahub.data.model.Conversation
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 历史页的一个分组：key 做 LazyColumn 的稳定键，title 是分组头文案。 */
data class HistoryDateGroup(
    val key: String,
    val title: String,
    val conversations: List<Conversation>,
)

const val HISTORY_PINNED_GROUP_KEY = "pinned"

/**
 * 会话最近活动时间：updateAt 有效时用它，旧数据没写过 updateAt（epoch 0）时退回 createAt。
 * 列表行显示、日期分组、日期筛选都用这一个口径，避免同一条会话在两处对不上。
 */
fun Conversation.lastActiveInstant(): Instant =
    updateAt.takeIf { it.toEpochMilli() > 0L } ?: createAt

/** 会话最近活动落在设备本地时区的哪一天。 */
fun Conversation.lastActiveLocalDate(zoneId: ZoneId = ZoneId.systemDefault()): LocalDate =
    lastActiveInstant().atZone(zoneId).toLocalDate()

/**
 * 把当前助手的全部会话整理成历史页要显示的分组：
 * - 置顶会话统一进最前面的「置顶」组，组内保持传入顺序；
 * - 其余按最近活动的设备本地日期倒序分组，组内保持传入顺序（仓库已按 updateAt 倒序给出）。
 * 日期标题以 [today] 为基准算「今天 / 昨天」，便于调用方传入同一时刻再缓存。
 */
fun groupHistoryConversations(
    conversations: List<Conversation>,
    today: LocalDate = LocalDate.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): List<HistoryDateGroup> {
    val groups = mutableListOf<HistoryDateGroup>()
    val pinned = conversations.filter { it.isPinned }
    if (pinned.isNotEmpty()) {
        groups += HistoryDateGroup(
            key = HISTORY_PINNED_GROUP_KEY,
            title = "置顶",
            conversations = pinned,
        )
    }
    val byDate = conversations
        .filterNot { it.isPinned }
        .groupBy { it.lastActiveLocalDate(zoneId) }
    byDate.keys.sortedDescending().forEach { date ->
        groups += HistoryDateGroup(
            key = "date:$date",
            title = historyDateGroupTitle(date, today),
            conversations = byDate.getValue(date),
        )
    }
    return groups
}

/** 日期筛选：只留下最近活动日期等于 [date] 的会话，保持传入顺序（置顶在前、更新时间倒序）。 */
fun filterHistoryConversationsByDate(
    conversations: List<Conversation>,
    date: LocalDate,
    zoneId: ZoneId = ZoneId.systemDefault(),
): List<Conversation> = conversations.filter { it.lastActiveLocalDate(zoneId) == date }

/** 日期分组头文案：今天 / 昨天 / 今年内的「12月25日」/ 跨年的「2025年12月25日」。 */
fun historyDateGroupTitle(date: LocalDate, today: LocalDate): String = when (date) {
    today -> "今天"
    today.minusDays(1) -> "昨天"
    else -> if (date.year == today.year) {
        "${date.monthValue}月${date.dayOfMonth}日"
    } else {
        "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
    }
}
