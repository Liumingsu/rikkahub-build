package me.rerere.rikkahub.data.whiff

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.data.continuity.ContinuityMemoryDatabase
import me.rerere.rikkahub.data.continuity.ContinuityMemoryEntry
import me.rerere.rikkahub.data.continuity.ContinuityMemoryFormat
import me.rerere.rikkahub.data.continuity.ContinuityMemoryIndex
import me.rerere.rikkahub.data.continuity.ContinuityMemoryIndexer
import me.rerere.rikkahub.data.continuity.ContinuityMemoryStore
import me.rerere.rikkahub.data.continuity.ContinuityMemoryVectorModel
import me.rerere.rikkahub.data.continuity.ContinuityStatus
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.reunion.ReunionArchive
import me.rerere.rikkahub.data.reunion.ReunionStore
import kotlin.math.sqrt

/**
 * whiff 的新增来源（Android/SQLite 侧）：
 *  A. 本机 Continuity 共享记忆库（active、非 private、experience/deep/intimate）：倒排关键词 + 可选本地语义；
 *  B. 重逢档案 reunion.db 的旧对话原文：当前助手已启用/就绪的档案，绑定档案优先，最多查最近 3 份。
 *
 * 单路内部失败只记日志并降级（例如语义不可用只用关键词、某份档案查失败跳过），
 * 不会影响另一路或旧通道；整体超时预算由 [WhiffRuntime] 统一控制。
 */
object WhiffRecallSources {
    private const val TAG = "WhiffRecallSources"

    /** 本机记忆语义编码最多让出这么久；模型未就绪时立即退回关键词，不阻塞本轮。 */
    private const val CONTINUITY_SEMANTIC_BUDGET_MS = 500L
    private const val CONTINUITY_KEYWORD_CANDIDATES = 80

    private const val REUNION_MAX_ARCHIVES = 3
    private const val REUNION_SEARCH_LIMIT = 40
    private const val REUNION_MIN_ARCHIVE_CHARS = 4

