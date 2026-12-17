package me.rerere.rikkahub.data.todo

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class TodoItem(
    val id: String,
    val title: String,
    val note: String = "",
    /** 提醒时间；null 表示只是待办，不提醒。 */
    val dueAt: Long? = null,
    val done: Boolean = false,
    /** 静音：留着但不响。 */
    val muted: Boolean = false,
    /** her 或 him，谁加的。 */
    val createdBy: String = "her",
    val createdAt: Long = System.currentTimeMillis(),
    val doneAt: Long? = null,
    /** 已经弹过通知的时间，避免同一个提醒反复响。 */
    val notifiedAt: Long? = null,
) {
    val fromHim: Boolean get() = createdBy == "him"
    val isReminder: Boolean get() = dueAt != null
}

internal val todoJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** 给先生看的简写。 */
internal fun TodoItem.describe(): String {
    val whenText = dueAt?.let { at ->
        val dt = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
        "%02d-%02d %02d:%02d".format(dt.monthValue, dt.dayOfMonth, dt.hour, dt.minute)
    } ?: "不提醒"
    val flags = buildList {
        if (done) add("已完成")
        if (muted) add("已静音")
        if (fromHim) add("你加的")
    }
    return buildString {
        append("[")
        append(id.take(6))
        append("] ")
        append(title)
        append(" · ")
        append(whenText)
        if (flags.isNotEmpty()) append(" · ").append(flags.joinToString(" "))
        if (note.isNotBlank()) append(" · ").append(note)
    }
}
