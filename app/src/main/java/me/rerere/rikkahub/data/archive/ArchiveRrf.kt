package me.rerere.rikkahub.data.archive

/**
 * 往昔的混合召回基础件：
 *  - 词法一路：中文词典词法 BM25（ArchiveRrf.lexicalSearch），词典不可用时无缝回退旧的空白/标点 BM25（bm25）；
 *  - 语义一路：向量余弦（本地离线 bge-small-zh 或远程 ELWV1），见 ArchiveSemanticSearch；
 *  - 融合：ArchiveHybridRanker 做统一尺度归一化 + RRF；本文件保留原 RRF fuse 供旧调用/回归对照。
 *
 * 往昔是 JSON 存储（不是 SQLite），所以关键词一路是在内存里做的 BM25，而不是 FTS5。
 */
object ArchiveRrf {
    const val DEFAULT_K = 60.0
    const val BM25_K1 = 1.2
    const val BM25_B = 0.75
    private val SPLIT = Regex("[\\s,，。、;；/|]+")

    /** 把查询切成词：按空白和中英文标点切；查询本身是一个词时就是整词匹配（旧语义，保留作回退）。 */
    fun tokenize(query: String): List<String> =
        query.lowercase().split(SPLIT).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /**
     * 旧版 BM25（空白/标点切词）：词典或词法层不可用时走这里，行为与改造前逐行一致。
     * 返回得分 > 0 的前 [limit] 条，分数相同按时间新的在前。
     */
    fun bm25(entries: List<ArchiveEntry>, query: String, limit: Int): List<ArchiveEntry> =
        legacySearch(entries, query, limit).hits.map { it.entry }

    /**
     * 词法检索（suspend 之前的纯计算；调用方先 ChineseLexicon.ensureLoaded）。
     *
     * 词典已加载：中文词典切词（人名/地名/专名加权、双字词保留、未登录词 bigram 兜底）+ 已知关键短语，
     * 用 BM25（tf 饱和 + 文档长度归一化 + idf）打分，查询词权重来自词法层（实体 2.0 / 三字词 1.2 / 双字词 1.0 /
     * 未登录 bigram 0.5 / 单字 0.15），命中的词随结果返回。
     * 词典未加载：自动回退 [legacySearch]，并保留原有 BM25 分数与排序（分析口径写进 analysis）。
     */
    fun lexicalSearch(
        entries: List<ArchiveEntry>,
        query: String,
        limit: Int,
        phraseIndex: LexPhraseIndex = LexPhraseIndex.EMPTY,
    ): LexicalSearchResult {
        val label = ChineseLexicon.label()
        if (entries.isEmpty() || limit <= 0 || query.isBlank()) {
            return LexicalSearchResult(emptyList(), lexiconUsed = ChineseLexicon.isLoaded, analysis = label, candidateCount = entries.size)
        }
        if (!ChineseLexicon.isLoaded) return legacySearch(entries, query, limit)
        return lexiconSearch(entries, query, limit, phraseIndex, label)
    }

