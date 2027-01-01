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
import me.rerere.rikkahub.data.pet.PetStore
import kotlin.uuid.Uuid

/**
 * 宠物：它能看状态、能照顾。
 */
internal fun buildPetTools(context: Context, assistantId: Uuid): List<Tool> = listOf(
    petStatusTool(context),
    petCareTool(context),
)

private fun petStatusTool(context: Context): Tool = Tool(
    name = "pet_status",
    description = """
        Check the pet's current state: food, water, mood, health and recent events.
        Call it when she mentions the pet, or when you want to know whether it needs something.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val state = PetStore.loadSettled(context, assistantId)
        val payload = buildJsonObject {
            put("success", true)
            put("name", state.name)
            put("food", state.food.toInt())
            put("water", state.water.toInt())
            put("mood", state.mood.toInt())
            put("health", state.health.toInt())
            put("state", state.moodLabel)
            put("boarding", state.boarding)
            put("recent", buildJsonArray {
                state.events.takeLast(5).forEach { event ->
                    add(buildJsonObject {
                        put("at", event.at)
                        put("action", event.action)
                        put("message", event.message)
                    })
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun petCareTool(context: Context): Tool = Tool(
    name = "pet_care",
    description = """
        Take care of the pet. action: "feed" | "water" | "pet" | "play" | "tidy" | "sleep" | "board" | "return".
        Use it when she asks you to look after it, or when pet_status shows something is low.
        Do not spam it — one meaningful action at a time.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("feed"))
                        add(JsonPrimitive("water"))
                        add(JsonPrimitive("pet"))
                        add(JsonPrimitive("play"))
                        add(JsonPrimitive("tidy"))
                        add(JsonPrimitive("sleep"))
                        add(JsonPrimitive("board"))
                        add(JsonPrimitive("return"))
                    })
                })
            },
            required = listOf("action"),
        )
    },
    execute = {
        val action = it.jsonObject["action"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val (state, message) = PetStore.care(context, assistantId, action)
        val payload = buildJsonObject {
            put("success", true)
            put("action", action)
            put("message", message)
            put("food", state.food.toInt())
            put("water", state.water.toInt())
            put("mood", state.mood.toInt())
            put("health", state.health.toInt())
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
