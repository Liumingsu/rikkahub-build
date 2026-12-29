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

/** 云端记忆工具：聊天记忆只通过小手机记忆库读写。 */
fun buildCloudMemoryTools(character: String = ""): List<Tool> = listOf(
    contextTool(character),
    searchTool(character),
    writeTool(character),
    recentTool(character),
    updateTool(character),
    deleteTool(character),
)

private const val DEFAULT_CONTEXT_K = 6
private const val DEFAULT_SEARCH_K = 8
private const val DEFAULT_RECENT_LIMIT = 5
private const val EMPTY_RESULT = "没有相关记忆。"
private val CLOUD_WHITESPACE = Regex("\\s+")

private fun contextTool(character: String) = Tool(
    name = "memory_context",
    description = "从云端记忆库按话题取相关记忆，返回带 #编号、日期、层、标题的条目；不传 query 时取最近的几条。想回忆过去的事、确认某个细节时先用它。",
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
            MemoryCloudClient.context(q = query, k = k, character = character).ifBlank { EMPTY_RESULT }
        }
    },
)

private fun searchTool(character: String) = Tool(
    name = "memory_search",
    description = "在云端记忆库里按意思搜记忆，每条带 #编号、日期、层、标题和正文。想回忆过去的事、确认某个细节时先搜它再回答；没搜到就如实说没找到，别编。",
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
                val items = MemoryCloudClient.search(q = query, k = k, character = character)
                if (items.isEmpty()) {
                    EMPTY_RESULT
                } else {
                    items.joinToString("\n") { item ->
                        val date = formatCloudDate(item.at)
                        val content = item.content.replace(CLOUD_WHITESPACE, " ").trim()
                        "- #${item.id} · $date · ${item.layer} · ${item.title}：$content"
                    }
                }
            }
        }
    },
)

private fun writeTool(character: String) = Tool(
    name = "memory_write",
    description = "把想留下的事写成你自己的记忆（想写就写，不用问值不值得）。content 写一段完整的叙事（150-600 字，分段，别写成一句话便签），title 不超过 18 字；happened_at 填事情发生的时间（YYYY-MM-DD HH:MM），拿不准就不填，别编日期。若系统提示里有「刚捞到的几件事」素材编号，想采用那条时把编号放进 candidate_ids。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("content", cloudStringSchema("记忆正文（必填），150-600 字的一段叙事"))
                put("title", cloudStringSchema("简短标题，不超过 18 字"))
                put("layer", cloudStringSchema("记忆层：experience / deep / dream / intimate / note / letter，默认 experience"))
                put("happened_at", cloudStringSchema("事情发生的时间 YYYY-MM-DD HH:MM；拿不准就不填"))
                put("mood", cloudStringSchema("一个词的心情，可省略"))
                put("tags", cloudStringSchema("标签，逗号分隔；也可传 JSON 数组字符串，如 [\"猫\",\"喜好\"]"))
                put("importance", cloudIntegerSchema("重要程度 1-5，默认 3"))
                put("candidate_ids", cloudStringSchema("用到的素材编号，逗号分隔或数组，如 \"3,7\""))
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
                        happenedAt = argString(args, "happened_at").orEmpty().trim(),
                        mood = argString(args, "mood").orEmpty().trim(),
                        candidateIds = argTags(args, "candidate_ids"),
                        source = if (character == "liuxingzhou") "jiaren" else "shen",
                        character = character,
                    )
                    "已记住，id=$id"
                }
            }
        }
    },
)

private fun recentTool(character: String) = Tool(
    name = "memory_recent",
    description = "查看云端记忆库里最近发生的几条记忆（按发生时间倒序，带 #编号、日期、层、标题和正文）。",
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
            val items = MemoryCloudClient.recent(limit = limit, character = character)
            if (items.isEmpty()) {
                EMPTY_RESULT
            } else {
                items.joinToString("\n") { item ->
                    val date = formatCloudDate(item.at)
                    val content = item.content.replace(CLOUD_WHITESPACE, " ").trim()
                    "- #${item.id} · $date · ${item.layer} · ${item.title}：$content"
                }
            }
        }
    },
)

