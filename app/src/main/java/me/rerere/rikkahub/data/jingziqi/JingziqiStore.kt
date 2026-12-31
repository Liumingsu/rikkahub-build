package me.rerere.rikkahub.data.jingziqi

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 井字棋的唯一状态源。
 *
 * 页面和工具都从这里读写，所以先生落子后棋盘会立刻变。
 * 存档位置：filesDir/jingziqi/game.json（和五子棋同一个写法）。
 */
object JingziqiStore {
    private const val FILE_NAME = "game.json"

    private val _state = MutableStateFlow(JingziqiState())
    val state: StateFlow<JingziqiState> = _state.asStateFlow()

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "jingziqi/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context) {
        val f = file(context)
        if (!f.exists()) return
        runCatching {
            _state.value = jingziqiJson.decodeFromString<JingziqiState>(f.readText())
        }
    }

    @Synchronized
    fun save(context: Context) {
        runCatching { file(context).writeText(jingziqiJson.encodeToString(_state.value)) }
    }

    /** 清干净重开：棋盘、步数、胜负全部回到初始，并立刻落盘。 */
    @Synchronized
    fun reset(context: Context) {
        _state.value = JingziqiState()
        save(context)
    }

    /** 落子。返回是否成功。 */
    @Synchronized
    fun place(context: Context, row: Int, cell: Int, by: String): Boolean {
        val before = _state.value
        val after = JingziqiRules.place(before, row, cell, by)
        if (after === before) return false
        _state.value = after
        save(context)
        return true
    }

    fun suggestFor(context: Context, stone: Int = JINGZIQI_O): Pair<Int, Int>? =
        JingziqiRules.suggest(_state.value, stone)
}
