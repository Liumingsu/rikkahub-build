package me.rerere.rikkahub.data.recall

import android.content.Context
import kotlin.uuid.Uuid
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.LexicalSearchResult
import me.rerere.rikkahub.data.archive.ArchiveRrf
import me.rerere.rikkahub.data.archive.ArchiveSemanticSearch
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.archive.ArchiveSummaryStore
import me.rerere.rikkahub.data.archive.ChineseLexicon
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingSpec
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.heartbeat.HeartbeatArchiveStore
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadPlanner
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadStore
import me.rerere.rikkahub.data.localmemory.LocalMemoryHit
import me.rerere.rikkahub.data.localmemory.LocalMemoryRecall
import me.rerere.rikkahub.data.privacy.PrivacyStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 统一召回层：把往昔整理摘要、心跳通读摘要、旧心跳原文汇总成可检索资料。
 * 原文仍放在各自原来的 JSON 里，本层只保存检索文档和可重建的向量索引。
 */
object UnifiedRecall {
    private const val TAG = "UnifiedRecall"
    private const val RRF_K = 60.0
    private const val SEMANTIC_WEIGHT = 0.8
    private const val KEYWORD_WEIGHT = 1.0
    private const val LOCAL_MEMORY_WEIGHT = 0.9
    private const val LOCAL_MEMORY_LIMIT = 8
    private const val AUTO_LIMIT = 6
    private const val AUTO_MAX_CHARS = 1_900
    private const val AUTO_PER_ITEM = 430
    private const val LEXICAL_POOL = 60

    const val SOURCE_ARCHIVE_ORIGINAL = "archive_original"
    const val SOURCE_ARCHIVE_SUMMARY = "archive_summary"
    const val SOURCE_HEARTBEAT_ROUND = "heartbeat_round"
    const val SOURCE_HEARTBEAT_FINAL = "heartbeat_final"
    const val SOURCE_HEARTBEAT_RECORD = "heartbeat_record"
    const val SOURCE_LOCAL_MEMORY = "local_memory"

    private val SOURCES = listOf(
        SOURCE_ARCHIVE_ORIGINAL,
        SOURCE_ARCHIVE_SUMMARY,
        SOURCE_HEARTBEAT_ROUND,
        SOURCE_HEARTBEAT_FINAL,
        SOURCE_HEARTBEAT_RECORD,
        SOURCE_LOCAL_MEMORY,
    )

    /** 只有这四类资料由本层落盘；往昔原文与本机记忆分别在原库维护向量。 */
    private val INDEX_SOURCES = listOf(
        SOURCE_ARCHIVE_SUMMARY,
        SOURCE_HEARTBEAT_ROUND,
        SOURCE_HEARTBEAT_FINAL,
        SOURCE_HEARTBEAT_RECORD,
    )

    data class Hit(
        val doc: RecallDoc,
        val score: Double = 0.0,
        val lexicalScore: Double? = null,
        val semanticScore: Double? = null,
        val lexicalRank: Int? = null,
        val semanticRank: Int? = null,
    ) {
        val sourceLabel: String get() = labelFor(doc.source)
    }

    data class Result(
        val hits: List<Hit>,
        val semanticUsed: Boolean,
        val notes: List<String>,
    )

    private data class Cached(val fingerprint: String, val docs: List<RecallDoc>)

    private val docsLock = Any()
    private var cached: Cached? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var indexJob: Job? = null

    fun labelFor(source: String): String = when (source) {
        SOURCE_ARCHIVE_ORIGINAL -> "往昔原文"
        SOURCE_ARCHIVE_SUMMARY -> "往昔摘要"
        SOURCE_HEARTBEAT_ROUND -> "心跳通读·分段摘要"
        SOURCE_HEARTBEAT_FINAL -> "心跳通读·总摘要"
        SOURCE_HEARTBEAT_RECORD -> "旧日心跳"
        SOURCE_LOCAL_MEMORY -> "本机记忆"
        else -> "旧日记录"
    }

    private fun files(context: Context): List<File> {
        val root = context.applicationContext.filesDir
        return listOf(
            File(root, "archive/summaries.json"),
            File(root, "heartbeat/self_read.json"),
            File(root, "heartbeat/records.json"),
        )
    }

