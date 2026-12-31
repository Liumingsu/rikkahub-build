package me.rerere.rikkahub.data.library

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 共读门控（read-gate）：给先生看的上下文只到用户已经翻到的位置。
 *
 * 书库只有章、没有真正的页，这里用「章号 + 章内字符偏移」当锚点。
 * 进度、批注、图片回执、停留发现都单独存在 read_gate 偏好里，
 * 不改 BookStore 的 index.json，旧书照常能读。
 */

/** 可读位置标签，章号从 0 起，展示成第 1 章。 */
fun anchorLabel(chapter: Int, offset: Int): String =
    "第${(chapter + 1).coerceAtLeast(1)}章 · 第${offset.coerceAtLeast(0)}字"

/** 一条气泡回复。 */
@Serializable
data class AnnotationReply(
    val id: String = java.util.UUID.randomUUID().toString(),
    /** "user" 或 "assistant" */
    val who: String = "assistant",
    val text: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * 一条批注（一个线程）：根气泡 + replies[]。
 * who 决定根气泡是用户（粉）还是先生（蓝）；page 是位置锚点的可读标签。
 */
@Serializable
data class ReadingAnnotation(
    val id: String = java.util.UUID.randomUUID().toString(),
    val bookId: String = "",
    /** 章下标，从 0 起 */
    val chapter: Int = 0,
    /** 章内字符偏移（读到哪儿） */
    val offset: Int = 0,
    /** 锚点附近的原文，用来指代「说得是哪一句」 */
    val quote: String = "",
    val text: String = "",
    /** 根气泡是谁： "user" 用户 / "assistant" 先生 */
    val who: String = "user",
    val createdAt: Long = System.currentTimeMillis(),
    val replies: List<AnnotationReply> = emptyList(),
    /** "note" 普通批注；"discovery" 停留发现 */
    val kind: String = "note",
    /** 位置锚点，如「第3章 · 第1200字」 */
    val page: String = "",
    /**
     * 来源： "user" 人类亲手写 / "assistant" AI 经宿主确认后落库 / "discovery" 停留发现。
     * 旧数据为空串时按 who + kind 推断（见 [origin]）。
     */
    val source: String = "",
    /** 写批注时书的 libraryRevision；编辑/删章后用于定位与重校验 */
    val libraryRevision: Int = 0,
    /** AI 批注预览用：段落序号（1 起，按空行分段）；旧批注为 0 */
    val paragraph: Int = 0,
    /** AI 批注预览用：引文在章内正文中的字符起点；旧批注为 -1 */
    val anchor: Int = -1,
    /**
     * 署名：AI 批注落库时固定写入伙伴名（设置里的助手名，缺省「先生」）；
     * 人类与旧数据为空串，界面按 origin 显示固定称谓或用户自己的名字。
     */
    val author: String = "",
) {
    /** 最后一句是她说的（根气泡或某条回复）= 等先生回 */
    val pending: Boolean
        get() = (replies.lastOrNull()?.who ?: who) == "user"

    /** 批注来源：人类 / AI 批注 / 停留发现。人类书签、人类笔记也归 "user"。 */
    val origin: String
        get() = when {
            source.isNotBlank() -> source
            kind == "discovery" -> "discovery"
            who == "assistant" -> "assistant"
            else -> "user"
        }

    /** 是否为 AI 提交的批注（区别于人类手写与停留发现）。 */
    val isAiAnnotation: Boolean get() = origin == "assistant"
}

/**
 * 一张图的回执：下载 ≠ 看见。
 * downloadedAt 只是拿到了文件；viewedAt > 0 才算有查看回执、才算它看过。
 */
@Serializable
data class ImageReceipt(
    val key: String = "",
    val source: String = "",
    val downloadedAt: Long = 0L,
    /** 0 表示没有查看回执 */
    val viewedAt: Long = 0L,
) {
    val viewed: Boolean get() = viewedAt > 0L
}

/** 门控后的一章：text 已截到用户翻到的位置；flipped=false 时 text 为空。 */
data class ChapterRead(
    val chapter: Chapter,
    val flipped: Boolean,
    val visibleChars: Int,
    val totalChars: Int,
)

object ReadGateStore {
    private const val PREFS = "read_gate"
    private const val BOOK_PREFIX = "book:"
    private const val RECEIPTS_KEY = "images"
    private const val DISCOVERY_ENABLED = "discovery_enabled"
    private const val DWELL_SECONDS = "dwell_seconds"
    private const val DEFAULT_DWELL_SECONDS = 45
    private const val DISCOVERY_COOLDOWN_MS = 5 * 60 * 1000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    private data class BookGate(
        /** 章号 -> 已翻到的章内字符位置（含当前屏） */
        val seen: Map<String, Int> = emptyMap(),
        val annotations: List<ReadingAnnotation> = emptyList(),
        /** 已经冒过泡的句子，避免同一句打扰两次 */
        val discoveryKeys: Set<String> = emptySet(),
        val lastBubbleAt: Long = 0L,
    )

    @Serializable
    private data class Receipts(
        val items: Map<String, ImageReceipt> = emptyMap(),
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readGate(context: Context, bookId: String): BookGate {
        val raw = prefs(context).getString(BOOK_PREFIX + bookId, null) ?: return BookGate()
        return runCatching { json.decodeFromString<BookGate>(raw) }.getOrElse { BookGate() }
    }

    private fun writeGate(context: Context, bookId: String, gate: BookGate) {
        prefs(context).edit().putString(BOOK_PREFIX + bookId, json.encodeToString(gate)).apply()
    }

    private fun bookIds(context: Context): List<String> =
        prefs(context).all.keys
            .filter { it.startsWith(BOOK_PREFIX) }
            .map { it.removePrefix(BOOK_PREFIX) }

    // ---------- 批注 ----------

    @Synchronized
    fun annotations(context: Context, bookId: String): List<ReadingAnnotation> =
        readGate(context, bookId).annotations.sortedBy { it.createdAt }

    @Synchronized
    fun pendingAnnotations(context: Context, bookId: String): List<ReadingAnnotation> =
        annotations(context, bookId).filter { it.pending }

    @Synchronized
    fun addAnnotation(context: Context, annotation: ReadingAnnotation) {
        val gate = readGate(context, annotation.bookId)
        writeGate(context, annotation.bookId, gate.copy(annotations = gate.annotations + annotation))
    }

    @Synchronized
    fun addUserAnnotation(
        context: Context,
        bookId: String,
        chapter: Int,
        offset: Int,
        quote: String,
        text: String,
        paragraph: Int = 0,
        anchor: Int = -1,
        libraryRevision: Int = 0,
    ): ReadingAnnotation {
        val annotation = ReadingAnnotation(
            bookId = bookId,
            chapter = chapter.coerceAtLeast(0),
            offset = offset.coerceAtLeast(0),
            quote = quote.trim().take(240),
            text = text.trim(),
            who = "user",
            kind = "note",
            page = anchorLabel(chapter, offset),
            source = "user",
            libraryRevision = libraryRevision.coerceAtLeast(0),
            paragraph = paragraph.coerceAtLeast(0),
            anchor = anchor,
        )
        addAnnotation(context, annotation)
        return annotation
    }

    /**
     * AI 批注经宿主原生确认弹窗同意后，原子的落库：
     * 在 libraryLock 里重新读书、校验 libraryRevision、防剧透门限、段落/引文锚点，
     * 通过才写一条 source="assistant" 的根批注。署名固定为伙伴名（由调用方传入 companionName）。
     *
     * - 版本过期：返回 Stale(current)，不落库；调用方提示 AI 用 book_read 重读并拿新 expected_revision。
     * - 未翻到章节/段落：Rejected，不落库。
     * - 同一份提议已经落过（同一 id）：返回已有的那条，幂等。
     */
    // 注意：这里不能挂 @Synchronized —— 必须先拿 libraryLock，再进 ReadGateStore 自己的文件锁，
    // 与 BookStore 保存章节时的加锁顺序（libraryLock → ReadGateStore）一致；反过来会和人类编辑并发时死锁。
    fun commitApprovedAiAnnotation(
        context: Context,
        proposal: AnnotationProposal,
        companionName: String,
    ): AnnotationCommit {
        synchronized(libraryLock) {
            val book = BookStore.all(context).firstOrNull { it.id == proposal.bookId }
                ?: return AnnotationCommit.Rejected("这本书已经不在书库里了", null)
            val gateNow = readGate(context, proposal.bookId)
            gateNow.annotations.firstOrNull { it.id == proposal.id }?.let { existing ->
                return AnnotationCommit.Committed(existing)
            }
            if (book.libraryRevision != proposal.expectedRevision) {
                return AnnotationCommit.Stale(book)
            }
            val chapters = BookStore.chapters(context, proposal.bookId)
            val chapter = chapters.getOrNull(proposal.chapter)
                ?: return AnnotationCommit.Rejected("章号超出范围（书共 ${chapters.size} 章），请重读确认", book)
            val gates = gatedChapters(context, book, chapters)
            val read = gates.getOrNull(proposal.chapter)
            if (read == null || !read.flipped) {
                return AnnotationCommit.Rejected("你还没翻到这一章，不能提前写批注；先请对方读到这一章再来", book)
            }
            val paragraphs = chapterParagraphs(chapter.text)
            val p = paragraphs.getOrNull(proposal.paragraph - 1)
                ?: return AnnotationCommit.Rejected("段落序号超出范围（本章共 ${paragraphs.size} 段）", book)
            if (!p.overlapsVisible(read.visibleChars)) {
                return AnnotationCommit.Rejected("这一段还没被读到，不能提前写批注；先请对方读到这一段再来", book)
            }
            val quote = proposal.quote.trim()
            if (quote.isEmpty()) return AnnotationCommit.Rejected("引文不能为空", book)
            if (!p.text.contains(quote)) {
                return AnnotationCommit.Rejected("引文不在这段正文里（可能内容已变）；请重读后用原文里的一句", book)
            }
            val anchor = (p.start + p.text.indexOf(quote)).coerceAtLeast(0)
            val annotation = ReadingAnnotation(
                id = proposal.id,
                bookId = proposal.bookId,
                chapter = proposal.chapter,
            offset = anchor,
            quote = quote,
            text = proposal.note.trim(),
            who = "assistant",
            createdAt = proposal.createdAt,
            kind = "note",
            page = anchorLabel(proposal.chapter, anchor),
            source = "assistant",
            libraryRevision = book.libraryRevision,
            paragraph = proposal.paragraph,
            anchor = anchor,
            author = companionName,
        )
            writeGate(
                context,
                proposal.bookId,
                gateNow.copy(annotations = gateNow.annotations + annotation),
            )
            return AnnotationCommit.Committed(annotation)
        }
    }

    /** 追加一条回复（先生用工具回，用户在界面里直接写批注或另起一条）。 */
    @Synchronized
    fun replyToAnnotation(
        context: Context,
        annotationId: String,
        who: String,
        text: String,
    ): ReadingAnnotation? {
        val content = text.trim()
        if (content.isEmpty()) return null
        bookIds(context).forEach { bookId ->
            val gate = readGate(context, bookId)
            val index = gate.annotations.indexOfFirst { it.id == annotationId }
            if (index >= 0) {
                val reply = AnnotationReply(who = who, text = content)
                val updated = gate.annotations[index].copy(
                    replies = gate.annotations[index].replies + reply,
                )
                val next = gate.annotations.toMutableList().also { it[index] = updated }
                writeGate(context, bookId, gate.copy(annotations = next))
                return updated
            }
        }
        return null
    }

    // ---------- 阅读进度 / 防剧透门控 ----------

    /** 记下用户真正翻到的位置；只增不减，跳页也不会解锁中间没翻过的章。 */
    @Synchronized
    fun markSeen(context: Context, bookId: String, chapter: Int, offset: Int) {
        if (chapter < 0) return
        val gate = readGate(context, bookId)
        val key = chapter.toString()
        val old = gate.seen[key]
        val end = offset.coerceAtLeast(0)
        if (old == null || end > old) {
            writeGate(context, bookId, gate.copy(seen = gate.seen + (key to end)))
        }
    }

    /** 当前阅读位置（章下标，章内偏移）。新数据没有时退回 Book 上的旧进度。 */
    @Synchronized
    fun frontier(context: Context, book: Book): Pair<Int, Int> {
        val seen = readGate(context, book.id).seen
        if (seen.isEmpty()) {
            return book.progressChapter.coerceAtLeast(0) to book.progressOffset.coerceAtLeast(0)
        }
        var bestChapter = -1
        var bestOffset = 0
        seen.forEach { (key, offset) ->
            val chapter = key.toIntOrNull() ?: return@forEach
            if (chapter > bestChapter) {
                bestChapter = chapter
                bestOffset = offset
            }
        }
        if (bestChapter < 0) {
            return book.progressChapter.coerceAtLeast(0) to book.progressOffset.coerceAtLeast(0)
        }
        return bestChapter to bestOffset
    }

    /**
     * 把每一章裁成用户已经翻到的样子。
     * - 翻过的章：text 只保留到已翻位置；flipped=true
     * - 没翻过的章：text 清空、flipped=false（先生看不到章名和正文）
     * 新门控没有记录时，用旧字段 progressChapter / progressOffset 兜底。
     */
    @Synchronized
    fun gatedChapters(context: Context, book: Book, chapters: List<Chapter>): List<ChapterRead> {
        val seen = readGate(context, book.id).seen
            .mapKeys { (key, _) -> key.toIntOrNull() ?: -1 }
        return chapters.map { chapter ->
            val fromSeen = seen[chapter.index]
            val fromLegacy = when {
                chapter.index < book.progressChapter -> chapter.text.length
                chapter.index == book.progressChapter && book.progressOffset > 0 -> book.progressOffset
                else -> null
            }
            val visible = listOfNotNull(fromSeen, fromLegacy).maxOrNull()
            if (visible == null || visible <= 0) {
                ChapterRead(
                    chapter = chapter.copy(text = ""),
                    flipped = false,
                    visibleChars = 0,
                    totalChars = chapter.text.length,
                )
            } else {
                val end = visible.coerceIn(0, chapter.text.length)
                ChapterRead(
                    chapter = chapter.copy(text = chapter.text.take(end)),
                    flipped = true,
                    visibleChars = end,
                    totalChars = chapter.text.length,
                )
            }
        }
    }

    @Synchronized
    fun clearBook(context: Context, bookId: String) {
        prefs(context).edit().remove(BOOK_PREFIX + bookId).apply()
    }

    /**
     * 人类改写某一章正文后，把这一章的旧批注/停留发现尽量挪回新正文里的同一句话：
     * - 引文还在：锚点挪到离旧锚点最近的那次出现；段落序号按新正文重算。
     * - 引文不在了：人类/AI 批注保留（不丢笔记），只把偏移夹进新正文并清掉行内锚点；
     *   停留发现是自动冒出来的，引文没了就移除。
     * 其它章节的批注、书签、阅读进度一概不动。调用方（BookStore）已持有 libraryLock。
     */
    @Synchronized
    fun rebaseChapterAnnotations(
        context: Context,
        bookId: String,
        chapterIndex: Int,
        oldText: String,
        newText: String,
    ) {
        val gate = readGate(context, bookId)
        if (gate.annotations.none { it.chapter == chapterIndex }) return
        val newParagraphs = chapterParagraphs(newText)
        var changed = false
        val rebased = gate.annotations.mapNotNull { annotation ->
            if (annotation.chapter != chapterIndex) return@mapNotNull annotation
            val quote = annotation.quote.trim()
            if (quote.isEmpty()) {
                val moved = annotation.offset.coerceIn(0, newText.length)
                if (moved != annotation.offset) {
                    changed = true
                    annotation.copy(offset = moved, anchor = -1)
                } else {
                    annotation
                }
            } else {
                val oldAnchor = when {
                    annotation.anchor >= 0 -> annotation.anchor
                    else -> findQuoteStart(oldText, quote, annotation.offset)
                }
                val near = oldAnchor ?: annotation.offset
                val found = findQuoteStart(newText, quote, near)
                if (found == null) {
                    if (annotation.origin == "discovery") {
                        changed = true
                        null
                    } else {
                        changed = true
                        annotation.copy(
                            offset = near.coerceIn(0, newText.length),
                            anchor = -1,
                            paragraph = 0,
                        )
                    }
                } else {
                    val paragraph = newParagraphs.lastOrNull { it.start <= found }?.index?.plus(1) ?: 0
                    changed = true
                    annotation.copy(offset = found, anchor = found, paragraph = paragraph)
                }
            }
        }
        if (changed) writeGate(context, bookId, gate.copy(annotations = rebased))
    }

    /**
     * 人类删除某一章后，把门控里指向它的批注与已读位置清掉，
     * 并把后面章节的批注、已读位置整体前移一位，避免错位到别的章。
     */
    @Synchronized
    fun onChapterDeleted(context: Context, bookId: String, deletedIndex: Int, newChapterCount: Int) {
        val gate = readGate(context, bookId)
        val newSeen = buildMap<String, Int> {
            gate.seen.forEach { (key, offset) ->
                val chapter = key.toIntOrNull() ?: return@forEach
                val next = when {
                    chapter == deletedIndex -> null
                    chapter > deletedIndex -> chapter - 1
                    else -> chapter
                }
                if (next != null && next in 0 until newChapterCount) {
                    put(next.toString(), offset)
                }
            }
        }
        val newAnnotations = gate.annotations.mapNotNull { annotation ->
            when {
                annotation.chapter == deletedIndex -> null
                annotation.chapter > deletedIndex -> annotation.copy(chapter = annotation.chapter - 1)
                else -> annotation
            }
        }
        writeGate(context, bookId, gate.copy(seen = newSeen, annotations = newAnnotations))
    }

    // ---------- 图片 / 截图回执 ----------

    private fun readReceipts(context: Context): Receipts {
        val raw = prefs(context).getString(RECEIPTS_KEY, null) ?: return Receipts()
        return runCatching { json.decodeFromString<Receipts>(raw) }.getOrElse { Receipts() }
    }

    @Synchronized
    fun imageReceipt(context: Context, key: String): ImageReceipt? =
        readReceipts(context).items[key.trim()]

    @Synchronized
    fun isImageViewed(context: Context, key: String): Boolean =
        imageReceipt(context, key)?.viewed == true

    @Synchronized
    fun imageReceipts(context: Context): List<ImageReceipt> =
        readReceipts(context).items.values.toList()

    /**
     * 只记录回执，不替它「看」。
     * state = "downloaded" 只记下载；state = "viewed" 才记查看回执。
     */
    @Synchronized
    fun recordImage(
        context: Context,
        key: String,
        source: String,
        state: String,
    ): ImageReceipt? {
        val k = key.trim()
        if (k.isEmpty()) return null
        if (state != "downloaded" && state != "viewed") return null
        val receipts = readReceipts(context)
        val old = receipts.items[k]
        val base = old ?: ImageReceipt(key = k)
        val now = System.currentTimeMillis()
        val next = if (state == "viewed") {
            base.copy(
                source = source.ifBlank { base.source },
                viewedAt = base.viewedAt.takeIf { it > 0 } ?: now,
            )
        } else {
            base.copy(
                source = source.ifBlank { base.source },
                downloadedAt = base.downloadedAt.takeIf { it > 0 } ?: now,
            )
        }
        prefs(context).edit()
            .putString(RECEIPTS_KEY, json.encodeToString(Receipts(receipts.items + (k to next))))
            .apply()
        return next
    }

    // ---------- 停留发现（可选 S/M，已做 S） ----------

    fun discoveryEnabled(context: Context): Boolean =
        prefs(context).getBoolean(DISCOVERY_ENABLED, true)

    fun setDiscoveryEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(DISCOVERY_ENABLED, enabled).apply()
    }

    fun dwellSeconds(context: Context): Int =
        prefs(context).getInt(DWELL_SECONDS, DEFAULT_DWELL_SECONDS).coerceIn(15, 300)

    fun setDwellSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(DWELL_SECONDS, seconds.coerceIn(15, 300)).apply()
    }

    /**
     * 停留发现：同一章待够 N 秒后，在已经看到的内容里找一句「值得停一停」的话。
     * 找不到就不冒泡；同一句只冒一次；5 分钟冷却，避免刷屏。
     *
     * 注意：只从已翻到的前缀里挑句子，绝不剧透后面。
     */
    @Synchronized
    fun tryDiscovery(
        context: Context,
        bookId: String,
        chapter: Int,
        offset: Int,
        text: String,
    ): ReadingAnnotation? {
        if (!discoveryEnabled(context)) return null
        val prefix = text.take(offset.coerceIn(0, text.length))
        if (prefix.isBlank()) return null

        val now = System.currentTimeMillis()
        val gate = readGate(context, bookId)
        if (gate.lastBubbleAt > 0 && now - gate.lastBubbleAt < DISCOVERY_COOLDOWN_MS) return null

        val candidate = discoveryRegex.findAll(prefix)
            .map { it.value.trim() }
            .filter { it.length in 10..90 && discoveryHints.any { hint -> it.contains(hint) } }
            .lastOrNull() ?: return null
        val sentenceKey = "$chapter:${candidate.hashCode()}"
        if (sentenceKey in gate.discoveryKeys) return null

        val annotation = ReadingAnnotation(
            bookId = bookId,
            chapter = chapter,
            offset = offset.coerceAtLeast(0),
            quote = candidate,
            text = "先生发现：「$candidate」",
            who = "assistant",
            kind = "discovery",
            page = anchorLabel(chapter, offset),
            source = "discovery",
        )
        writeGate(
            context,
            bookId,
            gate.copy(
                annotations = gate.annotations + annotation,
                discoveryKeys = gate.discoveryKeys + sentenceKey,
                lastBubbleAt = now,
            ),
        )
        return annotation
    }

    private val discoveryRegex = Regex("""[^。！？!?…\n]{6,90}[。！？!?…]+""")
    private val discoveryHints = listOf(
        "为什么", "其实", "原来", "但是", "却", "秘密", "第一次", "突然",
        "最后", "真相", "如果", "会不会", "？", "?",
    )
}

/**
 * TODO 收纳袋 / 年鉴小票：本轮只留数据结构，未接界面、未接生成与持久化。
 * 收纳袋：把某条批注/发现/章节收进一本「袋子」，带书、章、锚点与原文摘录。
 * 年鉴小票：按年汇总读过的书、批注数、发现数，做成一张可分享的小票。
 */
@Serializable
data class ReadingKeepSake(
    val id: String = java.util.UUID.randomUUID().toString(),
    val bookId: String = "",
    val bookTitle: String = "",
    val chapter: Int = 0,
    val anchor: String = "",
    val quote: String = "",
    /** "collection" 收纳袋 / "yearbook" 年鉴小票 */
    val kind: String = "collection",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class YearbookReceipt(
    val year: Int = 0,
    val booksFinished: Int = 0,
    val notesCount: Int = 0,
    val discoveriesCount: Int = 0,
    val generatedAt: Long = 0L,
)
