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
import me.rerere.rikkahub.data.gomoku.BLACK
import me.rerere.rikkahub.data.gomoku.GOMOKU_SIZE
import me.rerere.rikkahub.data.gomoku.GomokuRules
import me.rerere.rikkahub.data.gomoku.GomokuStore
import me.rerere.rikkahub.data.gomoku.WHITE

/**
 * 五子棋：它真的能下。
 *
 * 棋盘是 15×15，横轴 A–O，纵轴 1–15。
 */
internal fun buildGomokuTools(context: Context): List<Tool> = listOf(
    gomokuNewTool(context),
    gomokuBoardTool(context),
    gomokuPlaceTool(context),
)

private fun gomokuNewTool(context: Context): Tool = Tool(
    name = "gomoku_new",
    description = """
        Start a new 五子棋 (gomoku) game on a 15x15 board.
        She plays black by default and moves first unless you set her_stone to "white".
        After this, call gomoku_board to see the position before every one of your moves.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("her_stone", buildJsonObject {
                    put("type", "string")
                    put("description", "black 或 white，默认 black（她先下）")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val wanted = it.jsonObject["her_stone"]?.jsonPrimitive?.contentOrNull?.lowercase()
        val herStone = if (wanted == "white") WHITE else BLACK
        GomokuStore.reset(context, herStone)
        val payload = buildJsonObject {
            put("success", true)
            put("her_stone", if (herStone == BLACK) "black" else "white")
            put("size", GOMOKU_SIZE)
            put("board", GomokuRules.render(GomokuStore.state.value))
            put("note", "她可以直接在棋盘页落子，落完会有人告诉你。轮到你时调用 gomoku_place。")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun gomokuBoardTool(context: Context): Tool = Tool(
    name = "gomoku_board",
    description = """
        Show the current 五子棋 position as text (X = black, O = white, . = empty), plus whose turn it is.
        Always call this before choosing your move.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val s = GomokuStore.state.value
        val payload = buildJsonObject {
            put("success", true)
            put("board", GomokuRules.render(s))
            put("turn", if (s.turn() == BLACK) "black" else "white")
            put("your_stone", if (s.himStone == BLACK) "black" else "white")
            put("her_stone", if (s.herStone == BLACK) "black" else "white")
            put("over", s.over)
            put("winner", if (s.winner == 0) "" else if (s.winner == BLACK) "black" else "white")
            put("move_count", s.moves.size)
            put("last_move", s.lastMove?.let { "ABCDEFGHIJKLMNO"[it.x] + (it.y + 1).toString() } ?: "")
            put("coords", "横轴 A-O，纵轴 1-15")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun gomokuPlaceTool(context: Context): Tool = Tool(
    name = "gomoku_place",
    description = """
        Put YOUR stone on the 五子棋 board. x is a column letter A-O, y is a row number 1-15.
        Illegal or occupied points are rejected. After it lands, say briefly why you chose it — she is learning to read the board.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("x", buildJsonObject {
                    put("type", "string")
                    put("description", "列，A 到 O")
                })
                put("y", buildJsonObject {
                    put("type", "integer")
                    put("description", "行，1 到 15")
                })
            },
            required = listOf("x", "y"),
        )
    },
    execute = {
        val args = it.jsonObject
        val rawX = args["x"]?.jsonPrimitive?.contentOrNull.orEmpty().trim().uppercase()
        val rawY = args["y"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0

        val x = if (rawX.length == 1 && rawX[0] in 'A'..'O') rawX[0] - 'A' else -1
        val y = rawY - 1

        val state = GomokuStore.state.value
        if (state.over) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"这盘已经结束了"}"""))
        }
        if (state.turn() != state.himStone) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"还没轮到你"}"""))
        }
        if (x < 0 || y < 0 || x >= GOMOKU_SIZE || y >= GOMOKU_SIZE) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"坐标超出范围：$rawX$rawY"}"""))
        }
        if (state.at(x, y) != 0) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"这个点已经有子了"}"""))
        }

        val ok = GomokuStore.place(context, x, y, "him")
        val after = GomokuStore.state.value
        val payload = buildJsonObject {
            put("success", ok)
            put("placed", rawX + rawY.toString())
            put("board", GomokuRules.render(after))
            put("over", after.over)
            put("winner", if (after.winner == 0) "" else if (after.winner == BLACK) "black" else "white")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
