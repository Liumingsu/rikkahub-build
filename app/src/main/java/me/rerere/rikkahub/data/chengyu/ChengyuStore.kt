package me.rerere.rikkahub.data.chengyu

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 成语接龙的唯一状态源。
 *
 * 页面和先生用的工具都从这里读写，所以他在聊天里接完，页面会立刻刷新。
 */
object ChengyuStore {
    private const val FILE_NAME = "game.json"

    private val _state = MutableStateFlow(ChengyuState())
    val state: StateFlow<ChengyuState> = _state.asStateFlow()

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "chengyu/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context) {
        ChengyuRules.ensureLoaded(context)
        val f = file(context)
        if (!f.exists()) return
        runCatching {
            _state.value = chengyuJson.decodeFromString<ChengyuState>(f.readText())
        }
    }

    @Synchronized
    fun save(context: Context) {
        runCatching { file(context).writeText(chengyuJson.encodeToString(_state.value)) }
    }

    @Synchronized
    fun reset(context: Context) {
        ChengyuRules.ensureLoaded(context)
        _state.value = ChengyuState()
        save(context)
    }

    /** 落一个成语。成功返回 null，失败返回中文原因。 */
    @Synchronized
    fun play(context: Context, rawIdiom: String, by: String): String? {
        ChengyuRules.ensureLoaded(context)
        val before = _state.value
        val idiom = ChengyuRules.normalize(rawIdiom)
        val error = ChengyuRules.validate(before, idiom)
        if (error != null) return error
        _state.value = ChengyuRules.applyMove(before, idiom, by)
        save(context)
        return null
    }

    /** 她接不上，跳过这一轮，轮到先生。 */
    @Synchronized
    fun skipHer(context: Context): Boolean {
        val before = _state.value
        if (!before.isHerTurn() || before.moves.isEmpty()) return false
        _state.value = ChengyuRules.passHer(before)
        save(context)
        return true
    }

    /** 本地兜底：按尾字随便找一个还没用过的成语替先生接上。 */
    @Synchronized
    fun fallbackForHim(context: Context): Boolean {
        ChengyuRules.ensureLoaded(context)
        val before = _state.value
        if (!before.isHisTurn()) return false
        val pick = ChengyuRules.randomSuggestion(before)
        if (pick == null) {
            _state.value = ChengyuRules.markOver(before, "her", "轮到他时已经没有可接的成语了")
            save(context)
            return true
        }
        _state.value = ChengyuRules.applyMove(before, pick, "him")
        save(context)
        return true
    }
}
