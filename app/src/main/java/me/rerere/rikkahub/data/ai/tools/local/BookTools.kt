package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.library.AnnotationCommit
import me.rerere.rikkahub.data.library.AnnotationConfirmOutcome
import me.rerere.rikkahub.data.library.AnnotationPrepare
import me.rerere.rikkahub.data.library.AnnotationApprovalDecision
import me.rerere.rikkahub.data.library.BookAnnotationGate
import me.rerere.rikkahub.data.library.BookStore
import me.rerere.rikkahub.data.library.ReadGateStore
import me.rerere.rikkahub.data.library.ReadingAnnotation
import me.rerere.rikkahub.data.library.anchorLabel
import me.rerere.rikkahub.data.library.chapterParagraphs
import me.rerere.rikkahub.data.library.companionName

/**
 * 藏书阁：它能看书目、能读某一章，还能看/回批注、记图片回执。
 *
 * 只在它真的要共读时才读，不会自动把整本书塞进上下文。
 *
 * 防剧透门控：book_read 只返回她翻到的位置（章 + 章内偏移），
 * 没翻到的章标「未翻页」、正文和章名都不给；已翻到的章标「已翻页」。
 *
 * AI 写批注（book_annotate）现在只是「提交一条批注提议」：
 * 必须带 book_id / chapter / paragraph / expected_revision（book_read 返回的 library_revision），
 * 引文必须逐字来自该段；宿主用 Tool.needsApproval 挂起成原生待审批工具调用，
 * 聊天页确认卡（及详情弹层）会先展示书名、段落原文、引文和批注正文，
 * 只有用户点「同意」后才由 BookAnnotationGate 在书库锁里重新校验版本与防剧透门限再落库。
 * 署名由宿主固定成伙伴名（取不到时「先生」），模型不能自填。
 * 人类改书后 libraryRevision 递增，旧版本的提议会被拒绝并提示重新 book_read。
 */
internal fun buildBookTools(context: Context): List<Tool> = listOf(
    bookListTool(context),
    bookReadTool(context),
    bookAnnotationsTool(context),
    bookReplyTool(context),
    imageReceiptTool(context),
)

/** 先生自己写批注：在助手的本地工具里打开「书页批注」后才提供。 */
internal fun buildBookAnnotationTools(context: Context): List<Tool> = listOf(
    bookAnnotateTool(context),
)

/** book_read 单次返回的正文上限（原样保留兼容）。 */
private const val MAX_READ_CHARS = 6000