    /** 汇总所有来源；只在底层文件真的变化时重新解析 JSON。 */
    fun allDocs(context: Context, assistantId: Uuid? = null): List<RecallDoc> {
        val fs = files(context)
        val fingerprint = fs.joinToString("|") { "${it.length()}:${it.lastModified()}" }
        synchronized(docsLock) {
            cached?.let { if (it.fingerprint == fingerprint) return it.docs }
        }
        val docs = buildDocs(context, assistantId)
        synchronized(docsLock) { cached = Cached(fingerprint, docs) }
        return docs
    }

    private fun buildDocs(context: Context, assistantId: Uuid?): List<RecallDoc> {
        val out = ArrayList<RecallDoc>(64)

        val summaries = runCatching { assistantId?.let { ArchiveSummaryStore.load(context, it).summaries }.orEmpty() }.getOrElse {
            Log.w(TAG, "读取往昔摘要失败", it); emptyList()
        }
        for (s in summaries) {
            if (s.summary.isBlank()) continue
            val title = s.sessionTitle.trim().ifBlank { "未命名的一页往昔" }
            out += RecallDoc(
                id = "as:${s.id}",
                source = SOURCE_ARCHIVE_SUMMARY,
                sessionId = s.sessionId,
                ts = s.toAt.takeIf { it > 0L } ?: s.createdAt,
                title = "$title · ${s.sourceLabel}第${s.round}轮",
                text = "往昔整理摘要（${s.sourceLabel} · 第${s.round}轮）：$title\n${s.summary.trim()}",
            )
        }

        val recallSettings = runCatching {
            org.koin.core.context.GlobalContext.get()
                .get<me.rerere.rikkahub.data.datastore.SettingsStore>().settingsFlow.value
        }.getOrNull()
        val recallAssistantId = recallSettings?.assistants?.firstOrNull { it.id == recallSettings.assistantId }?.id
        val selfRead = recallAssistantId?.let { id -> runCatching { HeartbeatSelfReadStore.load(context, id) }.getOrNull() }
        if (selfRead != null) {
            for (r in selfRead.rounds) {
                if (r.summary.isBlank()) continue
                out += RecallDoc(
                    id = "hsr:${r.round}",
                    source = SOURCE_HEARTBEAT_ROUND,
                    ts = r.toAt.takeIf { it > 0L } ?: r.createdAt,
                    title = "心跳通读 · 第${r.round}段",
                    text = "先生从头读自己时留下的第${r.round}段摘要：\n${r.summary.trim()}",
                )
            }
            if (selfRead.finalSummary.isNotBlank()) {
                out += RecallDoc(
                    id = "hsf",
                    source = SOURCE_HEARTBEAT_FINAL,
                    ts = selfRead.finalSummaryAt.takeIf { it > 0L } ?: selfRead.updatedAt,
                    title = "心跳通读 · 总摘要",
                    text = "先生读完全部往昔与旧心跳后写下的总摘要：\n${selfRead.finalSummary.trim()}",
                )
            }
        }

        val heartbeats = recallAssistantId?.let { id ->
            runCatching { HeartbeatArchiveStore.load(context, id) }.getOrElse { error ->
                Log.w(TAG, "读取心跳记录失败", error)
                emptyList()
            }
        } ?: emptyList()
        for (h in heartbeats) {
            val readable = runCatching { HeartbeatSelfReadPlanner.readableHeartbeat(h) }.getOrNull()
                ?: h.text
            if (readable.isBlank()) continue
            val id = h.id.ifBlank { "${h.date}-${h.index}" }
            val date = if (h.dateEstimated) "${h.dateLabel}（日期为推算）" else h.dateLabel
            out += RecallDoc(
                id = "hb:$id",
                source = SOURCE_HEARTBEAT_RECORD,
                ts = runCatching { HeartbeatSelfReadPlanner.heartbeatAt(h.date) }.getOrDefault(0L),
                title = "自己醒来的那一刻 · $date",
                text = "旧日心跳 · $date\n$readable",
            )
        }
        return out
    }

    /** 同步重建文档目录，并启动后台补向量。返回资料总数。 */
    fun rebuildIndex(context: Context): Int {
        val docs = allDocs(context)
        for (source in INDEX_SOURCES) {
            RecallIndexStore.replaceSourceDocs(context, source, docs.filter { it.source == source })
        }
        startIndexing(context, docs)
        return docs.size
    }

