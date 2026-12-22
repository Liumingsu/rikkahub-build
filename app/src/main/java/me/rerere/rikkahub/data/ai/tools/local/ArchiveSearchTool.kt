package me.rerere.rikkahub.data.ai.tools.local

import me.rerere.rikkahub.data.privacy.PrivacyStore
import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.ArchiveRrf
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.archive.ArchiveVectorIndex
import me.rerere.rikkahub.data.homestead.MemoryWindowStore

/**
 * 往昔搜索：让柳行舟能回头查旧对话，而不是凭印象编。
 *
 * 混合召回：关键词一路本地 BM25，语义一路向量相似度，两路 RRF 融合。
 * 向量索引没载入、没配查询服务、或查询失败时，自动降级为纯关键词，不抛异常。
 */
internal fun buildArchiveSearchTool(context: Context): Tool = Tool(
    name = "archive_search",
    description = """
        查往昔里的旧对话（从 2026-08 到现在，一万七千多条）。
        当诉诉提到「上次」「那天」「以前」「你还记不记得」，或者你需要确认某个具体时间、
        具体数字、具体原话时，先调用这个工具去查，不要凭记忆直接答。
        query 用她话里的关键词（人名、地点、事件名），不要写整句话。
        每条结果会附带用户原话、原话发生的时间、语气和情绪坐标，引用时以原话为准。
        已归档的记录不参与召回（用户可以在往昔的「已归档」里自己找回）。
        查不到就如实说查不到，不要编。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "关键词，比如「海边」「头疼」「辞职」")
                })
                put("days", buildJsonObject {
                    put("type", "integer")
                    put("description", "只在最近多少天里找，默认 120 天；找很久以前的事就填大一点")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "最多返回几条，默认 8")
                })
            },
            required = listOf("query"),
        )
    },
    execute = { args ->
        val obj = args.jsonObject
        val query = obj["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val days = (obj["days"]?.jsonPrimitive?.intOrNull ?: 120).coerceIn(1, 4000)
        val limit = (obj["limit"]?.jsonPrimitive?.intOrNull ?: 8).coerceIn(1, 30)

        if (query.isEmpty()) {
            listOf(UIMessagePart.Text("要给一个关键词。"))
        } else {
            val now = System.currentTimeMillis()
            val from = now - days.toLong() * 24L * 60L * 60L * 1000L
            val state = ArchiveStore.load(context)
            // 已归档的不再参与召回；用户可在往昔「已归档」里找回
            val privacy = PrivacyStore.load(context)
            val candidates = state.entries.filter {
                it.at in from..now && !it.archived &&
                    !PrivacyStore.isPrivateChat(privacy, it.sessionId)
            }

            // ① 关键词一路：本地 BM25。查询按空白/标点切词，任意一个词命中都计分
            val keywordHits = ArchiveRrf.bm25(candidates, query, limit = limit * 4)

            // ② 语义一路：有向量索引 + 配置了查询服务才算；取不到查询向量就静默降级
            val queryVector = if (ArchiveVectorIndex.isReady && state.embedUrl.isNotBlank()) {
                runCatching { ArchiveVectorIndex.embedQuery(state.embedUrl, state.embedToken, query) }.getOrNull()
            } else {
                null
            }
            val semanticHits = if (queryVector != null) {
                runCatching {
                    val scored = ArchiveVectorIndex.search(queryVector, limit = 80)
                    if (scored.isEmpty()) {
                        emptyList<ArchiveEntry>()
                    } else {
                        val byHash = HashMap<String, ArchiveEntry>()
                        candidates.forEach { e -> byHash[ArchiveVectorIndex.hashOf(e.text)] = e }
                        val out = ArrayList<ArchiveEntry>()
                        val seen = HashSet<String>()
                        scored.forEach { (hash, score) ->
                            if (score < 0.45f) return@forEach
                            val e = byHash[hash] ?: return@forEach
                            if (seen.add(e.id)) out.add(e)
                        }
                        out
                    }
                }.getOrElse { emptyList<ArchiveEntry>() }
            } else {
                emptyList<ArchiveEntry>()
            }

            // ③ RRF 融合；semanticHits 为空时融合结果就是关键词一路的排序
            val hits = ArchiveRrf.fuse(keywordHits, semanticHits).take(limit)

            // 让家园记忆窗亮一下：这几条刚被想起（只在内存里亮，不记账）
            if (hits.isNotEmpty()) {
                MemoryWindowStore.litIds(hits.map { it.id })
            }

            if (hits.isEmpty()) {
                listOf(
                    UIMessagePart.Text(
                        "往昔里最近 $days 天没有和「$query」相关的记录。要么换个说法再找，要么就是真的没有。"
                    )
                )
            } else {
                val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                val body = hits.joinToString("\n") { e ->
                    val who = if (e.kind == "user") "她" else "先生"
                    val flat = e.text.replace("\n", " ").trim()
                    val text = if (flat.length > 200) flat.take(200) + "…" else flat
                    val quote = e.quoteText.replace("\n", " ").trim().let {
                        if (it.length > 120) it.take(120) + "…" else it
                    }
                    val details = ArrayList<String>()
                    if (quote.isNotEmpty() && quote != flat) {
                        details += "原话：「$quote」"
                    }
                    val originalTime = e.originalTime
                    if (originalTime > 0L && originalTime != e.at) {
                        details += "原话时间 " + fmt.format(Date(originalTime))
                    }
                    if (e.toneLabel.isNotBlank() && e.toneLabel != "未标注") {
                        details += "语气 ${e.toneLabel}"
                    }
                    if (e.valence != 0f || e.arousal != 0f) {
                        details += "情绪 愉悦" + "%.2f".format(Locale.US, e.valence) +
                            " 唤醒" + "%.2f".format(Locale.US, e.arousal)
                    }
                    val extra = if (details.isEmpty()) "" else "（${details.joinToString("；")}）"
                    "- ${fmt.format(Date(e.at))} [$who] $text$extra"
                }
                val modeNote = if (queryVector != null) {
                    "关键词 + 语义（RRF 融合）"
                } else {
                    "关键词（语义检索不可用，已降级）"
                }
                listOf(
                    UIMessagePart.Text(
                        "往昔里找到 ${hits.size} 条（关键词「$query」，$modeNote，范围最近 $days 天）：\n$body"
                    )
                )
            }
        }
    },
)
