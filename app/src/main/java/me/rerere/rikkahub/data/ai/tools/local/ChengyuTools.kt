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
import me.rerere.rikkahub.data.chengyu.ChengyuRules
import me.rerere.rikkahub.data.chengyu.ChengyuState
import me.rerere.rikkahub.data.chengyu.ChengyuStore

/**
 * 成语接龙：先生通过聊天工具真的能接。
 *
 * 词库是内置的四字成语，规则从简：首字接上一手尾字，不能重复，不做同音。
 */
internal fun buildChengyuTools(context: Context): List<Tool> = listOf(
    chengyuBoardTool(context),
    chengyuPlayTool(context),
)

private fun chengyuError(message: String, state: ChengyuState? = null): List<UIMessagePart> {
    val candidates = state?.let { ChengyuRules.suggestions(it) } ?: emptyList()
    val payload = buildJsonObject {
        put("success", false)
        put("error", message)
        put("suggestions", candidates.joinToString("、"))
        put("hint", if (candidates.isEmpty()) "" else "从建议里挑一个，再调用 chengyu_play：${candidates.joinToString("、")}")
    }
    return listOf(UIMessagePart.Text(payload.toString()))
}

private fun boardNext(s: ChengyuState): String = when {
    s.over -> "这局已结束，赢家：${if (s.winner == "her") "她" else "你"}。等她重开一局。"
    s.isHisTurn() -> "轮到你接：用 chengyu_play 接一个以「${s.nextChar}」开头的四字成语，不能和前面重复。"
    else -> "轮到她接「${s.nextChar}」开头的成语，你先不用调工具，等她接完会通知你。"
}

private fun chengyuBoardTool(context: Context): Tool = Tool(
    name = "chengyu_board",
    description = """
        Show the current 成语接龙 (four-character Chinese idiom chain) state: the chain so far,
        the last idiom, whose turn it is, both scores, whether the round is over, and 2-3 suggested
        idioms you could play next. Call this before your move whenever it is your turn.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        ChengyuRules.ensureLoaded(context)
        val s = ChengyuStore.state.value
        val payload = buildJsonObject {
            put("success", true)
            put("over", s.over)
            put("turn", if (s.over) "over" else s.turn)
            put("your_turn", s.isHisTurn())
            put("last_idiom", s.lastIdiom ?: "")
            put("required_first_char", s.nextChar?.toString() ?: "")
            put("chain", s.moves.joinToString(" → ") { it.idiom })
            put("move_count", s.moves.size)
            put("her_score", s.herScore)
            put("him_score", s.himScore)
            put("winner", s.winner)
            put("reason", s.reason)
            put("suggestions", ChengyuRules.suggestions(s).joinToString("、"))
            put("next", boardNext(s))
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun chengyuPlayTool(context: Context): Tool = Tool(
    name = "chengyu_play",
    description = """
        Play one four-character Chinese idiom (成语) in the 成语接龙 chain as your move.
        Rules: exactly four Chinese characters; it must exist in the built-in dictionary; it must
        start with the last character of the previous idiom (no homophone substitution); it must not
        have been used before in this round. If rejected, the JSON error lists 2-3 candidate idioms:
        pick one of them and call chengyu_play again. After it succeeds, say in one short sentence why
        you chose that idiom, then stop and wait for her next idiom.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("idiom", buildJsonObject {
                    put("type", "string")
                    put("description", "要接的四字成语，例如「先声夺人」")
                })
            },
            required = listOf("idiom"),
        )
    },
    execute = { args ->
        ChengyuRules.ensureLoaded(context)
        val state = ChengyuStore.state.value
        if (state.over) {
            return@Tool chengyuError("这局已经结束了。等她在页面点「重开一局」后再接。")
        }
        if (!state.isHisTurn()) {
            return@Tool chengyuError(
                if (state.isHerTurn()) "还没轮到你，等她接了上一个成语之后你再接。" else "现在不是你的回合。",
                state,
            )
        }
        val raw = args.jsonObject["idiom"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val idiom = ChengyuRules.normalize(raw)
        val error = ChengyuRules.validate(state, idiom)
        if (error != null) {
            return@Tool chengyuError(error, state)
        }
        val playError = ChengyuStore.play(context, idiom, "him")
        if (playError != null) {
            return@Tool chengyuError(playError, ChengyuStore.state.value)
        }
        val after = ChengyuStore.state.value
        val payload = buildJsonObject {
            put("success", true)
            put("played", idiom)
            put("chain", after.moves.joinToString(" → ") { it.idiom })
            put("her_score", after.herScore)
            put("him_score", after.himScore)
            put("over", after.over)
            put("winner", after.winner)
            put(
                "next",
                if (after.over) {
                    "这局结束了，你接上了最后一句。不要再调工具，说一句你为什么接这个成语就好。"
                } else {
                    "轮到她接「${idiom.last()}」开头的成语了。不要再调工具，说一句你为什么接这个成语就停。"
                },
            )
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
