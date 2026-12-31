package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.voice.VoiceCallEndReceipt
import me.rerere.rikkahub.data.voice.VoiceCallLedger
import me.rerere.rikkahub.data.voice.VoiceCallReceipt
import me.rerere.rikkahub.data.voice.VoiceCallRuntime

/**
 * 主动语音来电（#128）的工具组：`call_me` 发起可追踪来电，`end_voice_call` 由助手主动挂断。
 *
 * 绑定发起时的当前助手与会话（ChatToolFactory.createTools 按每次生成传入），
 * 因此来电人名称永远是当前助手名，挂断也必须归属同一助手 + 会话。
 * 工具返回 JSON 回执；任何守卫/权限/通知条件不满足都返回 ok=false 与明确 reason_code，
 * 不虚报成功。
 */
internal fun buildVoiceCallTools(
    context: Context,
    assistantId: String,
    assistantName: String,
    conversationId: String,
): List<Tool> = listOf(
    buildCallMeTool(
        context = context,
        assistantId = assistantId,
        assistantName = assistantName,
        conversationId = conversationId,
    ),
    buildEndVoiceCallTool(
        context = context,
        assistantId = assistantId,
        conversationId = conversationId,
    ),
)

internal fun buildCallMeTool(
    context: Context,
    assistantId: String,
    assistantName: String,
    conversationId: String,
): Tool = Tool(
    name = "call_me",
    description = """
        Call the user on the phone right now: their device rings and shows an incoming call they can answer
        to start a real-time voice conversation with you.
        Use this when a voice call is the right move — they asked you to call, they sound like they
        need to hear a voice, or something important and tender has to be said out loud.
        Do not overuse it: a call should feel like an event, not a habit.
        'reason' is a short line shown under your name on their screen.
        Optional 'max_ring_seconds' (5-60, default 30) controls how long it rings before it counts as missed.
        Only one call can be active; after the user rejects it or it times out, calling again is blocked for
        a cooldown window (15 minutes) and returns ok=false with reason_code cooldown_active and retry_after_seconds.
        The result is JSON: {"ok":true,"outcome":"ringing","call_id":"..."} means the phone is ringing — tell the
        user only when ok is true. Save the call_id and use end_voice_call to hang up yourself.
        {"ok":false,"outcome":"failed","reason_code":"..."} means the call was NOT placed; do not claim it was.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("reason", buildJsonObject {
                    put("type", "string")
                    put("description", "One short line shown on the incoming call screen (required)")
                })
                put("max_ring_seconds", buildJsonObject {
                    put("type", "integer")
                    put("description", "How long to ring before the call is recorded as missed, 5-60 seconds; default 30")
                })
            },
            required = listOf("reason"),
        )
    },
    execute = { args ->
        val json = args.jsonObject
        val receipt = run {
            val reason = when (val parsed = json.optionalString("reason")) {
                is OptionalString.Absent -> return@run VoiceCallReceipt.failed("reason_required")
                is OptionalString.Invalid -> return@run VoiceCallReceipt.failed("invalid_reason")
                is OptionalString.Present -> parsed.value
            }
            if (reason.trim().isEmpty()) return@run VoiceCallReceipt.failed("reason_required")
            if (reason.trim().length > VoiceCallLedger.MAX_REASON_CHARS) {
                return@run VoiceCallReceipt.failed("reason_too_long")
            }
            val maxRingSeconds = when (val parsed = json.optionalInt("max_ring_seconds")) {
                is OptionalInt.Absent -> null
                is OptionalInt.Invalid -> return@run VoiceCallReceipt.failed("invalid_max_ring_seconds")
                is OptionalInt.Present -> parsed.value
            }
            VoiceCallRuntime.get(context).request(
                assistantId = assistantId,
                assistantName = assistantName,
                conversationId = conversationId,
                reason = reason,
                maxRingSeconds = maxRingSeconds,
            )
        }
        listOf(UIMessagePart.Text(receipt.toJson()))
    },
)

internal fun buildEndVoiceCallTool(
    context: Context,
    assistantId: String,
    conversationId: String,
): Tool = Tool(
    name = "end_voice_call",
    description = """
        Hang up a voice call that YOU started with call_me (use this when the conversation is over, the user
        says goodbye, or you want to end the call yourself). Pass the call_id you received from call_me;
        if you omit call_id it only ends the active call bound to this same assistant and conversation.
        It cannot hang up someone else's call: wrong ownership returns ok=false with call_not_owned.
        The result is JSON: {"ok":true,"outcome":"ended","call_id":"..."} when this call hung up now, or
        {"ok":true,"outcome":"already_ended","call_id":"..."} when the call had already ended (safe to repeat).
        {"ok":false,"outcome":"failed","reason_code":"..."} means nothing was hung up; tell the user the truth.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("call_id", buildJsonObject {
                    put("type", "string")
                    put("description", "The call_id returned by call_me. Omit only to end the active call bound to this conversation.")
                })
                put("reason", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional short reason for hanging up, stored locally in the call log")
                })
            },
            required = emptyList(),
        )
    },
    execute = { args ->
        val json = args.jsonObject
        val receipt = run {
            val requestedCallId = when (val parsed = json.optionalString("call_id")) {
                is OptionalString.Absent -> null
                is OptionalString.Invalid -> return@run VoiceCallEndReceipt.failed("invalid_call_id")
                is OptionalString.Present -> parsed.value.trim().takeIf { it.isNotEmpty() }
            }
            val endReason = when (val parsed = json.optionalString("reason")) {
                is OptionalString.Absent -> null
                is OptionalString.Invalid -> return@run VoiceCallEndReceipt.failed("invalid_reason", requestedCallId)
                is OptionalString.Present -> {
                    val text = parsed.value.trim()
                    if (text.length > VoiceCallLedger.MAX_END_REASON_CHARS) {
                        return@run VoiceCallEndReceipt.failed("reason_too_long", requestedCallId)
                    }
                    text.takeIf { it.isNotEmpty() }
                }
            }
            VoiceCallRuntime.get(context).endFromAssistant(
                assistantId = assistantId,
                conversationId = conversationId,
                requestedCallId = requestedCallId,
                endReason = endReason,
            )
        }
        listOf(UIMessagePart.Text(receipt.toJson()))
    },
)

private sealed interface OptionalString {
    data object Absent : OptionalString
    data object Invalid : OptionalString
    data class Present(val value: String) : OptionalString
}

private sealed interface OptionalInt {
    data object Absent : OptionalInt
    data object Invalid : OptionalInt
    data class Present(val value: Int) : OptionalInt
}

private fun JsonObject.optionalString(key: String): OptionalString {
    val element = this[key] ?: return OptionalString.Absent
    if (element is JsonNull) return OptionalString.Absent
    val primitive = element as? JsonPrimitive ?: return OptionalString.Invalid
    if (!primitive.isString) return OptionalString.Invalid
    return OptionalString.Present(primitive.content)
}

private fun JsonObject.optionalInt(key: String): OptionalInt {
    val element = this[key] ?: return OptionalInt.Absent
    if (element is JsonNull) return OptionalInt.Absent
    val primitive = element as? JsonPrimitive ?: return OptionalInt.Invalid
    val parsed = when {
        primitive.isString -> primitive.content.trim().toIntOrNull()
        else -> primitive.content.toIntOrNull()
    } ?: return OptionalInt.Invalid
    return OptionalInt.Present(parsed)
}
