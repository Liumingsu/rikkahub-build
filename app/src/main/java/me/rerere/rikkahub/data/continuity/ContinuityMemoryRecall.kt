package me.rerere.rikkahub.data.continuity

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import kotlin.math.sqrt

/**
 * 供基础工具箱 `retrieve` 使用的本机记忆检索。
 *
 * 检索范围：该 character 的 active 记忆（experience / deep / intimate 三层，排除 is_private=1 的内部条目）；
 * 不含 letters 与 self_notes（它们分别用 read_letters / read_self_notes 读取）。
 *
 * 排序：关键词倒排索引得分（必达，无模型/无网络也可用）+ 本地语义向量相似度（模型可用时，
 * 有 1500ms 总预算；模型未安装/不可用/超时自动只用关键词）。0 条有明确提示。
 */
suspend fun retrieveFormatted(
    context: Context,
    character: String,
    query: String,
    limit: Int = 8,
): String = ContinuityMemoryRecall.retrieveFormatted(context, character, query, limit)

object ContinuityMemoryRecall {
    private const val TAG = "ContinuityMemoryRecall"
    private const val SEMANTIC_TOTAL_TIMEOUT_MS = 1500L
    private const val SEMANTIC_QUERY_TIMEOUT_MS = 1200L
    private const val SEMANTIC_MIN_SCORE = 0.35
    private const val SEMANTIC_WEIGHT = 0.6
    private const val KEYWORD_CANDIDATES = 80
    private const val MAX_SNIPPET_CODEPOINTS = 800

    private data class RecallData(
        val entries: List<ContinuityMemoryEntry>,
        val keywordScores: Map<Long, Double>,
        val vectors: Map<Long, FloatArray>,
    )

    suspend fun retrieveFormatted(
        context: Context,
        character: String,
        query: String,
        limit: Int = 8,
    ): String {
        val ch = character.trim()
        if (ch.isEmpty()) return "记忆检索失败：没有指定角色。"
        val q = ContinuityMemoryText.normalizeQuery(query)
        if (q.isEmpty()) return "没有提供检索词，未查找本机记忆。"
        val cappedLimit = limit.coerceIn(1, 20)
        val app = context.applicationContext

        val data: RecallData? = try {
            withContext(Dispatchers.IO) {
                val db = ContinuityMemoryDatabase.helper(app).readableDatabase
                val entries = ContinuityMemoryStore.listMemoryRows(
                    db = db,
                    character = ch,
                    statuses = listOf(ContinuityStatus.ACTIVE),
                    includePrivate = false,
                )
                if (entries.isEmpty()) {
                    null
                } else {
                    RecallData(
                        entries = entries,
                        keywordScores = ContinuityMemoryIndex.keywordScores(db, ch, q, KEYWORD_CANDIDATES),
                        vectors = ContinuityMemoryIndexer.loadVectors(db, ch),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "read continuity memory failed", t)
            return "记忆检索失败：本机记忆库暂时无法读取。"
        }
        if (data == null) return "本机还没有保存任何可检索的记忆（$ch）。"

        val semantic: Map<Long, Double> = try {
            withTimeoutOrNull(SEMANTIC_TOTAL_TIMEOUT_MS) {
                semanticScores(app, q, data.entries, data.vectors)
            } ?: emptyMap()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            emptyMap()
        }

        val maxKeyword = data.keywordScores.values.maxOrNull() ?: 0.0
        val scored = ArrayList<Pair<ContinuityMemoryEntry, Double>>()
        for (entry in data.entries) {
            val keywordRaw = data.keywordScores[entry.id] ?: 0.0
            val keywordNorm = if (maxKeyword > 0.0) keywordRaw / maxKeyword else 0.0
            val semanticRaw = semantic[entry.id] ?: 0.0
            val semanticPart = if (semanticRaw >= SEMANTIC_MIN_SCORE) semanticRaw else 0.0
            if (keywordRaw > 0.0 || semanticPart > 0.0) {
                scored.add(entry to (keywordNorm + semanticPart * SEMANTIC_WEIGHT))
            }
        }
        if (scored.isEmpty()) return "没有找到与「$q」相关的本机记忆（$ch）。"

        scored.sortWith(
            compareByDescending<Pair<ContinuityMemoryEntry, Double>> { it.second }
                .thenByDescending { it.first.updatedAt }
                .thenByDescending { it.first.id }
        )
        val top = scored.take(cappedLimit)
        return buildString {
            append("以下是从本机 Continuity 记忆库检索到的相关记忆（character=$ch；只含 experience / deep / intimate 三层记忆，不含信件与自我观察笔记），按相关度排序，共 ${top.size} 条：")
            for ((entry, _) in top) {
                append("\n- #").append(entry.id).append(" · ").append(entry.layer.wire)
                val date = entry.happenedAt.ifBlank { ContinuityMemoryFormat.formatDate(entry.createdAt) }
                append(" · ").append(date)
                if (entry.tags.isNotEmpty()) append(" · 标签：").append(entry.tags.joinToString("、"))
                append("\n  ").append(
                    ContinuityMemoryText.takeCodePoints(
                        ContinuityMemoryText.collapseWhitespace(entry.content),
                        MAX_SNIPPET_CODEPOINTS,
                        "…"
                    )
                )
            }
        }
    }

    private suspend fun semanticScores(
        context: Context,
        query: String,
        entries: List<ContinuityMemoryEntry>,
        vectors: Map<Long, FloatArray>,
    ): Map<Long, Double> {
        if (vectors.isEmpty()) return emptyMap()
        val eligible = entries.filter { vectors[it.id]?.isNotEmpty() == true }
        if (eligible.isEmpty()) return emptyMap()
        ArchiveEmbeddingRuntime.ensureStarted(context)
        val encoded = runCatching {
            ArchiveEmbeddingRuntime.encodeQuery(query, timeoutMs = SEMANTIC_QUERY_TIMEOUT_MS)
        }.getOrNull() ?: return emptyMap()
        val queryVector = when (encoded) {
            is ArchiveEmbeddingRuntime.EncodeResult.Success -> encoded.vector
            is ArchiveEmbeddingRuntime.EncodeResult.Failure -> return emptyMap()
        }
        if (queryVector.size != ContinuityMemoryVectorModel.DIM) return emptyMap()
        val out = HashMap<Long, Double>()
        for (entry in eligible) {
            val vector = vectors[entry.id] ?: continue
            if (vector.size != queryVector.size) continue
            val score = cosineSimilarity(queryVector, vector)
            if (score.isFinite()) out[entry.id] = score
        }
        return out
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            if (!x.isFinite() || !y.isFinite()) return 0.0
            dot += x * y
            normA += x * x
            normB += y * y
        }
        if (normA <= 0.0 || normB <= 0.0) return 0.0
        return dot / (sqrt(normA) * sqrt(normB))
    }
}
