package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.soup.SoupCatalogue
import me.rerere.rikkahub.data.soup.SoupCloud
import me.rerere.rikkahub.data.soup.SoupRecord
import me.rerere.rikkahub.data.soup.SoupStore
import kotlin.uuid.Uuid

/**
 * 海龟汤：它当主持人。
 *
 * 它拿到汤面也拿到汤底，规则是只回答"是 / 否 / 是也不是 / 无关"，不许漏底。
 */
internal fun buildSoupTools(context: Context, assistantId: Uuid): List<Tool> = listOf(
    soupStartTool(context),
    soupHintTool(context),
    soupFinishTool(context),
)

private fun soupStartTool(context: Context): Tool = Tool(
    name = "soup_start",
    description = """
        Start a 海龟汤 (lateral-thinking riddle) where YOU are the host.
        Returns the surface story and, separately, the hidden solution — you must know it to answer,
        but never reveal it until she gives up or solves it.
        Hosting rules: answer her questions with only 是 / 否 / 是也不是 / 无关, then one short line of
        flavour if needed. If she asks something outside the solution, say 无关.
        Two players: she guesses, and you may reason aloud as a fellow player without leaking the solution.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("difficulty", buildJsonObject {
                    put("type", "string")
                    put("description", "轻松 | 正常 | 困难，或者省略随便挑一道没玩过的")
                })
                put("puzzle_id", buildJsonObject {
                    put("type", "string")
                    put("description", "想指定某一题时填它的 id 或标题")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        SoupCloud.ensure(context)
        val args = it.jsonObject
        val wanted = args["puzzle_id"]?.jsonPrimitive?.contentOrNull
        val difficulty = args["difficulty"]?.jsonPrimitive?.contentOrNull

        val state = SoupStore.load(context, assistantId)
        val puzzle = if (!wanted.isNullOrBlank()) {
            SoupCatalogue.find(wanted)
        } else {
            val pool = SoupCatalogue.unplayed(state)
            val filtered = if (!difficulty.isNullOrBlank()) {
                pool.filter { it.difficulty == difficulty }.ifEmpty { pool }
            } else {
                pool
            }
            filtered.randomOrNull()
        } ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"没找到这道题"}"""))

        // 记成「没猜完的那碗」，页面下次进来能接着猜
        SoupStore.startCurrent(context, assistantId, puzzle)

        val payload = buildJsonObject {
            put("success", true)
            put("id", puzzle.id)
            put("title", puzzle.title)
            put("difficulty", puzzle.difficulty)
            put("surface", puzzle.surface)
            put("solution_secret", puzzle.solution)
            put("hint_count", puzzle.hints.size)
            put(
                "rule",
                "只回答 是 / 否 / 是也不是 / 无关。汤底绝不能直接说，除非她说放弃或者自己猜出来。",
            )
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun soupHintTool(context: Context): Tool = Tool(
    name = "soup_hint",
    description = """
        Give the next hint for the current 海龟汤. Call it only when she asks for one or is clearly stuck.
        The hint is a nudge, not the answer.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("puzzle_id", buildJsonObject {
                    put("type", "string")
                    put("description", "题的 id 或标题")
                })
                put("index", buildJsonObject {
                    put("type", "integer")
                    put("description", "第几个提示，从 0 开始")
                })
            },
            required = listOf("puzzle_id"),
        )
    },
    execute = {
        SoupCloud.ensure(context)
        val args = it.jsonObject
        val key = args["puzzle_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val index = args["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val puzzle = SoupCatalogue.find(key)
            ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"没找到这道题"}"""))
        val hint = puzzle.hints.getOrNull(index.coerceAtLeast(0))
            ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"没有更多提示了"}"""))
        val payload = buildJsonObject {
            put("success", true)
            put("hint", hint)
            put("remaining", (puzzle.hints.size - index - 1).coerceAtLeast(0))
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun soupFinishTool(context: Context): Tool = Tool(
    name = "soup_finish",
    description = """
        Close the current 海龟汤 round: record whether she solved it, then reveal the full solution
        and give a short verdict on how close she got.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("puzzle_id", buildJsonObject {
                    put("type", "string")
                    put("description", "题的 id 或标题")
                })
                put("solved", buildJsonObject {
                    put("type", "boolean")
                    put("description", "她猜出来了没有")
                })
            },
            required = listOf("puzzle_id", "solved"),
        )
    },
    execute = {
        SoupCloud.ensure(context)
        val args = it.jsonObject
        val key = args["puzzle_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val solved = args["solved"]?.jsonPrimitive?.contentOrNull == "true"
        val puzzle = SoupCatalogue.find(key)
            ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"没找到这道题"}"""))

        val state = SoupStore.load(context, assistantId)
        val previous = state.records.firstOrNull { it.puzzleId == puzzle.id }
        SoupStore.record(
            context,
            assistantId,
            SoupRecord(
                puzzleId = puzzle.id,
                solved = solved,
                questions = previous?.questions ?: 0,
                hintsUsed = previous?.hintsUsed ?: 0,
            ),
        )
        // 猜中/揭晓了，这碗就不算「没猜完」了
        SoupStore.clearCurrent(context, assistantId, puzzle.id)

        val payload = buildJsonObject {
            put("success", true)
            put("solution", puzzle.solution)
            put("solved", solved)
            put("played_total", SoupStore.load(context, assistantId).records.size)
            put("catalogue_size", SoupCatalogue.puzzles.size)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

/** 给别处用，避免未使用告警 */
internal val soupToolNames = listOf(JsonPrimitive("soup_start"), JsonPrimitive("soup_hint"), JsonPrimitive("soup_finish"))
