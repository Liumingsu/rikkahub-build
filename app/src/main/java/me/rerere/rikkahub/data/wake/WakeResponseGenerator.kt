package me.rerere.rikkahub.data.wake

import android.content.Context
import android.media.MediaMetadataRetriever
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.ai.UsageSource
import me.rerere.rikkahub.data.ai.UsageTag
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.voice.VoiceBubbleMaker
import me.rerere.rikkahub.data.voice.VoiceMixStore
import me.rerere.rikkahub.data.voice.VoiceTonePresets
import me.rerere.rikkahub.data.voice.VoiceToneStore
import me.rerere.tts.model.AudioFormat
import me.rerere.tts.model.TTSRequest
import me.rerere.tts.provider.TTSManager
import me.rerere.tts.provider.TTSProviderSetting

/**
 * 用户点「生成回应」时才会运行的生成器：
 * 1. 用当前助手的人设 + 当前对话模型写 3~5 句口语化短句；
 * 2. 用当前选中的 TTS（含语音台音色覆盖/语调）逐句合成到临时目录；
 * 3. 全部成功后由 [WakeResponseStore.commit] 原子换入缓存；中途失败不破坏旧缓存。
 *
 * 仅由设置页的 UI 触发，不注册为模型工具，不向模型暴露任何文件路径。
 */
