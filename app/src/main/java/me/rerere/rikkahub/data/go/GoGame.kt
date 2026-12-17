package me.rerere.rikkahub.data.go

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 围棋棋盘上的坐标字母，按惯例跳过 I。 */
private const val GO_LETTERS = "ABCDEFGHJKLMNOPQRST"

fun goLetter(x: Int): Char = GO_LETTERS.getOrElse(x) { '?' }

fun goLabel(x: Int, y: Int): String = "" + goLetter(x) + (y + 1)

@Serializable
data class GoMove(
    val x: Int,
    val y: Int,
    val stone: Int,
    val by: String = "her",
    val captured: Int = 0,
    val at: Long = System.currentTimeMillis(),
)

@Serializable
data class GoGameState(
    val size: Int = 9,
    val board: List<Int> = List(81) { GoEngine.EMPTY },
    val herStone: Int = GoEngine.BLACK,
    val ko: Int = -1,
    val moves: List<GoMove> = emptyList(),
    val over: Boolean = false,
    val startedAt: Long = System.currentTimeMillis(),
    val revision: Long = 0,
) {
    val himStone: Int get() = if (herStone == GoEngine.BLACK) GoEngine.WHITE else GoEngine.BLACK

    fun at(x: Int, y: Int): Int =
        if (x in 0 until size && y in 0 until size) board[y * size + x] else -1

    fun turn(): Int = if (herStone == GoEngine.BLACK) {
        if (moves.count { it.stone == GoEngine.BLACK } <= moves.count { it.stone == GoEngine.WHITE }) GoEngine.BLACK else GoEngine.WHITE
    } else {
        if (moves.count { it.stone == GoEngine.WHITE } <= moves.count { it.stone == GoEngine.BLACK }) GoEngine.WHITE else GoEngine.BLACK
    }

    fun isHerTurn(): Boolean = !over && turn() == herStone

    val lastMove: GoMove? get() = moves.lastOrNull()

    fun capturedByBlack(): Int = moves.filter { it.stone == GoEngine.BLACK }.sumOf { it.captured }

    fun capturedByWhite(): Int = moves.filter { it.stone == GoEngine.WHITE }.sumOf { it.captured }

    /** 给先生看的文字棋盘，带坐标。 */
    fun render(): String {
        val sb = StringBuilder()
        sb.append("   ")
        for (x in 0 until size) sb.append(goLetter(x)).append(' ')
        sb.append('\n')
        for (y in 0 until size) {
            sb.append(String.format("%2d ", y + 1))
            for (x in 0 until size) {
                sb.append(
                    when (board[y * size + x]) {
                        GoEngine.BLACK -> 'X'
                        GoEngine.WHITE -> 'O'
                        else -> '.'
                    }
                ).append(' ')
            }
            sb.append('\n')
        }
        return sb.toString()
    }
}

internal val goGameJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}
