package me.rerere.rikkahub.data.archive

import java.util.Locale

/** 语义一路的来源通道。 */
enum class ArchiveSemanticChannel(val label: String) {
    LOCAL_OFFLINE("本地离线 bge-small-zh-v1.5"),
    REMOTE_ELWV1("远程向量 ELWV1"),
}

/** 语义一路的单条候选：score 是原始余弦，normalized 是校准到 0..1 的统一尺度分。 */
data class SemanticCandidate(
    val entry: ArchiveEntry,
    val score: Double,
    val normalized: Double,
    val channel: ArchiveSemanticChannel,
)

/** 语义一路成功产出（可能是空列表）的结果。 */
data class SemanticSearchOutcome(
    val candidates: List<SemanticCandidate>,
    val channel: ArchiveSemanticChannel,
    val label: String,
    val notes: List<String> = emptyList(),
)

/** 语义一路的尝试结果：outcome 为 null 表示这一路没跑成（notes 写原因，词法单独承担排序）。 */
data class SemanticSearchAttempt(
    val outcome: SemanticSearchOutcome?,
    val notes: List<String> = emptyList(),
)

/** 一条结果命中的来源：只被词法命中 / 只被语义命中 / 两路都命中。 */
enum class ArchiveMatchSource(val label: String) {
    LEXICAL("词法 BM25"),
    SEMANTIC("语义余弦"),
    BOTH("词法 + 语义"),
}

/** 结果排序所用分数的类型；前端/工具据此解释分数含义，不把两类分数混着比较。 */
enum class ArchiveScoreType(val label: String) {
    BM25_NORMALIZED("BM25（统一归一化）"),
    RRF("RRF 融合分（k=60，归一化）"),
}

/** 混合召回最终结果：统一排序后每条带来源、分数类型、两路原始分与归一化分。 */
data class ArchiveHit(
    val entry: ArchiveEntry,
    val source: ArchiveMatchSource,
    /** 最终排序分：语义可用时为归一化 RRF 分（0..1），否则为 BM25 归一化分（0..1）。 */
    val score: Double,
    val scoreType: ArchiveScoreType,
    val lexicalScore: Double? = null,
    val lexicalNormalized: Double? = null,
    val semanticScore: Double? = null,
    val semanticNormalized: Double? = null,
    val lexicalRank: Int? = null,
    val semanticRank: Int? = null,
    val matchedTerms: List<String> = emptyList(),
    /** 两路统一尺度后的加权分（0..1）：语义 0.65 + 词法 0.35（缺一路时取另一路），只作 RRF 同分时的次序依据。 */
    val unifiedScore: Double = 0.0,
) {
    /** 工具/界面展示用的紧凑说明：来源、两路分数与分数类型。 */
    fun scoreLabel(): String {
        val sb = StringBuilder("来源 ").append(source.label)
        lexicalScore?.let { sb.append("；BM25 ").append("%.2f".format(Locale.US, it)) }
        semanticScore?.let { sb.append("；余弦 ").append("%.3f".format(Locale.US, it)) }
        sb.append("；分数类型 ").append(scoreType.label).append(" ").append("%.2f".format(Locale.US, score))
        return sb.toString()
    }
}

enum class ArchiveRetrievalMode(val label: String) {
    LEXICAL_ONLY("词法 BM25"),
    HYBRID("词法 BM25 + 语义余弦（统一尺度归一化 + RRF 融合）"),
}

data class ArchiveHybridResult(
    val hits: List<ArchiveHit>,
    val mode: ArchiveRetrievalMode,
    val lexical: LexicalSearchResult,
    val semantic: SemanticSearchOutcome?,
)

/**
 * 往昔两路结果的统一排序。
 *
 *  - 词法：BM25 原始分 → 本次词法候选内按最高分归一到 [0,1]；
 *  - 语义：余弦 → 按通道校准窗归一到 [0,1]（本地 (cos-0.40)/0.32，远程 (cos-0.45)/0.35）；
 *  - 两路都可用：主排序用 RRF `1/(k+lexRank+1) + 1/(k+semRank+1)`（k=60），再除以 `2/(k+1)` 归一到 [0,1]；
 *    同一 RRF 分时用统一尺度分 `0.65*semNorm + 0.35*lexNorm`、再按时间新→旧、id；
 *  - 只有词法：排序分就是归一化 BM25（scoreType=BM25_NORMALIZED），不假装有 RRF；
 *  - 语义一路为空列表（跑成但无命中）：RRF 退化成词法排名，模式仍标 HYBRID（语义确实参与了）；
 *  - 语义一路不可用（outcome=null）：纯词法排序，模式 LEXICAL_ONLY。
 */
