package me.rerere.rikkahub.data.jingziqi

import kotlin.math.max
import kotlin.math.min

/**
 * 井字棋规则：3×3，她执 X 先手，先生执 O。
 *
 * 坐标约定（页面、工具统一）：row 1-3 从上到下，cell 1-3 从左到右。
 * 这里内部用 0 基坐标；board 按行优先存 9 格。
 */
object JingziqiRules {
    private val LINES: List<IntArray> = listOf(
        intArrayOf(0, 1, 2),
        intArrayOf(3, 4, 5),
        intArrayOf(6, 7, 8),
        intArrayOf(0, 3, 6),
        intArrayOf(1, 4, 7),
        intArrayOf(2, 5, 8),
        intArrayOf(0, 4, 8),
        intArrayOf(2, 4, 6),
    )

    /** 兜底落子时平分优先的顺序：中心、四角、四边 */
    private val CELL_ORDER = intArrayOf(4, 0, 2, 6, 8, 1, 3, 5, 7)

    private fun other(stone: Int): Int =
        if (stone == JINGZIQI_X) JINGZIQI_O else JINGZIQI_X

    private fun composedLine(board: List<Int>, stone: Int): IntArray? {
        if (stone == JINGZIQI_EMPTY) return null
        return LINES.firstOrNull { line -> line.all { board[it] == stone } }
    }

    /** 返回连成三子的一条线（空表示没赢）。 */
    fun winningLine(board: List<Int>, stone: Int): List<Pair<Int, Int>> {
        val line = composedLine(board, stone) ?: return emptyList()
        return line.map { index -> (index / JINGZIQI_SIZE) to (index % JINGZIQI_SIZE) }
    }

    /** 落子并判胜/判平。非法落子原样返回（同一个对象）。 */
    fun place(state: JingziqiState, row: Int, cell: Int, by: String): JingziqiState {
        if (state.over) return state
        if (row !in 0 until JINGZIQI_SIZE || cell !in 0 until JINGZIQI_SIZE) return state
        if (state.at(row, cell) != JINGZIQI_EMPTY) return state

        val stone = state.turn()
        val board = state.board.toMutableList().also { it[row * JINGZIQI_SIZE + cell] = stone }
        val win = composedLine(board, stone) != null
        val full = board.none { it == JINGZIQI_EMPTY }
        return state.copy(
            board = board,
            moves = state.moves + JingziqiMove(row = row, cell = cell, stone = stone, by = by),
            winner = if (win) stone else 0,
            over = win || full,
            revision = state.revision + 1,
        )
    }

    /**
     * 本地兜底：给 [stone] 算一手最稳的棋（完整 minimax + alpha-beta）。
     *
     * 只在她点了「代先生下一手」时用。一局 3×3 很小，纯 Kotlin 算完是瞬间。
     */
    fun suggest(state: JingziqiState, stone: Int = JINGZIQI_O): Pair<Int, Int>? {
        if (state.over) return null
        val board = state.board.toMutableList()
        var best: Pair<Int, Int>? = null
        var bestScore = Int.MIN_VALUE
        for (index in CELL_ORDER) {
            if (board[index] != JINGZIQI_EMPTY) continue
            board[index] = stone
            val score = search(board, other(stone), stone, 1, Int.MIN_VALUE, Int.MAX_VALUE)
            board[index] = JINGZIQI_EMPTY
            if (score > bestScore) {
                bestScore = score
                best = (index / JINGZIQI_SIZE) to (index % JINGZIQI_SIZE)
            }
        }
        return best
    }

    /** 从 [ai] 的视角打分：自己赢为正，对手赢为负，平为 0。 */
    private fun search(
        board: MutableList<Int>,
        turn: Int,
        ai: Int,
        depth: Int,
        alphaIn: Int,
        betaIn: Int,
    ): Int {
        if (composedLine(board, ai) != null) return 10 - depth
        if (composedLine(board, other(ai)) != null) return depth - 10
        if (board.none { it == JINGZIQI_EMPTY }) return 0

        var alpha = alphaIn
        var beta = betaIn
        if (turn == ai) {
            var best = Int.MIN_VALUE
            for (index in CELL_ORDER) {
                if (board[index] != JINGZIQI_EMPTY) continue
                board[index] = turn
                val score = search(board, other(turn), ai, depth + 1, alpha, beta)
                board[index] = JINGZIQI_EMPTY
                best = max(best, score)
                alpha = max(alpha, best)
                if (alpha >= beta) break
            }
            return best
        }
        var best = Int.MAX_VALUE
        for (index in CELL_ORDER) {
            if (board[index] != JINGZIQI_EMPTY) continue
            board[index] = turn
            val score = search(board, other(turn), ai, depth + 1, alpha, beta)
            board[index] = JINGZIQI_EMPTY
            best = min(best, score)
            beta = min(beta, best)
            if (alpha >= beta) break
        }
        return best
    }

    /** 给先生和页面看的文字棋盘。X = 她，O = 先生，. = 空。 */
    fun render(state: JingziqiState): String {
        val sb = StringBuilder()
        sb.append("      cell 1  cell 2  cell 3\n")
        for (row in 0 until JINGZIQI_SIZE) {
            sb.append("row ").append(row + 1).append("    ")
            for (cell in 0 until JINGZIQI_SIZE) {
                sb.append(
                    when (state.at(row, cell)) {
                        JINGZIQI_X -> 'X'
                        JINGZIQI_O -> 'O'
                        else -> '.'
                    }
                )
                if (cell != JINGZIQI_SIZE - 1) sb.append("       ")
            }
            sb.append('\n')
        }
        return sb.toString()
    }
}
