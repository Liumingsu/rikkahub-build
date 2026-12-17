package me.rerere.rikkahub.data.notice

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** 抓到的一条通知。 */
@Serializable
data class NoticedPost(
    val packageName: String = "",
    val appLabel: String = "",
    val title: String = "",
    val text: String = "",
    val at: Long = System.currentTimeMillis(),
    val id: Int = 0,
)

/**
 * 通知记录：他监听别的应用弹了什么，存最近这些条。
 *
 * 只在内存里留一份给界面看，磁盘上留最近两百条，
 * 不存历史、不分类，不想让它变成一个偷偷摸摸的日志。
 */
object NoticeStore {
    private const val FILE = "notice/recent.json"
    private const val MAX = 200

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cache: List<NoticedPost> = emptyList()

    fun snapshot(): List<NoticedPost> = cache

    fun load(context: Context) {
        val f = File(context.applicationContext.filesDir, FILE)
        if (!f.exists()) return
        cache = runCatching {
            json.decodeFromString<List<NoticedPost>>(f.readText())
        }.getOrDefault(emptyList())
    }

    fun record(context: Context, post: NoticedPost) {
        val next = (listOf(post) + cache).take(MAX)
        cache = next
        runCatching {
            val f = File(context.applicationContext.filesDir, FILE).apply { parentFile?.mkdirs() }
            f.writeText(json.encodeToString(next))
        }
    }

    fun clear(context: Context) {
        cache = emptyList()
        runCatching {
            File(context.applicationContext.filesDir, FILE).delete()
        }
    }

    /** 最近这些天里，某个应用弹了几次。 */
    fun countByApp(since: Long): Map<String, Int> =
        cache.filter { it.at >= since }
            .groupBy { it.appLabel.ifBlank { it.packageName } }
            .mapValues { it.value.size }
}
