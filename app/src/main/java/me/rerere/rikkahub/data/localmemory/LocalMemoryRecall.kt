package me.rerere.rikkahub.data.localmemory

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingSpec
import me.rerere.rikkahub.data.privacy.PrivacyStore
import kotlin.math.sqrt

/** 本机语义向量缓存使用的模型标识（模型包 id + revision；模型包更新后旧向量自动失效）。 */
object LocalMemoryModel {
    val KEY: String = ArchiveEmbeddingSpec.SPEC.id + "@" + ArchiveEmbeddingSpec.SPEC.revision
    val DIM: Int = ArchiveEmbeddingSpec.DIM
}

/** 一次召回的结果；[mode] 表示实际生效的路径，[semanticFallbackReason] 非空说明语义路为何没用上。 */
data class LocalMemoryRecallOutcome(
    val mode: LocalMemoryRecallMode = LocalMemoryRecallMode.KEYWORD,
    val hits: List<LocalMemoryHit> = emptyList(),
    val semanticFallbackReason: String? = null,
)

/**
 * 本机记忆召回编排（关键词 + 语义候选）：
 *
 * - 只读当前助手 ACTIVE 条目；私密条目与来自私密会话的条目不参与（与注入一致）。
 * - 语义路优先复用往昔归档的 bge-small ONNX 运行时（`ArchiveEmbeddingRuntime`）：
 *   先查 `local_memory_vectors` 里与当前模型/版本匹配的向量，再 `encodeQuery` 计算 cosine；
 *   阈值与 RRF 融合交给纯逻辑 [LocalMemoryFusion]。
 * - 模型未安装 / 离线 / 加载中 / 编码超时 / 无索引 / 任何异常 → 一律回退关键词，
 *   整条语义分支有 [SEMANTIC_TOTAL_TIMEOUT_MS] 硬上限，绝不阻塞聊天或工具调用。
 * - 本函数只读，不触发模型下载、不联网、不修改条目；命中计数由注入/工具层单独更新。
 */
object LocalMemoryRecall {
    private const val TAG = "LocalMemoryRecall"

    /** 整条语义分支（等待加载 + 查询编码 + 余弦 + SQLite 读向量）的总预算。 */
    const val SEMANTIC_TOTAL_TIMEOUT_MS = 1_500L

    /** 等待本地模型加载的上限（含在总预算内）。 */
    const val SEMANTIC_LOAD_WAIT_MS = 800L

    /** 单次查询编码超时（含在总预算内）。 */
    const val SEMANTIC_QUERY_TIMEOUT_MS = 1_200L

    private sealed interface SemanticAttempt {
        data class Available(val scores: Map<String, Double>) : SemanticAttempt
        data class Unavailable(val reason: String) : SemanticAttempt
    }

    /**
     * 召回当前助手的本机记忆。
     *
     * @param query 用户当前输入（调用方已确认是正常用户轮次；空/空白会返回空结果）
     * @param semanticEnabled 是否尝试语义路；默认读 [LocalMemoryPrefs]（默认开启）
     * @param privateChatIds 私密会话集合；测试或调用方已有隐私状态时可传入以避免重复读盘
     */
    suspend fun recall(
        context: Context,
        assistantId: String?,
        query: String,
        limit: Int = LocalMemoryLimits.RECALL_LIMIT,
        semanticEnabled: Boolean? = null,
        privateChatIds: Set<String>? = null,
    ): LocalMemoryRecallOutcome {
        val scope = assistantId?.trim().orEmpty()
        if (scope.isEmpty() || limit <= 0) return LocalMemoryRecallOutcome()
        val q = runCatching { LocalMemoryText.normalizeQuery(query) }.getOrNull()?.trim().orEmpty()
        if (q.isEmpty()) return LocalMemoryRecallOutcome()

        val privateIds = privateChatIds ?: runCatching { PrivacyStore.load(context).privateChatIds }
            .getOrDefault(emptySet())
        val all = withContext(Dispatchers.IO) {
            runCatching { LocalMemoryStore.list(context, scope, includeDeleted = false) }
        }.getOrElse { t ->
            if (t is CancellationException) throw t
            Log.w(TAG, "list entries failed; recall falls back to empty", t)
            return LocalMemoryRecallOutcome(
                mode = LocalMemoryRecallMode.KEYWORD,
                semanticFallbackReason = "本机记忆读取失败",
            )
        }
        val eligible = all.filter {
            it.status == LocalMemoryStatus.ACTIVE && LocalMemoryPolicy.isVisibleToModel(it, privateIds)
        }
        if (eligible.isEmpty()) return LocalMemoryRecallOutcome()

        val keywordHits = LocalMemoryKeyword.rank(q, eligible, limit = 50)
        val useSemantic = semanticEnabled ?: LocalMemoryPrefs.load(context).semanticEnabled
        var semanticReason: String? = null
        var semanticScores: Map<String, Double> = emptyMap()

        if (useSemantic) {
            val attempt: SemanticAttempt = try {
                withTimeoutOrNull(SEMANTIC_TOTAL_TIMEOUT_MS) {
                    runSemantic(context, scope, eligible, q)
                } ?: SemanticAttempt.Unavailable("语义召回超时，已回退关键词")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "semantic recall failed; falling back to keyword", t)
                SemanticAttempt.Unavailable("语义召回不可用，已回退关键词")
            }
            when (attempt) {
                is SemanticAttempt.Available -> semanticScores = attempt.scores
                is SemanticAttempt.Unavailable -> semanticReason = attempt.reason
            }
        }

