package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.reunion.ReunionStore

/**
 * 重逢档案的只读检索：优先全文，语义向量就绪时补充余弦相似片段。
 * 只查当前重逢对话绑定的那一份档案，返回带《标题》和 #轮次 的原文引用，便于在聊天里回查。
 */
fun buildReunionTools(context: Context, assistantId: String, conversationId: String): List<Tool> = listOf(
    Tool(
        name = "reunion_search",
        description = "在重逢档案的旧对话原文、章节记忆里查找往事。每轮聊天已经带有「重逢总记忆」，只有当你要核对细节、想起具体的一句旧话、旧日期或某个约定时才调用；只读，不会改档案或写新记忆。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("query", buildJsonObject {
                        put("type", "string")
                        put("description", "要查找的人、事、约定、地点或原话关键词。")
                    })
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put("description", "返回条数，默认 8，最多 12。")
                    })
                },
                required = listOf("query"),
            )
        },
        execute = { args: JsonElement ->
            val query = (args.jsonObject["query"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val limit = (args.jsonObject["limit"] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()?.coerceIn(1, 12) ?: 8
            val text = try {
                ReunionStore.search(context.applicationContext, assistantId, conversationId, query, limit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "查找重逢档案失败：${e.message ?: "未知错误"}"
            }
            listOf(UIMessagePart.Text(text))
        },
    )
)
