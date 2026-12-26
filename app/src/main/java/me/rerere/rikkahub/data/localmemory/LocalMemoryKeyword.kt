package me.rerere.rikkahub.data.localmemory

import java.util.Locale

/** 关键词命中；[matchedTerms] 为命中的不同词项数（= Orbis 的 matches，用于判断是否“命中多次”）。 */
data class LocalMemoryKeywordMatch(
    val entry: LocalMemoryEntry,
    val score: Double,
    val matchedTerms: Int,
)

/**
 * 本地关键词召回（零依赖、离线可用；CJK 用二元组、拉丁用单词，标签加权最高）。
 * 不依赖 Android / 嵌入模型，模型缺失或超时时的回退路径与“关键词模式”共用此实现。
 */
object LocalMemoryKeyword {
    const val TAG_WEIGHT = 4.0
    const val SUMMARY_WEIGHT = 2.0
    const val CONTENT_WEIGHT = 1.5
    const val PHRASE_WEIGHT = 2.0
    const val REPEAT_WEIGHT = 0.25

    private const val MAX_OCCURRENCES = 3
    private const val MAX_TOKENS = 24
    private const val MAX_PHRASE_CODEPOINTS = 40

    private val ASCII_WORD = Regex("[a-z0-9_]{2,}")
    private val CJK_RUN = Regex("[\\u3400-\\u4dbf\\u4e00-\\u9fff\\uf900-\\ufaff]+")

    private val STOP_WORDS = setOf(
        "the", "and", "for", "you", "are", "was", "were", "with", "this", "that", "from",
        "have", "has", "had", "not", "but", "what", "how", "why", "when", "where", "who",
        "will", "would", "can", "could", "should", "about", "into", "out", "too", "very",
        "just", "then", "than", "they", "them", "their", "there", "here", "its", "don't",
        "did", "does", "do", "is", "am", "be", "been", "being", "of", "to", "in", "on",
        "at", "by", "as", "or", "if", "my", "me", "i", "we", "us", "our", "your", "his",
        "her", "he", "she", "a", "an", "so", "no", "yes", "ok", "okay", "please", "hi",
        "hello",
    )

    private val STOP_BIGRAMS = setOf(
        "什么", "怎么", "怎样", "为什", "可以", "能不", "不能", "不要", "不是", "没有",
        "一个", "这个", "那个", "这些", "那些", "我们", "你们", "他们", "她们", "自己",
        "觉得", "知道", "现在", "今天", "昨天", "明天", "时候", "如果", "但是", "因为",
        "所以", "然后", "还是", "或者", "而且", "已经", "可能", "应该", "需要", "一下",
        "一些", "这样", "那样", "这里", "那里", "哪里", "吗呢", "了吗", "的呢", "是吧",
        "好的", "谢谢", "请问", "帮我", "告诉", "记得", "想起", "关于", "对于", "以及",
        "还有", "就是", "只是", "我会", "你想", "我想", "你说", "我说", "好吗", "行吗",
        "是啊", "对的", "嗯嗯",
    )

    /** 纯虚词：整词命中时跳过；两个字符都是虚词的二元组跳过（避免“的/了”噪声）。 */
    private const val FUNCTION_CHARS =
        "的了吗呢吧啊呀哦嗯哈我你他她它是就在有不也都和与及或而但很太更最还再又才把被让给对向从到上下里中内外前后左右这那哪谁什么怎为以于之其所着过地得啦嘛呗"

    /**
     * 抽取查询词项：拉丁/数字单词（≥2）+ CJK 二元组（单字查询保留该字）。
     * 保持出现顺序并去重，最多 24 个。
     */
    fun queryTokens(query: String): List<String> {
        val q = query.lowercase(Locale.ROOT)
        val out = LinkedHashSet<String>()
        ASCII_WORD.findAll(q).forEach { match ->
            val token = match.value
            if (token !in STOP_WORDS) out.add(token)
        }
        CJK_RUN.findAll(q).forEach { match ->
            val run = match.value
            if (run.length == 1) {
                if (run[0] !in FUNCTION_CHARS) out.add(run)
            } else {
                for (i in 0 until run.length - 1) {
                    val bigram = run.substring(i, i + 2)
                    if (bigram in STOP_BIGRAMS) continue
                    if (bigram[0] in FUNCTION_CHARS && bigram[1] in FUNCTION_CHARS) continue
                    out.add(bigram)
                }
            }
        }
        return out.take(MAX_TOKENS)
    }

