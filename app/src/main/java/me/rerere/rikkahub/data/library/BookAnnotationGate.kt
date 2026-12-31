package me.rerere.rikkahub.data.library

import android.content.Context
import kotlinx.serialization.Serializable

/**
 * AI 批注提议（book_annotate 提交、宿主原生审批卡预览、用户同意后落库）。
 *
 * 它本身不是批注：book_annotate 通过 Tool.needsApproval 把这次调用挂起成宿主的
 * Pending 工具步骤（BookAnnotateToolUI 在聊天步骤和详情弹层里预览段落原文、引文与批注正文），
 * 只有用户点「同意」，AgentLoop 才会进入 execute → [resolve] 在书库锁里重新校验后写成一条
 * origin="assistant"、author=伙伴名 的批注；拒绝/取消/版本过期一律不落库。
 */
@Serializable
data class AnnotationProposal(
    /** 确认后落的批注 id；同一 id 重放是幂等的 */
    val id: String = java.util.UUID.randomUUID().toString(),
    val bookId: String = "",
    val bookTitle: String = "",
    /** 章下标，0 起 */
    val chapter: Int = 0,
    val chapterTitle: String = "",
    /** 段落序号，1 起（按空行分段，与 book_read 的 paragraphs 一致） */
    val paragraph: Int = 0,
    /** 提交时看到的书库版本；确认落库时还要再校验一次 */
    val expectedRevision: Int = 0,
    /** 引文：必须逐字来自该段（原文预览就展示它和所在段落） */
    val quote: String = "",
    /** 批注正文 */
    val note: String = "",
    /** 所选段落的完整原文（确认弹窗预览原文，防止只给一句被断章取义） */
    val originalText: String = "",
    /** 引文在章内正文的字符起点 */
    val anchor: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)

/** 点击「提交批注」时、弹确认框之前的预检结果。 */
sealed interface AnnotationPrepare {
    /** 可以弹原生确认框了。alreadyCommitted=true 表示同一条批注早已落库，无需再确认。 */
    data class Ready(
        val proposal: AnnotationProposal,
        val alreadyCommitted: Boolean = false,
    ) : AnnotationPrepare

    /** 版本过期：current 是书库最新状态（libraryRevision 已变），重新读取后再提交。 */
    data class Stale(val current: Book) : AnnotationPrepare

    /** 门控/参数不通过：不弹框、不落库。 */
    data class Rejected(val bookId: String, val message: String) : AnnotationPrepare
}

/** 宿主原生确认弹窗回传的用户决定。 */
enum class AnnotationApprovalDecision {
    APPROVED,
    DENIED,
    CANCELLED,
}

/** 确认弹窗结束后的落库结果。 */
sealed interface AnnotationConfirmOutcome {
    data class Committed(val annotation: ReadingAnnotation) : AnnotationConfirmOutcome

    /** 没落库（被拒/取消/版本过期/门控不过）；message 是给 AI 与日志的明确说明。 */
    data class NotCommitted(val message: String) : AnnotationConfirmOutcome
}

/**
 * 批注提议的门：提交前预检、确认后原子落库。
 * 不替宿主渲染确认界面（预览与同意/拒绝按钮在 BookTools 的 needsApproval 与 BookAnnotateToolUI 里），
 * 只负责数据层的校验与落库。
 */
object BookAnnotationGate {

    private const val MAX_NOTE_CHARS = 2000
    private const val MAX_QUOTE_CHARS = 400

