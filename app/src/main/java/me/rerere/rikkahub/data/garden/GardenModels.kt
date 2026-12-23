package me.rerere.rikkahub.data.garden

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 后花园里有哪些东西。 */
@Serializable
enum class GardenKind(val label: String, val hint: String) {
    DIARY("日记", "今天发生了什么"),
    ANCHOR("锚点", "不想忘的一刻"),
    LETTER("信件", "写给以后的话"),
    WISH("心愿", "想一起做的事"),
}

@Serializable
data class GardenComment(
    val id: String = UUID.randomUUID().toString(),
    /** 谁留的言：她，或者先生 */
    val author: String = "她",
    val text: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class GardenEntry(
    val id: String = UUID.randomUUID().toString(),
    val kind: GardenKind = GardenKind.DIARY,
    val title: String = "",
    val body: String = "",
    /** 谁写的：她，或者它 */
    val author: String = "她",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val revision: Int = 1,
    /** 时间锁：到这个时间（毫秒）之后才能拆开看；0 表示不锁 */
    val unlockAt: Long = 0L,
    /** 这条下面的留言，按时间从早到晚 */
    val comments: List<GardenComment> = emptyList(),
) {
    /** 时间锁是否还没到（到点后可读） */
    fun isLocked(now: Long = System.currentTimeMillis()): Boolean = unlockAt > now
}

internal val gardenJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** 一天的分组用这个做 key：2026-12-01 */
fun gardenDayKey(ms: Long): String {
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
    return fmt.format(java.util.Date(ms))
}
