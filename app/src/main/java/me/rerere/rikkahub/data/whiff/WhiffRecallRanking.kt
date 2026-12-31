package me.rerere.rikkahub.data.whiff

import me.rerere.rikkahub.data.continuity.ContinuityMemoryFormat
import java.security.MessageDigest
import java.util.Locale

/**
 * 本机 Continuity 记忆库里的一条候选（由 WhiffRecallSources 读出，纯数据，方便离线测试）。
 */
data class WhiffContinuityCandidate(
    val id: Long,
    val layer: String,
    val content: String,
    val summary: String = "",
    val tags: List<String> = emptyList(),
    val happenedAt: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val keywordScore: Double = 0.0,
    val semanticScore: Double = 0.0,
)

/** 真正浮现的一条本机记忆，带日期和层，供 [WhiffPlanner] 统一格式化。 */
data class WhiffContinuityHit(
    val id: Long,
    val layer: String,
    val content: String,
    val date: String = "",
    val summary: String = "",
    val tags: List<String> = emptyList(),
    val score: Double = 0.0,
)

/** 真正浮现的一条重逢档案旧对话，带档案名与时间。 */
data class WhiffReunionHit(
    val archiveId: String,
    val archiveTitle: String,
    val messageId: Long,
    val seq: Int,
    val role: String,
    val date: String = "",
    val content: String,
    val score: Double = 0.0,
)

/**
 * whiff 新来源（Continuity 共享记忆库、重逢档案旧对话）的纯逻辑：
 * 词面相关性、排序、去重、冷却 key。不碰 Android，也不调用模型，可被 JVM 单测直接引用。
 *
 * 相关性不靠“语义前排全收”：至少有一个有信息量的查询词真正出现在候选里才放行；
 * 只有通用弱词命中时，需要同时命中两个以上词。语义相似只作为额外加分，且要有较高门槛。
 */
object WhiffRecallRanking {
    internal const val MIN_SEMANTIC_SCORE = 0.55
    internal const val MIN_CONTENT_CHARS = 4
    private const val MIN_DEDUPE_CHARS = 10
    private const val MAX_KEYWORDS = 4

    private val CJK_RUN = Regex("[\\u4e00-\\u9fff]+")
    private val WORD_RUN = Regex("[a-zA-Z0-9_]{3,}")
    private val WHITESPACE = Regex("\\s+")
    private val CONTENT_NOISE = Regex("[\\s\\p{P}\\p{S}]+")

    /** 删掉后仍会让两句话误匹配的常见虚词/对话套话（按最长优先从查询里切开）。 */
    private val STOP_PHRASES = setOf(
        "为什么", "还记得", "那时候", "这个时候", "那个时候", "一个人", "怎么样",
        "什么", "怎么", "这个", "那个", "一个", "不是", "没有", "可以", "现在", "今天", "明天", "昨天",
        "有点", "因为", "所以", "但是", "然后", "还是", "就是", "只是", "已经", "我们", "你们", "他们",
        "自己", "知道", "记得", "觉得", "时候", "这样", "那样", "如果", "真的", "其实", "可能", "应该",
        "不会", "不能", "不要", "一点", "一下", "有些", "哪里", "这里", "那里", "刚才", "之前", "之后",
        "起来", "出来", "回来", "过去", "事情", "问题", "感觉", "心情", "那年", "那天", "那时", "当时",
        "以前", "以后", "后来", "宝宝", "小深", "诉诉",
    )

    /** 单字虚词/语气词：切句用，不作为检索词；避免“你还/还记/得那”这种跨词二元组。 */
    private val FUNCTION_CHARS = "的了着过吗呢啊吧呀啦哦嘛么我你他她它是在有就也都还又很太真不没要会能把被给和跟与对向从到这那个一嗯哦喂哈嘿唉"

    /** 单独命中这些词说明不了什么；只有弱词时至少要命中两个不同词才放行。 */
    private val WEAK_TOKENS = setOf(
        "喜欢", "想要", "希望", "需要", "告诉", "回答", "看到", "听到", "发现", "准备", "决定",
        "开始", "结束", "一直", "一起", "非常", "特别", "比较", "东西", "地方", "时间", "样子",
        "办法", "原因", "结果", "大家", "别人", "所有", "很多", "许多", "每个", "好像", "似乎",
    )

    private val STOP_TOKENS = STOP_PHRASES + setOf(
        "你还", "还记", "得那", "年海", "天天", "气很", "很好", "一些", "一样", "这种", "那种",
        "这时", "不会", "不能", "不要", "可能", "应该", "觉得", "感觉",
    )

    private data class LexicalMatch(val matched: Set<String>, val score: Double)

