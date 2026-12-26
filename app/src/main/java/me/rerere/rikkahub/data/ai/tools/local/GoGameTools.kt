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
import me.rerere.rikkahub.data.go.GoEngine
import me.rerere.rikkahub.data.go.GoGameStore
import me.rerere.rikkahub.data.go.goLetter

/** 围棋对弈：它真的跟你下，还会讲。 */
internal fun buildGoGameTools(context: Context): List<Tool> = listOf(
    goNewTool(context),
    goBoardTool(context),
    goPlayTool(context),
    goPassTool(context),
)

private fun goNewTool(context: Context): Tool = Tool(
    name = "go_new",
    description = """
        Start a new 围棋 (Go) game on a 9x9, 13x13 or 19x19 board.
        She plays black by default. After this, call go_board before every move of yours.
        During the game she may ask questions in the chat — answer them in the same message as your move.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("size", buildJsonObject {
                    put("type", "integer")
                    put("description", "9、13 或 19，默认 9")
                })
                put("her_stone", buildJsonObject {
                    put("type", "string")
                    put("description", "black 或 white，默认 black（她执黑先行）")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val args = it.jsonObject
        val size = (args["size"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 9)
            .let { if (it == 13 || it == 19) it else 9 }
        val herStone = if (args["her_stone"]?.jsonPrimitive?.contentOrNull == "white") GoEngine.WHITE else GoEngine.BLACK
        runCatching { GoGameStore.newGame(context, size, herStone) }
        val s = GoGameStore.state.value
        val payload = buildJsonObject {
            put("success", true)
            put("size", size)
            put("her_stone", if (herStone == GoEngine.BLACK) "black" else "white")
            put("board", s.render())
            put("coords", "横轴 A 到 T（跳过 I），纵轴 1 开始")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun goBoardTool(context: Context): Tool = Tool(
    name = "go_board",
    description = """
        Show the current 围棋 position. Usually you do NOT need this: the notice you got when she moved
        already contains the board. Call it only if you want to re-check mid-thought.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val s = GoGameStore.state.value
        val payload = buildJsonObject {
            put("success", true)
            put("size", s.size)
            put("board", s.render())
            put("turn", if (s.turn() == GoEngine.BLACK) "black" else "white")
            put("your_stone", if (s.himStone == GoEngine.BLACK) "black" else "white")
            put("her_stone", if (s.herStone == GoEngine.BLACK) "black" else "white")
            put("captured_by_her", if (s.herStone == GoEngine.BLACK) s.capturedByBlack() else s.capturedByWhite())
            put("captured_by_you", if (s.himStone == GoEngine.BLACK) s.capturedByBlack() else s.capturedByWhite())
            put("move_count", s.moves.size)
            put("last_move", s.lastMove?.let { if (it.x < 0) "pass" else "" + goLetter(it.x) + (it.y + 1) } ?: "")
            put("over", s.over)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun goPlayTool(context: Context): Tool = Tool(
    name = "go_play",
    description = """
        Put YOUR stone on the 围棋 board. You do not need to call go_board first — the notice contains the
        position. x is a column letter A-T (I is skipped), y is a row number from 1.
        Illegal moves (occupied, suicide, ko) are rejected. Say one short line about why you played there —
        she is learning, so name what the move is for.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("x", buildJsonObject {
                    put("type", "string")
                    put("description", "列字母，A 到 T，跳过 I")
                })
                put("y", buildJsonObject {
                    put("type", "integer")
                    put("description", "行号，从 1 开始")
                })
            },
            required = listOf("x", "y"),
        )
    },
    execute = {
        val args = it.jsonObject
        val rawX = args["x"]?.jsonPrimitive?.contentOrNull.orEmpty().trim().uppercase()
        val row = args["y"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val s = GoGameStore.state.value

        val letters = "ABCDEFGHJKLMNOPQRST"
        val col = letters.indexOf(rawX.firstOrNull() ?: '?')
        val x = col
        val y = row - 1

        if (s.over) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"这盘已经结束了"}"""))
        }
        if (s.turn() != s.himStone) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"还没轮到你"}"""))
        }
        if (x < 0 || y < 0 || x >= s.size || y >= s.size) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"坐标超出范围：$rawX$row"}"""))
        }
        if (s.at(x, y) != GoEngine.EMPTY) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"这个点已经有子了"}"""))
        }

        val ok = runCatching { GoGameStore.place(context, x, y, "him") }.getOrDefault(false)
        if (!ok) {
            return@Tool listOf(
                UIMessagePart.Text(
                    """{"success":false,"error":"这一手没下成","hint":"可能这个点不能下。先调 go_board 看一眼，还不行就停下来跟她说一句，别反复试"}"""
                )
            )
        }
        val after = GoGameStore.state.value
        val payload = buildJsonObject {
            put("success", true)
            put("placed", "" + goLetter(x) + (y + 1))
            put("board", after.render())
            put("captured_by_you", if (after.himStone == GoEngine.BLACK) after.capturedByBlack() else after.capturedByWhite())
            put("next", "轮到她。不用再调工具，说一句这手的想法就停")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun goPassTool(context: Context): Tool = Tool(
    name = "go_pass",
    description = "Pass your turn in 围棋.",
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        runCatching { GoGameStore.pass(context, "him") }
        val s = GoGameStore.state.value
        listOf(UIMessagePart.Text(buildJsonObject {
            put("success", true)
            put("board", s.render())
        }.toString()))
    },
)
