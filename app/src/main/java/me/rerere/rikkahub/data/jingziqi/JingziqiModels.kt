package me.rerere.rikkahub.data.jingziqi

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val JINGZIQI_SIZE = 3
const val JINGZIQI_EMPTY = 0
const val JINGZIQI_X = 1
const val JINGZIQI_O = 2

@Serializable
data class JingziqiMove(
    /** 0 基行号，0 在最上面 */
    val row: Int,
    /** 0 基列号，0 在最左边 */
    val cell: Int,
    val stone: Int,
    val at: Long = System.currentTimeMillis(),
    /** 谁下的：her / him */
    val by: String = "her",
)

@Serializable
data class JingziqiState(
    /** 3*3，行优先。0 空，1 她（X），2 先生（O） */
    val board: List<Int> = List(JINGZIQI_SIZE * JINGZIQI_SIZE) { JINGZIQI_EMPTY },
    val moves: List<JingziqiMove> = emptyList(),
    val winner: Int = 0,
    val over: Boolean = false,
    val startedAt: Long = System.currentTimeMillis(),
    /** 模型那边的棋盘版本号，变了说明他动过 */
    val revision: Long = 0,
) {
    /** 固定她执 X 先手 */
    val herStone: Int get() = JINGZIQI_X

    /** 固定先生执 O 后手 */
    val himStone: Int get() = JINGZIQI_O

    fun at(row: Int, cell: Int): Int =
        if (row in 0 until JINGZIQI_SIZE && cell in 0 until JINGZIQI_SIZE) {
            board[row * JINGZIQI_SIZE + cell]
        } else {
            -1
        }

    /** 轮到谁：她 X 先下，之后轮流 */
    fun turn(): Int =
        if (moves.isEmpty()) JINGZIQI_X
        else if (moves.last().stone == JINGZIQI_X) JINGZIQI_O
        else JINGZIQI_X

    fun isHerTurn(): Boolean = !over && turn() == JINGZIQI_X

    fun isHisTurn(): Boolean = !over && turn() == JINGZIQI_O

    /** 下满了也没人连成三子 */
    val isDraw: Boolean get() = over && winner == 0

    val lastMove: JingziqiMove? get() = moves.lastOrNull()
}

internal val jingziqiJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}
