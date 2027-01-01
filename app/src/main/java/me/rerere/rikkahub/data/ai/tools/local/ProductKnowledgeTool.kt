package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.archive.ArchiveVectorIndex
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore

/**
 * 《Elowen 产品知识》：写给先生看的手册，分章按需读。
 *
 * 两个工具：product_knowledge 搜章节（关键词 + 语义），product_knowledge_read 读整章。
 * 使用说明挂在 product_knowledge 的 systemPrompt 上，随工具一起进系统提示词。
 */
internal fun buildProductKnowledgeTools(context: Context, assistantId: Uuid): List<Tool> = listOf(
    productKnowledgeSearchTool(context),
    productKnowledgeReadTool(context),
)

private data class KnowledgeHit(
    val chapter: ProductKnowledgeChapter,
    val kw: Double,
    val cos: Double,
    val total: Double,
)

private val PRODUCT_KNOWLEDGE_PROMPT = """
    【Elowen 产品知识】遇到不确定的功能、页面入口、某个工具怎么用、或者不知道该用哪个工具时，先调用 product_knowledge 搜索《Elowen 产品知识》，再用 product_knowledge_read 读命中的章节。查到就照手册做；手册里没写就如实说没写，不要编造入口或功能。只在拿不准时查，不要每次对话都查，也不要每次把整本手册读一遍。
""".trimIndent().replace("\n", " ")

private fun productKnowledgeSearchTool(context: Context): Tool = Tool(
    name = "product_knowledge",
    description = """
        搜索《Elowen 产品知识》——写给先生看的 App 使用手册。
        当你不确定某个功能怎么用、某个页面/设置入口在哪、某个工具能做什么、或者不知道该用哪个工具时，先调用它。
        它返回最相关的 2–3 章的编号、标题、摘要和命中片段；要细节时再用 product_knowledge_read 读整章。
        不要凭印象猜入口或工具名。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "想查的问题或关键词，比如「怎么定闹钟」「记忆库入口」「怎么查往昔」")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "最多返回几章，默认 3")
                })
            },
            required = listOf("query"),
        )
    },
    systemPrompt = { _, _ -> PRODUCT_KNOWLEDGE_PROMPT },
    execute = { args ->
        val obj = args.jsonObject
        val query = obj["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val limit = (obj["limit"]?.jsonPrimitive?.intOrNull ?: 3).coerceIn(1, 6)
        if (query.isEmpty()) {
            listOf(UIMessagePart.Text("要给一个查询词，比如「怎么定闹钟」「记忆库入口」。"))
        } else {
            val all = ProductKnowledgeIndex.load(context)
            val configOwner = LegacyOwnerStore.legacyOwnerId(context) ?: assistantId
            val state = ArchiveStore.load(context, configOwner)
            val queryVector = if (state.embedUrl.isNotBlank()) {
                runCatching {
                    ArchiveVectorIndex.embedQuery(state.embedUrl, state.embedToken, query)
                }.getOrNull()
            } else {
                null
            }
            val ranked = all.map { ch ->
                val kw = ProductKnowledgeIndex.keywordScore(ch, query)
                val cos = ProductKnowledgeIndex.vectorScore(queryVector, ch)
                KnowledgeHit(
                    chapter = ch,
                    kw = kw,
                    cos = cos,
                    total = kw + if (cos >= 0.55) cos * 4.0 else 0.0,
                )
            }.filter { it.kw >= 0.5 || it.cos >= 0.55 }
                .sortedByDescending { it.total }
            // 已有明确的关键词命中时，弱语义章节不再凑数
            val strongKeyword = (ranked.firstOrNull()?.kw ?: 0.0) >= 3.0
            val hits = ranked.filter {
                it.kw >= 0.5 || it.cos >= (if (strongKeyword) 0.58 else 0.55)
            }.take(limit)

            if (hits.isEmpty()) {
                val directory = all.joinToString("\n") { ch ->
                    "- ${ch.id} ${ch.label}：${ch.intro.take(60)}"
                }
                listOf(
                    UIMessagePart.Text(
                        "《Elowen 产品知识》里没找到和「$query」直接相关的章节。可以换个说法再查，或者从目录里选一章读：\n$directory"
                    )
                )
            } else {
                val body = hits.joinToString("\n\n") { hit ->
                    val ch = hit.chapter
                    val snippet = ProductKnowledgeIndex.snippet(ch, query)
                    val mode = when {
                        hit.kw > 0.0 && hit.cos >= 0.55 -> "关键词+语义"
                        hit.kw > 0.0 -> "关键词"
                        else -> "语义"
                    }
                    buildString {
                        append("【${ch.id}】${ch.label}\n")
                        if (ch.intro.isNotBlank()) append("这一篇会讲到：${ch.intro}\n")
                        append("命中（$mode）：$snippet\n")
                        append("要读整章：product_knowledge_read chapter=\"${ch.id}\"")
                    }
                }
                listOf(
                    UIMessagePart.Text(
                        "《Elowen 产品知识》里找到 ${hits.size} 章：\n\n$body"
                    )
                )
            }
        }
    },
)

private fun productKnowledgeReadTool(context: Context): Tool = Tool(
    name = "product_knowledge_read",
    description = """
        读《Elowen 产品知识》的一整章。chapter 传章节编号（如 01_memory）或章号/标题（如「1」「记忆库」）。
        一般先用 product_knowledge 搜，再用它读命中的那一章。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("chapter", buildJsonObject {
                    put("type", "string")
                    put("description", "章节编号或标题，如 01_memory、1、记忆库")
                })
            },
            required = listOf("chapter"),
        )
    },
    execute = { args ->
        val obj = args.jsonObject
        val chapterArg = obj["chapter"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val chapter = ProductKnowledgeIndex.find(context, chapterArg)
        if (chapter == null) {
            val directory = ProductKnowledgeIndex.load(context).joinToString("\n") { ch ->
                "- ${ch.id} ${ch.label}"
            }
            listOf(
                UIMessagePart.Text("没有「$chapterArg」这一章。可用的章节：\n$directory")
            )
        } else {
            listOf(UIMessagePart.Text(chapter.raw.trim()))
        }
    },
)
