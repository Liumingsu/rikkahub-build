package me.rerere.rikkahub.data.archive

/**
 * 往昔的混合召回：关键词一路用本地 BM25 打分，语义一路用向量相似度，
 * 两路结果按 RRF（Reciprocal Rank Fusion）融合：score(d) = Σ 1 / (k + rank)。
 *
 * 只依赖两路的排序，不要求分数尺度一致；语义那一路为空时，融合结果等价于纯关键词排序。
 * 往昔是 JSON 存储（不是 SQLite），所以关键词这一路是在内存里做的 BM25，而不是 FTS5。
 */
object ArchiveRrf {
    const val DEFAULT_K = 60.0
    private const val BM25_K1 = 1.2
    private const val BM25_B = 0.75
    private val SPLIT = Regex("[\\s,，。、;；/|]+")

    /** 把查询切成词：按空白和中英文标点切；查询本身是一个词时就是整词匹配。 */
    fun tokenize(query: String): List<String> =
        query.lowercase().split(SPLIT).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** 本地 BM25：返回得分 > 0 的前 [limit] 条，分数相同按时间新的在前。 */
    fun bm25(entries: List<ArchiveEntry>, query: String, limit: Int): List<ArchiveEntry> {
        if (entries.isEmpty() || limit <= 0) return emptyList()
        val terms = tokenize(query)
        if (terms.isEmpty()) return emptyList()
        val lower = entries.map { it.text.lowercase() }
        val n = lower.size
        val avgLen = lower.sumOf { it.length }.toDouble() / n.toDouble()
        val df = terms.associateWith { term -> lower.count { it.contains(term) } }

        val scored = entries.mapIndexed { index, entry ->
            val doc = lower[index]
            val docLen = doc.length.toDouble()
            var score = 0.0
            terms.forEach { term ->
                val tf = countOccurrences(doc, term)
                if (tf > 0) {
                    val docFreq = df[term] ?: 0
                    val idf = kotlin.math.ln(1.0 + (n - docFreq + 0.5) / (docFreq + 0.5))
                    val denom = tf + BM25_K1 * (1.0 - BM25_B + BM25_B * docLen / maxOf(avgLen, 1.0))
                    score += idf * (tf * (BM25_K1 + 1.0)) / denom
                }
            }
            entry to score
        }
        return scored
            .filter { it.second > 0.0 }
            .sortedWith(
                compareByDescending<Pair<ArchiveEntry, Double>> { it.second }
                    .thenByDescending { it.first.at }
            )
            .take(limit)
            .map { it.first }
    }

    /** RRF 融合：keyword 与 semantic 都按排名（0 开始）计分，重复条目分数相加，返回按融合分降序。 */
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

    private fun keyOf(entry: ArchiveEntry): String =
        if (entry.id.isNotBlank()) {
            entry.id
        } else {
            "${entry.sessionId}|${entry.at}|${entry.text.hashCode()}"
        }

    private fun countOccurrences(text: String, term: String): Int {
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
