package me.rerere.rikkahub.data.localmemory

/**
 * 关键词与语义候选的融合：Reciprocal Rank Fusion（RRF，k=60）。
 *
 * - 两路各自独立排名，只看名次不看原始分数量纲（关键词分与 cosine 不可直接相加）。
 * - 语义路只接受 [minSemanticScore] 以上的候选；cosine 阈值 0.40 是经验起点，
 *   达到阈值但低于阈值不该出现的语义噪声由该参数过滤。
 * - 输出按 fusedScore 降序；同分依次 important、updatedAt 新者、id 升序，保证注入顺序稳定。
 */
object LocalMemoryFusion {
    const val RRF_K = 60
    const val KEYWORD_WEIGHT = 1.0
    const val SEMANTIC_WEIGHT = 0.8
    const val DEFAULT_MIN_SEMANTIC_SCORE = 0.40
    private const val MAX_PER_SOURCE = 50

    fun fuse(
        entries: List<LocalMemoryEntry>,
        keywordHits: List<LocalMemoryKeywordMatch>,
        semanticScores: Map<String, Double>,
        limit: Int = LocalMemoryLimits.RECALL_LIMIT,
        minSemanticScore: Double = DEFAULT_MIN_SEMANTIC_SCORE,
    ): List<LocalMemoryHit> {
        if (limit <= 0) return emptyList()
        val byId = entries.associateBy { it.id }

        val keywordRanked = keywordHits
            .filter { byId.containsKey(it.entry.id) }
            .distinctBy { it.entry.id }
            .take(MAX_PER_SOURCE)
        val keywordRank = keywordRanked.mapIndexed { index, match -> match.entry.id to index + 1 }.toMap()
        val keywordById = keywordRanked.associateBy { it.entry.id }

        val semanticRanked = semanticScores.entries
            .filter { (id, score) -> byId.containsKey(id) && score.isFinite() && score >= minSemanticScore }
            .sortedWith(
                compareByDescending<Map.Entry<String, Double>> { it.value }
                    .thenByDescending { byId[it.key]!!.important }
                    .thenByDescending { byId[it.key]!!.updatedAt }
                    .thenBy { it.key },
            )
            .take(MAX_PER_SOURCE)
        val semanticRank = semanticRanked.mapIndexed { index, item -> item.key to index + 1 }.toMap()

        val orderedIds = LinkedHashSet<String>()
        orderedIds.addAll(keywordRank.keys)
        orderedIds.addAll(semanticRank.keys)

        val hits = ArrayList<LocalMemoryHit>(orderedIds.size)
        for (id in orderedIds) {
            val entry = byId[id] ?: continue
            val keyword = keywordById[id]
            val keywordPosition = keywordRank[id]
            val semanticPosition = semanticRank[id]
            val score = (if (keywordPosition != null) KEYWORD_WEIGHT / (RRF_K + keywordPosition) else 0.0) +
                (if (semanticPosition != null) SEMANTIC_WEIGHT / (RRF_K + semanticPosition) else 0.0)
            val source = when {
                keywordPosition != null && semanticPosition != null -> LocalMemoryMatchSource.KEYWORD_AND_SEMANTIC
                keywordPosition != null -> LocalMemoryMatchSource.KEYWORD
                else -> LocalMemoryMatchSource.SEMANTIC
            }
            hits.add(
                LocalMemoryHit(
                    entry = entry,
                    source = source,
                    keywordScore = keyword?.score ?: 0.0,
                    matchedTerms = keyword?.matchedTerms ?: 0,
                    semanticScore = semanticScores[id] ?: 0.0,
                    fusedScore = score,
                ),
            )
        }
        return hits
            .sortedWith(
                compareByDescending<LocalMemoryHit> { it.fusedScore }
                    .thenByDescending { it.entry.important }
                    .thenByDescending { it.entry.updatedAt }
                    .thenBy { it.entry.id },
            )
            .take(limit)
    }
}