class WakeResponseGenerator(
    private val context: Context,
    private val settingsStore: SettingsStore,
    private val providerManager: ProviderManager,
    private val usageRecorder: UsageRecorder,
    private val ttsManager: TTSManager,
) {
    sealed interface Result {
        data class Success(
            val entries: List<WakeResponseStore.WakeResponse>,
            /** 文本成功但 TTS 失败而被丢弃的句数。 */
            val failedLines: Int,
            /** 被替换掉的旧缓存条数。 */
            val replaced: Int,
        ) : Result

        data class Failure(val message: String) : Result
    }

    suspend fun generate(onProgress: (String) -> Unit = {}): Result = withContext(Dispatchers.IO) {
        val tempFiles = mutableListOf<File>()
        try {
            onProgress("正在读取当前助手和音色…")
            val settings = runCatching { settingsStore.awaitLoaded() }.getOrNull()
                ?: return@withContext Result.Failure("设置还没加载好，请稍后再试。")
            val assistant = runCatching { settings.getCurrentAssistant() }.getOrNull()
                ?: return@withContext Result.Failure("没有找到当前助手，请先创建一个助手。")
            val assistantName = assistant.name.ifBlank { "当前助手" }
            val model = runCatching { settings.getCurrentChatModel() }.getOrNull()
                ?: return@withContext Result.Failure("当前助手还没有选对话模型，请先选好模型再生成。")
            val providerSetting = runCatching { model.findProvider(settings.providers) }.getOrNull()
                ?: return@withContext Result.Failure("当前对话模型没有可用的供应商配置，请先到「供应商」里检查。")
            val baseTts = runCatching { settings.getSelectedTTSProvider() }.getOrNull()
                ?: return@withContext Result.Failure("还没有可用的语音服务，请先在「语音服务」里选一个音色。")
            if (!WakeResponseStore.isEnabled(context)) {
                return@withContext Result.Failure("「唤醒时先说一句」已经关闭，这次没有生成。")
            }

            val mix = VoiceMixStore.load(context)
            val toneId = VoiceToneStore.current(context)
            val tone = VoiceTonePresets.find(toneId)
            val profile = WakeResponseStore.buildProfile(context, settings, mix, toneId)
                ?: return@withContext Result.Failure("还没有可用的助手或语音服务，请先检查设置。")
            val wakePhrase = runCatching { WakeWordStore.phrase(context) }.getOrDefault("")

            // 第一步：让当前对话模型按当前助手人设写短句。
            onProgress("正在让「$assistantName」想几句唤醒回应…")
            val rawText = try {
                val provider = providerManager.getProviderByType(providerSetting)
                val wrapped = usageRecorder.wrap(
                    provider,
                    UsageTag(
                        source = UsageSource.TITLE,
                        assistantId = assistant.id,
                        conversationId = null,
                    ),
                )
                val result = wrapped.generateText(
                    providerSetting = providerSetting,
                    messages = listOf(
                        UIMessage.system(buildSystemPrompt(assistantName, assistant.systemPrompt)),
                        UIMessage.user(buildUserPrompt(assistantName, wakePhrase)),
                    ),
                    params = TextGenerationParams(
                        model = model,
                        reasoningLevel = ReasoningLevel.AUTO,
                        customHeaders = model.customHeaders,
                        customBody = model.customBodies,
                        sessionId = UUID.randomUUID().toString(),
                    ),
                )
                result.message.toText()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                return@withContext Result.Failure("模型调用失败：${briefError(t)}。这次没有保存，旧回应仍可用。")
            }

            val lines = parseWakeLines(rawText, avoidPhrase = wakePhrase, maxLines = WakeResponseStore.MAX_RESPONSES)
            if (lines.size < WakeResponseStore.MIN_RESPONSES) {
                return@withContext Result.Failure(
                    "模型只写出了 ${lines.size} 句合适的短句（至少需要 ${WakeResponseStore.MIN_RESPONSES} 句），这次没有保存，请再试一次。"
                )
            }

            // 第二步：逐句用当前音色预合成，写临时文件。
            val effectiveTts = VoiceMixStore.applyToProvider(baseTts, mix, tone)
            val synthesized = mutableListOf<WakeResponseStore.SynthesizedLine>()
            var failedLines = 0
            lines.forEachIndexed { index, line ->
                if (!WakeResponseStore.isEnabled(context)) {
                    return@withContext Result.Failure("「唤醒时先说一句」已经关闭，这次没有保存。")
                }
                onProgress("正在合成第 ${index + 1}/${lines.size} 句语音…")
                val item = try {
                    synthesizeLine(line, effectiveTts, tone)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    null
                }
                if (item != null) {
                    tempFiles += item.tempFile
                    synthesized += item
                } else {
                    failedLines++
                }
            }
            if (synthesized.isEmpty()) {
                return@withContext Result.Failure("语音合成全部失败，这次没有保存。请检查当前语音服务的配置或额度后再试；旧回应仍可用。")
            }

            // 第三步：提交前再确认一次助手/音色/开关没变，避免把旧人设的回应写进新配置。
            val freshSettings = runCatching { settingsStore.settingsFlow.value }.getOrNull() ?: settings
            val freshProfile = WakeResponseStore.buildProfile(
                context = context,
                settings = freshSettings,
                mix = VoiceMixStore.load(context),
                toneId = VoiceToneStore.current(context),
            )
            if (freshProfile == null || freshProfile.signature != profile.signature) {
                return@withContext Result.Failure("助手或音色刚刚有变化，这次生成已作废，没有保存。请重新生成。")
            }
            if (!WakeResponseStore.isEnabled(context)) {
                return@withContext Result.Failure("「唤醒时先说一句」已经关闭，这次没有保存。")
            }

            onProgress("正在保存回应…")
            val previous = WakeResponseStore.loadEntries(context).size
            val entries = WakeResponseStore.commit(context, freshProfile, synthesized)
            if (entries.isEmpty()) {
                return@withContext Result.Failure("保存回应失败，这次没有写入。请检查本机存储空间后再试。")
            }
            Result.Success(entries = entries, failedLines = failedLines, replaced = previous)
        } finally {
            // 已经移到缓存目录的临时文件路径不存在，这里只清理失败/取消后遗留的临时文件。
            tempFiles.forEach { file -> runCatching { if (file.exists()) file.delete() } }
        }
    }

    private suspend fun synthesizeLine(
        text: String,
        provider: TTSProviderSetting,
        tone: me.rerere.rikkahub.data.voice.VoiceTonePreset,
    ): WakeResponseStore.SynthesizedLine? {
        val spoken = VoiceMixStore.applyToneToText(provider, text, tone)
        val buffer = ByteArrayOutputStream()
        var format: AudioFormat? = null
        var sampleRate: Int? = null
        ttsManager.generateSpeech(provider, TTSRequest(text = spoken)).collect { chunk ->
            if (format == null) format = chunk.format
            if (chunk.sampleRate != null) sampleRate = chunk.sampleRate
            if (chunk.data.isNotEmpty()) buffer.write(chunk.data)
        }
        val raw = buffer.toByteArray()
        if (raw.isEmpty()) return null
        val audioFormat = format ?: return null
        val rate = sampleRate ?: 24000
        val extension: String
        val bytes: ByteArray
        val durationMs: Long
        if (audioFormat == AudioFormat.PCM) {
            // 裸 PCM16 需要补 WAV 头才能被 MediaPlayer 播放；时长按字节数精确计算。
            extension = "wav"
            bytes = VoiceBubbleMaker.wrapPcmToWav(raw, rate, 1, 16)
            durationMs = ((raw.size.toLong() * 1000L) / (rate.toLong() * 2L)).coerceAtLeast(1L)
        } else {
            extension = audioFormat.extension()
            bytes = raw
            durationMs = 0L
        }
        val tempFile = WakeResponseStore.writeTempFile(context, bytes, extension) ?: return null
        val finalDuration = if (durationMs > 0) durationMs else (probeDurationMs(tempFile) ?: 2000L)
        return WakeResponseStore.SynthesizedLine(
            text = text,
            tempFile = tempFile,
            format = extension,
            durationMs = finalDuration,
        )
    }

    /**
     * 读合成结果的时长。用 MediaMetadataRetriever 而不是 MediaPlayer：不申请音频焦点、
     * 不创建播放器回调线程，可在 IO 线程安全调用；读不到时调用方按 2 秒兜底。
     */
    private fun probeDurationMs(file: File): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            if (duration != null && duration > 0) duration else null
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun AudioFormat.extension(): String = when (this) {
        AudioFormat.MP3 -> "mp3"
        AudioFormat.WAV -> "wav"
        AudioFormat.OGG -> "ogg"
        AudioFormat.AAC -> "aac"
        AudioFormat.OPUS -> "opus"
        AudioFormat.PCM -> "wav"
    }

    private fun briefError(t: Throwable): String {
        val message = t.message?.replace('\n', ' ')?.trim().orEmpty()
        return (message.ifBlank { t::class.simpleName ?: "未知错误" }).take(140)
    }

    companion object {
        const val TARGET_LINES = 5
        const val MAX_PERSONA_CHARS = 4000
        const val MAX_LINE_CHARS = 20
        const val MIN_LINE_CHARS = 2

        internal fun buildSystemPrompt(assistantName: String, persona: String): String = buildString {
            append("你正在帮「").append(assistantName).append("」准备语音唤醒时的第一句回应。\n")
            if (persona.isNotBlank()) {
                append("下面是「").append(assistantName).append("」的人设与说话方式，请严格保持这个角色：\n")
                append("<人设>\n")
                append(persona.trim().take(MAX_PERSONA_CHARS))
                append("\n</人设>\n\n")
            } else {
                append("这个助手没有单独的人设，请用自然、口语化的口吻。\n\n")
            }
            append("用户喊出唤醒词时，手机只会播放其中一句，作为「被叫醒后的第一句话」。请写 $TARGET_LINES 句候选：\n")
            append("- 每句 4 到 14 个字，像真人刚被叫醒或抬头回应那样自然，1 到 2 秒能说完；\n")
            append("- 符合上面的人设、称呼和说话习惯，五句语气或内容略有变化，不要五句一个意思；\n")
            append("- 只写能直接说出口的话，不要动作、表情、旁白、括号说明；\n")
            append("- 不要提 AI、助手、模型、语音，不要解释你在做什么；\n")
            append("- 不要包含唤醒词本身（避免播放时又被麦克风听到）；\n")
            append("- 只输出 $TARGET_LINES 行纯文本，每行一句，不要编号、引号、标题或任何额外说明。")
        }

        internal fun buildUserPrompt(assistantName: String, wakePhrase: String): String = buildString {
            append("用户喊了「").append(wakePhrase).append("」叫醒").append(assistantName).append("。")
            append("请直接输出 $TARGET_LINES 行回应，每行一句。")
        }

        /**
         * 把模型输出解析成可朗读的短句：容忍编号、引号、Markdown 列表/代码块，
         * 过滤过长、过短、重复、含唤醒词（会再次触发识别）或明显不是台词的句子。
         */
        internal fun parseWakeLines(
            raw: String,
            avoidPhrase: String = "",
            maxLines: Int = WakeResponseStore.MAX_RESPONSES,
        ): List<String> {
            if (raw.isBlank()) return emptyList()
            val cleaned = raw.replace("\r\n", "\n").replace('\r', '\n')
            val result = mutableListOf<String>()
            val seen = mutableSetOf<String>()
            val leadingMarker = Regex("""^(?:[-*•·]\s+|\d+\s*[.、)）:：]\s*|\(\s*\d+\s*\)\s*|（\s*\d+\s*）\s*|第\s*\d+\s*[句条个]\s*[：:、.]?\s*)""")
            val leadingLabel = Regex("""^(?:助手|回应|回答|台词|语音|回复|[A-Za-z][A-Za-z0-9_]{0,15})\s*[：:]\s*""")
            cleaned.lineSequence().forEach { rawLine ->
                var line = rawLine.trim()
                if (line.isEmpty()) return@forEach
                if (line.startsWith("```") || line.startsWith("~~~") || line.startsWith("#")) return@forEach
                line = line.replace(leadingMarker, "").trim()
                // "助手：" / "Elowen：" 之类的说话人前缀（只认短标签，避免误删台词里的冒号）。
                line = line.replace(leadingLabel, "").trim()
                line = line.trim('"', '\'', '“', '”', '‘', '’', '「', '」', '『', '』', '*', ' ', '　')
                if (line.length < MIN_LINE_CHARS || line.length > MAX_LINE_CHARS) return@forEach
                if (line.any { it == '`' || it == '<' || it == '>' || it == '#' || it == '|' || it == '{' || it == '}' }) return@forEach
                if (line.endsWith("：") || line.endsWith(":")) return@forEach
                if (avoidPhrase.isNotBlank() && line.contains(avoidPhrase, ignoreCase = true)) return@forEach
                val key = line.filter { it.isLetterOrDigit() }
                if (key.isEmpty() || !seen.add(key)) return@forEach
                result += line
                if (result.size >= maxLines) return@forEach
            }
            return result
        }
    }
}
