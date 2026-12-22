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
import me.rerere.rikkahub.data.ershidian.ErshidianStore

/**
 * 24 点：它陪她一起算。
 *
 * 题目、判分全在本地；模型只能看题、提交自己的算式、要一个小提示。
 */
internal fun buildErshidianTools(context: Context): List<Tool> = listOf(
    ershidianBoardTool(context),
    ershidianAnswerTool(context),
    ershidianHintTool(context),
)

private fun ershidianBoardTool(context: Context): Tool = Tool(
    name = "ershidian_board",
    description = """
        Show the current 24点 puzzle: four numbers from 1-13, whether she or you have solved it, and the scores.
        Use each of the four numbers exactly once with + - × ÷ and parentheses to make 24.
        Call this before submitting an answer.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        ErshidianStore.ensureRound(context)
        val s = ErshidianStore.state.value
        val payload = buildJsonObject {
            put("success", true)
            put("numbers", s.numbers.joinToString(" "))
            put("rule", "用这 4 个数字各一次，只允许 + - × ÷ 和括号，算出 24。")
            put("her_solved", s.herSolved)
            put("her_answer", s.herAnswer)
            put("him_solved", s.himSolved)
            put("him_answer", s.himAnswer)
            put("her_score", s.herScore)
            put("him_score", s.himScore)
            put("her_streak", s.herStreak)
            put("rounds", s.rounds)
            put("note", "还没答就用 ershidian_answer 提交算式；想给她一点提示就用 ershidian_hint。")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun ershidianAnswerTool(context: Context): Tool = Tool(
    name = "ershidian_answer",
    description = """
        Submit YOUR solution to the current 24点 puzzle. Use the four numbers in the puzzle once each and + - × ÷ and parentheses. Example: (3+3)×(4+4). Wrong answers return a Chinese error and you may try again.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("expression", buildJsonObject {
                    put("type", "string")
                    put("description", "只含四个数字、+ - × ÷ 和括号的算式，例如 (3+3)×(4+4)")
                })
            },
            required = listOf("expression"),
        )
    },
    execute = {
        val expression = it.jsonObject["expression"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val payload = buildJsonObject {
            if (expression.isEmpty()) {
                put("success", false)
                put("error", "expression 不能为空，请写一个算式，例如 (3+3)×(4+4)。")
            } else {
                val check = ErshidianStore.answerAsHim(context, expression)
                put("success", check.ok)
                if (check.ok) {
                    put("message", check.message)
                    put("expression", check.expression)
                } else {
                    put("error", check.message)
                    put("note", "可以换一个算式再试一次。")
                }
            }
            val s = ErshidianStore.state.value
            put("numbers", s.numbers.joinToString(" "))
            put("him_solved", s.himSolved)
            put("her_solved", s.herSolved)
            put("him_score", s.himScore)
            put("her_score", s.herScore)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun ershidianHintTool(context: Context): Tool = Tool(
    name = "ershidian_hint",
    description = """
        Get one small hint for the current 24点 puzzle (a first calculation step taken from a valid solution). Tell her only this step, never the whole expression.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        ErshidianStore.ensureRound(context)
        val s = ErshidianStore.state.value
        val hint = ErshidianStore.hint()
        val payload = buildJsonObject {
            put("success", hint != null)
            put("numbers", s.numbers.joinToString(" "))
            if (hint != null) {
                put("hint", hint)
                put("note", "只把这个小步骤告诉她，不要直接说出完整算式。")
            } else {
                put("error", "这题暂时没有可用提示。")
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