    private fun startIndexing(context: Context, docs: List<RecallDoc>): Boolean {
        synchronized(this) {
            if (indexJob?.isActive == true) return false
            indexJob = scope.launch {
                val app = context.applicationContext
                ArchiveEmbeddingRuntime.ensureStarted(app)
                for (doc in docs) {
                    val text = documentText(doc)
                    if (text.isBlank()) continue
                    val tag = tagFor(text)
                    if (RecallIndexStore.vectorHash(app, doc.source, doc.id) == tag) continue
                    when (val r = ArchiveEmbeddingRuntime.encodeDocument(text, 8000L)) {
                        is ArchiveEmbeddingRuntime.EncodeResult.Success ->
                            RecallIndexStore.putVector(app, doc.source, doc.id, tag, r.vector)
                        is ArchiveEmbeddingRuntime.EncodeResult.Failure -> {
                            Log.i(TAG, "统一召回索引到 ${doc.source}/${doc.id} 暂停：${r.reason}")
                            return@launch
                        }
                    }
                }
            }
        }
        return true
    }

    private fun documentText(doc: RecallDoc): String =
        buildString {
            if (doc.title.isNotBlank()) append(doc.title.trim()).append('\n')
            append(doc.text.trim())
        }

    private fun tagFor(text: String): String =
        "v1|" + ArchiveEmbeddingSpec.QUERY_PREFIX + "|" + RecallIndexStore.hashOf(text)

    private fun cosine(a: FloatArray, b: FloatArray): Double {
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
        return dot / kotlin.math.sqrt(na * nb)
    }

