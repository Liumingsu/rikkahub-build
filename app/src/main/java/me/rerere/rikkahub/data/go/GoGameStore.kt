package me.rerere.rikkahub.data.go

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 对弈状态，页面和工具共用这一份。
 *
 * 写盘放在单独的后台线程里：工具被调用时不碰磁盘，
 * 界面线程也不会因为它拿着锁而停下来。
 */
object GoGameStore {
    private const val FILE = "game.json"

    private val _state = MutableStateFlow(GoGameState())
    val state: StateFlow<GoGameState> = _state.asStateFlow()

    /** 只保护「读状态 → 算 → 写状态」这一小段，里面绝不做 IO。 */
    private val lock = Any()

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "go-game-store").apply { isDaemon = true }
    }

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "gogame/$FILE").apply { parentFile?.mkdirs() }

    fun load(context: Context) {
        val f = file(context)
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrNull() ?: return
        val loaded = runCatching { goGameJson.decodeFromString<GoGameState>(text) }.getOrNull() ?: return
        // 读到的盘面大小和 size 对不上的（旧档），丢掉重来，别让它越界
        if (loaded.board.size != loaded.size * loaded.size) return
        _state.value = loaded
    }

    /** 异步落盘，谁调用都不会卡。 */
    private fun persist(context: Context, snapshot: GoGameState) {
        val target = file(context)
        val text = runCatching { goGameJson.encodeToString(snapshot) }.getOrNull() ?: return
        runCatching {
            io.execute {
                runCatching { target.writeText(text) }
            }
        }
    }

    fun newGame(context: Context, size: Int, herStone: Int) {
        val next = synchronized(lock) {
            GoGameState(
                size = size,
                board = List(size * size) { GoEngine.EMPTY },
                herStone = herStone,
            ).also { _state.value = it }
        }
        persist(context, next)
    }

    fun place(context: Context, x: Int, y: Int, by: String): Boolean {
        val next = synchronized(lock) {
            val s = _state.value
            if (s.over) return false
            // 落子顺序严格按轮次，不看是谁调的
            when (val r = GoEngine.play(s.board.toIntArray(), s.size, x, y, s.turn(), s.ko)) {
                is GoEngine.MoveResult.Ok -> s.copy(
                    board = r.board.toList(),
                    ko = GoEngine.koPointAfter(r.board, s.size, x, y, r.captured),
                    moves = s.moves + GoMove(x, y, s.turn(), by, r.captured.size),
                    revision = s.revision + 1,
                )
                else -> null
            }?.also { _state.value = it }
        } ?: return false
        persist(context, next)
        return true
    }

    fun pass(context: Context, by: String) {
        val next = synchronized(lock) {
            val s = _state.value
            s.copy(
                ko = -1,
                moves = s.moves + GoMove(-1, -1, s.turn(), by, 0),
                revision = s.revision + 1,
            ).also { _state.value = it }
        }
        persist(context, next)
    }

    fun resign(context: Context) {
        val next = synchronized(lock) {
            val s = _state.value
            s.copy(over = true, revision = s.revision + 1).also { _state.value = it }
        }
        persist(context, next)
    }

    fun undoTwo(context: Context) {
        val next = synchronized(lock) {
            val s = _state.value
            val kept = s.moves.dropLast(2)
            val board = IntArray(s.size * s.size)
            var ko = -1
            kept.forEach { m ->
                if (m.x >= 0) {
                    when (val r = GoEngine.play(board, s.size, m.x, m.y, m.stone, ko)) {
                        is GoEngine.MoveResult.Ok -> {
                            r.board.copyInto(board)
                            ko = GoEngine.koPointAfter(board, s.size, m.x, m.y, r.captured)
                        }
                        else -> Unit
                    }
                }
            }
            s.copy(
                board = board.toList(),
                moves = kept,
                ko = ko,
                over = false,
                revision = s.revision + 1,
            ).also { _state.value = it }
        }
        persist(context, next)
    }
}
