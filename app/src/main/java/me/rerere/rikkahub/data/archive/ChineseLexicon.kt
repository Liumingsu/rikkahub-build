package me.rerere.rikkahub.data.archive

import android.content.Context
import java.io.FileNotFoundException
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 词法单元类型（人名/地名/专名来自 jieba 词典词性，短语来自已知标题/实体，其余为普通词）。 */
enum class LexKind(val label: String) {
    PERSON("人名"),
    PLACE("地名"),
    ENTITY("专名"),
    PHRASE("关键短语"),
    WORD("词"),
}

data class LexToken(val text: String, val kind: LexKind, val weight: Double)

/** 已知短语的首字索引（按长度降序），一次构建供多次分词复用。 */
class LexPhraseIndex internal constructor(internal val byFirstChar: Map<Char, List<String>>) {
    val size: Int get() = byFirstChar.values.sumOf { it.size }

    companion object {
        val EMPTY = LexPhraseIndex(emptyMap())
    }
}

/**
 * 往昔中文词法分析层（无状态、纯本地）。
 *
 * 词典来源：Orbis-3.0.8 自带的 jieba 词典 `app/src/main/assets/simple_dict/jieba.dict.utf8`
 * （348,982 行，含词性、词频）。`tools/embedding/build_lexicon.py` 离线裁剪成
 * `assets/archive-lexicon/jieba-lexicon.tsv.gz`（82,914 词 ≈ 496 KB）：
 *  - 人名/地名/机构/专名（词性前缀 nr、ns、nt、nz，词频 ≥ 5）全保留，用来识别人名/地名/书名；
 *  - 其余多字词按词频取前 40,000，用来保证常见词的双字/多字切分与关键短语；
 *  - 单字按词频取前 1,500，只作兜底证据。
 *
 * 对词典未收录的新名字（如「陆昭」「林晚」「阿澈」）用两条保守启发式：
 *  - 常见姓氏 + 非虚词第二字 → 视作人名，bigram 加权；
 *  - 「阿/小/老」+ 非虚词 → 视作昵称。
 * 同时输出重叠 bigram 兜底，保证未登录双字词也能命中。
 *
 * 词典缺失/损坏时 [isLoaded] 为 false，调用方回退到旧的空白/标点分词 BM25（ArchiveRrf.bm25）。
 */
object ChineseLexicon {
    private const val ASSET = "archive-lexicon/jieba-lexicon.tsv.gz"
    private const val MAX_WORD_CHARS = 8
    private const val PHRASE_WEIGHT = 2.0
    private const val SURNAME_WEIGHT = 1.4
    private const val NICKNAME_WEIGHT = 1.5
    private const val BIGRAM_WEIGHT = 0.5
    private const val SINGLE_WEIGHT = 0.15

    private data class LexEntry(val freq: Int, val pos: String)

    private val loadMutex = Mutex()

    @Volatile
    private var entries: Map<String, LexEntry>? = null

    @Volatile
    private var loadFailure: String? = null

    @Volatile
    private var entryCount: Int = 0

    @Volatile
    private var lexiconVersion: String = ""

    val isLoaded: Boolean get() = entries != null

    /** 词典加载失败原因；null 表示未失败（可能尚未加载）。 */
    val loadError: String? get() = loadFailure

    val wordCount: Int get() = entryCount

    val version: String get() = lexiconVersion