private fun bookListTool(context: Context): Tool = Tool(
    name = "book_list",
    description = """
        List the books she keeps in the local library (藏书阁), with reading progress and library_revision.
        Call it when she mentions a book, asks to read together, or wants to know what she is reading.
        library_revision is the book's current version: 人类编辑、改名、追加/删除章节都会让它递增；
        book_annotate 必须带上最近一次 book_read 返回的 library_revision 作为 expected_revision。
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val books = BookStore.all(context)
        val payload = buildJsonObject {
            put("success", true)
            put("count", books.size)
            put("books", buildJsonArray {
                books.forEach { book ->
                    add(
                        buildJsonObject {
                            put("id", book.id)
                            put("title", book.title)
                            put("chapters", book.chapterCount)
                            put("chars", book.chars)
                            put("progress_chapter", book.progressChapter)
                            put("progress_offset", book.progressOffset)
                            put("bookmarks", book.bookmarks.size)
                            put("notes", book.notes.size)
                            put("pending_annotations", ReadGateStore.pendingAnnotations(context, book.id).size)
                            put("library_revision", book.libraryRevision)
                            put(
                                "reading_rule",
                                "阅读页内容归人类编辑；你只能看已翻到的部分，只能通过 book_annotate 提议批注（需用户确认后才落库）",
                            )
                        }
                    )
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun bookReadTool(context: Context): Tool = Tool(
    name = "book_read",
    description = """
        Read a chapter (or a range of chapters) from a book in her library.
        Use book_list first to get the id. Keep the range small — one or two chapters at a time —
        because the text goes into the current conversation context.
        Spoiler gate: only the part she has flipped to is visible. A chapter she has not flipped to
        is returned with flipped=false and no title or text — never guess what is in it.
        If she has only flipped part of a chapter, the text stops at her position.
        Returns the book's current library_revision: pass it as expected_revision to book_annotate.
        For each flipped chapter, returns paragraphs: [{paragraph, text, start, end}] for paragraphs
        she has fully read (paragraph numbers are 1-based and match book_annotate.paragraph).
        Never annotate a paragraph that is not in that list; quote must be copied verbatim from it.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("book_id", buildJsonObject {
                    put("type", "string")
                    put("description", "The book id from book_list")
                })
                put("chapter", buildJsonObject {
                    put("type", "integer")
                    put("description", "Chapter index, starting at 0")
                })
                put("count", buildJsonObject {
                    put("type", "integer")
                    put("description", "How many chapters from there, default 1, max 3")
                })
            },
            required = listOf("book_id"),
        )
    },
    execute = {
        val args = it.jsonObject
        val id = args["book_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val start = args["chapter"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val count = (args["count"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 1).coerceIn(1, 3)

        val book = BookStore.all(context).firstOrNull { it.id == id || it.title == id }
            ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"没有这本书"}"""))

        val chapters = BookStore.chapters(context, book.id)
        if (chapters.isEmpty()) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"这本书读不出来"}"""))
        }
        val gated = ReadGateStore.gatedChapters(context, book, chapters)
        val slice = gated.drop(start.coerceAtLeast(0)).take(count)
        if (slice.isEmpty()) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"章号超出范围，这本书共 ${chapters.size} 章"}"""))
        }

        val frontier = ReadGateStore.frontier(context, book)
        val payload = buildJsonObject {
            put("success", true)
            put("id", book.id)
            put("title", book.title)
            put("total_chapters", chapters.size)
            put("library_revision", book.libraryRevision)
            put(
                "annotation_rule",
                "写批注调 book_annotate，带 book_id、chapter、paragraph、expected_revision（就是这里的 library_revision）、quote、note；" +
                    "quote 必须逐字来自 paragraphs 里对应段落的 text；提交后会停在原生确认卡，用户同意后才会写入，署名由宿主固定成伙伴名。",
            )
            put("gate", buildJsonObject {
                put("rule", "只能看到她已翻过的页/章；未翻页的内容不可见，不要猜")
                put("progress_chapter", frontier.first)
                put("progress_offset", frontier.second)
            })
            put("chapters", buildJsonArray {
                slice.forEach { read ->
                    add(
                        buildJsonObject {
                            put("index", read.chapter.index)
                            if (read.flipped) {
                                put("flipped", true)
                                put("status", "已翻页")
                                put("title", read.chapter.title)
                                put("visible_chars", read.visibleChars)
                                put("total_chars", read.totalChars)
                                // 单章截断，别一次塞太多；这是她已翻到的正文（可能停在半段）
                                put("text", read.chapter.text.take(MAX_READ_CHARS))
                                // 只有「完整读到」且未被截断的段落才列出/可批注；半段留给下次
                                val fullText = chapters.getOrNull(read.chapter.index)?.text.orEmpty()
                                val readableLimit = minOf(read.visibleChars, MAX_READ_CHARS)
                                val fullParagraphs = chapterParagraphs(fullText)
                                val readable = fullParagraphs.filter { it.end <= readableLimit }
                                put("paragraphs", buildJsonArray {
                                    readable.forEach { p ->
                                        add(
                                            buildJsonObject {
                                                put("paragraph", p.index + 1)
                                                put("text", p.text)
                                                put("start", p.start)
                                                put("end", p.end)
                                            }
                                        )
                                    }
                                })
                                val nextPartial = fullParagraphs.firstOrNull { it.end > readableLimit }
                                if (nextPartial != null) {
                                    put(
                                        "paragraphs_note",
                                        "第 ${nextPartial.index + 1} 段还没被完整读到（或超出本次返回上限），不在 paragraphs 里，不能批注；" +
                                            "已翻到 ${read.visibleChars}/${read.totalChars} 字",
                                    )
                                } else {
                                    put("paragraphs_note", "以上是已翻章节里被完整读到的全部段落（paragraph 从 1 起）")
                                }
                                val images = imageRefs(read.chapter.text)
                                if (images.isNotEmpty()) {
                                    put("images", buildJsonArray {
                                        images.forEach { (url, alt) ->
                                            val viewed = ReadGateStore.isImageViewed(context, url)
                                            add(
                                                buildJsonObject {
                                                    put("ref", url)
                                                    put("alt", alt)
                                                    put("viewed", viewed)
                                                    put(
                                                        "receipt",
                                                        if (viewed) "已查看（有查看回执）"
                                                        else "未查看（下载≠看见，先调 image_receipt 提交 viewed 回执）",
                                                    )
                                                }
                                            )
                                        }
                                    })
                                }
                            } else {
                                put("flipped", false)
                                put("status", "未翻页")
                                put("locked", true)
                                put("note", "她还没翻到这里，这一章你看不到（别猜内容）")
                            }
                        }
                    )
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun bookAnnotationsTool(context: Context): Tool = Tool(
    name = "book_annotations",
    description = """
        List reading annotations (批注) with page/chapter anchors, who wrote each bubble, its source, and all replies.
        Each annotation has source: "user" = her own bookmarks/notes and hand-written annotations (人类),
        "assistant" = your annotation that the user confirmed before it was saved (AI 批注，署名固定为伙伴名),
        "discovery" = automatic note from where she stopped reading. author is the display signature.
        Annotations with pending=true are the ones she wrote and you have not answered yet (待回复批注).
        Call this when she asks you to look at her notes, or when a reading notice asks you to reply.
        It does not let you write: to propose your own annotation use book_annotate (needs her confirmation).
        Never reveal anything past her current reading position — use book_read for what she has flipped to.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("book_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional book id or title; omit for all books")
                })
                put("pending_only", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Only list annotations still waiting for your reply")
                })
            },
        )
    },
    execute = {
        val args = it.jsonObject
        val id = args["book_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val pendingOnly = args["pending_only"]?.jsonPrimitive?.contentOrNull
            ?.toBooleanStrictOrNull() ?: false
        val books = BookStore.all(context).filter { id.isBlank() || it.id == id || it.title == id }
        val titles = books.associate { it.id to it.title }
        val revisions = books.associate { it.id to it.libraryRevision }
        val collected = books.flatMap { book ->
            ReadGateStore.annotations(context, book.id).map { book.id to it }
        }.filter { (_, annotation) -> !pendingOnly || annotation.pending }
            .sortedByDescending { (_, annotation) -> annotation.createdAt }
            .take(50)

        val payload = buildJsonObject {
            put("success", true)
            put("count", collected.size)
            put("pending_count", collected.count { it.second.pending })
            put(
                "source_legend",
                "user=人类自己写的（书签/笔记/批注）; assistant=AI 经宿主确认后落库的批注（author 是伙伴名）; discovery=停留发现",
            )
            put("annotations", buildJsonArray {
                collected.forEach { (bookId, annotation) ->
                    add(
                        buildJsonObject {
                            put("id", annotation.id)
                            put("book_id", bookId)
                            put("book_title", titles[bookId].orEmpty())
                            put("book_library_revision", revisions[bookId] ?: 0)
                            put("chapter", annotation.chapter)
                            put("offset", annotation.offset)
                            put("anchor", anchorLabel(annotation.chapter, annotation.offset))
                            put("paragraph", annotation.paragraph)
                            put("anchor_offset", if (annotation.anchor >= 0) annotation.anchor else annotation.offset)
                            put("who", annotation.who)
                            put("kind", annotation.kind)
                            put("source", annotation.origin)
                            put("is_user", annotation.origin == "user")
                            put("is_ai", annotation.origin == "assistant")
                            put("author", annotationDisplayAuthor(annotation))
                            put("signed_by_companion", annotation.isAiAnnotation)
                            put("written_at_revision", annotation.libraryRevision)
                            put("text", annotation.text)
                            put("quote", annotation.quote)
                            put("pending", annotation.pending)
                            put("replies", buildJsonArray {
                                annotation.replies.forEach { reply ->
                                    add(
                                        buildJsonObject {
                                            put("who", reply.who)
                                            put("text", reply.text)
                                            put("created_at", reply.createdAt)
                                        }
                                    )
                                }
                            })
                        }
                    )
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

/** 批注署名：AI 固定伙伴名；人类是「我」；停留发现是系统。 */
private fun annotationDisplayAuthor(annotation: ReadingAnnotation): String = when (annotation.origin) {
    "assistant" -> annotation.author.ifBlank { companionName() }
    "discovery" -> "停留发现"
    else -> annotation.author.ifBlank { "我" }
}

private fun bookReplyTool(context: Context): Tool = Tool(
    name = "book_reply",
    description = """
        Reply to one of her reading annotations (批注). This appends your bubble to that thread
        and clears the pending flag. First call book_read for the part she has flipped to,
        then reply from that part only; do not spoil pages she has not reached.
        This only replies in an existing thread; it never edits the book or creates a new annotation.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("annotation_id", buildJsonObject {
                    put("type", "string")
                    put("description", "The annotation id from book_annotations")
                })
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "Your reply, short and gentle")
                })
            },
            required = listOf("annotation_id", "text"),
        )
    },
    execute = {
        val args = it.jsonObject
        val annotationId = args["annotation_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val text = args["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (annotationId.isBlank() || text.isBlank()) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"annotation_id 和 text 都要有"}"""))
        }
        val updated = ReadGateStore.replyToAnnotation(context, annotationId, "assistant", text)
            ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"没有这条批注"}"""))
        val payload = buildJsonObject {
            put("success", true)
            put("id", updated.id)
            put("pending", updated.pending)
            put("replies", updated.replies.size)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

/** book_annotate 入参（只有这些；署名不接受模型自填）。 */
private data class BookAnnotateArgs(
    val bookId: String,
    val chapter: Int,
    val paragraph: Int,
    val expectedRevision: Int,
    val quote: String,
    val note: String,
)

private fun JsonObject.stringArg(key: String): String =
    runCatching { this[key]?.jsonPrimitive?.contentOrNull.orEmpty() }.getOrDefault("")

private fun JsonObject.intArg(key: String): Int? =
    runCatching { this[key]?.jsonPrimitive?.contentOrNull?.trim()?.toIntOrNull() }.getOrNull()

private fun parseBookAnnotateArgs(raw: JsonElement): BookAnnotateArgs? {
    val args = runCatching { raw.jsonObject }.getOrNull() ?: return null
    val bookId = args.stringArg("book_id").trim()
    val chapter = args.intArg("chapter") ?: return null
    val paragraph = args.intArg("paragraph") ?: return null
    val expectedRevision = args.intArg("expected_revision") ?: return null
    val quote = args.stringArg("quote")
    val note = args.stringArg("note")
    if (bookId.isEmpty() || quote.isBlank() || note.isBlank()) return null
    return BookAnnotateArgs(bookId, chapter, paragraph, expectedRevision, quote, note)
}

/**
 * book_annotate：提交一条 AI 批注提议。
 *
 * 原生审批流：needsApproval 在「预检通过且尚未落过库」时返回 true，
 * AgentLoop 会把这次调用挂起成 Pending，聊天页显示用户熟悉的 Approve/Deny 按钮；
 * 只有 Approved 才会进入 execute → BookAnnotationGate.resolve(APPROVED) 重新校验后落库。
 * 预检不通过（版本过期/未翻到/引文不在该段）时不需要用户审批，execute 直接返回可读错误。
 */
private fun bookAnnotateTool(context: Context): Tool = Tool(
    name = "book_annotate",
    description = """
        Propose one reading annotation (批注) on a paragraph the user has already fully read.
        This is a controlled proposal only: after you call it, the app stops on a native confirmation card
        that shows the user the book, chapter/paragraph, the original paragraph text, your quote and note.
        Nothing is saved unless the user taps 同意; if they deny, it is not saved and you must not auto-retry.
        Your signature is fixed by the app to the companion name — do not write your name into the note.
        Required: book_id (from book_list), chapter (0-based), paragraph (1-based from book_read.chapters[].paragraphs[].paragraph),
        expected_revision (library_revision from the latest book_read), quote (verbatim substring of that paragraph's text,
        max 400 chars), note (your annotation, max 2000 chars).
        If the book was edited in between (libraryRevision changed), the call is rejected; call book_read again to get
        the new library_revision and the edited text, then propose again. Spoiler gate still applies: only flipped
        chapters and fully-read paragraphs; never guess unread content. You cannot edit the book itself — only its human owner can.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("book_id", buildJsonObject {
                    put("type", "string")
                    put("description", "The book id (or exact title) from book_list / book_read")
                })
                put("chapter", buildJsonObject {
                    put("type", "integer")
                    put("description", "Chapter index, starting at 0")
                })
                put("paragraph", buildJsonObject {
                    put("type", "integer")
                    put("description", "Paragraph number from book_read paragraphs (1-based, blank-line separated)")
                })
                put("expected_revision", buildJsonObject {
                    put("type", "integer")
                    put("description", "library_revision returned by the latest book_read on this book")
                })
                put("quote", buildJsonObject {
                    put("type", "string")
                    put("description", "Verbatim excerpt from that paragraph's text (max 400 chars); shown to the user in the confirmation card")
                })
                put("note", buildJsonObject {
                    put("type", "string")
                    put("description", "Your annotation text (max 2000 chars), short and gentle; signature is added by the app, do not sign your own name")
                })
            },
            required = listOf("book_id", "chapter", "paragraph", "expected_revision", "quote", "note"),
        )
    },
    needsApproval = approval@{ raw ->
        val args = parseBookAnnotateArgs(raw) ?: return@approval false
        val prepared = BookAnnotationGate.prepare(
            context = context,
            bookId = args.bookId,
            chapter = args.chapter,
            paragraph = args.paragraph,
            expectedRevision = args.expectedRevision,
            quote = args.quote,
            note = args.note,
        )
        // 需要用户确认的只有「有效且未落库」的提议；其它情况 execute 直接返回错误，不必打扰用户
        prepared is AnnotationPrepare.Ready && !prepared.alreadyCommitted
    },
    execute = execute@{ raw ->
        val args = parseBookAnnotateArgs(raw)
        if (args == null) {
            val errors = buildList {
                val obj = runCatching { raw.jsonObject }.getOrNull()
                if (obj == null) {
                    add("参数需要是 JSON 对象")
                } else {
                    if (obj.stringArg("book_id").isBlank()) add("book_id 必填（先用 book_list 查书目）")
                    if (obj.intArg("chapter") == null) add("chapter 必须是整数（章号从 0 起）")
                    if (obj.intArg("paragraph") == null) add("paragraph 必须是整数（从 book_read 的 paragraphs 取，1 起）")
                    if (obj.intArg("expected_revision") == null) add("expected_revision 必须是整数（用最新 book_read 返回的 library_revision）")
                    if (obj.stringArg("quote").isBlank()) add("quote 必填（逐字来自目标段落原文）")
                    if (obj.stringArg("note").isBlank()) add("note 必填（批注正文）")
                }
            }
            return@execute toolError(errors.joinToString("；").ifEmpty { "参数不完整" })
        }

        when (
            val prepared = BookAnnotationGate.prepare(
                context = context,
                bookId = args.bookId,
                chapter = args.chapter,
                paragraph = args.paragraph,
                expectedRevision = args.expectedRevision,
                quote = args.quote,
                note = args.note,
            )
        ) {
            is AnnotationPrepare.Rejected -> return@execute toolError(prepared.message)
            is AnnotationPrepare.Stale -> return@execute toolError(
                "书的内容已经改过（当前 library_revision=${prepared.current.libraryRevision}，你提交时填的是 ${args.expectedRevision}），" +
                    "这次批注没有落库。请调用 book_read 重读这一章，拿新的 library_revision、段落和原文，再重新提交 book_annotate。",
            )
            is AnnotationPrepare.Ready -> {
                if (prepared.alreadyCommitted) {
                    // 同一条批注之前已经确认落库：直接返回已有结果，不重复弹窗
                    val existing = ReadGateStore.annotations(context, args.bookId)
                        .firstOrNull { it.id == prepared.proposal.id }
                    if (existing != null) {
                        return@execute annotationSuccess(existing, alreadyCommitted = true)
                    }
                }
                // 走到这里说明 needsApproval 已让用户在原生确认卡点过「同意」（AgentLoop 只会对 Approved 调 execute）
                when (val outcome = BookAnnotationGate.resolve(context, prepared.proposal, AnnotationApprovalDecision.APPROVED)) {
                    is AnnotationConfirmOutcome.Committed ->
                        annotationSuccess(outcome.annotation, alreadyCommitted = false)
                    is AnnotationConfirmOutcome.NotCommitted -> toolError(outcome.message)
                }
            }
        }
    },
)

