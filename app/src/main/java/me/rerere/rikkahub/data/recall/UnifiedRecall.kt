package me.rerere.rikkahub.data.recall

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.LexicalSearchResult
import me.rerere.rikkahub.data.archive.ArchiveRrf
import me.rerere.rikkahub.data.archive.ArchiveSemanticSearch
import me.rerere.rikkahub.data.archive.ArchiveSummaryStore
import me.rerere.rikkahub.data.archive.ChineseLexicon
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingSpec
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.heartbeat.HeartbeatArchiveStore
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadPlanner
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadStore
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
    private const val AUTO_LIMIT = 6
    private const val AUTO_MAX_CHARS = 1_900
    private const val AUTO_PER_ITEM = 430
    private const val LEXICAL_POOL = 60

    const val SOURCE_ARCHIVE_SUMMARY = "archive_summary"
    const val SOURCE_HEARTBEAT_ROUND = "heartbeat_round"
    const val SOURCE_HEARTBEAT_FINAL = "heartbeat_final"
    const val SOURCE_HEARTBEAT_RECORD = "heartbeat_record"

    private val SOURCES = listOf(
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
        SOURCE_ARCHIVE_SUMMARY -> "往昔摘要"
        SOURCE_HEARTBEAT_ROUND -> "心跳通读·分段摘要"
        SOURCE_HEARTBEAT_FINAL -> "心跳通读·总摘要"
        SOURCE_HEARTBEAT_RECORD -> "旧日心跳"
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
    fun allDocs(context: Context): List<RecallDoc> {
        val fs = files(context)
        val fingerprint = fs.joinToString("|") { "${it.length()}:${it.lastModified()}" }
        synchronized(docsLock) {
            cached?.let { if (it.fingerprint == fingerprint) return it.docs }
        }
        val docs = buildDocs(context)
        synchronized(docsLock) { cached = Cached(fingerprint, docs) }
        return docs
    }

    private fun buildDocs(context: Context): List<RecallDoc> {
        val out = ArrayList<RecallDoc>(64)

        val summaries = runCatching { ArchiveSummaryStore.load(context).summaries }.getOrElse {
            Log.w(TAG, "读取往昔摘要失败", it); emptyList()
        }
        for (s in summaries) {
            if (s.summary.isBlank()) continue
            val title = s.sessionTitle.trim().ifBlank { "未命名的一页往昔" }
            out += RecallDoc(
                id = "as:${s.id}",
                source = SOURCE_ARCHIVE_SUMMARY,
                ts = s.toAt.takeIf { it > 0L } ?: s.createdAt,
                title = "$title · ${s.sourceLabel}第${s.round}轮",
                text = "往昔整理摘要（${s.sourceLabel} · 第${s.round}轮）：$title\n${s.summary.trim()}",
            )
        }

        val selfRead = runCatching { HeartbeatSelfReadStore.load(context) }.getOrNull()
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

        val heartbeats = runCatching { HeartbeatArchiveStore.load(context) }.getOrElse {
            Log.w(TAG, "读取心跳记录失败", it); emptyList()
        }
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
        for (source in SOURCES) {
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
    suspend fun search(context: Context, query: String, limit: Int = 8): Result {
        val q = query.trim()
        if (q.isBlank() || limit <= 0) return Result(emptyList(), false, emptyList())
        val docs = allDocs(context)
        if (docs.isEmpty()) return Result(emptyList(), false, listOf("还没有可召回的摘要、心跳或往昔资料"))

        runCatching { ChineseLexicon.ensureLoaded(context) }
        val entries = docs.map {
            ArchiveEntry(id = it.id, sessionId = it.source, at = it.ts, kind = "text", text = it.text)
        }
        val byId = docs.associateBy { it.id }
        val lexResult = runCatching {
            ArchiveRrf.lexicalSearch(entries, q, LEXICAL_POOL)
        }.getOrElse { LexicalSearchResult(emptyList(), false, "词法检索失败", 0) }
        val lexHits = lexResult.hits.take(LEXICAL_POOL)
        val lexRank = HashMap<String, Int>()
        val lexScore = HashMap<String, Double>()
        lexHits.forEachIndexed { i, h ->
            lexRank[h.entry.id] = i + 1
            lexScore[h.entry.id] = h.score
        }

        val semRank = HashMap<String, Int>()
        val semScore = HashMap<String, Double>()
        val notes = ArrayList<String>()
        var semanticUsed = false
        val rawSem = ArrayList<Pair<String, Double>>()
        runCatching {
            ArchiveEmbeddingRuntime.ensureStarted(context)
            when (val enc = ArchiveEmbeddingRuntime.encodeQuery(q)) {
                is ArchiveEmbeddingRuntime.EncodeResult.Success -> {
                    val qv = enc.vector
                    val docTags = docs.associate { it.id to it.source to tagFor(documentText(it)) }
                    val seen = HashSet<String>()
                    for (source in SOURCES) {
                        RecallIndexStore.forEachVector(context, source) { id, hash, vec ->
                            val doc = byId[id] ?: return@forEachVector
                            if (doc.source != source) return@forEachVector
                            if (docTags[id to source] != hash) return@forEachVector
                            if (!seen.add(id)) return@forEachVector
                            val sim = cosine(qv, vec)
                            if (sim >= ArchiveSemanticSearch.LOCAL_MIN_COS) rawSem += id to sim
                        }
                    }
                    semanticUsed = true
                }
                is ArchiveEmbeddingRuntime.EncodeResult.Failure -> {
                    notes += "本机语义检索未参与：${enc.reason}"
                }
            }
        }.onFailure { notes += "本机语义检索未参与：${it.message ?: "未知原因"}" }
        if (semanticUsed) {
            rawSem.sortByDescending { it.second }
            rawSem.take(LEXICAL_POOL).forEachIndexed { i, p ->
                semRank[p.first] = i + 1
                semScore[p.first] = p.second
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

        val candidates = LinkedHashSet<String>()
        candidates.addAll(lexRank.keys)
        candidates.addAll(semRank.keys)
        val scored = candidates.mapNotNull { id ->
            val doc = byId[id] ?: return@mapNotNull null
            val lr = lexRank[id]
            val sr = semRank[id]
            var fused = 0.0
            if (lr != null) fused += KEYWORD_WEIGHT / (RRF_K + lr)
            if (sr != null) fused += SEMANTIC_WEIGHT / (RRF_K + sr)
            Hit(
                doc = doc,
                score = fused,
                lexicalScore = lexScore[id],
                semanticScore = semScore[id],
                lexicalRank = lr,
                semanticRank = sr,
            )
        }.sortedWith(
            compareByDescending<Hit> { it.score }
                .thenByDescending { it.semanticScore ?: 0.0 }
                .thenByDescending { it.lexicalScore ?: 0.0 }
                .thenByDescending { it.doc.ts }
        )
        return Result(scored.take(limit), semanticUsed, notes)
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
