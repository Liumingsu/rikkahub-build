package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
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
import me.rerere.rikkahub.data.library.BookStore
import me.rerere.rikkahub.data.library.ReadGateStore
import me.rerere.rikkahub.data.library.ReadingAnnotation
import me.rerere.rikkahub.data.library.anchorLabel

/**
 * 藏书阁：它能看书目、能读某一章，还能看/回批注、记图片回执。
 *
 * 只在它真的要共读时才读，不会自动把整本书塞进上下文。
 *
 * 防剧透门控：book_read 只返回她翻到的位置（章 + 章内偏移），
 * 没翻到的章标「未翻页」、正文和章名都不给；已翻到的章标「已翻页」。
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

private fun bookListTool(context: Context): Tool = Tool(
    name = "book_list",
    description = """
        List the books she keeps in the local library (藏书阁), with reading progress.
        Call it when she mentions a book, asks to read together, or wants to know what she is reading.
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
            put("title", book.title)
            put("total_chapters", chapters.size)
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
                                // 单章截断，别一次塞太多
                                put("text", read.chapter.text.take(6000))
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
        List her reading annotations (批注) with page/chapter anchors, who wrote each bubble, and all replies.
        Annotations with pending=true are the ones she wrote and you have not answered yet (待回复批注).
        Call this when she asks you to look at her notes, or when a reading notice asks you to reply.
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
        val collected = books.flatMap { book ->
            ReadGateStore.annotations(context, book.id).map { book.id to it }
        }.filter { (_, annotation) -> !pendingOnly || annotation.pending }
            .sortedByDescending { (_, annotation) -> annotation.createdAt }
            .take(50)

        val payload = buildJsonObject {
            put("success", true)
            put("count", collected.size)
            put("pending_count", collected.count { it.second.pending })
            put("annotations", buildJsonArray {
                collected.forEach { (bookId, annotation) ->
                    add(
                        buildJsonObject {
                            put("id", annotation.id)
                            put("book_id", bookId)
                            put("book_title", titles[bookId].orEmpty())
                            put("chapter", annotation.chapter)
                            put("offset", annotation.offset)
                            put("anchor", anchorLabel(annotation.chapter, annotation.offset))
                            put("who", annotation.who)
                            put("kind", annotation.kind)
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

private fun bookReplyTool(context: Context): Tool = Tool(
    name = "book_reply",
    description = """
        Reply to one of her reading annotations (批注). This appends your bubble to that thread
        and clears the pending flag. First call book_read for the part she has flipped to,
        then reply from that part only; do not spoil pages she has not reached.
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

private fun bookAnnotateTool(context: Context): Tool = Tool(
    name = "book_annotate",
    description = """
        Write your own reading annotation (批注) on a book she keeps in her library.
        Use it when you want to leave a short note beside a sentence you both can see —
        for example after reading a chapter together or replying to her annotation.
        Spoiler gate applies: only a chapter she has already flipped to, and only an offset
        inside the part she has read. Call book_list / book_read first.
        quote is optional: the original excerpt the note points at (max 240 chars).
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("book_id", buildJsonObject {
                    put("type", "string")
                    put("description", "The book id (or exact title) from book_list")
                })
                put("chapter", buildJsonObject {
                    put("type", "integer")
                    put("description", "Chapter index, starting at 0")
                })
                put("offset", buildJsonObject {
                    put("type", "integer")
                    put("description", "Character offset inside the chapter; must be within the part she has read")
                })
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "Your annotation, short and gentle")
                })
                put("quote", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional original excerpt the note refers to (max 240 chars)")
                })
            },
            required = listOf("book_id", "chapter", "offset", "text"),
        )
    },
    execute = {
        val args = it.jsonObject
        val id = args["book_id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (id.isEmpty()) {
            return@Tool toolError("book_id 不能为空，先用 book_list 查书目")
        }
        val chapter = args["chapter"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: return@Tool toolError("chapter 必须是整数（章号从 0 起）")
        val offset = args["offset"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: return@Tool toolError("offset 必须是整数（章内字符偏移）")
        if (offset < 0) {
            return@Tool toolError("offset 不能小于 0")
        }
        val text = args["text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (text.isEmpty()) {
            return@Tool toolError("text 不能为空，批注要写一句")
        }
        val quote = args["quote"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()

        val book = BookStore.all(context).firstOrNull { it.id == id || it.title == id }
            ?: return@Tool toolError("没有这本书")
        val chapters = BookStore.chapters(context, book.id)
        if (chapters.isEmpty()) {
            return@Tool toolError("这本书读不出来")
        }
        if (chapter !in chapters.indices) {
            return@Tool toolError("章号超出范围，这本书共 ${chapters.size} 章")
        }
        val gated = ReadGateStore.gatedChapters(context, book, chapters).getOrNull(chapter)
        if (gated == null || !gated.flipped) {
            return@Tool toolError("她还没翻到第${chapter + 1}章，不能先写批注（会剧透）")
        }
        if (offset > gated.visibleChars) {
            return@Tool toolError("offset 超出她已读到的位置（第${gated.visibleChars}字），先别剧透后面")
        }
        val annotation = ReadingAnnotation(
            bookId = book.id,
            chapter = chapter,
            offset = offset,
            quote = quote.take(240),
            text = text,
            who = "assistant",
            kind = "note",
            page = anchorLabel(chapter, offset),
        )
        ReadGateStore.addAnnotation(context, annotation)
        val payload = buildJsonObject {
            put("success", true)
            put("id", annotation.id)
            put("book_id", book.id)
            put("book_title", book.title)
            put("chapter", chapter)
            put("offset", offset)
            put("anchor", annotation.page)
            put("who", annotation.who)
            put("kind", annotation.kind)
            put("text", annotation.text)
            put("quote", annotation.quote)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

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