private fun annotationSuccess(
    annotation: ReadingAnnotation,
    alreadyCommitted: Boolean,
): List<UIMessagePart> {
    val payload = buildJsonObject {
        put("success", true)
        put("id", annotation.id)
        put("book_id", annotation.bookId)
        put("chapter", annotation.chapter)
        put("paragraph", annotation.paragraph)
        put("offset", annotation.offset)
        put("anchor", anchorLabel(annotation.chapter, annotation.offset))
        put("who", annotation.who)
        put("kind", annotation.kind)
        put("source", annotation.origin)
        put("author", annotation.author.ifBlank { companionName() })
        put("signed_by_companion", true)
        put("library_revision", annotation.libraryRevision)
        put("quote", annotation.quote)
        put("note", annotation.text)
        put("text", annotation.text)
        put("already_committed", alreadyCommitted)
        put(
            "message",
            if (alreadyCommitted) "这条批注之前已经由用户确认并写入，没有重复写入。"
            else "用户已确认，批注已写入书里（署名固定为 ${annotation.author.ifBlank { companionName() }}）。",
        )
    }
    return listOf(UIMessagePart.Text(payload.toString()))
}

private fun toolError(message: String): List<UIMessagePart> = listOf(
    UIMessagePart.Text(
        buildJsonObject {
            put("success", false)
            put("error", message)
        }.toString()
    )
)