    private fun tagHits(tag: String, token: String): Boolean {
        if (tag.isEmpty() || token.isEmpty()) return false
        if (tag.contains(token)) return true
        if (tag == token) return true
        // 反向包含只对 CJK 标签开放，避免 "ai" 命中 "said" 这类拉丁误报
        return tag.any { it.code > 0x2E7F } && token.contains(tag)
    }

    private fun occurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var index = haystack.indexOf(needle)
        while (index >= 0 && count < MAX_OCCURRENCES) {
            count++
            index = haystack.indexOf(needle, index + needle.length)
        }
        return count
    }

    private fun buildHaystack(entry: LocalMemoryEntry): String = buildString {
        append(entry.content.lowercase(Locale.ROOT))
        append('\n')
        append(entry.summary.lowercase(Locale.ROOT))
        entry.tags.forEach { tag ->
            append('\n')
            append(tag.lowercase(Locale.ROOT))
        }
    }

    /** 查询在条目（正文+摘要+标签）中命中的不同词项数；供测试与外部核对使用。 */
    fun matchedTerms(query: String, entry: LocalMemoryEntry): Int {
        val q = LocalMemoryText.collapseWhitespace(query).lowercase(Locale.ROOT)
        if (q.isEmpty()) return 0
        val haystack = buildHaystack(entry)
        return queryTokens(q).count { haystack.contains(it) }
    }

    /**
     * 打分并排序：标签 4.0 / 摘要 2.0 / 正文 1.5 / 完整短语 2.0 / 正文重复出现额外 +0.25×次数(≤3)。
     * 同分依次按：命中词数、important、updatedAt 新者、id 升序（结果稳定）。
     */
    fun rank(query: String, entries: List<LocalMemoryEntry>, limit: Int = 50): List<LocalMemoryKeywordMatch> {
        val q = LocalMemoryText.collapseWhitespace(query).lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        val tokens = queryTokens(q)
        val phrase = q.takeIf {
            LocalMemoryText.codepointLength(it) in 2..MAX_PHRASE_CODEPOINTS
        }
        val matches = ArrayList<LocalMemoryKeywordMatch>()
        for (entry in entries) {
            val content = entry.content.lowercase(Locale.ROOT)
            val summary = entry.summary.lowercase(Locale.ROOT)
            val tags = entry.tags.map { it.lowercase(Locale.ROOT) }
            var score = 0.0
            var matched = 0
            for (token in tokens) {
                var hit = false
                if (tags.any { tagHits(it, token) }) {
                    score += TAG_WEIGHT
                    hit = true
                }
                if (summary.contains(token)) {
                    score += SUMMARY_WEIGHT
                    hit = true
                }
                if (content.contains(token)) {
                    score += CONTENT_WEIGHT
                    hit = true
                    val count = occurrences(content, token)
                    if (count > 1) score += REPEAT_WEIGHT * count
                }
                if (hit) matched++
            }
            if (phrase != null) {
                val phraseHit = content.contains(phrase) ||
                    summary.contains(phrase) ||
                    tags.any { it.contains(phrase) || tagHits(it, phrase) }
                if (phraseHit) score += PHRASE_WEIGHT
            }
            if (score > 0.0 && matched > 0) {
                matches.add(LocalMemoryKeywordMatch(entry = entry, score = score, matchedTerms = matched))
            }
        }
        return matches
            .sortedWith(
                compareByDescending<LocalMemoryKeywordMatch> { it.score }
                    .thenByDescending { it.matchedTerms }
                    .thenByDescending { it.entry.important }
                    .thenByDescending { it.entry.updatedAt }
                    .thenBy { it.entry.id },
            )
            .take(limit.coerceAtLeast(1))
    }
}