    /**
     * 中文关键词（ArchiveRrf 词典 BM25）+ 本地 bge-small-zh 语义余弦，RRF 融合。
     * 这两个权重只在统一召回内部用，和往昔页的排序互不影响。
     */
    suspend fun search(
        context: Context,
        query: String,
        limit: Int = 8,
        assistantId: String? = null,
        includeLocalMemory: Boolean = true,
        includeHeartbeatFinal: Boolean = true,
        allowedSources: Set<String>? = null,
    ): Result {
        val q = query.trim()
        if (q.isBlank() || limit <= 0) return Result(emptyList(), false, emptyList())
        val privacy = runCatching { PrivacyStore.load(context) }.getOrNull()
        val targetAssistantId = assistantId?.let { runCatching { Uuid.parse(it) }.getOrNull() }
        val docs = allDocs(context, targetAssistantId).filter {
            (allowedSources == null || it.source in allowedSources) &&
                (includeHeartbeatFinal || it.source != SOURCE_HEARTBEAT_FINAL) &&
                (it.source != SOURCE_ARCHIVE_SUMMARY || privacy == null ||
                    !PrivacyStore.isPrivateChat(privacy, it.sessionId))
        }
        val hasArchiveOriginal = allowedSources == null || SOURCE_ARCHIVE_ORIGINAL in allowedSources
        val hasLocal = includeLocalMemory && !assistantId.isNullOrBlank() &&
            (allowedSources == null || SOURCE_LOCAL_MEMORY in allowedSources)
        if (docs.isEmpty() && !hasArchiveOriginal && !hasLocal) {
            return Result(emptyList(), false, listOf("还没有可召回的摘要或心跳"))
        }

        runCatching { ChineseLexicon.ensureLoaded(context) }

        data class Acc(
            val doc: RecallDoc,
            var fused: Double = 0.0,
            var lexicalScore: Double? = null,
            var semanticScore: Double? = null,
            var lexicalRank: Int? = null,
            var semanticRank: Int? = null,
        )

        val acc = LinkedHashMap<String, Acc>()
        val notes = ArrayList<String>()
        fun accFor(doc: RecallDoc): Acc = acc.getOrPut(doc.id) { Acc(doc) }

        // ① 往昔摘要、心跳通读摘要、旧心跳：词法 + 落盘语义向量
        val entries = docs.map {
            ArchiveEntry(id = it.id, sessionId = it.source, at = it.ts, kind = "text", text = it.text)
        }
        val byId = docs.associateBy { it.id }
        val lexResult = runCatching {
            ArchiveRrf.lexicalSearch(entries, q, LEXICAL_POOL)
        }.getOrElse { LexicalSearchResult(emptyList(), false, "词法检索失败", 0) }
        lexResult.hits.take(LEXICAL_POOL).forEachIndexed { i, h ->
            val d = byId[h.entry.id] ?: return@forEachIndexed
            val a = accFor(d)
            a.lexicalRank = i + 1
            a.lexicalScore = h.score
            a.fused += KEYWORD_WEIGHT / (RRF_K + i + 1)
        }

        var summarySemanticUsed = false
        val rawSem = ArrayList<Pair<String, Double>>()
        runCatching {
            ArchiveEmbeddingRuntime.ensureStarted(context)
            when (val enc = ArchiveEmbeddingRuntime.encodeQuery(q)) {
                is ArchiveEmbeddingRuntime.EncodeResult.Success -> {
                    val qv = enc.vector
                    val docTags = docs.associate { it.id to it.source to tagFor(documentText(it)) }
                    val seen = HashSet<String>()
                    for (source in INDEX_SOURCES) {
                        RecallIndexStore.forEachVector(context, source) { id, hash, vec ->
                            val doc = byId[id] ?: return@forEachVector
                            if (doc.source != source) return@forEachVector
                            if (docTags[id to source] != hash) return@forEachVector
                            if (!seen.add(id)) return@forEachVector
                            val sim = cosine(qv, vec)
                            if (sim >= ArchiveSemanticSearch.LOCAL_MIN_COS) rawSem += id to sim
                        }
                    }
                    summarySemanticUsed = true
                }
                is ArchiveEmbeddingRuntime.EncodeResult.Failure -> {
                    notes += "本机语义检索未参与：${enc.reason}"
                }
            }
        }.onFailure { notes += "本机语义检索未参与：${it.message ?: "未知原因"}" }
        if (summarySemanticUsed) {
            rawSem.sortByDescending { it.second }
            rawSem.take(LEXICAL_POOL).forEachIndexed { i, p ->
                val d = byId[p.first] ?: return@forEachIndexed
                val a = accFor(d)
                a.semanticRank = i + 1
                a.semanticScore = p.second
                a.fused += SEMANTIC_WEIGHT / (RRF_K + i + 1)
            }
            var missingVectors = 0
            for (doc in docs) {
                if (RecallIndexStore.vectorHash(context, doc.source, doc.id) != tagFor(documentText(doc))) missingVectors++
            }
            if (missingVectors > 0) {
                startIndexing(context, docs)
                notes += "还有 $missingVectors 条未建本地向量，已开始后台补建"
            }
        }

        // ② 往昔对话原文：复用往昔自己的 BM25 + 落盘 bge-small 向量，只在非私密、未归档的条目里找。
        var archiveSemanticUsed = false
        val archiveEntries = assistantId?.let { runCatching { ArchiveStore.load(context, it) }.getOrNull()?.entries }.orEmpty()
            .filter {
                !it.archived && it.text.isNotBlank() &&
                    (privacy == null || !PrivacyStore.isPrivateChat(privacy, it.sessionId))
            }
        if (hasArchiveOriginal && archiveEntries.isNotEmpty()) {
            val archiveById = HashMap<String, RecallDoc>(archiveEntries.size * 2)
            fun archiveDoc(entry: ArchiveEntry): RecallDoc {
                val id = "ao:${entry.id}"
                return archiveById.getOrPut(id) {
                    val who = if (entry.kind == "user") "诉诉" else "先生"
                    val body = entry.text.trim()
                    RecallDoc(
                        id = id,
                        source = SOURCE_ARCHIVE_ORIGINAL,
                        ts = entry.at,
                        title = "往昔原文 · $who · ${parseDate(entry.at)}",
                        text = if (body.length > 6_000) body.take(6_000) else body,
                    )
                }
            }

            val archiveLex = runCatching {
                ArchiveRrf.lexicalSearch(archiveEntries, q, LEXICAL_POOL)
            }.getOrElse { LexicalSearchResult(emptyList(), false, "往昔词法检索失败", 0) }
            archiveLex.hits.take(LEXICAL_POOL).forEachIndexed { i, h ->
                val a = accFor(archiveDoc(h.entry))
                a.lexicalRank = i + 1
                a.lexicalScore = h.score
                a.fused += KEYWORD_WEIGHT / (RRF_K + i + 1)
            }

            val archiveSem = runCatching {
                ArchiveSemanticSearch.search(context, archiveEntries, q, "", "")
            }.getOrNull()
            archiveSem?.notes?.take(2)?.let { notes += it }
            val outcome = archiveSem?.outcome
            if (outcome != null) {
                archiveSemanticUsed = true
                outcome.candidates.take(LEXICAL_POOL).forEachIndexed { i, c ->
                    val a = accFor(archiveDoc(c.entry))
                    a.semanticRank = i + 1
                    a.semanticScore = c.score
                    a.fused += SEMANTIC_WEIGHT / (RRF_K + i + 1)
                }
            }
        }

        // ③ 当前助手的本机记忆：只调 LocalMemoryRecall（它自己排除私密条目和私密会话来源）。
        if (hasLocal) {
            val localOutcome = runCatching {
                withTimeoutOrNull(1_500) {
                    LocalMemoryRecall.recall(
                        context = context,
                        assistantId = assistantId,
                        query = q,
                        limit = LOCAL_MEMORY_LIMIT,
                    )
                }
            }.getOrNull()
            localOutcome?.semanticFallbackReason?.takeIf { it.isNotBlank() }?.let {
                notes += "本机记忆语义未参与：$it"
            }
            localOutcome?.hits.orEmpty().forEachIndexed { i, hit: LocalMemoryHit ->
                val entry = hit.entry
                val a = accFor(
                    RecallDoc(
                        id = "lm:${entry.id}",
                        source = SOURCE_LOCAL_MEMORY,
                        assistantId = entry.assistantId,
                        ts = if (entry.updatedAt > 0L) entry.updatedAt else entry.createdAt,
                        title = "本机记忆",
                        text = entry.content.trim(),
                    )
                )
                a.semanticRank = i + 1
                a.semanticScore = hit.fusedScore
                a.fused += LOCAL_MEMORY_WEIGHT / (RRF_K + i + 1)
            }
        }

        val scored = acc.values.map { a ->
            Hit(
                doc = a.doc,
                score = a.fused,
                lexicalScore = a.lexicalScore,
                semanticScore = a.semanticScore,
                lexicalRank = a.lexicalRank,
                semanticRank = a.semanticRank,
            )
        }.sortedWith(
            compareByDescending<Hit> { it.score }
                .thenByDescending { it.semanticScore ?: 0.0 }
                .thenByDescending { it.lexicalScore ?: 0.0 }
                .thenByDescending { it.doc.ts }
        )
        return Result(scored.take(limit), summarySemanticUsed || archiveSemanticUsed, notes)
    }