    private fun lexiconSearch(
        entries: List<ArchiveEntry>,
        query: String,
        limit: Int,
        phraseIndex: LexPhraseIndex,
        label: String,
    ): LexicalSearchResult {
        val raw = ChineseLexicon.analyze(query, phraseIndex)
        if (raw.isEmpty()) {
            return LexicalSearchResult(emptyList(), lexiconUsed = true, analysis = label, candidateCount = entries.size)
        }
        // 停用词只在有实词时过滤；单字/弱 bigram 只在没有任何更强词时保留
        val base = raw.filter { it.text !in ChineseLexicon.STOPWORDS }.ifEmpty { raw }
        val strong = base.filter { it.weight >= 0.3 }
        val chosen = strong.ifEmpty { base }

        val qWeights = LinkedHashMap<String, Double>()
        for (t in chosen) {
            val prev = qWeights[t.text]
            if (prev == null || t.weight > prev) qWeights[t.text] = t.weight
        }
        if (qWeights.isEmpty()) {
            return LexicalSearchResult(emptyList(), lexiconUsed = true, analysis = label, candidateCount = entries.size)
        }

        // 文档侧词频：词典切词 + 已知短语 + 未登录 bigram
        val docs = ArrayList<HashMap<String, Int>>(entries.size)
        val docLens = IntArray(entries.size)
        var totalLen = 0L
        for ((idx, e) in entries.withIndex()) {
            val tokens = ChineseLexicon.analyze(searchText(e), phraseIndex)
            val counts = HashMap<String, Int>(tokens.size * 2 + 1)
            for (t in tokens) counts.merge(t.text, 1) { a, b -> a + b }
            docs += counts
            docLens[idx] = tokens.size
            totalLen += tokens.size
        }
        val n = entries.size
        val avgLen = if (totalLen > 0L) totalLen.toDouble() / n.toDouble() else 1.0
        val df = HashMap<String, Int>(qWeights.size * 2)
        for (term in qWeights.keys) {
            var c = 0
            for (counts in docs) if (counts.containsKey(term)) c++
            df[term] = c
        }

        val scored = ArrayList<LexicalHit>()
        for ((idx, entry) in entries.withIndex()) {
            val counts = docs[idx]
            if (counts.isEmpty()) continue
            val docLen = docLens[idx].toDouble()
            var score = 0.0
            val matched = ArrayList<String>(minOf(qWeights.size, 6))
            for ((term, qWeight) in qWeights) {
                val tf = counts[term] ?: continue
                val docFreq = df[term] ?: 0
                val idf = kotlin.math.ln(1.0 + (n - docFreq + 0.5) / (docFreq + 0.5))
                val denom = tf + BM25_K1 * (1.0 - BM25_B + BM25_B * docLen / maxOf(avgLen, 1.0))
                score += qWeight * idf * (tf * (BM25_K1 + 1.0)) / denom
                matched += term
            }
            if (score > 0.0) scored += LexicalHit(entry, score, 0.0, matched)
        }
        scored.sortWith(
            compareByDescending<LexicalHit> { it.score }
                .thenByDescending { it.entry.at }
                .thenBy { it.entry.id }
        )
        val top = scored.take(limit)
        val maxScore = top.firstOrNull()?.score ?: 0.0
        val hits = if (maxScore > 0.0) {
            top.map { it.copy(normalized = (it.score / maxScore).coerceIn(0.0, 1.0)) }
        } else {
            top
        }
        return LexicalSearchResult(
            hits = hits,
            lexiconUsed = true,
            analysis = label,
            candidateCount = n,
            termCount = qWeights.size,
        )
    }

    /** 旧版 BM25 的完整实现（带命中的词），只在词典不可用时使用；分数口径与原实现一致。 */
    private fun legacySearch(entries: List<ArchiveEntry>, query: String, limit: Int): LexicalSearchResult {
        val label = ChineseLexicon.label()
        if (entries.isEmpty() || limit <= 0) {
            return LexicalSearchResult(emptyList(), lexiconUsed = false, analysis = label, candidateCount = entries.size)
        }
        val terms = tokenize(query)
        if (terms.isEmpty()) {
            return LexicalSearchResult(emptyList(), lexiconUsed = false, analysis = label, candidateCount = entries.size, termCount = 0)
        }
        val lower = entries.map { it.text.lowercase() }
        val n = lower.size
        val avgLen = lower.sumOf { it.length }.toDouble() / n.toDouble()
        val df = terms.associateWith { term -> lower.count { it.contains(term) } }

        val scored = ArrayList<LexicalHit>(n)
        entries.forEachIndexed { index, entry ->
            val doc = lower[index]
            val docLen = doc.length.toDouble()
            var score = 0.0
            val matched = ArrayList<String>()
            terms.forEach { term ->
                val tf = countOccurrences(doc, term)
                if (tf > 0) {
                    val docFreq = df[term] ?: 0
                    val idf = kotlin.math.ln(1.0 + (n - docFreq + 0.5) / (docFreq + 0.5))
                    val denom = tf + BM25_K1 * (1.0 - BM25_B + BM25_B * docLen / maxOf(avgLen, 1.0))
                    score += idf * (tf * (BM25_K1 + 1.0)) / denom
                    matched += term
                }
            }
            if (score > 0.0) scored += LexicalHit(entry, score, 0.0, matched)
        }
        scored.sortWith(
            compareByDescending<LexicalHit> { it.score }
                .thenByDescending { it.entry.at }
        )
        val top = scored.take(limit)
        val maxScore = top.firstOrNull()?.score ?: 0.0
        val hits = if (maxScore > 0.0) {
            top.map { it.copy(normalized = (it.score / maxScore).coerceIn(0.0, 1.0)) }
        } else {
            top
        }
        return LexicalSearchResult(
            hits = hits,
            lexiconUsed = false,
            analysis = label,
            candidateCount = n,
            termCount = terms.size,
        )
    }

