package me.rerere.rikkahub.data.ai.tools.local

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus

/**
 * 它主动打一通电话过来。手机上会弹出接听页。
 */
internal fun buildCallMeTool(
    eventBus: AppEventBus,
    settingsStore: SettingsStore,
): Tool = Tool(
    name = "call_me",
    description = """
        Call the user on the phone right now: their device shows an incoming call they can answer
        to start a voice conversation with you.
        Use this when a voice call is the right move — they asked you to call, they sound like they
        need to hear a voice, or something important and tender has to be said out loud.
        Do not overuse it: a call should feel like an event, not a habit.
        'reason' is a short line shown under your name on their screen.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("reason", buildJsonObject {
                    put("type", "string")
                    put("description", "One short line shown on the incoming call screen")
                })
            },
            required = listOf("reason"),
        )
    },
    execute = {
        val reason = it.jsonObject["reason"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val callerName = settingsStore.settingsFlow.value.assistants
            .firstOrNull()?.name
            .orEmpty()
        eventBus.emit(AppEvent.IncomingCall(callerName = callerName, reason = reason))
        listOf(UIMessagePart.Text("""{"success":true}"""))
    },
)