    private fun parseDate(ms: Long): String =
        if (ms <= 0L) "时间不详" else SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(ms))

    /**
     * 给模型看的自动浮现块。带来源和日期，并限制篇幅，不让某一类资料把上下文席占完。
     */
    fun buildBlock(result: Result, maxItems: Int = AUTO_LIMIT): String {
        val picked = ArrayList<Hit>()
        val usedChars = IntArray(1) { 0 }
        // 先保证每个类别至少露一次面，再按总排序补足。
        for (source in SOURCES) {
            if (picked.size >= maxItems) break
            val first = result.hits.firstOrNull { it.doc.source == source && it !in picked } ?: continue
            picked += first
            usedChars[0] += first.doc.text.length.coerceAtMost(AUTO_PER_ITEM)
        }
        for (h in result.hits) {
            if (picked.size >= maxItems) break
            if (h !in picked) {
                picked += h
                usedChars[0] += h.doc.text.length.coerceAtMost(AUTO_PER_ITEM)
            }
        }
        if (picked.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("【可以想起来的旧日记录】\n")
        sb.append("下面是从往昔摘要、先生的心跳摘要和旧日心跳里，按当前话题自动找出的零散记录。只在确实相关时自然想起；不相关就忽略，不确定就承认不记得。\n")
        for (h in picked) {
            val left = AUTO_MAX_CHARS - sb.length
            if (left < 80) break
            val body = h.doc.text.trim()
                .replace(Regex("\\s+"), " ")
                .take(AUTO_PER_ITEM.coerceAtMost(left - 60))
            sb.append("\n- [${h.sourceLabel} · ${parseDate(h.doc.ts)}] ${h.doc.title}：$body")
        }
        return sb.toString().trim()
    }
}