    /**
     * 读本机 Continuity 共享记忆库并返回真正相关的 top N。
     * 记忆库所有助手共享同一 character（调用方传 [me.rerere.rikkahub.data.repository.CloudMemoryIdentity.memoryCharacterFor]）。
     * 公开 API 只按 character/status/private 过滤，不读信件或自我观察笔记。
     */
    suspend fun recallContinuity(
        context: Context,
        character: String,
        query: String,
        limit: Int = WhiffPlanner.MAX_CONTINUITY_ENTRIES * 3,
    ): List<WhiffContinuityHit> = withContext(Dispatchers.IO) {
        val ch = character.trim()
        if (ch.isEmpty() || query.isBlank()) return@withContext emptyList()
        val app = context.applicationContext
        val db = ContinuityMemoryDatabase.helper(app).readableDatabase
        val entries = ContinuityMemoryStore.listMemoryRows(
            db = db,
            character = ch,
            statuses = listOf(ContinuityStatus.ACTIVE),
            includePrivate = false,
        )
        if (entries.isEmpty()) return@withContext emptyList()

        // 关键词倒排索引失败时仍可用整库词面相关性兜底；不让索引问题拖垮来源。
        val keywordScores = try {
            ContinuityMemoryIndex.keywordScores(db, ch, query, CONTINUITY_KEYWORD_CANDIDATES)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "continuity keyword index unavailable", e)
            emptyMap()
        }
        val vectors = try {
            ContinuityMemoryIndexer.loadVectors(db, ch)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "continuity vectors unavailable", e)
            emptyMap()
        }
        val semantic = if (vectors.isEmpty()) {
            emptyMap()
        } else {
            semanticScores(app, query, entries, vectors)
        }

        val candidates = entries.map { entry ->
            WhiffContinuityCandidate(
                id = entry.id,
                layer = entry.layer.wire,
                content = entry.content,
                summary = entry.summary,
                tags = entry.tags,
                happenedAt = entry.happenedAt,
                createdAt = entry.createdAt,
                updatedAt = entry.updatedAt,
                keywordScore = keywordScores[entry.id] ?: 0.0,
                semanticScore = semantic[entry.id] ?: 0.0,
            )
        }
        WhiffRecallRanking.rankContinuity(query, candidates, limit)
    }

    /**
     * 读重逢档案旧对话并返回真正相关的 top N。
     * 只读当前会话精确绑定的启用档案：其它对话（包括普通聊天/别的重逢窗）不属于这一窗的旧历史，
     * 不能把旧重逢原文又漏回普通对话。普通对话的往昔只走统一召回、长期记忆和旧往昔（先生专属）。
     * 当前用户这轮的话和 [recentTexts] 会被排除，避免把当前会话刚说过的话当旧事带回。
     */
    suspend fun recallReunion(
        context: Context,
        assistantId: String,
        conversationId: String?,
        query: String,
        currentText: String,
        recentTexts: List<String>,
        alreadyInContext: String = "",
        limit: Int = WhiffPlanner.MAX_REUNION_ENTRIES * 3,
    ): List<WhiffReunionHit> = withContext(Dispatchers.IO) {
        val aid = assistantId.trim()
        if (aid.isEmpty() || query.isBlank()) return@withContext emptyList()
        val keywords = WhiffRecallRanking.searchKeywords(query)
        if (keywords.isEmpty()) return@withContext emptyList()

        val archives = boundReadyArchive(context, aid, conversationId)
        if (archives.isEmpty()) return@withContext emptyList()

        // 同一档案消息可能被多个关键词命中，按 档案+消息 保留一次；真正相关性由 ranker 统一计算。
        val collected = LinkedHashMap<String, WhiffReunionHit>()
        for (archive in archives) {
            for (keyword in keywords) {
                val messages = try {
                    ReunionStore.searchMessages(context, archive.id, keyword, REUNION_SEARCH_LIMIT)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "reunion search failed: archive=${archive.id}", e)
                    continue
                }
                for (message in messages) {
                    val key = "${archive.id}:${message.id}"
                    if (key in collected) continue
                    val role = message.role.trim().lowercase()
                    if (role != "user" && role != "assistant") continue
                    val content = message.content.trim()
                    if (content.length < REUNION_MIN_ARCHIVE_CHARS) continue
                    collected[key] = WhiffReunionHit(
                        archiveId = archive.id,
                        archiveTitle = archive.title,
                        messageId = message.id,
                        seq = message.seq,
                        role = role,
                        date = reunionDate(message.timestamp, archive),
                        content = content,
                    )
                }
            }
        }
        if (collected.isEmpty()) return@withContext emptyList()
        WhiffRecallRanking.rankReunion(
            query = query,
            candidates = collected.values.toList(),
            limit = limit,
            excludeTexts = listOf(currentText) + recentTexts,
            alreadyInContext = alreadyInContext,
        )
    }

    private fun boundReadyArchive(
        context: Context,
        assistantId: String,
        conversationId: String?,
    ): List<ReunionArchive> {
        val bound = try {
            ReunionStore.boundEnabledArchive(context, assistantId, conversationId)
                ?.takeIf { it.enabled && it.isReady }
        } catch (e: Exception) {
            Log.w(TAG, "read bound reunion archive failed", e)
            null
        } ?: return emptyList()
        return listOf(bound)
    }

    private suspend fun semanticScores(
        context: Context,
        query: String,
        entries: List<ContinuityMemoryEntry>,
        vectors: Map<Long, FloatArray>,
    ): Map<Long, Double> {
        val eligible = entries.filter { vectors[it.id]?.isNotEmpty() == true }
        if (eligible.isEmpty()) return emptyMap()
        return try {
            ArchiveEmbeddingRuntime.ensureStarted(context)
            val queryVector = withTimeoutOrNull(CONTINUITY_SEMANTIC_BUDGET_MS) {
                when (val encoded = ArchiveEmbeddingRuntime.encodeQuery(query, timeoutMs = CONTINUITY_SEMANTIC_BUDGET_MS)) {
                    is ArchiveEmbeddingRuntime.EncodeResult.Success -> encoded.vector
                    is ArchiveEmbeddingRuntime.EncodeResult.Failure -> null
                }
            } ?: return emptyMap()
            if (queryVector.size != ContinuityMemoryVectorModel.DIM) return emptyMap()
            val out = HashMap<Long, Double>()
            for (entry in eligible) {
                val vector = vectors[entry.id] ?: continue
                if (vector.size != queryVector.size) continue
                val score = cosineSimilarity(queryVector, vector)
                if (score.isFinite()) out[entry.id] = score
            }
            out
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "continuity semantic query failed", e)
            emptyMap()
        }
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

    private fun reunionDate(raw: String, archive: ReunionArchive): String {
        val cleaned = raw.trim().replace('T', ' ').removeSuffix("Z").trim()
        if (cleaned.isNotEmpty()) return cleaned.take(16)
        return if (archive.importedAt > 0L) ContinuityMemoryFormat.formatDate(archive.importedAt) else ""
    }
}
