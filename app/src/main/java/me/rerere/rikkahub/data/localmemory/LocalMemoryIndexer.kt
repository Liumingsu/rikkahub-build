package me.rerere.rikkahub.data.localmemory

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime

/**
 * 本机记忆语义索引（bge-small ONNX 向量）维护：
 *
 * - 复用 `ArchiveEmbeddingRuntime.encodeDocument`（正文侧不加查询前缀），不联网、不触发下载；
 * - 向量写入 `local_memory_vectors`，带 `modelKey@revision + dim + entry.version`；
 *   条目更新/恢复改变正文时旧向量由 Store 删除，未删除的旧版本向量在召回时被跳过；
 * - 模型未安装/离线/超时时不抛异常、不影响关键词召回与聊天：
 *   [indexEntry] 返回 false；[indexPending] 在 [Summary.notReadyReason] 说明原因。
 * - 调用时机：store/update/restore 之后 best-effort 调 [indexEntry]；管理页提供「重建语义索引」按钮
 *   调用 [indexPending]（可强制全量重建）。
 */
object LocalMemoryIndexer {
    private const val TAG = "LocalMemoryIndexer"

    /** 显式重建索引时等待模型加载的上限。 */
    const val DEFAULT_LOAD_WAIT_MS = 4_000L

    /** 单条正文编码超时。 */
    const val DEFAULT_ENCODE_TIMEOUT_MS = 8_000L

    data class Summary(
        val indexed: Int = 0,
        val skipped: Int = 0,
        val failed: Int = 0,
        val notReadyReason: String? = null,
    ) {
        val total: Int get() = indexed + skipped + failed
    }

    /** 当前助手有多少条 ACTIVE/PAUSED 条目缺少与当前版本匹配的向量（用于管理页提示）。 */
    suspend fun pendingCount(context: Context, assistantId: String?): Int {
        val scope = assistantId?.trim().orEmpty()
        if (scope.isEmpty()) return 0
        return try {
            withContext(Dispatchers.IO) {
                val entries = LocalMemoryStore.list(context, scope, includeDeleted = false)
                    .filter { it.status != LocalMemoryStatus.DELETED }
                if (entries.isEmpty()) return@withContext 0
                val vectors = LocalMemoryStore.vectors(context, scope, LocalMemoryModel.KEY, LocalMemoryModel.DIM)
                entries.count { entry ->
                    val vector = vectors[entry.id]
                    vector == null || vector.version != entry.version
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "pendingCount failed", t)
            0
        }
    }

    /**
     * 为单条记忆建立（或重建）语义向量。成功写入返回 true；模型未就绪/编码失败/条目已变化返回 false，
     * 均不抛出（除协程取消）。
     *
     * @param loadWaitMs 等待模型加载的上限；工具写后 best-effort 调用时用较短值（例如 1000ms）
     * @param encodeTimeoutMs 单条编码超时
     */
    suspend fun indexEntry(
        context: Context,
        assistantId: String?,
        entry: LocalMemoryEntry,
        loadWaitMs: Long = DEFAULT_LOAD_WAIT_MS,
        encodeTimeoutMs: Long = DEFAULT_ENCODE_TIMEOUT_MS,
    ): Boolean {
        val scope = assistantId?.trim().orEmpty()
        if (scope.isEmpty() || entry.assistantId != scope) return false
        if (entry.status == LocalMemoryStatus.DELETED || entry.content.isBlank()) return false
        return try {
            ArchiveEmbeddingRuntime.ensureStarted(context)
            var state = ArchiveEmbeddingRuntime.snapshot()
            if (state !is ArchiveEmbeddingRuntime.State.Ready) {
                state = ArchiveEmbeddingRuntime.awaitReady(loadWaitMs)
            }
            if (state !is ArchiveEmbeddingRuntime.State.Ready) return false
            if (state.dim != LocalMemoryModel.DIM) return false

            val encoded = ArchiveEmbeddingRuntime.encodeDocument(entry.content, timeoutMs = encodeTimeoutMs)
            val vector = when (encoded) {
                is ArchiveEmbeddingRuntime.EncodeResult.Success -> encoded.vector
                is ArchiveEmbeddingRuntime.EncodeResult.Failure -> {
                    Log.i(TAG, "encode document skipped: ${encoded.reason}")
                    return false
                }
            }
            if (vector.size != LocalMemoryModel.DIM || vector.any { !it.isFinite() }) return false

            withContext(Dispatchers.IO) {
                // 编码期间条目可能被更新/删除/恢复：只在版本仍一致时落盘，避免写入过期向量。
                val latest = LocalMemoryStore.find(context, scope, entry.id) ?: return@withContext false
                if (latest.status == LocalMemoryStatus.DELETED || latest.version != entry.version) {
                    return@withContext false
                }
                LocalMemoryStore.putVector(
                    context = context,
                    assistantId = scope,
                    memoryId = entry.id,
                    version = entry.version,
                    modelId = LocalMemoryModel.KEY,
                    dim = LocalMemoryModel.DIM,
                    values = vector,
                )
                true
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "indexEntry failed", t)
            false
        }
    }

    /**
     * 为当前助手所有缺向量/向量过期的条目补建语义索引（或 [force] 全量重建）。
     * 顺序：置顶/最近更新优先（即 Store.list 的顺序）；单条失败不中断，计入 failed。
     *
     * @param limit 本次最多尝试编码的条数（防止一次性占满主线程/电量）；其余计入 skipped
     */
    suspend fun indexPending(
        context: Context,
        assistantId: String?,
        force: Boolean = false,
        limit: Int = 200,
    ): Summary {
        val scope = assistantId?.trim().orEmpty()
        if (scope.isEmpty()) return Summary(notReadyReason = "未绑定当前助手")
        return try {
            val entries = withContext(Dispatchers.IO) {
                LocalMemoryStore.list(context, scope, includeDeleted = false)
            }.filter { it.status != LocalMemoryStatus.DELETED }
            if (entries.isEmpty()) return Summary()

            ArchiveEmbeddingRuntime.ensureStarted(context)
            var state = ArchiveEmbeddingRuntime.snapshot()
            if (state !is ArchiveEmbeddingRuntime.State.Ready) {
                state = ArchiveEmbeddingRuntime.awaitReady(DEFAULT_LOAD_WAIT_MS)
            }
            if (state !is ArchiveEmbeddingRuntime.State.Ready || state.dim != LocalMemoryModel.DIM) {
                val reason = ArchiveEmbeddingRuntime.stateReason(state).ifBlank { "本地语义模型维度不匹配" }
                return Summary(skipped = entries.size, notReadyReason = "$reason，已跳过语义索引（仍可用关键词召回）")
            }

            val existing = withContext(Dispatchers.IO) {
                LocalMemoryStore.vectors(context, scope, LocalMemoryModel.KEY, LocalMemoryModel.DIM)
            }
            var indexed = 0
            var skipped = 0
            var failed = 0
            var attempted = 0
            for (entry in entries) {
                val vector = existing[entry.id]
                if (!force && vector != null && vector.version == entry.version) {
                    skipped++
                    continue
                }
                if (attempted >= limit.coerceAtLeast(1)) {
                    skipped++
                    continue
                }
                attempted++
                if (indexEntry(context, scope, entry)) indexed++ else failed++
            }
            Summary(indexed = indexed, skipped = skipped, failed = failed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "indexPending failed", t)
            Summary(notReadyReason = "语义索引重建失败，请稍后重试")
        }
    }
}