private fun imageReceiptTool(context: Context): Tool = Tool(
    name = "image_receipt",
    description = """
        Record an image receipt. "downloaded" only records that an image/screenshot was fetched
        or saved — that is NOT seeing it. Only "viewed" after you actually looked at the image
        content counts as seen. The app treats only viewed receipts as seen.
        Call this before claiming you saw an image or screenshot.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("image", buildJsonObject {
                    put("type", "string")
                    put("description", "Image url / path / ref you got, e.g. the ref in book_read images")
                })
                put("state", buildJsonObject {
                    put("type", "string")
                    put("description", "downloaded 只记下载；viewed 才是有查看回执")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("downloaded"))
                        add(JsonPrimitive("viewed"))
                    })
                })
            },
            required = listOf("image", "state"),
        )
    },
    execute = {
        val args = it.jsonObject
        val image = args["image"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val state = args["state"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
        if (image.isBlank() || (state != "downloaded" && state != "viewed")) {
            return@Tool listOf(
                UIMessagePart.Text("""{"success":false,"error":"image 要填，state 只能是 downloaded 或 viewed"}""")
            )
        }
        val receipt = ReadGateStore.recordImage(context, image, "tool", state)
            ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"记不下这张图的回执"}"""))
        val payload = buildJsonObject {
            put("success", true)
            put("image", receipt.key)
            put("downloaded", receipt.downloadedAt > 0L)
            put("viewed", receipt.viewed)
            put("note", if (receipt.viewed) "已记录查看回执" else "只记录了下载，不算看见")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private val imageRefRegex = Regex("""!\[([^\]]*)\]\(([^)\s]+)[^)]*\)""")

/** 从已翻到的文字里挑 Markdown 图片引用，给它们挂查看回执状态。 */
private fun imageRefs(text: String): List<Pair<String, String>> =
    imageRefRegex.findAll(text)
        .map { it.groupValues[2] to it.groupValues[1] }
        .distinctBy { it.first }
        .toList()

/** 给别处用的占位，避免未使用告警 */
internal val bookToolKinds = listOf(
    JsonPrimitive("book_list"),
    JsonPrimitive("book_read"),
    JsonPrimitive("book_annotations"),
    JsonPrimitive("book_reply"),
    JsonPrimitive("book_annotate"),
    JsonPrimitive("image_receipt"),
)
