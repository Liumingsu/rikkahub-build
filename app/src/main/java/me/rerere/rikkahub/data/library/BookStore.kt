package me.rerere.rikkahub.data.library

import android.content.Context
import kotlinx.serialization.Serializable
import java.io.File

/**
 * 书库锁：人类改书（BookStore 的写入方法）和 AI 批注「校验版本 → 落库」
 * 都在同一把锁里完成，保证 expected_revision 校验与批注写入是原子的。
 * 锁顺序固定为 libraryLock → ReadGateStore 的监视器，ReadGateStore 不反向调用 BookStore。
 */
internal val libraryLock = Any()

/** 一次人类改书的结果。 */
sealed interface BookEditOutcome {
    data class Ok(val book: Book) : BookEditOutcome

    /** 版本过期：current 是书库里的最新版本；调用方保留草稿并提示重读。 */
    data class Conflict(val current: Book) : BookEditOutcome

    data class Failed(val message: String) : BookEditOutcome
}

/**
 * 旧书没有章节边车文件时，章节一直由 ChapterSplitter 从正文切出来；
 * 新建的书、或第一次被人类改过的书，用 `$id.chapters.json` 保存显式章节（标题 + 正文），
 * 同时继续把拼好的全文写回 `$id.txt`，旧入口（BookStore.content / 旧版 App）照常能读。
 */
@Serializable
private data class StoredChapter(
    val title: String,
    val text: String,
)

/**
 * 书库：正文按书存成 .txt，元信息集中一个 index.json。
 * 人类编辑后的书额外有一份章节边车；index.json 的 Book 里带递增的 libraryRevision。
 */