    /** 一次 IO 加载；失败只记录原因，不抛出，后续调用直接回退传统分词。 */
    suspend fun ensureLoaded(context: Context) {
        if (entries != null || loadFailure != null) return
        loadMutex.withLock {
            if (entries != null || loadFailure != null) return
            withContext(Dispatchers.IO) {
                try {
                    val map = HashMap<String, LexEntry>(100_000)
                    var count = 0
                    var header = ""
                    context.applicationContext.assets.open(ASSET).use { raw ->
                        GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).use { reader ->
                            var line: String? = reader.readLine()
                            while (line != null) {
                                if (line.startsWith("#")) {
                                    if (line.contains("elowen-archive-lexicon") || line.contains("entries:")) header = line.trim()
                                } else if (line.isNotEmpty()) {
                                    val p = line.split('\t')
                                    if (p.size >= 3) {
                                        val word = p[0]
                                        if (word.length >= 2) {
                                            val freq = p[1].toIntOrNull() ?: 1
                                            map[word] = LexEntry(freq, p[2])
                                            count++
                                        }
                                    }
                                }
                                line = reader.readLine()
                            }
                        }
                    }
                    if (count < 1_000) throw IllegalStateException("词典条目过少（$count）")
                    lexiconVersion = header
                    entryCount = count
                    entries = map
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    loadFailure = when (t) {
                        is FileNotFoundException -> "词典资产缺失"
                        else -> t.message?.takeIf { it.isNotBlank() } ?: "词典资产不可读"
                    }
                }
            }
        }
    }

    /** 结果说明里的词法口径。 */
    fun label(): String = if (isLoaded) {
        "中文词典词法（jieba 词典 $entryCount 词）"
    } else {
        "空白/标点分词（传统回退${loadFailure?.let { "：$it" } ?: ""}）"
    }

    /** 把已知短语（标题、实体名等）编成首字索引；短语小写、去重、限长 2..24。 */
    fun phraseIndex(phrases: Collection<String>): LexPhraseIndex {
        if (phrases.isEmpty()) return LexPhraseIndex.EMPTY
        val normalized = LinkedHashSet<String>()
        for (p in phrases) {
            val s = p.trim().lowercase(Locale.ROOT)
            if (s.length in 2..24 && s.none { it == '\n' || it == '\t' || it == '\r' }) normalized += s
        }
        if (normalized.isEmpty()) return LexPhraseIndex.EMPTY
        val byFirst = normalized.groupBy { it[0] }
            .mapValues { (_, v) -> v.sortedWith(compareByDescending<String> { it.length }.thenBy { it }) }
        return LexPhraseIndex(byFirst)
    }

    /**
     * 词法分析：先按已知短语做最长匹配，再对中文连续段做词典最长匹配切词（保留两字词），
     * 未登录词走 bigram + 姓氏/昵称启发；ASCII 字母数字段按整词小写输出。
     */
    fun analyze(text: String, phraseIndex: LexPhraseIndex? = null): List<LexToken> {
        val map = entries ?: return emptyList()
        if (text.isBlank()) return emptyList()
        val lower = text.lowercase(Locale.ROOT)
        val n = lower.length
        val out = ArrayList<LexToken>(minOf(n, 64))
        var i = 0
        while (i < n) {
            val c = lower[i]
            val phraseList = phraseIndex?.byFirstChar?.get(c)
            if (phraseList != null) {
                var matched: String? = null
                for (p in phraseList) {
                    if (lower.startsWith(p, i)) {
                        matched = p
                        break
                    }
                }
                if (matched != null) {
                    out += LexToken(matched, LexKind.PHRASE, PHRASE_WEIGHT)
                    i += matched.length
                    continue
                }
            }
            if (isCjk(c)) {
                var j = i + 1
                while (j < n && isCjk(lower[j])) j++
                segmentRun(lower.substring(i, j), out, map, phraseIndex)
                i = j
                continue
            }
            if (c.code < 128 && c.isLetterOrDigit()) {
                var j = i + 1
                while (j < n && lower[j].code < 128 && lower[j].isLetterOrDigit()) j++
                val word = lower.substring(i, j)
                out += LexToken(word, LexKind.WORD, if (word.length >= 2) 0.8 else 0.2)
                i = j
                continue
            }
            i++
        }
        return out
    }

    /** 文档里可作为「关键短语」的候选：人名/地名/专名/昵称启发词，长度 ≥ 2。 */
    fun phraseCandidates(text: String): List<String> =
        analyze(text, null).asSequence()
            .filter { it.kind != LexKind.WORD && it.text.length >= 2 }
            .map { it.text }
            .distinct()
            .toList()

    private fun segmentRun(
        run: String,
        out: MutableList<LexToken>,
        map: Map<String, LexEntry>,
        phraseIndex: LexPhraseIndex?,
    ) {
        val n = run.length
        var i = 0
        while (i < n) {
            // 关键短语优先于词典切词：一整段中文里出现的标题/实体（如「白色栀子花」）也必须整体命中，
            // 否则会被切成「白色 + 栀子 + 子花」，查询侧和文档侧都对不上。
            val phraseList = phraseIndex?.byFirstChar?.get(run[i])
            if (phraseList != null) {
                var matchedPhrase: String? = null
                for (p in phraseList) {
                    if (run.startsWith(p, i)) {
                        matchedPhrase = p
                        break
                    }
                }
                if (matchedPhrase != null) {
                    out += LexToken(matchedPhrase, LexKind.PHRASE, PHRASE_WEIGHT)
                    i += matchedPhrase.length
                    continue
                }
            }
            var matched: String? = null
            var matchedEntry: LexEntry? = null
            var len = minOf(MAX_WORD_CHARS, n - i)
            while (len >= 2) {
                val w = run.substring(i, i + len)
                val e = map[w]
                if (e != null) {
                    matched = w
                    matchedEntry = e
                    break
                }
                len--
            }
            if (matched != null && matchedEntry != null) {
                val kind = kindOf(matchedEntry.pos)
                val weight = when (kind) {
                    LexKind.PERSON, LexKind.PLACE, LexKind.ENTITY -> 2.0
                    else -> if (matched.length >= 3) 1.2 else 1.0
                }
                out += LexToken(matched, kind, weight)
                i += matched.length
                continue
            }
            if (i + 2 <= n) {
                val bg = run.substring(i, i + 2)
                val first = bg[0]
                val second = bg[1]
                val kind: LexKind
                val weight: Double
                when {
                    isNicknamePrefix(first) && !isFunctionChar(second) -> {
                        kind = LexKind.PERSON
                        weight = NICKNAME_WEIGHT
                    }
                    isSurname(first) && !isFunctionChar(second) -> {
                        kind = LexKind.PERSON
                        weight = SURNAME_WEIGHT
                    }
                    else -> {
                        kind = LexKind.WORD
                        weight = BIGRAM_WEIGHT
                    }
                }
                out += LexToken(bg, kind, weight)
                i += 1
                continue
            }
            out += LexToken(run.substring(i, i + 1), LexKind.WORD, SINGLE_WEIGHT)
            i += 1
        }
    }

    private fun kindOf(pos: String): LexKind = when {
        pos.startsWith("nr") -> LexKind.PERSON
        pos.startsWith("ns") -> LexKind.PLACE
        pos.startsWith("nt") || pos.startsWith("nz") -> LexKind.ENTITY
        else -> LexKind.WORD
    }

    private fun isCjk(c: Char): Boolean =
        c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF || c.code in 0xF900..0xFAFF

    private fun isSurname(c: Char): Boolean = c in SURNAMES

    private fun isNicknamePrefix(c: Char): Boolean = c == '阿' || c == '小' || c == '老'

    private fun isFunctionChar(c: Char): Boolean = c in FUNCTION_CHARS

    /** 查询里这些词单独出现不作为锚点（仅当筛选后没有任何词时才整体回退）。 */
    val STOPWORDS: Set<String> = setOf(
        "的", "了", "吗", "呢", "啊", "吧", "嘛", "呀", "哦", "嗯", "我", "你", "他", "她", "它", "我们", "你们", "他们",
        "是", "在", "和", "与", "就", "都", "也", "还", "又", "很", "太", "要", "会", "能", "有", "没", "不", "这", "那",
        "哪", "谁", "什么", "怎么", "怎样", "怎么样", "为什么", "哪个", "哪些", "几", "多少", "一下", "一个", "这个", "那个",
        "然后", "但是", "因为", "所以", "如果", "可以", "没有", "不是", "就是", "还是", "已经", "现在", "时候", "最近",
        "今天", "昨天", "明天", "关于", "对于", "是不是", "有没有", "记得", "还记得", "说了", "说过", "提到", "提过", "当时",
    )

    private val SURNAMES: Set<Char> = (
        "王李张刘陈杨黄赵吴周徐孙马朱胡郭何高林罗郑梁谢宋唐许韩冯邓曹彭曾肖田董袁潘于蒋蔡余杜叶程苏魏吕丁任沈" +
            "姚卢姜崔钟谭陆汪范金石廖贾夏韦付方白邹孟熊秦邱江尹薛闫段雷侯龙史陶黎贺顾毛郝龚邵万钱严覃武戴莫孔向汤柳"
        ).toSet()

    private val FUNCTION_CHARS: Set<Char> = (
        "的了是我你他她它在和与就都也还又很太要会能有没不这那哪谁什么怎吗呢啊吧嘛呀哦嗯个们过着之其或及等被把让给" +
            "对从到以为而但却只才再已曾将正刚最更去来看想觉得地上下里中后前时天年月日点些么样种次回位名件条"
        ).toSet()
}
