package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.jingziqi.JINGZIQI_EMPTY
import me.rerere.rikkahub.data.jingziqi.JINGZIQI_O
import me.rerere.rikkahub.data.jingziqi.JINGZIQI_SIZE
import me.rerere.rikkahub.data.jingziqi.JINGZIQI_X
import me.rerere.rikkahub.data.jingziqi.JingziqiRules
import me.rerere.rikkahub.data.jingziqi.JingziqiState
import me.rerere.rikkahub.data.jingziqi.JingziqiStore

/**
 * 井字棋：它真的能跟她在聊天里下。
 *
 * 3×3，她执 X 先手，先生执 O 后手。
 * 坐标：row 1-3 从上到下，cell 1-3 从左到右。
 */
internal fun buildJingziqiTools(context: Context): List<Tool> = listOf(
    jingziqiBoardTool(),
    jingziqiPlaceTool(context),
)

private fun jingziqiBoardTool(): Tool = Tool(
    name = "tictactoe_board",
    description = """
        Show the current 井字棋 (tic-tac-toe) position as text (X = her, O = you, . = empty),
        plus whose turn it is. Always call this before choosing your move.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val s = JingziqiStore.state.value
        val payload = buildJsonObject {
            put("success", true)
            put("board", JingziqiRules.render(s))
            put("turn", if (s.turn() == JINGZIQI_X) "X" else "O")
            put("your_stone", "O")
            put("her_stone", "X")
            put("over", s.over)
            put("winner", winnerLabel(s))
            put("move_count", s.moves.size)
            put("last_move", s.lastMove?.let { "row ${it.row + 1}, cell ${it.cell + 1}" } ?: "")
            put("coords", "row 1-3 从上到下，cell 1-3 从左到右；她 X 先手，你 O")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun jingziqiPlaceTool(context: Context): Tool = Tool(
    name = "tictactoe_place",
    description = """
        Put YOUR O on the 井字棋 board. row is a row number 1-3 from top to bottom,
        cell is a cell number 1-3 from left to right. Occupied or out-of-range cells and
        wrong-turn calls are rejected. After it lands, say one short line about why you played there.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("row", buildJsonObject {
                    put("type", "integer")
                    put("description", "行，1 到 3，从上到下")
                })
                put("cell", buildJsonObject {
                    put("type", "integer")
                    put("description", "列，1 到 3，从左到右")
                })
            },
            required = listOf("row", "cell"),
        )
    },
    execute = {
        val args = it.jsonObject
        val rawRow = args["row"]?.jsonPrimitive?.contentOrNull?.trim()
        val rawCell = args["cell"]?.jsonPrimitive?.contentOrNull?.trim()
        val row = rawRow?.toIntOrNull()
        val cell = rawCell?.toIntOrNull()
        val s = JingziqiStore.state.value

        if (s.over) {
            return@Tool fail("这盘已经结束了，不用再下。可以说一句结果。")
        }
        if (!s.isHisTurn()) {
            return@Tool fail(
                "还没轮到你：她执 X 先手，要等她在棋盘页落子。收到通知再下。",
                "现在轮到她，不用调 tictactoe_place。",
            )
        }
        if (row == null || cell == null) {
            return@Tool fail(
                "坐标无效：row 和 cell 都要填 1 到 3 的整数，收到的是 row=$rawRow, cell=$rawCell",
                "坐标是 row 1-3 从上到下、cell 1-3 从左到右。",
            )
        }
        if (row !in 1..JINGZIQI_SIZE || cell !in 1..JINGZIQI_SIZE) {
            return@Tool fail(
                "坐标超出范围：row=$row, cell=$cell（只能是 1 到 3）",
                "先调 tictactoe_board 看棋盘，再用 tictactoe_place 下在空格。",
            )
        }
        val r = row - 1
        val c = cell - 1
        if (s.at(r, c) != JINGZIQI_EMPTY) {
            return@Tool fail(
                "这个格子已经有子了：row $row, cell $cell",
                "先调 tictactoe_board 看棋盘，挑一个空格。",
            )
        }

        val ok = JingziqiStore.place(context, r, c, "him")
        if (!ok) {
            return@Tool fail(
                "这一手没下成",
                "可能回合变了。先调 tictactoe_board 看一眼；还不行就停下跟她说一句，别反复试。",
            )
        }
        val after = JingziqiStore.state.value
        val payload = buildJsonObject {
            put("success", true)
            put("placed", "row $row, cell $cell")
            put("board", JingziqiRules.render(after))
            put("over", after.over)
            put("winner", winnerLabel(after))
            put("next", if (after.over) "这盘结束了，说一句结果就停" else "轮到她。不用再调工具，说一句你为什么下这里就停")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun winnerLabel(state: JingziqiState): String = when {
    state.winner == JINGZIQI_X -> "X"
    state.winner == JINGZIQI_O -> "O"
    state.isDraw -> "draw"
    else -> ""
}

private fun fail(message: String, hint: String = ""): List<UIMessagePart> = listOf(
    UIMessagePart.Text(
        buildJsonObject {
            put("success", false)
            put("error", message)
            if (hint.isNotEmpty()) put("hint", hint)
        }.toString()
    )
)