object ArchiveHybridRanker {
    const val RRF_K = 60.0
    const val SEMANTIC_WEIGHT = 0.65
    const val LEXICAL_WEIGHT = 0.35

    fun rank(
        lexical: LexicalSearchResult,
        semantic: SemanticSearchOutcome?,
        limit: Int,
        k: Double = RRF_K,
    ): ArchiveHybridResult {
        val safeLimit = limit.coerceAtLeast(1)
        val safeK = if (k > 0.0) k else RRF_K
        val semCandidates = semantic?.candidates.orEmpty()
        if (lexical.hits.isEmpty() && semCandidates.isEmpty()) {
            return ArchiveHybridResult(
                hits = emptyList(),
                mode = if (semantic != null) ArchiveRetrievalMode.HYBRID else ArchiveRetrievalMode.LEXICAL_ONLY,
                lexical = lexical,
                semantic = semantic,
            )
        }

        val lexHits = lexical.hits
        val lexRankByKey = HashMap<String, Int>(lexHits.size * 2)
        lexHits.forEachIndexed { index, hit -> lexRankByKey.putIfAbsent(ArchiveRrf.keyOf(hit.entry), index) }
        val semRankByKey = HashMap<String, Int>(semCandidates.size * 2)
        semCandidates.forEachIndexed { index, hit -> semRankByKey.putIfAbsent(ArchiveRrf.keyOf(hit.entry), index) }

        val entriesByKey = LinkedHashMap<String, ArchiveEntry>()
        lexHits.forEach { entriesByKey.putIfAbsent(ArchiveRrf.keyOf(it.entry), it.entry) }
        semCandidates.forEach { entriesByKey.putIfAbsent(ArchiveRrf.keyOf(it.entry), it.entry) }

        val hybrid = semantic != null
        val maxRrf = 2.0 / (safeK + 1.0)
        val scored = ArrayList<ArchiveHit>(entriesByKey.size)
        for ((key, entry) in entriesByKey) {
            val lexRank = lexRankByKey[key]
            val semRank = semRankByKey[key]
            val lexHit = lexRank?.let { lexHits[it] }
            val semHit = semRank?.let { semCandidates[it] }
            val lexScore = lexHit?.score
            val lexNorm = lexHit?.normalized
            val semScore = semHit?.score
            val semNorm = semHit?.normalized

            val unified = when {
                lexNorm != null && semNorm != null -> SEMANTIC_WEIGHT * semNorm + LEXICAL_WEIGHT * lexNorm
                semNorm != null -> semNorm
                lexNorm != null -> lexNorm
                else -> 0.0
            }
            val source = when {
                lexRank != null && semRank != null -> ArchiveMatchSource.BOTH
                semRank != null -> ArchiveMatchSource.SEMANTIC
                else -> ArchiveMatchSource.LEXICAL
            }
            val scoreType: ArchiveScoreType
            val score: Double
            if (hybrid) {
                var rrf = 0.0
                if (lexRank != null) rrf += 1.0 / (safeK + lexRank + 1.0)
                if (semRank != null) rrf += 1.0 / (safeK + semRank + 1.0)
                score = if (maxRrf > 0.0) (rrf / maxRrf).coerceIn(0.0, 1.0) else 0.0
                scoreType = ArchiveScoreType.RRF
            } else {
                score = (lexNorm ?: 0.0).coerceIn(0.0, 1.0)
                scoreType = ArchiveScoreType.BM25_NORMALIZED
            }
            scored += ArchiveHit(
                entry = entry,
                source = source,
                score = score,
                scoreType = scoreType,
                lexicalScore = lexScore,
                lexicalNormalized = lexNorm,
                semanticScore = semScore,
                semanticNormalized = semNorm,
                lexicalRank = lexRank,
                semanticRank = semRank,
                matchedTerms = lexHit?.matchedTerms.orEmpty(),
                unifiedScore = unified,
            )
        }
        scored.sortWith(
            compareByDescending<ArchiveHit> { it.score }
                .thenByDescending { it.unifiedScore }
                .thenByDescending { it.entry.at }
                .thenBy { it.entry.id }
        )
        return ArchiveHybridResult(
            hits = scored.take(safeLimit),
            mode = if (hybrid) ArchiveRetrievalMode.HYBRID else ArchiveRetrievalMode.LEXICAL_ONLY,
            lexical = lexical,
            semantic = semantic,
        )
    }
}