    /**
     * 提交时预检：书存在、版本匹配、已翻到该章该段、引文逐字来自该段、批注正文非空。
     * 纯读校验；真正落库时 [resolve] 会在锁里重来一遍。
     */
    @Synchronized
    fun prepare(
        context: Context,
        bookId: String,
        chapter: Int,
        paragraph: Int,
        expectedRevision: Int,
        quote: String,
        note: String,
    ): AnnotationPrepare {
        val book = BookStore.all(context).firstOrNull { it.id == bookId }
            ?: return AnnotationPrepare.Rejected(bookId, "书库里没有这本书：$bookId")
        if (book.libraryRevision != expectedRevision) return AnnotationPrepare.Stale(book)
        val chapters = BookStore.chapters(context, bookId)
        val target = chapters.getOrNull(chapter)
            ?: return AnnotationPrepare.Rejected(bookId, "章号超出范围（书共 ${chapters.size} 章）")
        val read = ReadGateStore.gatedChapters(context, book, chapters).getOrNull(chapter)
        if (read == null || !read.flipped) {
            return AnnotationPrepare.Rejected(bookId, "你还没翻到第${chapter + 1}章，不能提前写批注；先请对方读到这一章再来")
        }
        val paragraphs = chapterParagraphs(target.text)
        val p = paragraphs.getOrNull(paragraph - 1)
            ?: return AnnotationPrepare.Rejected(bookId, "段落序号超出范围（第${chapter + 1}章共 ${paragraphs.size} 段）")
        if (!p.overlapsVisible(read.visibleChars)) {
            return AnnotationPrepare.Rejected(bookId, "第${paragraph}段还没被读到，不能提前写批注；先请对方读到这一段再来")
        }
        val cleanQuote = quote.trim()
        if (cleanQuote.isEmpty()) return AnnotationPrepare.Rejected(bookId, "quote 不能为空")
        if (cleanQuote.length > MAX_QUOTE_CHARS) {
            return AnnotationPrepare.Rejected(bookId, "quote 太长了（最多 $MAX_QUOTE_CHARS 字），挑原句里的一小段就好")
        }
        if (!p.text.contains(cleanQuote)) {
            return AnnotationPrepare.Rejected(bookId, "quote 必须逐字来自第${chapter + 1}章第${paragraph}段的原文（不要改写、拼接或加省略号）")
        }
        val cleanNote = note.trim()
        if (cleanNote.isEmpty()) return AnnotationPrepare.Rejected(bookId, "批注正文不能为空")
        if (cleanNote.length > MAX_NOTE_CHARS) {
            return AnnotationPrepare.Rejected(bookId, "批注正文太长了（最多 $MAX_NOTE_CHARS 字）")
        }
        // 同一章同一句同一段文字的 AI 批注已经存在：直接视为已提交，避免重复刷屏
        val existing = ReadGateStore.annotations(context, bookId).firstOrNull {
            it.origin == "assistant" && it.chapter == chapter && it.quote == cleanQuote && it.text == cleanNote
        }
        val proposal = AnnotationProposal(
            id = existing?.id ?: java.util.UUID.randomUUID().toString(),
            bookId = bookId,
            bookTitle = book.title,
            chapter = chapter,
            chapterTitle = target.title,
            paragraph = paragraph,
            expectedRevision = expectedRevision,
            quote = cleanQuote,
            note = cleanNote,
            originalText = p.text,
            anchor = p.start + p.text.indexOf(cleanQuote),
        )
        return AnnotationPrepare.Ready(proposal, alreadyCommitted = existing != null)
    }

    /**
     * 用户给出决定后落库（或拒绝）。APPROVED 会在同一把锁里重新校验版本 + 门控，
     * 通过才写；版本过期/门控不过/被拒/取消一律不落库并返回说明。
     */
    @Synchronized
    fun resolve(
        context: Context,
        proposal: AnnotationProposal,
        decision: AnnotationApprovalDecision,
    ): AnnotationConfirmOutcome {
        when (decision) {
            AnnotationApprovalDecision.DENIED ->
                return AnnotationConfirmOutcome.NotCommitted("用户拒绝了这条批注，没有落库。不要自动重试；如果对方之后明确想讨论这句，再重新提议。")
            AnnotationApprovalDecision.CANCELLED ->
                return AnnotationConfirmOutcome.NotCommitted("用户关掉了确认窗口，这条批注没有落库。没有征得同意前不要重复弹窗。")
            AnnotationApprovalDecision.APPROVED -> Unit
        }
        val name = companionName()
        return when (val result = ReadGateStore.commitApprovedAiAnnotation(context, proposal, name)) {
            is AnnotationCommit.Committed -> AnnotationConfirmOutcome.Committed(result.annotation)
            is AnnotationCommit.Stale -> AnnotationConfirmOutcome.NotCommitted(
                "确认时发现书的内容已经改过（libraryRevision 现在是 ${result.current.libraryRevision}，你提交时填的是 ${proposal.expectedRevision}），批注没有落库。" +
                    "请用 book_read 重新读这一章，拿到新的 library_revision 和改后的原文，再重新提交 book_annotate。",
            )
            is AnnotationCommit.Rejected -> AnnotationConfirmOutcome.NotCommitted(
                "${result.message}；批注没有落库。",
            )
        }
    }
}

/** [ReadGateStore.commitApprovedAiAnnotation] 的底层结果。 */
sealed interface AnnotationCommit {
    data class Committed(val annotation: ReadingAnnotation) : AnnotationCommit
    data class Stale(val current: Book) : AnnotationCommit
    data class Rejected(val message: String, val current: Book?) : AnnotationCommit
}
