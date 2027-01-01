package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.dream.DreamStore
import me.rerere.rikkahub.data.dream.DreamRunner
import kotlin.uuid.Uuid

/**
 * 念头池和梦：他替她记下念头、写下梦，也能翻看她最近记的。
 *
 * 三个工具都只读写本地 state.json，没有网络、没有模型调用。
 */
internal fun buildDreamTools(context: Context, assistantId: Uuid): List<Tool> = listOf(
    dreamNoteTool(context),
    dreamWriteTool(context),
    dreamReadTool(context),
    dreamNowTool(context),
)

private fun dreamNowTool(context: Context): Tool = Tool(
    name = "dream_now",
    description = """
        现在做一场梦：把最近没整理过的一段对话回味一遍，把值得留下的写成记忆。
        平时不用调用，定时做梦会自己发生；只有她明确说「现在做一场梦」「整理一下最近的记忆」时调用。
        如果今天已经梦过了或者没有新的话，会告诉你结果。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject { },
            required = listOf<String>(),
        )
    },
    execute = {
        val result = DreamRunner.runIfDue(context, assistantId, force = true)
        val run = result.getOrNull()
        val payload = buildJsonObject {
            put("success", result.isSuccess)
            when {
                result.isFailure -> {
                    put("status", "error")
                    put("note", result.exceptionOrNull()?.message.orEmpty())
                }
                run == null -> {
                    put("status", "nothing")
                    put("note", "最近没有新的话可整理。")
                }
                else -> {
                    put("status", run.status)
                    put("note", run.note)
                    put("count", run.entries.size)
                    put("entries", buildJsonArray {
                        run.entries.forEach { item ->
                            add(buildJsonObject {
                                put("text", item.text)
                                put("accepted", item.accepted)
                                put("skipped", item.skipped)
                                item.memoryId?.let { put("memory_id", it) }
                            })
                        }
                    })
                }
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun dreamNoteTool(context: Context): Tool = Tool(
    name = "dream_note",
    description = """
        在「念头池」里记下一条念头，作者标成你。
        当她随口说出一句话、一个念头，或你听到一句想替她留下的句子时调用。
        可以把她的话稍作整理，但不要编造；每次只记一条，正文就是那一句念头。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "要记下的念头，一句或一小段")
                })
            },
            required = listOf("text"),
        )
    },
    execute = {
        val args = it.jsonObject
        val text = args["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val thought = DreamStore.addThought(context, assistantId, text, author = "ai")
            ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"内容是空的，没记下来"}"""))
        val payload = buildJsonObject {
            put("success", true)
            put("id", thought.id)
            put("total", DreamStore.load(context, assistantId).thoughts.size)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun dreamWriteTool(context: Context): Tool = Tool(
    name = "dream_write",
    description = """
        在「梦境」里写下一个梦，作者标成你。
        只有当她明确让你写梦或记住一个梦，或你想为她写一个短梦时调用。
        写得短、具体、像梦里会看到的画面，不要写成分析或道理。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "这个梦的内容，一小段")
                })
            },
            required = listOf("text"),
        )
    },
    execute = {
        val args = it.jsonObject
        val text = args["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val dream = DreamStore.addDream(context, assistantId, text, from = "ai")
            ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"内容是空的，没写下来"}"""))
        val payload = buildJsonObject {
            put("success", true)
            put("id", dream.id)
            put("total", DreamStore.load(context, assistantId).dreams.size)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun dreamReadTool(context: Context): Tool = Tool(
    name = "dream_read",
    description = """
        查看念头池和梦境：返回最近的念头（thoughts）和梦（dreams），新的在前。
        当她问「你记得我之前说过什么吗」「你给我写过什么梦」时调用。
        limit 控制每类最多返回几条，默认 10。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "每类最多返回几条，1-50，默认 10")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val args = it.jsonObject
        val limit = (args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 10)
            .coerceIn(1, 50)
        val state = DreamStore.load(context, assistantId)

        val payload = buildJsonObject {
            put("success", true)
            put("thought_total", state.thoughts.size)
            put("dream_total", state.dreams.size)
            put("thoughts", buildJsonArray {
                state.thoughts.takeLast(limit).reversed().forEach { thought ->
                    add(buildJsonObject {
                        put("at", thought.at)
                        put("text", thought.text)
                        put("author", thought.author)
                    })
                }
            })
            put("dreams", buildJsonArray {
                state.dreams.takeLast(limit).reversed().forEach { dream ->
                    add(buildJsonObject {
                        put("at", dream.at)
                        put("text", dream.text)
                        put("from", dream.from)
                    })
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
