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
import me.rerere.rikkahub.data.homestead.Angler
import me.rerere.rikkahub.data.homestead.FishCatalog
import me.rerere.rikkahub.data.homestead.FishingStore
import me.rerere.rikkahub.data.homestead.bookOf
import kotlin.uuid.Uuid

/**
 * 家园钓鱼给先生的工具：自己下竿、查双方图鉴、放/捞/回漂流瓶。
 *
 * 先生的渔获写入 FishingState.assistant，她的是 FishingState.user，互不混。
 * 这些工具和 GardenTools 一样始终可用，不需要在助手设置里单独勾选。
 */
internal fun buildFishingTools(context: Context, assistantId: Uuid, assistantName: () -> String): List<Tool> = listOf(
    fishCastTool(context, assistantId),
    fishCodexTool(context, assistantId),
    driftBottleTool(context, assistantId, assistantName),
)

private fun fishCastTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "fish_cast",
    description = """
        Go fishing at the homestead pond as yourself (the assistant). You catch one random fish
        and it is added to your own fish basket, separate from hers. Returns the species, length,
        value, and whether it is a new entry in your codex. Use when she asks you to fish with
        her or when you want to try your luck; do not call it many times in one turn.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject { },
            required = listOf<String>(),
        )
    },
    execute = {
        val result = FishingStore.cast(context, assistantId, Angler.ASSISTANT)
        val payload = buildJsonObject {
            put("success", true)
            put("species", result.species.name)
            put("species_id", result.species.id)
            put("rarity", result.species.rarity.label)
            put("length_cm", result.catch.lengthCm)
            put("value", result.catch.value)
            put("new_species", result.isNewSpecies)
            put("your_total_catches", result.book.totalCatches)
            put("your_species_count", result.book.records.size)
            put("species_total", FishCatalog.ALL.size)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun fishCodexTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "fish_codex",
    description = """
        Read the fish codex. who="assistant" (default) reads your own records;
        who="user" reads hers. Returns total catches, unlocked species count and each
        discovered species with count, max length, best value and first-caught time.
        Call when she asks what you caught or what is in the fish codex.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("who", buildJsonObject {
                    put("type", "string")
                    put("description", "assistant (default) or user")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("assistant"))
                        add(JsonPrimitive("user"))
                    })
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val args = it.jsonObject
        val angler = if (args["who"]?.jsonPrimitive?.contentOrNull == "user") Angler.USER else Angler.ASSISTANT
        val book = FishingStore.load(context, assistantId).bookOf(angler)
        val entries = FishCatalog.ALL.mapNotNull { species ->
            val record = book.records[species.id] ?: return@mapNotNull null
            buildJsonObject {
                put("species", species.name)
                put("species_id", species.id)
                put("rarity", species.rarity.label)
                put("count", record.count)
                put("max_length_cm", record.maxCm)
                put("best_value", record.bestValue)
                put("first_caught_at", record.firstCaughtAt)
            }
        }
        val payload = buildJsonObject {
            put("success", true)
            put("who", if (angler == Angler.USER) "user" else "assistant")
            put("total_catches", book.totalCatches)
            put("unlocked", book.records.size)
            put("species_total", FishCatalog.ALL.size)
            put("entries", buildJsonArray { entries.forEach { add(it) } })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun driftBottleTool(context: Context, assistantId: Uuid, assistantName: () -> String): Tool = Tool(
    name = "drift_bottle",
    description = """
        Drift bottles in the homestead pond. action:
        - "release": put a sentence in a bottle (requires text, max 200 chars), signed with your name.
        - "fish": fish up a floating bottle. Prefers a bottle she released. Optional "reply"
          puts your own reply in it; without reply a quiet local echo is used.
        - "read": list recent bottles with id, text, author, whether caught, and replies.
        - "reply": add/replace a reply on a bottle by id (requires id and reply), which also
          marks it as caught by you if it was still floating.
        Use it naturally when she talks about the pond or drift bottles.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("release"))
                        add(JsonPrimitive("fish"))
                        add(JsonPrimitive("read"))
                        add(JsonPrimitive("reply"))
                    })
                })
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "For release: the sentence to put in the bottle (max 200 chars)")
                })
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "For reply: bottle id from drift_bottle read/fish")
                })
                put("reply", buildJsonObject {
                    put("type", "string")
                    put("description", "For fish/reply: your reply text")
                })
            },
            required = listOf("action"),
        )
    },
    execute = {
        val args = it.jsonObject
        val action = args["action"]?.jsonPrimitive?.contentOrNull ?: "read"
        val name = assistantName().ifBlank { "先生" }
        val payload = when (action) {
            "release" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val bottle = FishingStore.releaseBottle(
                    context = context,
                    assistantId = assistantId,
                    text = text,
                    author = name,
                    fromAssistant = true,
                )
                val floating = FishingStore.load(context, assistantId).bottles.count { it.caughtAt <= 0L }
                buildJsonObject {
                    put("success", bottle != null)
                    put("floating", floating)
                    if (bottle != null) {
                        put("id", bottle.id)
                        put("text", bottle.text)
                        put("author", bottle.author)
                    } else {
                        put("message", "The bottle is empty; write a sentence first.")
                    }
                }
            }

            "fish" -> {
                val reply = args["reply"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val bottle = FishingStore.catchBottle(
                    context = context,
                    assistantId = assistantId,
                    byAssistant = true,
                    reply = reply.takeIf { it.isNotBlank() },
                    replyAuthor = name,
                )
                buildJsonObject {
                    put("success", bottle != null)
                    if (bottle != null) {
                        put("id", bottle.id)
                        put("text", bottle.text)
                        put("author", bottle.author)
                        put("from_you", bottle.fromAssistant)
                        put("reply", bottle.reply)
                        put("reply_author", bottle.replyAuthor)
                        put("caught_at", bottle.caughtAt)
                    } else {
                        put("message", "No bottle is floating right now.")
                    }
                }
            }

            "reply" -> {
                val id = args["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val reply = args["reply"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val bottle = FishingStore.replyBottle(
                    context = context,
                    assistantId = assistantId,
                    id = id,
                    reply = reply,
                    author = name,
                )
                buildJsonObject {
                    put("success", bottle != null)
                    if (bottle != null) {
                        put("id", bottle.id)
                        put("text", bottle.text)
                        put("reply", bottle.reply)
                        put("reply_author", bottle.replyAuthor)
                    } else {
                        put("message", "Bottle not found or reply is empty.")
                    }
                }
            }

            else -> {
                val bottles = FishingStore.load(context, assistantId)
                    .bottles
                    .sortedByDescending { it.createdAt }
                    .take(20)
                buildJsonObject {
                    put("success", true)
                    put("count", bottles.size)
                    put("bottles", buildJsonArray {
                        bottles.forEach { bottle ->
                            add(
                                buildJsonObject {
                                    put("id", bottle.id)
                                    put("text", bottle.text)
                                    put("author", bottle.author)
                                    put("from_you", bottle.fromAssistant)
                                    put("floating", bottle.caughtAt <= 0L)
                                    put(
                                        "caught_by",
                                        when {
                                            bottle.caughtAt <= 0L -> ""
                                            bottle.caughtByAssistant -> "assistant"
                                            else -> "user"
                                        },
                                    )
                                    put("reply", bottle.reply)
                                    put("reply_author", bottle.replyAuthor)
                                    put("created_at", bottle.createdAt)
                                }
                            )
                        }
                    })
                }
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
