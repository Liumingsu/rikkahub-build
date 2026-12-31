package me.rerere.rikkahub.data.whiff

import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一次自动回想的留档。
 *
 * [text] 是当时真正注入请求的 whiff 正文；[query] 只是当轮检索用的短 query，
 * 方便回看"为什么会想起这些"，不是诉诉原话，也不是新的上下文。
 */
@Serializable
data class WhiffRecallRecord(
    val at: Long,
    val query: String = "",
    val text: String = "",
)

/** 自动回想日志的纯逻辑：裁剪、只留最近几次、渲染成给模型的只读回看。 */
object WhiffRecallLog {
    const val MAX_RECORDS = 12
    const val MAX_TEXT_CHARS = 8_000
    const val MAX_QUERY_CHARS = 400

    fun record(
        now: Long,
        query: String,
        text: String,
    ): WhiffRecallRecord? {
        val body = text.trim().take(MAX_TEXT_CHARS)
        if (body.isEmpty()) return null
        return WhiffRecallRecord(
            at = now,
            query = query.trim().take(MAX_QUERY_CHARS),
            text = body,
        )
    }

    fun append(
        existing: List<WhiffRecallRecord>,
        record: WhiffRecallRecord,
        maxRecords: Int = MAX_RECORDS,
    ): List<WhiffRecallRecord> = (existing + record).takeLast(maxRecords.coerceAtLeast(1))

    fun render(
        records: List<WhiffRecallRecord>,
        limit: Int = 3,
    ): String {
        if (records.isEmpty()) return "还没有可回看的自动回想记录。"
        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val recent = records.takeLast(limit.coerceAtLeast(1)).reversed()
        return buildString {
            append("【最近自动回想的旧事（whiff）】\n")
            append("下面是系统在本会话最近几轮自动浮上来、附在请求里的旧事记录（只读，不是新消息，也没有重新搜索）。")
            append("自动回想只是碎片，可能记错时间、人物或上下文；不确定时用 archive_search / memory_search / memory_context 查原文核对，别把它当诉诉刚说的。\n")
            recent.forEachIndexed { index, record ->
                append("\n[")
                append(index + 1)
                append("] ")
                append(timeFormat.format(Date(record.at)))
                if (record.query.isNotBlank()) {
                    append(" · 当次检索词：")
                    append(record.query)
                }
                append("\n")
                append(record.text.trim())
                append("\n")
            }
        }.trimEnd()
    }
}
