package me.rerere.rikkahub.data.archive

import android.content.Context
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingSpec
import me.rerere.rikkahub.data.recall.RecallIndexStore

/**
 * 往昔的语义一路（余弦）。它本身不碰隐私过滤：调用方只把「允许被搜到」的候选传进来，
 * 远程向量命中回填时也只认这些候选的正文指纹，范围外/私密/已归档的条目不会因向量命中而泄漏。
 *
 * 通道：
 *  1. 本地离线 bge-small-zh-v1.5（int8 ONNX，CPU 单线程，查询加检索前缀，[CLS] 池化 + L2 归一化）；
 *     模型未下载 / 未就绪 / 索引未建完时返回 outcome=null，由上层降级为纯词法。
 *  2. 兼容旧的远程 embedUrl：ELWV1 int8 本地索引 + 服务器换查询向量（需已配置 embedUrl 且索引已载入）。
 * 任何一路成功都返回 SemanticSearchOutcome（可能 0 条命中）；两路都不行返回 outcome=null + 原因。
 * 结果候选内归一化：本地 (cos-0.40)/0.32，远程 (cos-0.45)/0.35，截到 [0,1]。
 */
object ArchiveSemanticSearch {
    const val LOCAL_MIN_COS = 0.30
    const val LOCAL_MATCH_FLOOR = 0.40
    const val LOCAL_MATCH_CEIL = 0.72
    const val REMOTE_MIN_COS = 0.35
    const val REMOTE_MATCH_FLOOR = 0.45
    const val REMOTE_MATCH_CEIL = 0.80
    const val LOCAL_MAX_DOCS = 300
    private const val LOCAL_DOC_CACHE_MAX = 2000
    private const val REMOTE_CANDIDATES = 40
    private const val TAG_PREFIX = "v1|"

    private class LocalVector(
        val tag: String,
        val vector: FloatArray,
    )

