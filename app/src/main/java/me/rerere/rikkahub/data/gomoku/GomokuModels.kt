package me.rerere.rikkahub.data.gomoku

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val GOMOKU_SIZE = 15
const val EMPTY = 0
const val BLACK = 1
const val WHITE = 2

@Serializable
data class GomokuMove(
    val x: Int,
    val y: Int,
    val stone: Int,
    val at: Long = System.currentTimeMillis(),
    /** 谁下的：her / him */
    val by: String = "her",
)

@Serializable
data class GomokuState(
    /** 15*15，行优先。0 空，1 黑，2 白 */
    val board: List<Int> = List(GOMOKU_SIZE * GOMOKU_SIZE) { EMPTY },
    /** 她的颜色。默认她执黑先行 */
    val herStone: Int = BLACK,
    val moves: List<GomokuMove> = emptyList(),
    val winner: Int = 0,
    val over: Boolean = false,
    val startedAt: Long = System.currentTimeMillis(),
    /** 先生那边的棋盘版本号，变了说明他动过 */
    val revision: Long = 0,
) {
    val himStone: Int get() = if (herStone == BLACK) WHITE else BLACK

    fun at(x: Int, y: Int): Int =
        if (x in 0 until GOMOKU_SIZE && y in 0 until GOMOKU_SIZE) board[y * GOMOKU_SIZE + x] else -1

    /** 轮到谁 */
    fun turn(): Int = if (moves.isEmpty()) BLACK else if (moves.last().stone == BLACK) WHITE else BLACK

    fun isHerTurn(): Boolean = !over && turn() == herStone
    fun isHisTurn(): Boolean = !over && turn() == himStone

    val lastMove: GomokuMove? get() = moves.lastOrNull()
}

internal val gomokuJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

object GomokuRules {
    private val DIRS = arrayOf(1 to 0, 0 to 1, 1 to 1, 1 to -1)

    /** 落子后判胜，返回连成五子的坐标列表（空表示没赢）。 */
    fun winningLine(board: List<Int>, x: Int, y: Int, stone: Int): List<Pair<Int, Int>> {
        for ((dx, dy) in DIRS) {
            val line = mutableListOf(x to y)
            var i = 1
            while (true) {
                val nx = x + dx * i
                val ny = y + dy * i
                if (nx !in 0 until GOMOKU_SIZE || ny !in 0 until GOMOKU_SIZE) break
                if (board[ny * GOMOKU_SIZE + nx] != stone) break
                line.add(nx to ny)
                i++
            }
            i = 1
            while (true) {
                val nx = x - dx * i
                val ny = y - dy * i
                if (nx !in 0 until GOMOKU_SIZE || ny !in 0 until GOMOKU_SIZE) break
                if (board[ny * GOMOKU_SIZE + nx] != stone) break
                line.add(0, nx to ny)
                i++
            }
            if (line.size >= 5) return line
        }
        return emptyList()
    }

    fun place(state: GomokuState, x: Int, y: Int, by: String): GomokuState {
        if (state.over) return state
        if (x !in 0 until GOMOKU_SIZE || y !in 0 until GOMOKU_SIZE) return state
        if (state.at(x, y) != EMPTY) return state

        val stone = state.turn()
        val idx = y * GOMOKU_SIZE + x
        val board = state.board.toMutableList().also { it[idx] = stone }
        val move = GomokuMove(x = x, y = y, stone = stone, by = by)
        val win = winningLine(board, x, y, stone)

        return state.copy(
            board = board,
            moves = state.moves + move,
            winner = if (win.isNotEmpty()) stone else 0,
            over = win.isNotEmpty(),
            revision = state.revision + 1,
        )
    }

    fun undo(state: GomokuState, count: Int = 1): GomokuState {
        if (state.moves.isEmpty()) return state
        val keep = (state.moves.size - count).coerceAtLeast(0)
        val kept = state.moves.take(keep)
        val board = MutableList(GOMOKU_SIZE * GOMOKU_SIZE) { EMPTY }
        kept.forEach { m -> board[m.y * GOMOKU_SIZE + m.x] = m.stone }
        return state.copy(
            board = board,
            moves = kept,
            winner = 0,
            over = false,
            revision = state.revision + 1,
        )
    }

    /**
     * 本地兜底：找一个还行的点。
     *
     * 不追求强，只求能下——它先看自己能不能连五，再看要不要堵她。
     */
    fun suggest(state: GomokuState, stone: Int): Pair<Int, Int>? {
        if (state.over) return null
        val empty = mutableListOf<Pair<Int, Int>>()
        for (y in 0 until GOMOKU_SIZE) {
            for (x in 0 until GOMOKU_SIZE) {
                if (state.board[y * GOMOKU_SIZE + x] == EMPTY) empty.add(x to y)
            }
        }
        if (empty.isEmpty()) return null
        if (state.moves.isEmpty()) return GOMOKU_SIZE / 2 to GOMOKU_SIZE / 2

        val opponent = if (stone == BLACK) WHITE else BLACK

        // 1) 自己能连五就连五
        for ((x, y) in empty) {
            val board = state.board.toMutableList().also { it[y * GOMOKU_SIZE + x] = stone }
            if (winningLine(board, x, y, stone).size >= 5) return x to y
        }
        // 2) 她要连五就堵
        for ((x, y) in empty) {
            val board = state.board.toMutableList().also { it[y * GOMOKU_SIZE + x] = opponent }
            if (winningLine(board, x, y, opponent).size >= 5) return x to y
        }
        // 3) 挑附近子最多的地方
        var best: Pair<Int, Int>? = null
        var bestScore = -1
        for ((x, y) in empty) {
            var score = 0
            for (dy in -2..2) {
                for (dx in -2..2) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx in 0 until GOMOKU_SIZE && ny in 0 until GOMOKU_SIZE) {
                        val v = state.board[ny * GOMOKU_SIZE + nx]
                        if (v != EMPTY) score += if (v == stone) 2 else 1
                    }
                }
            }
            if (score > bestScore) {
                bestScore = score
                best = x to y
            }
        }
        return best ?: empty.random()
    }

    /** 给先生看的棋盘：15 行，用 . X O 表示。 */
    fun render(state: GomokuState): String {
        val sb = StringBuilder()
        sb.append("   ")
        for (x in 0 until GOMOKU_SIZE) sb.append(('A' + x)).append(' ')
        sb.append('\n')
        for (y in 0 until GOMOKU_SIZE) {
            sb.append(String.format("%2d ", y + 1))
            for (x in 0 until GOMOKU_SIZE) {
                val v = state.board[y * GOMOKU_SIZE + x]
                sb.append(
                    when (v) {
                        BLACK -> 'X'
                        WHITE -> 'O'
                        else -> '.'
                    }
                ).append(' ')
            }
            sb.append('\n')
        }
        return sb.toString()
    }
}
