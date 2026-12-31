package me.rerere.rikkahub.data.ai.tools.local

import me.rerere.rikkahub.data.voice.VoiceTonePresets
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import android.content.Context
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.voice.VoiceBubbleMaker
import me.rerere.tts.provider.TTSManager

/**
 * 发一条语音条：合成英文语音，挂到消息里，显示成可播放的气泡。
 *
 * 要不要发由它自己判断——语气比内容重要的时候才发。
 */
internal fun buildVoiceMessageTool(
    context: Context,
    ttsManager: TTSManager,
    settingsStore: SettingsStore,
): Tool = Tool(
    name = "send_voice_message",
    description = """
        Send the user a voice message (an audio bubble they can tap to play).
        'en' is what the voice actually says, in English, natural spoken phrasing.
        'zh' is the Chinese translation, shown when the user taps 转文字.
        Use your own judgement: send voice when tone matters — tenderness, teasing,
        quiet scolding, saying goodnight — not for long technical answers or lists.
        In the chat reply, still write the text you want them to read; the bubble carries the voice.
        Keep 'en' short: one to three sentences.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("en", buildJsonObject {
                    put("type", "string")
                    put("description", "English text that the voice will speak")
                })
                put("zh", buildJsonObject {
                    put("type", "string")
                    put("description", "Chinese translation shown under 转文字")
                })
                put("tone", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional voice tone id: " + VoiceTonePresets.all.joinToString(", ") { it.id })
                    put("enum", buildJsonArray { VoiceTonePresets.all.forEach { add(JsonPrimitive(it.id)) } })
                })
            },
            required = listOf("en", "zh"),
        )
    },
    execute = {
        val args = it.jsonObject
        val en = args["en"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val zh = args["zh"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val tone = args["tone"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        if (en.isEmpty()) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"en is empty"}"""))
        }
        val provider = settingsStore.settingsFlow.value.getSelectedTTSProvider()
            ?: return@Tool listOf(
                UIMessagePart.Text("""{"success":false,"error":"还没有选择语音合成服务"}""")
            )
        val path = VoiceBubbleMaker.make(
            context = context,
            ttsManager = ttsManager,
            provider = provider,
            text = en,
            toneId = tone,
        ) ?: return@Tool listOf(
            UIMessagePart.Text("""{"success":false,"error":"语音生成失败"}""")
        )

        listOf(
            UIMessagePart.Audio(
                url = path,
                metadata = buildJsonObject {
                    put("kind", "voice")
                    put("en", en)
                    put("zh", zh)
                    if (tone != null) put("tone", tone)
                },
            ),
        )
    },
)
