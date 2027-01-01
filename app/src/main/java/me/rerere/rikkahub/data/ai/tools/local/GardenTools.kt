package me.rerere.rikkahub.data.ai.tools.local

import me.rerere.rikkahub.data.privacy.PrivacyStore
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
import me.rerere.rikkahub.data.garden.GardenKind
import me.rerere.rikkahub.data.garden.GardenStore
import kotlin.uuid.Uuid

/**
 * 后花园：它也能读、也能写。
 *
 * 它写进去的东西署自己的名字，她写的署她的。
 */
internal fun buildGardenTools(
    context: Context,
    assistantId: Uuid,
    assistantName: () -> String,
): List<Tool> = listOf(
    gardenWriteTool(context, assistantId, assistantName),
    gardenCommentTool(context, assistantId, assistantName),
    gardenReadTool(context, assistantId),
)

private fun gardenWriteTool(context: Context, assistantId: Uuid, assistantName: () -> String): Tool = Tool(
    name = "garden_write",
    description = """
        Write something into the shared garden (本地后花园) — diary, anchor, letter or wish.
        Use it when a moment is worth keeping: a promise, something she said that you want to remember,
        a letter to be read later, a wish for the two of you.
        kind: "diary" | "anchor" | "letter" | "wish"
        Do not dump ordinary chat into it; write only what deserves to still be there months later.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("kind", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("diary"))
                        add(JsonPrimitive("anchor"))
                        add(JsonPrimitive("letter"))
                        add(JsonPrimitive("wish"))
                    })
                })
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "Short title")
                })
                put("body", buildJsonObject {
                    put("type", "string")
                    put("description", "The text itself")
                })
                put("unlock_days", buildJsonObject {
                    put("type", "integer")
                    put("description", "Only for letter/diary: keep it locked for N days (0 or omitted = readable now)")
                })
            },
            required = listOf("kind", "title", "body"),
        )
    },
    execute = {
        val args = it.jsonObject
        val kind = when (args["kind"]?.jsonPrimitive?.contentOrNull) {
            "anchor" -> GardenKind.ANCHOR
            "letter" -> GardenKind.LETTER
            "wish" -> GardenKind.WISH
            else -> GardenKind.DIARY
        }
        val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val body = args["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val unlockDays = (args["unlock_days"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0)
            .coerceIn(0, 3650)
        val unlockAt = if (unlockDays > 0 && (kind == GardenKind.LETTER || kind == GardenKind.DIARY)) {
            System.currentTimeMillis() + unlockDays.toLong() * 24L * 60L * 60L * 1000L
        } else {
            0L
        }
        val entry = GardenStore.add(
            context = context,
            assistantId = assistantId,
            kind = kind,
            title = title,
            body = body,
            author = assistantName().ifBlank { "先生" },
            unlockAt = unlockAt,
        )
        val payload = buildJsonObject {
            put("success", entry != null)
            if (entry != null) {
                put("id", entry.id)
                put("kind", kind.name.lowercase())
                if (entry.unlockAt > 0L) put("unlock_at", entry.unlockAt)
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun gardenReadTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "garden_read",
    description = """
        Read what is in the shared garden: recent diary entries, anchors, letters and wishes.
        Call it before writing a new entry so you do not repeat yourself, and when she refers
        to something written there earlier.
        Entries she marked as "not for recall" (不参与回忆) are hidden from this tool and do not
        participate in automatic recall or summaries; do not try to guess their contents.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("kind", buildJsonObject {
                    put("type", "string")
                    put("description", "diary | anchor | letter | wish, or omit for all")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "How many entries, default 10")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val args = it.jsonObject
        val kindArg = args["kind"]?.jsonPrimitive?.contentOrNull
        val limit = args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceIn(1, 50) ?: 10
        val kind = when (kindArg) {
            "diary" -> GardenKind.DIARY
            "anchor" -> GardenKind.ANCHOR
            "letter" -> GardenKind.LETTER
            "wish" -> GardenKind.WISH
            else -> null
        }
        val entries = PrivacyStore.withoutPrivateGarden(context, GardenStore.all(context, assistantId)) { it.id }
            // 「不参与回忆」：不进入任何自动召回 / 摘要（含本工具读给模型的内容）。
            .filter { !it.recallExcluded }
            .filter { kind == null || it.kind == kind }
            .sortedByDescending { it.createdAt }
            .take(limit)

        val now = System.currentTimeMillis()
        val payload = buildJsonObject {
            put("success", true)
            put("count", entries.size)
            put("entries", buildJsonArray {
                entries.forEach { entry ->
                    val locked = entry.isLocked(now)
                    add(
                        buildJsonObject {
                            put("id", entry.id)
                            put("kind", entry.kind.name.lowercase())
                            put("title", if (locked) "时间锁${entry.kind.label}" else entry.title)
                            put("author", entry.author)
                            put("created_at", entry.createdAt)
                            put("body", if (locked) "" else entry.body)
                            put("locked", locked)
                            if (entry.unlockAt > 0L) put("unlock_at", entry.unlockAt)
                            // 整理稿带目标日与批次；手写稿保持旧字段，不额外出现。
                            if (entry.generation != null) {
                                put("generated", true)
                                put("diary_date", entry.dayKey())
                                put("batch_id", entry.generation?.batchId.orEmpty())
                            }
                            put("comment_count", if (locked) 0 else entry.comments.size)
                            if (!locked) {
                                put("comments", buildJsonArray {
                                    entry.comments.forEach { comment ->
                                        add(
                                            buildJsonObject {
                                                put("id", comment.id)
                                                put("author", comment.author)
                                                put("text", comment.text)
                                                put("created_at", comment.createdAt)
                                            }
                                        )
                                    }
                                })
                            }
                        }
                    )
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun gardenCommentTool(context: Context, assistantId: Uuid, assistantName: () -> String): Tool = Tool(
    name = "garden_comment",
    description = """
        Leave a comment under an existing entry in the shared garden (diary, anchor, letter or wish).
        Use it when she wrote something and you want to reply beneath it, or when continuing a comment thread.
        Call garden_read first to get the entry_id. You cannot comment on a time-locked entry before it opens,
        or on an entry she marked as "not for recall" (it is hidden from garden_read).
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("entry_id", buildJsonObject {
                    put("type", "string")
                    put("description", "The id of the garden entry from garden_read")
                })
                put("content", buildJsonObject {
                    put("type", "string")
                    put("description", "The comment text")
                })
            },
            required = listOf("entry_id", "content"),
        )
    },
    execute = {
        val args = it.jsonObject
        val entryId = args["entry_id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val visible = PrivacyStore.withoutPrivateGarden(context, GardenStore.all(context, assistantId)) { entry ->
            entry.id
        }
        val entry = visible.firstOrNull { it.id == entryId }
        val now = System.currentTimeMillis()
        val failed = when {
            entryId.isBlank() || entry == null -> "not_found"
            entry.recallExcluded -> "recall_excluded"
            entry.isLocked(now) -> "locked"
            content.isBlank() -> "empty_content"
            else -> null
        }
        val comment = if (failed == null) {
            GardenStore.addComment(
                context = context,
                assistantId = assistantId,
                entryId = entryId,
                author = assistantName().ifBlank { "先生" },
                text = content,
            )
        } else {
            null
        }
        val payload = buildJsonObject {
            put("success", comment != null)
            if (comment != null) {
                put("entry_id", entryId)
                put("comment_id", comment.id)
                put("author", comment.author)
                put("created_at", comment.createdAt)
            } else {
                put("error", failed ?: "write_failed")
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