    /** LRU：按条目 id 缓存文档向量；tag 含模型版本标记 + 文本指纹，正文/语气/工具变了就重编码。 */
    private val localCache = object : LinkedHashMap<String, LocalVector>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LocalVector>?): Boolean =
            size > LOCAL_DOC_CACHE_MAX
    }
    private val localLock = Any()
    private val localIndexing = AtomicBoolean(false)

    /** 本地索引后台任务不挂在页面 scope 上：离开往昔页也继续建，进程退出自然停。 */
    private val indexScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 给设置弹层看的本地索引进度（running=false 时 message 是上次结果）。 */
    data class LocalIndexState(
        val running: Boolean = false,
        val indexed: Int = 0,
        val total: Int = 0,
        val message: String = "",
    )

    private val _localIndexState = MutableStateFlow(LocalIndexState())
    val localIndexState: StateFlow<LocalIndexState> = _localIndexState.asStateFlow()

    /** 后台建本地语义索引的结果（给设置弹层用）。 */
    data class LocalIndexRefresh(
        val indexed: Int,
        val total: Int,
        val message: String,
    ) {
        val complete: Boolean get() = total > 0 && indexed >= total
    }

    /**
     * 语义检索入口：先本地离线，失败再看远程（embedUrl 非空且 ELWV1 已载入）。
     * 返回 outcome=null 时 notes 给出两路各自的原因，上层据此走纯词法并如实标注。
     */
    suspend fun search(
        context: Context,
        entries: List<ArchiveEntry>,
        query: String,
        embedUrl: String,
        embedToken: String,
    ): SemanticSearchAttempt {
        if (entries.isEmpty() || query.isBlank()) {
            return SemanticSearchAttempt(null, listOf("没有可检索的候选"))
        }
        val local = searchLocal(context, entries, query)
        if (local.outcome != null) return local
        val notes = ArrayList<String>(2)
        notes += local.notes
        if (embedUrl.isNotBlank()) {
            val remote = searchRemote(context, entries, query, embedUrl, embedToken)
            if (remote.outcome != null) {
                return SemanticSearchAttempt(remote.outcome, notes + remote.notes)
            }
            notes += remote.notes
        } else {
            notes += "语义：未配置远程 embedUrl"
        }
        return SemanticSearchAttempt(null, notes)
    }

    /** 仅本地离线通道。 */
    suspend fun searchLocal(
        context: Context,
        entries: List<ArchiveEntry>,
        query: String,
    ): SemanticSearchAttempt = withContext(Dispatchers.IO) {
        try {
            ArchiveEmbeddingRuntime.ensureStarted(context)
            val state = ArchiveEmbeddingRuntime.awaitReady(1200L)
            if (state !is ArchiveEmbeddingRuntime.State.Ready) {
                return@withContext SemanticSearchAttempt(
                    null,
                    listOf("本地离线语义未参与：${ArchiveEmbeddingRuntime.stateReason(state)}"),
                )
            }
            when (val encoded = ArchiveEmbeddingRuntime.encodeQuery(query, 4000L)) {
                is ArchiveEmbeddingRuntime.EncodeResult.Failure -> SemanticSearchAttempt(
                    null,
                    listOf("本地离线语义未参与：查询编码失败（${encoded.reason}）"),
                )
                is ArchiveEmbeddingRuntime.EncodeResult.Success -> {
                    val qv = encoded.vector
                    var compared = 0
                    val scored = ArrayList<SemanticCandidate>()
                    val byKey = HashMap<String, Pair<ArchiveEntry, String>>(entries.size * 2)
                    val evaluated = HashSet<String>(entries.size * 2)
                    val scoredKeys = HashSet<String>(entries.size * 2)
                    for (e in entries) {
                        val text = documentText(e)
                        if (text.isBlank()) continue
                        val key = ArchiveRrf.keyOf(e)
                        val tag = tagFor(text)
                        byKey[key] = e to tag
                        val vec = synchronized(localLock) {
                            localCache[key]?.takeIf { it.tag == tag }?.vector
                        }
                        if (vec != null) {
                            compared++
                            evaluated += key
                            if (vec.size == qv.size) {
                                val sim = cosine(qv, vec)
                                if (sim >= LOCAL_MIN_COS) {
                                    val norm = normalize(sim, LOCAL_MATCH_FLOOR, LOCAL_MATCH_CEIL)
                                    scored += SemanticCandidate(e, sim, norm, ArchiveSemanticChannel.LOCAL_OFFLINE)
                                    scoredKeys += key
                                }
                            }
                        }
                    }
                    // 内存 LRU 只保留最近的一部分；完整向量在 SQLite 里，逐条流式比对，避免重启后索引丢失。
                    if (evaluated.size < byKey.size) {
                        RecallIndexStore.forEachVector(
                            context,
                            RecallIndexStore.SOURCE_ARCHIVE,
                        ) { id, hash, vector ->
                            if (id in evaluated) return@forEachVector
                            val (entry, tag) = byKey[id] ?: return@forEachVector
                            if (hash != tag || vector.size != qv.size) return@forEachVector
                            evaluated += id
                            compared++
                            if (id in scoredKeys) return@forEachVector
                            val sim = cosine(qv, vector)
                            if (sim < LOCAL_MIN_COS) return@forEachVector
                            val norm = normalize(sim, LOCAL_MATCH_FLOOR, LOCAL_MATCH_CEIL)
                            scored += SemanticCandidate(entry, sim, norm, ArchiveSemanticChannel.LOCAL_OFFLINE)
                            scoredKeys += id
                        }
                    }
                    val missing = byKey.size - evaluated.size
                    if (compared == 0) {
                        // 还没有向量时先让后台自动补建；本次仍走词法。
                        startLocalIndexing(context, entries)
                        return@withContext SemanticSearchAttempt(
                            null,
                            listOf("本地离线语义未参与：索引还没建（0/${entries.size} 条，已开始后台自动补建，也可在往昔页手动重建）"),
                        )
                    }
                    if (missing > 0) startLocalIndexing(context, entries)
                    scored.sortWith(
                        compareByDescending<SemanticCandidate> { it.score }
                            .thenByDescending { it.entry.at }
                            .thenBy { it.entry.id }
                    )
                    val top = scored.take(LOCAL_MAX_DOCS)
                    val localNotes = ArrayList<String>(2)
                    if (missing > 0) {
                        localNotes += "本地索引部分就绪（已索引 $compared/${entries.size} 条，未索引的仅词法可达）"
                    }
                    if (top.isEmpty()) localNotes += "本地语义无命中（余弦均低于 $LOCAL_MIN_COS）"
                    SemanticSearchAttempt(
                        outcome = SemanticSearchOutcome(
                            candidates = top,
                            channel = ArchiveSemanticChannel.LOCAL_OFFLINE,
                            label = "本地离线 bge-small-zh-int8（已比对 $compared 条）",
                            notes = localNotes,
                        ),
                        notes = emptyList(),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SemanticSearchAttempt(null, listOf("本地离线语义异常：${e.message ?: e.javaClass.simpleName}"))
        }
    }

    /** 旧远程 ELWV1 通道：查询向量需服务器换，索引在本地。 */
    suspend fun searchRemote(
        context: Context,
        entries: List<ArchiveEntry>,
        query: String,
        embedUrl: String,
        embedToken: String,
    ): SemanticSearchAttempt = withContext(Dispatchers.IO) {
        val base = embedUrl.trim()
        if (base.isEmpty()) return@withContext SemanticSearchAttempt(null, listOf("语义：未配置远程 embedUrl"))
        try {
            val count = synchronized(ArchiveVectorIndex) {
                ArchiveVectorIndex.ensureLoaded(context)
                if (ArchiveVectorIndex.isReady) ArchiveVectorIndex.count else 0
            }
            if (count <= 0) return@withContext SemanticSearchAttempt(null, listOf("语义：远程向量索引 ELWV1 未载入"))
            val q = ArchiveVectorIndex.embedQuery(base, embedToken, query)
                ?: return@withContext SemanticSearchAttempt(null, listOf("语义：远程查询向量获取失败（网络/服务/配额）"))
            val remoteHits = synchronized(ArchiveVectorIndex) { ArchiveVectorIndex.search(q, REMOTE_CANDIDATES) }
            if (remoteHits.isEmpty()) {
                return@withContext SemanticSearchAttempt(null, listOf("语义：远程向量维度不匹配或索引为空"))
            }
            // 只认允许被搜到的候选（隐私/已归档/时间窗已由调用方过滤）
            val byHash = HashMap<String, ArchiveEntry>(entries.size * 2)
            for (e in entries) byHash.putIfAbsent(ArchiveVectorIndex.hashOf(e.text), e)
            val scored = ArrayList<SemanticCandidate>()
            for ((hash, rawSim) in remoteHits) {
                val e = byHash[hash] ?: continue
                val sim = rawSim.toDouble()
                if (sim < REMOTE_MIN_COS) continue
                scored += SemanticCandidate(e, sim, normalize(sim, REMOTE_MATCH_FLOOR, REMOTE_MATCH_CEIL), ArchiveSemanticChannel.REMOTE_ELWV1)
            }
            // ELWV1 已按相似度降序返回，回填后仍需重排（范围过滤后仍保持序，但显式排序更稳）
            scored.sortWith(
                compareByDescending<SemanticCandidate> { it.score }
                    .thenByDescending { it.entry.at }
                    .thenBy { it.entry.id }
            )
            val top = scored.take(REMOTE_CANDIDATES)
            SemanticSearchAttempt(
                outcome = SemanticSearchOutcome(
                    candidates = top,
                    channel = ArchiveSemanticChannel.REMOTE_ELWV1,
                    label = "远程 ELWV1（索引 $count 条）",
                    notes = if (top.isEmpty()) listOf("远程语义无命中（余弦均低于 $REMOTE_MIN_COS）") else emptyList(),
                ),
                notes = emptyList(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SemanticSearchAttempt(null, listOf("远程语义异常：${e.message ?: e.javaClass.simpleName}"))
        }
    }

    /**
     * 后台建本地语义索引（应用级后台协程，离开页面也继续；CPU 单线程串行编码；已编码且文本未变的条目走缓存跳过）。
     * 只编码内存里的候选，不写盘；进程重启后需重建（模型包本身已持久化）。不自动联网。
     * 返回 false 表示已有任务在跑。进度写进 [localIndexState]。
     */
    fun startLocalIndexing(context: Context, entries: List<ArchiveEntry>): Boolean {
        if (entries.isEmpty()) {
            _localIndexState.value = LocalIndexState(false, 0, 0, "没有可索引的条目")
            return false
        }
        if (!localIndexing.compareAndSet(false, true)) return false
        val app = context.applicationContext
        _localIndexState.value = LocalIndexState(true, 0, entries.size, "正在准备离线模型…")
        indexScope.launch {
            try {
                val result = runLocalIndexing(app, entries) { done, total ->
                    _localIndexState.value = LocalIndexState(
                        running = true,
                        indexed = done,
                        total = total,
                        message = "正在建本地语义索引：$done/$total 条（CPU 单线程，可退出页面）",
                    )
                }
                _localIndexState.value = LocalIndexState(false, result.indexed, result.total, result.message)
            } finally {
                localIndexing.set(false)
            }
        }
        return true
    }

    /** 同步版本（测试/工具用；UI 用 [startLocalIndexing] + [localIndexState]）。调用方负责在 IO 线程调用。 */
    suspend fun refreshLocalIndex(
        context: Context,
        entries: List<ArchiveEntry>,
        onProgress: ((indexed: Int, total: Int) -> Unit)? = null,
    ): LocalIndexRefresh = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) return@withContext LocalIndexRefresh(0, 0, "没有可索引的条目")
        if (!localIndexing.compareAndSet(false, true)) {
            return@withContext LocalIndexRefresh(0, entries.size, "已有一个本地索引任务在跑，等它结束再看。")
        }
        try {
            runLocalIndexing(context.applicationContext, entries, onProgress)
        } finally {
            localIndexing.set(false)
        }
    }

    /** 实际编码循环；调用前必须已占住 [localIndexing]。 */
    private suspend fun runLocalIndexing(
        context: Context,
        entries: List<ArchiveEntry>,
        onProgress: ((indexed: Int, total: Int) -> Unit)?,
    ): LocalIndexRefresh {
        return try {
            ArchiveEmbeddingRuntime.ensureStarted(context)
            val state = ArchiveEmbeddingRuntime.awaitReady(1500L)
            if (state !is ArchiveEmbeddingRuntime.State.Ready) {
                return LocalIndexRefresh(0, entries.size, "离线模型不可用：${ArchiveEmbeddingRuntime.stateReason(state)}")
            }
            var failed = 0
            var firstFailure: String? = null
            for ((index, e) in entries.withIndex()) {
                val text = documentText(e)
                if (text.isNotBlank()) {
                    val key = ArchiveRrf.keyOf(e)
                    val tag = tagFor(text)
                    val cached = synchronized(localLock) { localCache[key]?.tag == tag } ||
                        RecallIndexStore.vectorHash(context, RecallIndexStore.SOURCE_ARCHIVE, key) == tag
                    if (!cached) {
                        when (val r = ArchiveEmbeddingRuntime.encodeDocument(text, 8000L)) {
                            is ArchiveEmbeddingRuntime.EncodeResult.Success -> {
                                val vector = r.vector
                                synchronized(localLock) { localCache[key] = LocalVector(tag, vector) }
                                RecallIndexStore.putVector(
                                    context,
                                    RecallIndexStore.SOURCE_ARCHIVE,
                                    key,
                                    tag,
                                    vector,
                                )
                            }
                            is ArchiveEmbeddingRuntime.EncodeResult.Failure -> {
                                failed++
                                if (firstFailure == null) firstFailure = r.reason
                                // 连续失败说明模型/线程有问题，别把时间耗光
                                if (failed >= 3 && failed * 2 > index + 1) break
                            }
                        }
                    }
                }
                onProgress?.invoke(index + 1, entries.size)
            }
            val indexed = entries.count { e ->
                val t = documentText(e)
                if (t.isBlank()) return@count true
                val key = ArchiveRrf.keyOf(e)
                synchronized(localLock) { localCache[key]?.tag == tagFor(t) } ||
                    RecallIndexStore.vectorHash(context, RecallIndexStore.SOURCE_ARCHIVE, key) == tagFor(t)
            }
            val message = when {
                failed == 0 && indexed >= entries.size -> "本地语义索引已就绪：$indexed/${entries.size} 条"
                indexed >= entries.size -> "本地语义索引已就绪：$indexed/${entries.size} 条（$failed 条失败）"
                failed > 0 -> "本地语义索引未完成：$indexed/${entries.size} 条（失败 $failed 条：${firstFailure ?: "未知原因"}）；已索引部分仍参与语义召回"
                else -> "本地语义索引未完成：$indexed/${entries.size} 条；已索引部分仍参与语义召回"
            }
            LocalIndexRefresh(indexed, entries.size, message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LocalIndexRefresh(0, entries.size, "本地语义索引异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 当前内存里已缓存的本地文档向量数（弹层状态用）。 */
    fun localIndexedCount(): Int = synchronized(localLock) { localCache.size }

    /** 清空本地文档向量（模型被删除/切换时由弹层调用；下次检索会重建）。 */
    fun clearLocalIndex(context: Context? = null) {
        synchronized(localLock) { localCache.clear() }
        if (context != null) {
            runCatching {
                RecallIndexStore.clearSource(context, RecallIndexStore.SOURCE_ARCHIVE)
            }
        }
    }

    /**
     * 语义编码用的文档文本：正文 + 与原话不同的引文 + 标注过的语气 + 工具名。
     * （bge 是通用检索模型，不带指令前缀对文档生效；查询侧加「为这个句子生成表示以用于检索相关文章：」。）
     */
    fun documentText(entry: ArchiveEntry): String {
        val parts = ArrayList<String>(4)
        val text = entry.text.trim()
        if (text.isNotEmpty()) parts += text
        val quote = entry.quoteText.trim()
        if (quote.isNotEmpty() && quote != text && !text.contains(quote)) parts += "原话：$quote"
        val tone = entry.toneLabel.trim()
        if (tone.isNotEmpty() && tone != "未标注") parts += "语气：$tone"
        if (entry.tool.isNotBlank()) parts += "工具：${entry.tool}"
        return parts.joinToString("\n")
    }

    private fun tagFor(documentText: String): String =
        TAG_PREFIX + ArchiveEmbeddingSpec.QUERY_PREFIX + "|" + sha256Hex(documentText)

    private fun normalize(sim: Double, floor: Double, ceil: Double): Double =
        if (ceil <= floor) 0.0 else ((sim - floor) / (ceil - floor)).coerceIn(0.0, 1.0)

    internal fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            dot += x * y
            na += x * x
            nb += y * y
        }
        if (na <= 0.0 || nb <= 0.0) return 0.0
        return dot / (sqrt(na) * sqrt(nb))
    }

    private fun sha256Hex(text: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(d.size * 2)
        d.forEach { b -> sb.append(String.format("%02x", b)) }
        return sb.toString()
    }
}