private fun updateTool(character: String = "") = Tool(
    name = "memory_update",
    description = "改一条已经写下的云端记忆，只传要改的字段；至少传一个要改的字段，只传 id 和 reason 不会改动任何内容。记错了、过时了、后来变了——改原来那条（#编号），别另写一条新的；旧版本会自动留在修改留痕里，可以回看和恢复。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", cloudIntegerSchema("记忆编号（#后面的数字），必填"))
                put("content", cloudStringSchema("新的完整正文；不改就不传"))
                put("title", cloudStringSchema("新标题；不改就不传"))
                put("layer", cloudStringSchema("新层级 experience / deep / dream / intimate / note / letter"))
                put("happened_at", cloudStringSchema("修正后的发生时间 YYYY-MM-DD HH:MM"))
                put("mood", cloudStringSchema("一个词的心情"))
                put("tags", cloudStringSchema("新标签，逗号分隔或 JSON 数组"))
                put("importance", cloudIntegerSchema("重要程度 1-5"))
                put("reason", cloudStringSchema("为什么改（一句话，会留在记录里）"))
            },
            required = listOf("id")
        )
    },
    execute = { args ->
        runCloudTool {
            val id = argLong(args, "id")
            if (id == null || id <= 0L) {
                "修改失败：没给要改的记忆 id。"
            } else {
                val content = argString(args, "content")?.trim()?.takeIf { it.isNotEmpty() }
                val title = argString(args, "title")?.trim()?.takeIf { it.isNotEmpty() }
                val layer = argString(args, "layer")?.trim()?.takeIf { it.isNotEmpty() }
                val happenedAt = argString(args, "happened_at")?.trim()?.takeIf { it.isNotEmpty() }
                val mood = argString(args, "mood")?.trim()?.takeIf { it.isNotEmpty() }
                val tags = if (args.jsonObject["tags"] != null) argTags(args, "tags") else null
                val importance = argInt(args, "importance")?.coerceIn(1, 5)
                // 至少要有一样真要改的内容；只传 id / reason（或空值）时不发请求，直接说明原因
                if (content == null && title == null && layer == null && happenedAt == null &&
                    mood == null && tags == null && importance == null
                ) {
                    return@runCloudTool "修改失败：没有要改的内容（只传 id 和 reason 不会改动记忆）"
                }
                if (content != null) {
                    val forbidden = findForbiddenMemoryContent(content)
                    if (forbidden != null) {
                        return@runCloudTool "修改失败：内容看起来包含敏感信息（$forbidden），不能保存为记忆。"
                    }
                }
                val ok = MemoryCloudClient.update(
                    id = id,
                    content = content,
                    layer = layer,
                    title = title,
                    tags = tags,
                    importance = importance,
                    happenedAt = happenedAt,
                    mood = mood,
                    reason = argString(args, "reason").orEmpty().trim(),
                    character = character,
                )
                if (ok) "改好了（#$id），旧版本留在修改留痕里。" else "修改失败：没找到这条记忆（#$id）或没有可改的内容。"
            }
        }
    },
)

private fun deleteTool(character: String = "") = Tool(
    name = "memory_delete",
    description = "把一条云端记忆移出记忆库（#编号）。只是移出去，正文和修改留痕都还在，管理页能看见也能恢复——真不想留了就移出，不用勉强留着。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", cloudIntegerSchema("记忆编号（#后面的数字），必填"))
                put("reason", cloudStringSchema("为什么移出（一句话）"))
            },
            required = listOf("id")
        )
    },
    execute = { args ->
        runCloudTool {
            val id = argLong(args, "id")
            if (id == null || id <= 0L) {
                "移出失败：没给要移出的记忆 id。"
            } else {
                val ok = MemoryCloudClient.delete(
                    id = id,
                    reason = argString(args, "reason").orEmpty().trim(),
                    character = character,
                )
                if (ok) "已移出记忆库（#$id），还能在管理页恢复。" else "移出失败：没找到这条记忆（#$id）或已经移出过了。"
            }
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

private fun argLong(args: JsonElement, key: String): Long? =
    (args.jsonObject[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toLongOrNull()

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
