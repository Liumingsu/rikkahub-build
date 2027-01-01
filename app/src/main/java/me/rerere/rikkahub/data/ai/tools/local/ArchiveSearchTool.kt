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
import me.rerere.rikkahub.data.archive.ArchiveHybridRanker
import me.rerere.rikkahub.data.archive.ArchiveRrf
import me.rerere.rikkahub.data.archive.ArchiveSemanticSearch
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.archive.ChineseLexicon
import me.rerere.rikkahub.data.homestead.MemoryWindowStore
import kotlin.uuid.Uuid

/**
 * 往昔搜索：让柳行舟能回头查旧对话，而不是凭印象编。
 *
 * 混合召回（P0 #209）：
 *  - 词法一路：jieba 词典中文词法（人名/地名/专名、双字词、关键短语，未登录词 bigram 兜底）BM25；
 *    词典不可用时无缝回退旧的空白/标点 BM25；
 *  - 语义一路：本地离线 bge-small-zh-v1.5（int8 ONNX，需用户主动下载/校验）优先；未装/未就绪时兼容旧的远程
 *    embedUrl + ELWV1 本地向量索引；两路都不行则纯词法，不抛异常；
 *  - 排序：两路归一化 + RRF 统一排序；每条结果标注来源（词法/语义/两者）与分数类型，LLM 与界面不混用两种分数。
 * 已归档与私密会话在候选阶段就排除，远程向量命中回填也只认候选集内的正文指纹。
 */
internal fun buildArchiveSearchTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "archive_search",
    description = """
        查往昔里的旧对话（从 2026-08 到现在，一万七千多条）。
        当诉诉提到「上次」「那天」「以前」「你还记不记得」，或者你需要确认某个具体时间、
        具体数字、具体原话时，先调用这个工具去查，不要凭记忆直接答。
        query 用她话里的关键词（人名、地点、事件名），不要写整句话。
        每条结果会附带用户原话、原话发生的时间、语气和情绪坐标，以及命中的来源与分数；引用时以原话为准。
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
            val state = ArchiveStore.load(context, assistantId)
            // 已归档的不再参与召回；用户可在往昔「已归档」里找回。私密会话也不参与。
            val privacy = PrivacyStore.load(context)
            val candidates = state.entries.filter {
                it.at in from..now && !it.archived &&
                    !PrivacyStore.isPrivateChat(privacy, it.sessionId)
            }

            // ① 词法一路：确保词典已加载（首次约几百毫秒，IO 线程；失败只记原因并回退旧 BM25）
            ChineseLexicon.ensureLoaded(context)
            val phraseIndex = ChineseLexicon.phraseIndex(ChineseLexicon.phraseCandidates(query))
            val lexical = ArchiveRrf.lexicalSearch(candidates, query, limit = limit * 4, phraseIndex = phraseIndex)

            // ② 语义一路：本地离线优先，其次远程 ELWV1；都不可用则 outcome=null，纯词法兜底
            val semanticAttempt = ArchiveSemanticSearch.search(
                context = context,
                entries = candidates,
                query = query,
                embedUrl = state.embedUrl,
                embedToken = state.embedToken,
            )
            val semantic = semanticAttempt.outcome

            // ③ 统一排序：语义参与 → 归一化 RRF；否则 → 归一化 BM25。每条带来源与分数类型
            val hybrid = ArchiveHybridRanker.rank(lexical, semantic, limit = limit)
            val hits = hybrid.hits

            // 让家园记忆窗亮一下：这几条刚被想起（只在内存里亮，不记账）
            if (hits.isNotEmpty()) {
                MemoryWindowStore.litIds(hits.map { it.entry.id })
            }

            if (hits.isEmpty()) {
                listOf(
                    UIMessagePart.Text(
                        "往昔里最近 $days 天没有和「$query」相关的记录。要么换个说法再找，要么就是真的没有。"
                    )
                )
            } else {
                val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                val body = hits.joinToString("\n") { hit ->
                    val e = hit.entry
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
                    // 召回口径：来源、两路原始分、最终排序分类型；命中词只在词法一路有
                    details += "召回 ${hit.scoreLabel()}"
                    if (hit.matchedTerms.isNotEmpty()) {
                        details += "命中词 " + hit.matchedTerms.take(6).joinToString("、")
                    }
                    val extra = if (details.isEmpty()) "" else "（${details.joinToString("；")}）"
                    "- ${fmt.format(Date(e.at))} [$who] $text$extra"
                }
                val lexDesc = if (hybrid.lexical.lexiconUsed) "中文词典词法" else "空白/标点分词回退"
                val semDesc = if (semantic == null) {
                    val why = semanticAttempt.notes.firstOrNull() ?: "未配置或不可用"
                    "语义未参与（$why），已降级为纯词法"
                } else {
                    val note = semantic.notes.firstOrNull()?.let { "（$it）" }.orEmpty()
                    "语义 ${semantic.channel.label}$note"
                }
                val scoreDesc = if (semantic != null) {
                    "RRF 归一化分（同分时按 0.65×语义归一 + 0.35×词法归一 排先后）"
                } else {
                    "BM25 归一化分"
                }
                val modeNote = "${hybrid.mode.label}；词法 $lexDesc；$semDesc；排序分 $scoreDesc"
                listOf(
                    UIMessagePart.Text(
                        "往昔里找到 ${hits.size} 条（关键词「$query」，$modeNote，范围最近 $days 天）：\n$body"
                    )
                )
            }
        }
    },
)