    /**
     * 词法文档文本：正文 + 与原话不同的用户原话/引文。
     * 让「她还记得我当时说过的原话」这种查询也能词法命中，同时结果里的 quote/originalTime 不变。
     */
    fun searchText(entry: ArchiveEntry): String {
        val text = entry.text.trim()
        val quote = entry.quoteText.trim()
        return if (quote.isNotEmpty() && quote != text && !text.contains(quote)) {
            if (text.isEmpty()) quote else "$text\n原话：$quote"
        } else {
            text
        }
    }

    /** RRF 融合（旧版，保留供回归对照）：keyword 与 semantic 都按排名（0 开始）计分，重复条目分数相加，按融合分降序。 */
    fun fuse(
        keyword: List<ArchiveEntry>,
        semantic: List<ArchiveEntry>,
        k: Double = DEFAULT_K,
    ): List<ArchiveEntry> {
        if (keyword.isEmpty() && semantic.isEmpty()) return emptyList()
        val safeK = if (k > 0.0) k else DEFAULT_K
        val scores = LinkedHashMap<String, Double>()
        val byKey = LinkedHashMap<String, ArchiveEntry>()
        keyword.forEachIndexed { index, entry ->
            val key = keyOf(entry)
            scores[key] = (scores[key] ?: 0.0) + 1.0 / (safeK + index + 1)
            byKey.putIfAbsent(key, entry)
        }
        semantic.forEachIndexed { index, entry ->
            val key = keyOf(entry)
            scores[key] = (scores[key] ?: 0.0) + 1.0 / (safeK + index + 1)
            byKey.putIfAbsent(key, entry)
        }
        return scores.entries
            .sortedByDescending { it.value }
            .mapNotNull { byKey[it.key] }
    }

    internal fun keyOf(entry: ArchiveEntry): String =
        if (entry.id.isNotBlank()) {
            entry.id
        } else {
            "${entry.sessionId}|${entry.at}|${entry.text.hashCode()}"
        }

    internal fun countOccurrences(text: String, term: String): Int {
        if (term.isEmpty()) return 0
        var count = 0
        var from = 0
        while (from <= text.length - term.length) {
            val index = text.indexOf(term, from)
            if (index < 0) break
            count++
            from = index + term.length
        }
        return count
    }
}

/** 词法一路的单条命中：score 为原始 BM25 分，normalized 为本次候选内按最高分归一到 0..1 的值。 */
data class LexicalHit(
    val entry: ArchiveEntry,
    val score: Double,
    val normalized: Double,
    val matchedTerms: List<String> = emptyList(),
)

/** 词法检索结果 + 口径（是否用上词典、命中词数、候选数）。 */
data class LexicalSearchResult(
    val hits: List<LexicalHit>,
    val lexiconUsed: Boolean,
    val analysis: String,
    val candidateCount: Int,
    val termCount: Int = 0,
) {
    val isLegacyFallback: Boolean get() = !lexiconUsed
}
