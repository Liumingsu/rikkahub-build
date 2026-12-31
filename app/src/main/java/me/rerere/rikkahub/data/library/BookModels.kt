package me.rerere.rikkahub.data.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 一本书的元信息。正文单独存，不放这里。 */
@Serializable
data class Book(
    val id: String = java.util.UUID.randomUUID().toString(),
    val title: String = "",
    val author: String = "",
    val chars: Int = 0,
    val chapterCount: Int = 0,
    val addedAt: Long = System.currentTimeMillis(),
    /** 读到第几章 */
    val progressChapter: Int = 0,
    /** 这一章里读到第几个字，粗粒度就够 */
    val progressOffset: Int = 0,
    val bookmarks: List<Bookmark> = emptyList(),
    val notes: List<BookNote> = emptyList(),
    /**
     * 书库版本号：正文、章节结构或书名每被人类改一次就 +1。
     * AI 批注必须带上它（book_annotate.expected_revision），过期就拒，防止按旧内容乱标。
     * 旧书没有这个字段时按 1 读入。
     */
    val libraryRevision: Int = 1,
)

@Serializable
data class Bookmark(
    val id: String = java.util.UUID.randomUUID().toString(),
    val chapter: Int = 0,
    val snippet: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class BookNote(
    val id: String = java.util.UUID.randomUUID().toString(),
    val chapter: Int = 0,
    val text: String = "",
    val quote: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

/** 切好的一章。 */
data class Chapter(
    val index: Int,
    val title: String,
    val text: String,
)

internal val bookJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 按常见的中文章节标题切章。
 *
 * 认不出章节就整本当一章，不硬切。
 */
object ChapterSplitter {
    private val chapterRegex = Regex(
        "^\\s*(第[零一二三四五六七八九十百千万0-9]{1,8}[章节回卷篇部]|Chapter\\s+\\d+|CHAPTER\\s+\\d+).{0,40}$",
        RegexOption.MULTILINE,
    )

    fun split(content: String): List<Chapter> {
        if (content.isBlank()) return listOf(Chapter(0, "正文", ""))
        val matches = chapterRegex.findAll(content).toList()
        if (matches.size < 2) {
            return listOf(Chapter(0, "正文", content))
        }
        val chapters = mutableListOf<Chapter>()
        matches.forEachIndexed { i, match ->
            val start = match.range.first
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else content.length
            val title = match.value.trim().take(40)
            val body = content.substring(start, end).trim()
            if (body.isNotBlank()) {
                chapters.add(Chapter(i, title, body))
            }
        }
        return chapters.ifEmpty { listOf(Chapter(0, "正文", content)) }
    }
}
