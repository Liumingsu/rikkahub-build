package me.rerere.rikkahub.data.library

import android.content.Context
import java.io.File

/**
 * 书库：正文按书存成 .txt，元信息集中一个 index.json。
 */
object BookStore {
    private const val INDEX = "index.json"
    private const val MAX_LIBRARY_BYTES = 64L * 1024 * 1024

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "books").apply { mkdirs() }

    private fun indexFile(context: Context) = File(dir(context), INDEX)

    @Synchronized
    fun all(context: Context): List<Book> {
        val f = indexFile(context)
        if (!f.exists()) return emptyList()
        return runCatching {
            bookJson.decodeFromString<List<Book>>(f.readText())
        }.getOrElse { emptyList() }
    }

    @Synchronized
    private fun writeIndex(context: Context, books: List<Book>) {
        runCatching { indexFile(context).writeText(bookJson.encodeToString(books)) }
    }

    private fun contentFile(context: Context, id: String) = File(dir(context), "$id.txt")

    fun usedBytes(context: Context): Long =
        dir(context).listFiles()?.filter { it.name.endsWith(".txt") }?.sumOf { it.length() } ?: 0L

    /** 导入一本书。返回它，失败返回 null 并给原因。 */
    fun import(
        context: Context,
        title: String,
        content: String,
    ): Result<Book> {
        val bytes = content.toByteArray(Charsets.UTF_8).size
        if (usedBytes(context) + bytes > MAX_LIBRARY_BYTES) {
            return Result.failure(IllegalStateException("书库满了（上限 64 MB）"))
        }
        val chapters = ChapterSplitter.split(content)
        val book = Book(
            title = title.trim().ifBlank { "未命名" },
            chars = content.length,
            chapterCount = chapters.size,
        )
        return runCatching {
            contentFile(context, book.id).writeText(content)
            writeIndex(context, all(context) + book)
            book
        }
    }

    fun content(context: Context, id: String): String? {
        val f = contentFile(context, id)
        if (!f.exists()) return null
        return runCatching { f.readText() }.getOrNull()
    }

    fun chapters(context: Context, id: String): List<Chapter> {
        val text = content(context, id) ?: return emptyList()
        return ChapterSplitter.split(text)
    }

    fun update(context: Context, book: Book) {
        writeIndex(context, all(context).map { if (it.id == book.id) book else it })
    }

    fun progress(context: Context, id: String, chapter: Int, offset: Int = 0) {
        val books = all(context)
        val book = books.firstOrNull { it.id == id } ?: return
        writeIndex(
            context,
            books.map { if (it.id == id) book.copy(progressChapter = chapter, progressOffset = offset) else it },
        )
    }

    fun addBookmark(context: Context, id: String, chapter: Int, snippet: String) {
        val books = all(context)
        val book = books.firstOrNull { it.id == id } ?: return
        val mark = Bookmark(chapter = chapter, snippet = snippet.take(80))
        writeIndex(context, books.map { if (it.id == id) book.copy(bookmarks = book.bookmarks + mark) else it })
    }

    fun addNote(context: Context, id: String, chapter: Int, text: String, quote: String) {
        val books = all(context)
        val book = books.firstOrNull { it.id == id } ?: return
        val note = BookNote(chapter = chapter, text = text, quote = quote.take(200))
        writeIndex(context, books.map { if (it.id == id) book.copy(notes = book.notes + note) else it })
    }

    fun remove(context: Context, id: String) {
        runCatching { contentFile(context, id).delete() }
        writeIndex(context, all(context).filterNot { it.id == id })
    }
}