        val hits = LocalMemoryFusion.fuse(
            entries = eligible,
            keywordHits = keywordHits,
            semanticScores = semanticScores,
            limit = limit,
        )
        val mode = if (semanticScores.isNotEmpty()) LocalMemoryRecallMode.HYBRID else LocalMemoryRecallMode.KEYWORD
        return LocalMemoryRecallOutcome(mode = mode, hits = hits, semanticFallbackReason = semanticReason)
    }

    private suspend fun runSemantic(
        context: Context,
        assistantId: String,
        eligible: List<LocalMemoryEntry>,
        query: String,
    ): SemanticAttempt {
        // 只加载已存在的本地模型；未安装时停在 NotInstalled，不触发任何网络/下载。
        ArchiveEmbeddingRuntime.ensureStarted(context)
        var state = ArchiveEmbeddingRuntime.snapshot()
        if (state !is ArchiveEmbeddingRuntime.State.Ready) {
            state = ArchiveEmbeddingRuntime.awaitReady(SEMANTIC_LOAD_WAIT_MS)
        }
        if (state !is ArchiveEmbeddingRuntime.State.Ready) {
            val reason = when (state) {
                is ArchiveEmbeddingRuntime.State.NotInstalled -> "本地语义模型未安装，已用关键词召回"
                is ArchiveEmbeddingRuntime.State.Loading -> "本地语义模型加载中，已用关键词召回"
                is ArchiveEmbeddingRuntime.State.Failed -> "本地语义模型不可用，已用关键词召回"
                is ArchiveEmbeddingRuntime.State.Ready -> ""
            }
            return SemanticAttempt.Unavailable(reason)
        }
        if (state.dim != LocalMemoryModel.DIM) {
            return SemanticAttempt.Unavailable("本地语义模型维度不匹配，已用关键词召回")
        }

        val vectors = withContext(Dispatchers.IO) {
            runCatching { LocalMemoryStore.vectors(context, assistantId, LocalMemoryModel.KEY, LocalMemoryModel.DIM) }
                .getOrNull()
                ?: emptyMap()
        }
        if (vectors.isEmpty()) {
            return SemanticAttempt.Unavailable("本机记忆尚未建立语义索引，已用关键词召回")
        }

        val encoded = ArchiveEmbeddingRuntime.encodeQuery(query, timeoutMs = SEMANTIC_QUERY_TIMEOUT_MS)
        val queryVector = when (encoded) {
            is ArchiveEmbeddingRuntime.EncodeResult.Success -> encoded.vector
            is ArchiveEmbeddingRuntime.EncodeResult.Failure -> {
                return SemanticAttempt.Unavailable("语义编码不可用，已用关键词召回")
            }
        }
        if (queryVector.size != LocalMemoryModel.DIM) {
            return SemanticAttempt.Unavailable("语义查询向量维度不匹配，已用关键词召回")
        }

        val scores = HashMap<String, Double>()
        for (entry in eligible) {
            val vector = vectors[entry.id] ?: continue
            // 条目内容变化/恢复后旧向量自动失效，避免用过期正文的向量打分。
            if (vector.version != entry.version) continue
            if (vector.values.size != queryVector.size) continue
            scores[entry.id] = cosineSimilarity(queryVector, vector.values)
        }
        if (scores.isEmpty()) {
            return SemanticAttempt.Unavailable("本机语义索引已过期，已用关键词召回")
        }
        return SemanticAttempt.Available(scores)
    }

    /** 余弦相似度；维度不一致/零向量/非有限值返回 0（调用方不会把它当作有效候选）。 */
    fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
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
        val sim = dot / (sqrt(normA) * sqrt(normB))
        return if (sim.isFinite()) sim else 0.0
    }
}
