package me.rerere.rikkahub.data.chengyu

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 一次落词。by: her / him */
@Serializable
data class ChengyuMove(
    val idiom: String,
    val by: String,
    val at: Long = System.currentTimeMillis(),
)

@Serializable
data class ChengyuState(
    val moves: List<ChengyuMove> = emptyList(),
    val herScore: Int = 0,
    val himScore: Int = 0,
    /** 轮到谁：her / him */
    val turn: String = "her",
    val over: Boolean = false,
    /** 赢家：her / him / "" */
    val winner: String = "",
    val reason: String = "",
    val revision: Long = 0,
    val startedAt: Long = System.currentTimeMillis(),
) {
    val lastIdiom: String? get() = moves.lastOrNull()?.idiom
    val used: Set<String> get() = moves.mapTo(HashSet()) { it.idiom }
    val nextChar: Char? get() = lastIdiom?.lastOrNull()

    fun isHerTurn(): Boolean = !over && turn == "her"
    fun isHisTurn(): Boolean = !over && turn == "him"
}

internal val chengyuJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 成语接龙规则+词库。
 *
 * 词库来自 assets/games/chengyu.txt（antfu/handle，MIT），只收四字成语。
 * 规则从简：首字必须等于上一手尾字，不做同音/谐音；本局里不能重复。
 */
object ChengyuRules {
    private const val ASSET = "games/chengyu.txt"
    private const val NOISE = " \t\r\n，。！？、；：,.!?;:\"'“”‘’()（）"

    private val lock = Any()

    @Volatile
    private var loaded = false
    private var words: Set<String> = emptySet()
    private var byFirstChar: Map<Char, List<String>> = emptyMap()

    /** 读一次词库并缓存。返回是否加载成功。 */
    fun ensureLoaded(context: Context): Boolean {
        if (loaded) return true
        synchronized(lock) {
            if (loaded) return true
            runCatching {
                val text = context.applicationContext.assets
                    .open(ASSET)
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                val set = HashSet<String>()
                for (raw in text.lineSequence()) {
                    val word = raw.trim()
                    if (word.length == 4) set.add(word)
                }
                if (set.isNotEmpty()) {
                    val index = HashMap<Char, MutableList<String>>()
                    for (word in set) {
                        index.getOrPut(word.first()) { mutableListOf() }.add(word)
                    }
                    words = set
                    byFirstChar = index.mapValues { (_, list) -> list.sorted() }
                    loaded = true
                }
            }
            return loaded
        }
    }

    fun isLoaded(): Boolean = loaded

    /** 去掉空白和常见标点，其余原样保留。 */
    fun normalize(raw: String): String = raw.filterNot { it.isWhitespace() || it in NOISE }

    fun contains(idiom: String): Boolean = loaded && words.contains(idiom)

    fun candidates(first: Char, used: Set<String>): List<String> =
        byFirstChar[first]?.filterNot { it in used } ?: emptyList()

    /** 当前局面下可接的成语（按字典序）。 */
    fun candidatesFor(state: ChengyuState): List<String> {
        val last = state.lastIdiom ?: return emptyList()
        return candidates(last.last(), state.used)
    }

    fun suggestions(state: ChengyuState, limit: Int = 3): List<String> =
        candidatesFor(state).take(limit)

    fun randomSuggestion(state: ChengyuState): String? = candidatesFor(state).randomOrNull()

    /** 给出的首字后面还有没有没用过的成语。 */
    fun hasContinuation(first: Char, used: Set<String>): Boolean =
        byFirstChar[first]?.any { it !in used } == true

    /** 校验她的输入或先生工具传来的成语。合法返回 null，否则返回中文原因。 */
    fun validate(state: ChengyuState, idiom: String): String? {
        if (!loaded) return "词库还没加载好，稍等一下再试"
        if (state.over) return "这局已经结束了，点「重开一局」再来"
        if (idiom.length != 4) return "要输入四个字的成语"
        if (idiom !in words) return "词库里没有「$idiom」这个成语，换一个试试"
        if (idiom in state.used) return "「$idiom」前面已经用过了，换一个"
        val last = state.lastIdiom
        if (last != null && idiom.first() != last.last()) {
            return "接不上：上一个成语是「$last」，要接「${last.last()}」开头的成语"
        }
        return null
    }

    /** 给错误文案补一句候选建议。 */
    fun hint(state: ChengyuState, limit: Int = 3): String {
        val list = suggestions(state, limit)
        return if (list.isEmpty()) "" else "可以试试：" + list.joinToString("、")
    }

    /** 落一个合法成语。若尾字后面再也接不上，则最后出词的人赢。 */
    fun applyMove(state: ChengyuState, idiom: String, by: String): ChengyuState {
        val used = state.used + idiom
        val stuck = !hasContinuation(idiom.last(), used)
        return state.copy(
            moves = state.moves + ChengyuMove(idiom = idiom, by = by),
            herScore = state.herScore + if (by == "her") 1 else 0,
            himScore = state.himScore + if (by == "him") 1 else 0,
            turn = if (by == "her") "him" else "her",
            over = stuck,
            winner = if (stuck) by else "",
            reason = if (stuck) "「${idiom.last()}」后面没有可接的成语了" else "",
            revision = state.revision + 1,
        )
    }

    /** 她跳过这一轮，轮到先生。 */
    fun passHer(state: ChengyuState): ChengyuState =
        state.copy(turn = "him", revision = state.revision + 1)

    fun markOver(state: ChengyuState, winner: String, reason: String): ChengyuState =
        state.copy(
            over = true,
            winner = winner,
            reason = reason,
            revision = state.revision + 1,
        )
}
