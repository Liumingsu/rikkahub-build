package me.rerere.rikkahub.data.gomoku

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 五子棋的唯一状态源。
 *
 * 页面和工具都从这里读写，所以先生落子后棋盘会立刻变。
 */
object GomokuStore {
    private const val FILE_NAME = "game.json"

    private val _state = MutableStateFlow(GomokuState())
    val state: StateFlow<GomokuState> = _state.asStateFlow()

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "gomoku/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context) {
        val f = file(context)
        if (!f.exists()) return
        runCatching {
            _state.value = gomokuJson.decodeFromString<GomokuState>(f.readText())
        }
    }

    @Synchronized
    fun save(context: Context) {
        runCatching { file(context).writeText(gomokuJson.encodeToString(_state.value)) }
    }

    fun reset(context: Context, herStone: Int = BLACK) {
        _state.value = GomokuState(herStone = herStone)
        save(context)
    }

    /** 落子。返回是否成功。 */
    fun place(context: Context, x: Int, y: Int, by: String): Boolean {
        val before = _state.value
        val after = GomokuRules.place(before, x, y, by)
        if (after === before || after.moves.size == before.moves.size) return false
        _state.value = after
        save(context)
        return true
    }

    fun undo(context: Context, count: Int = 2) {
        _state.value = GomokuRules.undo(_state.value, count)
        save(context)
    }

    fun suggestFor(context: Context, stone: Int): Pair<Int, Int>? =
        GomokuRules.suggest(_state.value, stone)
}
