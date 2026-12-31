package me.rerere.rikkahub.data.ershidian

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ErshidianState(
    /** 当前题目：4 个 1–13 的不重复数字 */
    val numbers: List<Int> = emptyList(),
    val herSolved: Boolean = false,
    val himSolved: Boolean = false,
    val herAnswer: String = "",
    val himAnswer: String = "",
    val herScore: Int = 0,
    val himScore: Int = 0,
    val herStreak: Int = 0,
    val herBestStreak: Int = 0,
    val rounds: Int = 0,
    val startedAt: Long = System.currentTimeMillis(),
    val revision: Long = 0,
)

internal val ershidianJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 24 点的唯一状态源。
 *
 * 页面和先生那边的工具都读写这里，所以谁答对了对方马上能看到。
 * 存档和五子棋一样放在 filesDir/ershidian/game.json。
 */
object ErshidianStore {
    private const val FILE_NAME = "game.json"

    private val _state = MutableStateFlow(ErshidianState())
    val state: StateFlow<ErshidianState> = _state.asStateFlow()

    private var loaded = false

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "ershidian/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context) {
        val f = file(context)
        if (f.exists()) {
            runCatching {
                _state.value = ershidianJson.decodeFromString<ErshidianState>(f.readText())
            }
        }
        loaded = true
    }

    @Synchronized
    fun save(context: Context) {
        runCatching { file(context).writeText(ershidianJson.encodeToString(_state.value)) }
    }

    /** 换一题，分数和连胜保留。 */
    @Synchronized
    fun newRound(context: Context) {
        val numbers = ErshidianSolver.generate()
        val before = _state.value
        _state.value = before.copy(
            numbers = numbers,
            herSolved = false,
            himSolved = false,
            herAnswer = "",
            himAnswer = "",
            rounds = before.rounds + 1,
            startedAt = System.currentTimeMillis(),
            revision = before.revision + 1,
        )
        save(context)
    }

    /** 页面或工具第一次用的时候，保证有一道题。 */
    @Synchronized
    fun ensureRound(context: Context) {
        // 工具可能在页面打开之前就被调用（比如 App 重启后先生先来读题），
        // 先补一次读盘，避免用默认空状态覆盖旧存档。
        if (!loaded) load(context)
        if (_state.value.numbers.isEmpty()) newRound(context)
    }

    /** 她提交答案；返回校验结果给页面显示。 */
    @Synchronized
    fun answerAsHer(context: Context, input: String): ErshidianCheck {
        ensureRound(context)
        val before = _state.value
        if (before.herSolved) {
            return ErshidianCheck(false, "这题你已经答对了，点「下一题」换一题吧。", kind = "done")
        }
        val result = ErshidianChecker.check(before.numbers, input)
        if (result.ok) {
            _state.value = before.copy(
                herSolved = true,
                herAnswer = result.expression,
                herScore = before.herScore + 1,
                herStreak = before.herStreak + 1,
                herBestStreak = maxOf(before.herBestStreak, before.herStreak + 1),
                revision = before.revision + 1,
            )
            save(context)
        } else if (result.kind == "wrong" && before.herStreak != 0) {
            // 算式合法但结果不对，连胜断了；打错字、数字用错不算
            _state.value = before.copy(herStreak = 0)
            save(context)
        }
        return result
    }

    /** 先生（模型）提交答案。 */
    @Synchronized
    fun answerAsHim(context: Context, input: String): ErshidianCheck {
        ensureRound(context)
        val before = _state.value
        if (before.himSolved) {
            return ErshidianCheck(false, "这题你已经答对了，等下一题吧。", kind = "done")
        }
        val result = ErshidianChecker.check(before.numbers, input)
        if (result.ok) {
            _state.value = before.copy(
                himSolved = true,
                himAnswer = result.expression,
                himScore = before.himScore + 1,
                revision = before.revision + 1,
            )
            save(context)
        }
        return result
    }

    /** 当前题目的一步小提示，没有题时返回 null。 */
    fun hint(): String? = ErshidianSolver.solve(_state.value.numbers)?.hint
}