    /**
     * 从查询里抽出有信息量的检索词。
     *
     * CJK 连续段先切掉常见虚词/套话和单字虚词，再在剩余片段里取二元组（英文/数字取 3 字母以上整词）。
     * 这样“你还记得那年海边吗”只留下“海边”，不会拿“你还”“还记”去乱撞；
     * 只有单个实词（如“猫”）的短查询会回退成单字词，避免完全搜不到。
     */
    fun relevanceTokens(query: String): Set<String> {
        val flat = flatten(query).lowercase(Locale.ROOT)
        if (flat.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        CJK_RUN.findAll(flat).forEach { match ->
            for (segment in splitCjk(match.value)) {
                if (segment.length < 2) continue
                for (i in 0 until segment.length - 1) {
                    val token = segment.substring(i, i + 2)
                    if (token !in STOP_TOKENS) out += token
                }
            }
        }
        WORD_RUN.findAll(flat).forEach { match ->
            val token = match.value
            if (token !in STOP_TOKENS) out += token
        }
        if (out.isEmpty() && flat.length <= 4) {
            // 单字/纯语气查询的回退：只取不是虚词的实字，最多两个。
            val chars = flat.filter {
                it in '\u4e00'..'\u9fff' && it.toString() !in FUNCTION_CHARS && it.toString() !in STOP_TOKENS
            }
            if (chars.isNotEmpty()) out += chars.take(2).map { it.toString() }
        }
        return out
    }

    private fun splitCjk(run: String): List<String> {
        val segments = ArrayList<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) {
                segments += current.toString()
                current.clear()
            }
        }
        var i = 0
        while (i < run.length) {
            var matchedStop = false
            for (len in minOf(4, run.length - i) downTo 2) {
                if (run.substring(i, i + len) in STOP_PHRASES) {
                    flush()
                    i += len
                    matchedStop = true
                    break
                }
            }
            if (matchedStop) continue
            val ch = run[i]
            if (ch.toString() in FUNCTION_CHARS) {
                flush()
            } else {
                current.append(ch)
            }
            i += 1
        }
        flush()
        return segments
    }

    /** 搜查关键词：优先有信息量的实词，再按长度/出现顺序，最多 [MAX_KEYWORDS] 个。 */
    fun searchKeywords(query: String, max: Int = MAX_KEYWORDS): List<String> {
        val tokens = relevanceTokens(query).toList()
        if (tokens.isEmpty() || max <= 0) return emptyList()
        val indexed = tokens.withIndex().associate { it.value to it.index }
        return tokens.sortedWith(
            compareByDescending<String> { it !in WEAK_TOKENS }
                .thenByDescending { it.length }
                .thenBy { indexed[it] ?: Int.MAX_VALUE }
        ).take(max.coerceAtMost(MAX_KEYWORDS))
    }

    private fun lexicalMatch(query: String, text: String): LexicalMatch? {
        val tokens = relevanceTokens(query)
        if (tokens.isEmpty()) return null
        val haystack = normalizeSearch(text)
        if (haystack.isEmpty()) return null
        val matched = tokens.filter { haystack.contains(it) }
        if (matched.isEmpty()) return null
        val strong = matched.filter { it !in WEAK_TOKENS }
        // 只有一个通用弱词（比如“喜欢”）不算相关；至少两个不同词命中才放行。
        if (strong.isEmpty() && matched.size < 2) return null
        val coverage = matched.size.toDouble() / tokens.size
        val density = matched.size.toDouble() / minOf(tokens.size, 4).toDouble()
        val score = 0.65 * coverage + 0.35 * density
        return LexicalMatch(matched.toSet(), score)
    }

    /**
     * 给本机记忆打分、过滤弱命中、按正文去重并按相关度取前 [limit] 条。
     * 语义分只接受 >= [MIN_SEMANTIC_SCORE] 的高相似；没有词面命中的纯语义项分数低于任何词面命中。
     */
    fun rankContinuity(
        query: String,
        candidates: List<WhiffContinuityCandidate>,
        limit: Int = 3,
    ): List<WhiffContinuityHit> {
        if (query.isBlank() || candidates.isEmpty() || limit <= 0) return emptyList()
        val maxKeyword = candidates.maxOfOrNull { it.keywordScore.coerceAtLeast(0.0) } ?: 0.0
        val picked = LinkedHashMap<String, Pair<WhiffContinuityHit, Double>>()
        for (candidate in candidates) {
            val content = flatten(candidate.content).ifEmpty { flatten(candidate.summary) }
            if (content.isEmpty()) continue
            val searchText = buildString {
                append(candidate.summary).append(' ')
                append(candidate.content).append(' ')
                append(candidate.tags.joinToString(" "))
            }
            val match = lexicalMatch(query, searchText)
            val semantic = candidate.semanticScore
                .takeIf { it.isFinite() && it >= MIN_SEMANTIC_SCORE } ?: 0.0
            if (match == null && semantic <= 0.0) continue
            // 词面分 0.65*覆盖率 + 0.35*密度；关键词倒排只作同文档内外的次级加分；
            // 纯语义项压在词面命中之下，避免“向量前排但没一个字相关”的记录挤掉真正相关的旧事。
            val score = if (match != null) {
                val keywordNorm = if (maxKeyword > 0.0) {
                    (candidate.keywordScore.coerceAtLeast(0.0) / maxKeyword).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
                0.55 * match.score + 0.25 * keywordNorm + 0.35 * semantic
            } else {
                0.45 * semantic
            }
            val date = flatten(candidate.happenedAt).take(24)
                .ifEmpty { if (candidate.createdAt > 0L) ContinuityMemoryFormat.formatDate(candidate.createdAt) else "" }
            val key = contentKey(content)
            val hit = WhiffContinuityHit(
                id = candidate.id,
                layer = candidate.layer,
                content = content,
                date = date,
                summary = flatten(candidate.summary),
                tags = candidate.tags,
                score = score,
            )
            // 同一段正文只留分数最高的那条；同分保留先来的（调用方按稳定顺序传入）。
            val previous = picked[key]
            if (previous == null || score > previous.second) {
                picked[key] = hit to score
            }
        }
        return picked.values
            .sortedWith(
                compareByDescending<Pair<WhiffContinuityHit, Double>> { it.second }
                    .thenByDescending { it.first.id }
            )
            .take(limit)
            .map { it.first }
    }

    /**
     * 给重逢档案旧对话打分、过滤弱命中与当前会话最近几轮/请求已有内容重复的条目，
     * 按正文去重并取前 [limit] 条。旧对话只认词面命中（没有语义分）；对话双方助手/用户角色都可以。
     */
    fun rankReunion(
        query: String,
        candidates: List<WhiffReunionHit>,
        limit: Int = 3,
        excludeTexts: List<String> = emptyList(),
        alreadyInContext: String = "",
    ): List<WhiffReunionHit> {
        if (query.isBlank() || candidates.isEmpty() || limit <= 0) return emptyList()
        val excluded = excludeTexts.map(::contentKey).filter { it.isNotEmpty() }
        // alreadyInContext 带换行/标点；候选侧用 contentKey 折叠，这里也必须同样折叠才比得上。
        val existingNorm = contentKey(alreadyInContext)
        val picked = LinkedHashMap<String, Pair<WhiffReunionHit, Double>>()
        for (candidate in candidates) {
            val role = candidate.role.trim().lowercase(Locale.ROOT)
            if (role != "user" && role != "assistant") continue
            val content = flatten(candidate.content)
            if (content.length < MIN_CONTENT_CHARS) continue
            val norm = contentKey(content)
            if (norm.isEmpty()) continue
            if (excluded.any { it == norm || (it.length > norm.length && it.contains(norm)) }) continue
            if (alreadyKnownNorm(norm, existingNorm)) continue
            val match = lexicalMatch(query, content) ?: continue
            val key = norm
            val previous = picked[key]
            if (previous != null && previous.second >= match.score) continue
            val date = flatten(candidate.date).take(24)
            picked[key] = candidate.copy(date = date, score = match.score) to match.score
        }
        return picked.values
            .sortedWith(
                compareByDescending<Pair<WhiffReunionHit, Double>> { it.second }
                    .thenByDescending { it.first.date }
                    .thenByDescending { it.first.messageId }
            )
            .take(limit)
            .map { it.first }
    }

    fun filterCoolingContinuity(
        hits: List<WhiffContinuityHit>,
        coolingKeys: Set<String>,
    ): List<WhiffContinuityHit> = hits.filterNot {
        continuityCooldownKey(it) in coolingKeys || continuityTextCooldownKey(it.content) in coolingKeys
    }

    fun filterCoolingReunion(
        hits: List<WhiffReunionHit>,
        coolingKeys: Set<String>,
    ): List<WhiffReunionHit> = hits.filterNot {
        reunionCooldownKey(it) in coolingKeys || reunionTextCooldownKey(it.content) in coolingKeys
    }

    /** 本机记忆条目的稳定身份：记忆 id 不随正文编辑改变；再加正文 key 防止同文换 id 重复浮现。 */
    fun continuityCooldownKey(hit: WhiffContinuityHit): String = "continuity:${hit.id}"

    fun continuityTextCooldownKey(content: String): String = "continuity-text:${shortHash(contentKey(content))}"

    /** 旧对话条目身份：档案 + 原序号 + 正文 hash，导入/重新打开档案后仍然稳定。 */
    fun reunionCooldownKey(hit: WhiffReunionHit): String =
        "reunion:${hit.archiveId.trim()}:${hit.seq}:${shortHash(contentKey(hit.content))}"

    fun reunionTextCooldownKey(content: String): String = "reunion-text:${shortHash(contentKey(content))}"

    internal fun isWeakToken(token: String): Boolean = token in WEAK_TOKENS

    private fun alreadyKnownNorm(norm: String, existingNorm: String): Boolean {
        if (existingNorm.isEmpty() || norm.length < MIN_DEDUPE_CHARS) return false
        return existingNorm.contains(norm)
    }

    private fun flatten(text: String): String = text.replace(WHITESPACE, " ").trim()

    /** 用于相关性匹配：保留空格但统一小写。 */
    private fun normalizeSearch(text: String): String = flatten(text).lowercase(Locale.ROOT)

    /** 用于去重/冷却：折叠空白、统一小写、去掉标点符号，避免只差一个逗号就当成两条。 */
    internal fun contentKey(text: String): String =
        flatten(text).lowercase(Locale.ROOT).replace(CONTENT_NOISE, "")

    private fun shortHash(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }
}