object BookStore {
    private const val INDEX = "index.json"
    private const val CHAPTERS_SUFFIX = ".chapters.json"
    private const val MAX_LIBRARY_BYTES = 64L * 1024 * 1024
    private const val MAX_TITLE_CHARS = 80

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "books").apply { mkdirs() }

    private fun indexFile(context: Context) = File(dir(context), INDEX)

    private fun contentFile(context: Context, id: String) = File(dir(context), "$id.txt")

    private fun chaptersFile(context: Context, id: String) = File(dir(context), "$id$CHAPTERS_SUFFIX")

    /** 先写临时文件再替换，避免写到一半留下半截 JSON / 正文。 */
    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }

    private fun readIndex(context: Context): List<Book> {
        val f = indexFile(context)
        if (!f.exists()) return emptyList()
        return runCatching {
            bookJson.decodeFromString<List<Book>>(f.readText())
        }.getOrElse { emptyList() }
    }

    private fun writeIndexOrThrow(context: Context, books: List<Book>) {
        writeAtomically(indexFile(context), bookJson.encodeToString(books))
    }

    fun all(context: Context): List<Book> = synchronized(libraryLock) { readIndex(context) }

    fun usedBytes(context: Context): Long = synchronized(libraryLock) {
        dir(context).listFiles()?.filter { it.name.endsWith(".txt") }?.sumOf { it.length() } ?: 0L
    }

    /** 导入一本书（旧路径，保持原样：只写 .txt + index，不建章节边车）。 */
    fun import(
        context: Context,
        title: String,
        content: String,
    ): Result<Book> = synchronized(libraryLock) {
        val bytes = content.toByteArray(Charsets.UTF_8).size
        if (usedBytes(context) + bytes > MAX_LIBRARY_BYTES) {
            return@synchronized Result.failure(IllegalStateException("书库满了（上限 64 MB）"))
        }
        val chapters = ChapterSplitter.split(content)
        val book = Book(
            title = title.trim().ifBlank { "未命名" },
            chars = content.length,
            chapterCount = chapters.size,
            libraryRevision = 1,
        )
        runCatching {
            writeAtomically(contentFile(context, book.id), content)
            writeIndexOrThrow(context, readIndex(context) + book)
            book
        }
    }

    /** 全文（旧入口 / 技能卡用）；编辑过的书这里也是章节拼回去的全文。 */
    fun content(context: Context, id: String): String? = synchronized(libraryLock) {
        val f = contentFile(context, id)
        if (!f.exists()) {
            null
        } else {
            runCatching { f.readText() }.getOrNull()
        }
    }

    private fun readChapters(context: Context, id: String): List<Chapter> {
        val sidecar = chaptersFile(context, id)
        if (sidecar.exists()) {
            val stored = runCatching {
                bookJson.decodeFromString<List<StoredChapter>>(sidecar.readText())
            }.getOrNull()
            if (!stored.isNullOrEmpty()) {
                return stored.mapIndexed { index, chapter ->
                    Chapter(index, chapter.title, chapter.text)
                }
            }
        }
        // 旧书：没有边车（或边车损坏）就按原来的规则从全文切章
        val f = contentFile(context, id)
        if (!f.exists()) return emptyList()
        val text = runCatching { f.readText() }.getOrNull() ?: return emptyList()
        return ChapterSplitter.split(text)
    }

    fun chapters(context: Context, id: String): List<Chapter> = synchronized(libraryLock) {
        readChapters(context, id)
    }

    fun update(context: Context, book: Book) {
        synchronized(libraryLock) {
            runCatching {
                writeIndexOrThrow(
                    context,
                    readIndex(context).map { if (it.id == book.id) book else it },
                )
            }
        }
    }

    /** 阅读进度：不改变 libraryRevision（不是内容变更，不该让在途批注失效）。 */
    fun progress(context: Context, id: String, chapter: Int, offset: Int = 0) {
        synchronized(libraryLock) {
            val books = readIndex(context)
            val book = books.firstOrNull { it.id == id } ?: return
            runCatching {
                writeIndexOrThrow(
                    context,
                    books.map {
                        if (it.id == id) book.copy(progressChapter = chapter, progressOffset = offset) else it
                    },
                )
            }
        }
    }

    /** 人类书签：独立保存，不动 libraryRevision。 */
    fun addBookmark(context: Context, id: String, chapter: Int, snippet: String) {
        synchronized(libraryLock) {
            val books = readIndex(context)
            val book = books.firstOrNull { it.id == id } ?: return
            val mark = Bookmark(chapter = chapter, snippet = snippet.take(80))
            runCatching {
                writeIndexOrThrow(
                    context,
                    books.map { if (it.id == id) book.copy(bookmarks = book.bookmarks + mark) else it },
                )
            }
        }
    }

    /** 人类笔记（旧结构）：独立保存，不动 libraryRevision。 */
    fun addNote(context: Context, id: String, chapter: Int, text: String, quote: String) {
        synchronized(libraryLock) {
            val books = readIndex(context)
            val book = books.firstOrNull { it.id == id } ?: return
            val note = BookNote(chapter = chapter, text = text, quote = quote.take(200))
            runCatching {
                writeIndexOrThrow(
                    context,
                    books.map { if (it.id == id) book.copy(notes = book.notes + note) else it },
                )
            }
        }
    }

    fun remove(context: Context, id: String) {
        synchronized(libraryLock) {
            runCatching {
                contentFile(context, id).delete()
                chaptersFile(context, id).delete()
                writeIndexOrThrow(context, readIndex(context).filterNot { it.id == id })
            }
            runCatching { ReadGateStore.clearBook(context, id) }
        }
    }

    // ---------- 人类编辑：新建 / 改名 / 改正文 / 追加 / 删章节 ----------

    private fun fitsLibrary(context: Context, id: String, newRaw: String): Boolean {
        val oldBytes = contentFile(context, id).let { if (it.exists()) it.length() else 0L }
        val newBytes = newRaw.toByteArray(Charsets.UTF_8).size.toLong()
        return usedBytes(context) - oldBytes + newBytes <= MAX_LIBRARY_BYTES
    }

    /** 写章节边车 + 拼好的全文 + index；三者都在持有 libraryLock 时调用。 */
    private fun persistChapters(context: Context, chapters: List<Chapter>, updated: Book, books: List<Book>) {
        val raw = chapters.joinToString("\n\n") { it.text }
        val sidecar = chapters.map { StoredChapter(it.title, it.text) }
        writeAtomically(chaptersFile(context, updated.id), bookJson.encodeToString(sidecar))
        writeAtomically(contentFile(context, updated.id), raw)
        writeIndexOrThrow(context, books.map { if (it.id == updated.id) updated else it })
    }

    /** 新建一本书：书名 + 第一章标题 + 正文（单章，默认标题「第一章」）。只存在本机。 */
    fun createBook(
        context: Context,
        title: String,
        chapterTitle: String,
        text: String,
    ): BookEditOutcome = synchronized(libraryLock) {
        val bookTitle = title.trim().take(MAX_TITLE_CHARS).ifBlank { "未命名" }
        val firstTitle = chapterTitle.trim().take(MAX_TITLE_CHARS).ifBlank { "第一章" }
        val body = text.trim()
        if (body.isEmpty()) return@synchronized BookEditOutcome.Failed("正文不能为空，写一点再新建")
        if (usedBytes(context) + body.toByteArray(Charsets.UTF_8).size > MAX_LIBRARY_BYTES) {
            return@synchronized BookEditOutcome.Failed("书库满了（上限 64 MB）")
        }
        val book = Book(
            title = bookTitle,
            chars = body.length,
            chapterCount = 1,
            libraryRevision = 1,
        )
        runCatching {
            writeAtomically(
                chaptersFile(context, book.id),
                bookJson.encodeToString(listOf(StoredChapter(firstTitle, body))),
            )
            writeAtomically(contentFile(context, book.id), body)
            writeIndexOrThrow(context, readIndex(context) + book)
        }.fold(
            onSuccess = { BookEditOutcome.Ok(book) },
            onFailure = { failure ->
                runCatching {
                    contentFile(context, book.id).delete()
                    chaptersFile(context, book.id).delete()
                }
                BookEditOutcome.Failed("没能保存：${failure.message ?: "写入失败"}")
            },
        )
    }

    /**
     * 保存某一章的标题和正文（阅读页的「编辑正文」和「本章改名」都走这里）。
     * 正文变了会重定位这一章的旧批注/发现锚点；书签与阅读进度保留，剪贴板不参与。
     */
    fun saveChapter(
        context: Context,
        id: String,
        chapterIndex: Int,
        expectedRevision: Int,
        title: String,
        text: String,
    ): BookEditOutcome = synchronized(libraryLock) {
        val books = readIndex(context)
        val book = books.firstOrNull { it.id == id } ?: return@synchronized BookEditOutcome.Failed("没有这本书")
        if (book.libraryRevision != expectedRevision) {
            return@synchronized BookEditOutcome.Conflict(book)
        }
        val chapterTitle = title.trim().take(MAX_TITLE_CHARS)
        if (chapterTitle.isEmpty()) return@synchronized BookEditOutcome.Failed("章节标题不能为空")
        val body = text.trim()
        if (body.isEmpty()) return@synchronized BookEditOutcome.Failed("章节正文不能为空；想删掉内容可以删除这一章（至少留一章）")
        val chapters = readChapters(context, id).toMutableList()
        if (chapterIndex !in chapters.indices) return@synchronized BookEditOutcome.Failed("章号超出范围")
        val oldText = chapters[chapterIndex].text
        chapters[chapterIndex] = chapters[chapterIndex].copy(title = chapterTitle, text = body)
        val raw = chapters.joinToString("\n\n") { it.text }
        if (!fitsLibrary(context, id, raw)) return@synchronized BookEditOutcome.Failed("书库满了（上限 64 MB）")
        val updated = book.copy(
            libraryRevision = book.libraryRevision + 1,
            chars = raw.length,
            chapterCount = chapters.size,
        )
        runCatching {
            persistChapters(context, chapters, updated, books)
        }.fold(
            onSuccess = {
                if (oldText != body) {
                    runCatching { ReadGateStore.rebaseChapterAnnotations(context, id, chapterIndex, oldText, body) }
                }
                BookEditOutcome.Ok(updated)
            },
            onFailure = { failure -> BookEditOutcome.Failed("没能保存：${failure.message ?: "写入失败"}") },
        )
    }

    /** 只改章节标题；正文与章节锚点不动。 */
    fun renameChapter(
        context: Context,
        id: String,
        chapterIndex: Int,
        expectedRevision: Int,
        newTitle: String,
    ): BookEditOutcome {
        val existingText = synchronized(libraryLock) {
            val chapters = readChapters(context, id)
            if (chapterIndex in chapters.indices) chapters[chapterIndex].text else null
        } ?: return BookEditOutcome.Failed("章号超出范围")
        return saveChapter(context, id, chapterIndex, expectedRevision, newTitle, existingText)
    }

    /** 追加一章到书尾。 */
    fun appendChapter(
        context: Context,
        id: String,
        expectedRevision: Int,
        title: String,
        text: String,
    ): BookEditOutcome = synchronized(libraryLock) {
        val books = readIndex(context)
        val book = books.firstOrNull { it.id == id } ?: return@synchronized BookEditOutcome.Failed("没有这本书")
        if (book.libraryRevision != expectedRevision) {
            return@synchronized BookEditOutcome.Conflict(book)
        }
        val body = text.trim()
        if (body.isEmpty()) return@synchronized BookEditOutcome.Failed("新章节正文不能为空")
        val chapters = readChapters(context, id).toMutableList()
        val resolvedTitle = title.trim().take(MAX_TITLE_CHARS).ifBlank { "第${chapters.size + 1}章" }
        chapters.add(Chapter(chapters.size, resolvedTitle, body))
        val raw = chapters.joinToString("\n\n") { it.text }
        if (!fitsLibrary(context, id, raw)) return@synchronized BookEditOutcome.Failed("书库满了（上限 64 MB）")
        val updated = book.copy(
            libraryRevision = book.libraryRevision + 1,
            chars = raw.length,
            chapterCount = chapters.size,
        )
        runCatching {
            persistChapters(context, chapters, updated, books)
        }.fold(
            onSuccess = { BookEditOutcome.Ok(updated) },
            onFailure = { failure -> BookEditOutcome.Failed("没能保存：${failure.message ?: "写入失败"}") },
        )
    }

    /**
     * 删除一章（至少留一章）。书签/进度/批注里指向被删章节的条目移除，
     * 后面的章节与它们的批注/书签/已读位置整体前移一位；未涉及章节的旧批注不动。
     */
    fun deleteChapter(
        context: Context,
        id: String,
        chapterIndex: Int,
        expectedRevision: Int,
    ): BookEditOutcome = synchronized(libraryLock) {
        val books = readIndex(context)
        val book = books.firstOrNull { it.id == id } ?: return@synchronized BookEditOutcome.Failed("没有这本书")
        if (book.libraryRevision != expectedRevision) {
            return@synchronized BookEditOutcome.Conflict(book)
        }
        val chapters = readChapters(context, id).toMutableList()
        if (chapterIndex !in chapters.indices) return@synchronized BookEditOutcome.Failed("章号超出范围")
        if (chapters.size <= 1) {
            return@synchronized BookEditOutcome.Failed("至少留一章；这本书只剩这一章了，不能删")
        }
        chapters.removeAt(chapterIndex)
        val reindexed = chapters.mapIndexed { index, chapter -> chapter.copy(index = index) }
        val raw = reindexed.joinToString("\n\n") { it.text }
        val lastIndex = reindexed.lastIndex

        val oldProgress = book.progressChapter.coerceIn(0, chapters.size)
        val newProgressChapter = when {
            oldProgress > chapterIndex -> oldProgress - 1
            oldProgress == chapterIndex -> chapterIndex.coerceAtMost(lastIndex)
            else -> oldProgress.coerceAtMost(lastIndex)
        }
        val newProgressOffset = if (oldProgress == chapterIndex) 0 else book.progressOffset
        val newBookmarks = book.bookmarks.mapNotNull { mark ->
            when {
                mark.chapter == chapterIndex -> null
                mark.chapter > chapterIndex -> mark.copy(chapter = mark.chapter - 1)
                else -> mark
            }
        }
        val newNotes = book.notes.mapNotNull { note ->
            when {
                note.chapter == chapterIndex -> null
                note.chapter > chapterIndex -> note.copy(chapter = note.chapter - 1)
                else -> note
            }
        }
        val updated = book.copy(
            libraryRevision = book.libraryRevision + 1,
            chars = raw.length,
            chapterCount = reindexed.size,
            progressChapter = newProgressChapter,
            progressOffset = newProgressOffset,
            bookmarks = newBookmarks,
            notes = newNotes,
        )
        runCatching {
            persistChapters(context, reindexed, updated, books)
        }.fold(
            onSuccess = {
                runCatching { ReadGateStore.onChapterDeleted(context, id, chapterIndex, reindexed.size) }
                BookEditOutcome.Ok(updated)
            },
            onFailure = { failure -> BookEditOutcome.Failed("没能保存：${failure.message ?: "写入失败"}") },
        )
    }

    /** 改书名；不动正文和章节。 */
    fun renameBook(
        context: Context,
        id: String,
        expectedRevision: Int,
        newTitle: String,
    ): BookEditOutcome = synchronized(libraryLock) {
        val title = newTitle.trim().take(MAX_TITLE_CHARS)
        if (title.isEmpty()) return@synchronized BookEditOutcome.Failed("书名不能为空")
        val books = readIndex(context)
        val book = books.firstOrNull { it.id == id } ?: return@synchronized BookEditOutcome.Failed("没有这本书")
        if (book.libraryRevision != expectedRevision) {
            return@synchronized BookEditOutcome.Conflict(book)
        }
        val updated = book.copy(title = title, libraryRevision = book.libraryRevision + 1)
        runCatching {
            writeIndexOrThrow(context, books.map { if (it.id == id) updated else it })
        }.fold(
            onSuccess = { BookEditOutcome.Ok(updated) },
            onFailure = { failure -> BookEditOutcome.Failed("没能保存：${failure.message ?: "写入失败"}") },
        )
    }
}
