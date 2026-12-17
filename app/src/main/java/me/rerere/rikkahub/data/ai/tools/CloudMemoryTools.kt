package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import java.time.Instant
import java.time.ZoneId

/** 云端记忆工具：聊天记忆改走小手机记忆库时，替代本地记忆文件工具的读写入口。 */
fun buildCloudMemoryTools(): List<Tool> = listOf(
    contextTool(),
    searchTool(),
    writeTool(),
    recentTool(),
)

private const val DEFAULT_CONTEXT_K = 6
private const val DEFAULT_SEARCH_K = 8
private const val DEFAULT_RECENT_LIMIT = 5
private const val EMPTY_RESULT = "没有相关记忆。"
private val CLOUD_WHITESPACE = Regex("\\s+")

private fun contextTool() = Tool(
    name = "memory_context",
    description = "读取与当前话题相关的云端长期记忆（小手机记忆库）。不传 query 时返回最近的几条记忆。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", cloudStringSchema("要查询的话题或关键词；可省略"))
                put("k", cloudIntegerSchema("最多返回几条相关记忆（默认 6）"))
            }
        )
    },
    execute = { args ->
        runCloudTool {
            val query = argString(args, "query").orEmpty()
            val k = (argInt(args, "k") ?: DEFAULT_CONTEXT_K).coerceAtLeast(1)
            MemoryCloudClient.context(q = query, k = k).ifBlank { EMPTY_RESULT }
        }
    },
)

private fun searchTool() = Tool(
    name = "memory_search",
    description = "搜索云端长期记忆（小手机记忆库），返回每条记忆的日期、层级、标题和内容。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", cloudStringSchema("要搜索的内容或关键词"))
                put("k", cloudIntegerSchema("最多返回几条（默认 8）"))
            },
            required = listOf("query")
        )
    },
    execute = { args ->
        runCloudTool {
            val query = argString(args, "query").orEmpty().trim()
            if (query.isEmpty()) {
                "搜索失败：query 不能为空。"
            } else {
                val k = (argInt(args, "k") ?: DEFAULT_SEARCH_K).coerceAtLeast(1)
                val items = MemoryCloudClient.search(q = query, k = k)
                if (items.isEmpty()) {
                    EMPTY_RESULT
                } else {
                    items.joinToString("\n") { item ->
                        val date = formatCloudDate(item.at)
                        val content = item.content.replace(CLOUD_WHITESPACE, " ").trim()
                        "- $date · ${item.layer} · ${item.title}：$content"
                    }
                }
            }
        }
    },
)

private fun writeTool() = Tool(
    name = "memory_write",
    description = "把值得长期记住的信息写入云端长期记忆（小手机记忆库）。适合稳定的用户事实、偏好，以及诉诉明确要求记住、提醒或安排的事；这类事优先写一条记忆，再视需要调其它工具。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("content", cloudStringSchema("要记住的完整内容（必填）"))
                put("layer", cloudStringSchema("记忆层级，如 fact / experience / preference，默认 experience"))
                put("title", cloudStringSchema("简短标题，可省略"))
                put("tags", cloudStringSchema("标签，逗号分隔；也可传 JSON 数组字符串，如 [\"猫\",\"喜好\"]"))
                put("importance", cloudIntegerSchema("重要程度 1-5，默认 3"))
            },
            required = listOf("content")
        )
    },
    execute = { args ->
        runCloudTool {
            val content = argString(args, "content").orEmpty().trim()
            if (content.isEmpty()) {
                "写入失败：content 不能为空。"
            } else {
                val forbidden = findForbiddenMemoryContent(content)
                if (forbidden != null) {
                    "写入失败：内容看起来包含敏感信息（$forbidden），不能保存为记忆。"
                } else {
                    val id = MemoryCloudClient.write(
                        content = content,
                        layer = argString(args, "layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "experience",
                        title = argString(args, "title").orEmpty().trim(),
                        tags = argTags(args, "tags"),
                        importance = (argInt(args, "importance") ?: 3).coerceIn(1, 5),
                    )
                    "已记住，id=$id"
                }
            }
        }
    },
)

private fun recentTool() = Tool(
    name = "memory_recent",
    description = "查看云端长期记忆（小手机记忆库）里最近的几条记忆。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("limit", cloudIntegerSchema("最多返回几条（默认 5）"))
            }
        )
    },
    execute = { args ->
        runCloudTool {
            val limit = (argInt(args, "limit") ?: DEFAULT_RECENT_LIMIT).coerceAtLeast(1)
            MemoryCloudClient.context(q = "", k = limit).ifBlank { EMPTY_RESULT }
        }
    },
)

private fun cloudStringSchema(description: String) = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun cloudIntegerSchema(description: String) = buildJsonObject {
    put("type", "integer")
    put("description", description)
}

private fun argString(args: JsonElement, key: String): String? =
    (args.jsonObject[key] as? JsonPrimitive)?.contentOrNull

private fun argInt(args: JsonElement, key: String): Int? =
    (args.jsonObject[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()

private fun argTags(args: JsonElement, key: String): List<String> {
    val raw = args.jsonObject[key] ?: return emptyList()
    return when (raw) {
        is JsonArray -> raw.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            .filter { it.isNotEmpty() }
        is JsonPrimitive -> parseTags(raw.contentOrNull.orEmpty())
        else -> emptyList()
    }
}

private fun parseTags(raw: String): List<String> {
    val text = raw.trim()
    if (text.isEmpty()) return emptyList()
    if (text.startsWith("[")) {
        val parsed = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonArray
        if (parsed != null) {
            return parsed.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                .filter { it.isNotEmpty() }
        }
    }
    return text.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
}

private fun formatCloudDate(at: Long): String =
    if (at <= 0L) "未知日期"
    else Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().toString()

private suspend fun runCloudTool(block: suspend () -> String): List<UIMessagePart> =
    try {
        listOf(UIMessagePart.Text(block()))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        listOf(UIMessagePart.Text("云端记忆服务出错：${e.message ?: "未知错误"}"))
    }
