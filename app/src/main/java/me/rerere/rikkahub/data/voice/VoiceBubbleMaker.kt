package me.rerere.rikkahub.data.voice

import android.content.Context
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.PresetReverb
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.WeakHashMap
import kotlinx.coroutines.flow.collect
import me.rerere.tts.model.AudioChunk
import me.rerere.tts.model.AudioFormat
import me.rerere.tts.model.TTSRequest
import me.rerere.tts.provider.TTSManager
import me.rerere.tts.provider.TTSProviderSetting

/**
 * 把一段文字合成成语音文件，放在应用私有目录里，消息里挂它的路径。
 *
 * 合成时套用语音台参数（音色覆盖）和语气（MiMo 风格标签 / Step 语气说明）；
 * 播放时再按语音台 + 语气倍率调语速、音调、空间感和距离感。
 */
object VoiceBubbleMaker {
    /** 播放器 -> 为它开的混响器，停止/播完/出错时一起关掉，避免音频效果泄漏。 */
    private val reverbs = WeakHashMap<MediaPlayer, PresetReverb>()

    private fun releaseAudio(player: MediaPlayer) {
        reverbs.remove(player)?.let { reverb ->
            runCatching { reverb.enabled = false }
            runCatching { reverb.release() }
        }
        runCatching { player.release() }
    }

    /** 停下并释放播放器（连同混响器）。 */
    fun release(player: MediaPlayer?) {
        if (player == null) return
        runCatching { player.stop() }
        releaseAudio(player)
    }

    private fun applyTuning(player: MediaPlayer, tuning: VoiceTuning) {
        runCatching {
            player.playbackParams = PlaybackParams()
                .setSpeed(tuning.speed)
                .setPitch(tuning.pitch)
        }
        runCatching { player.setVolume(tuning.volume, tuning.volume) }
        if (tuning.reverb > 0.01f) {
            runCatching {
                val reverb = PresetReverb(0, player.audioSessionId)
                reverb.preset = when {
                    tuning.reverb >= 0.66f -> PresetReverb.PRESET_LARGEHALL
                    tuning.reverb >= 0.33f -> PresetReverb.PRESET_MEDIUMHALL
                    else -> PresetReverb.PRESET_SMALLROOM
                }
                reverb.enabled = true
                reverbs[player] = reverb
            }
        }
    }

    private suspend fun ensureSynthesis(
        context: Context,
        ttsManager: TTSManager,
        provider: TTSProviderSetting,
        text: String,
        tone: VoiceTonePreset,
    ): File? = runCatching {
        val mix = VoiceMixStore.load(context)
        val effective = VoiceMixStore.applyToProvider(provider, mix, tone)
        val spoken = VoiceMixStore.applyToneToText(effective, text, tone)
        val dir = File(context.filesDir, "voice").apply { mkdirs() }
        val raw = ByteArrayOutputStream()
        var format: AudioFormat? = null
        var sampleRate: Int? = null
        ttsManager.generateSpeech(effective, TTSRequest(text = spoken)).collect { chunk: AudioChunk ->
            if (format == null) format = chunk.format
            if (sampleRate == null) sampleRate = chunk.sampleRate
            raw.write(chunk.data)
        }
        if (raw.size() == 0) return@runCatching null
        // 有的服务（MiMo / DeepSeek）回的是裸 PCM，直接写成 .mp3 播不出来，要补 WAV 头
        val audioFormat = format ?: AudioFormat.MP3
        val bytes = if (audioFormat == AudioFormat.PCM) {
            wrapPcmToWav(raw.toByteArray(), sampleRate ?: 24000)
        } else {
            raw.toByteArray()
        }
        val ext = if (audioFormat == AudioFormat.PCM) "wav" else audioFormat.name.lowercase()
        val file = File(dir, "voice_${System.currentTimeMillis()}.$ext")
        file.writeBytes(bytes)
        if (file.length() == 0L) null else file
    }.getOrNull()

    /**
     * 生成语音条，返回本地路径，失败返回 null。
     * toneId 不传时用语音台当前选中的语气；生成后记下这条语音用的语气，气泡里可以再换。
     */
    suspend fun make(
        context: Context,
        ttsManager: TTSManager,
        provider: TTSProviderSetting,
        text: String,
        toneId: String? = null,
    ): String? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val tone = VoiceTonePresets.find(toneId ?: VoiceToneStore.current(context))
        val file = ensureSynthesis(context, ttsManager, provider, clean, tone) ?: return null
        VoiceToneStore.assign(context, file.absolutePath, tone.id)
        // 存绝对路径，MediaPlayer 直接认；UI 里再判断要不要加 file://
        return file.absolutePath
    }

    /** 把各种写法的路径统一成文件系统路径。 */
    fun normalize(path: String): String = path
        .removePrefix("file://")
        .removePrefix("file:")

    /**
     * 简单播放：点一下播，再点停。
     * 传 context 就套用语音台参数和这条语音的语气；不传保持旧行为（原速原调）。
     */
    fun togglePlay(
        path: String,
        player: MediaPlayer?,
        onReleased: (MediaPlayer?) -> Unit,
        context: Context? = null,
        toneId: String? = null,
    ) {
        if (player != null) {
            val wasPlaying = runCatching { player.isPlaying }.getOrDefault(false)
            release(player)
            if (wasPlaying) {
                onReleased(null)
                return
            }
        }
        val p = MediaPlayer()
        runCatching {
            p.setDataSource(normalize(path))
            p.setOnCompletionListener {
                releaseAudio(it)
                onReleased(null)
            }
            p.prepare()
            if (context != null) {
                val mix = VoiceMixStore.load(context)
                val tone = toneId?.let { id -> VoiceTonePresets.find(id) }
                    ?: VoiceToneStore.toneFor(context, path)
                applyTuning(p, VoiceMixStore.tuning(mix, tone))
            }
            p.start()
            onReleased(p)
        }.onFailure {
            releaseAudio(p)
            onReleased(null)
        }
    }

    /** 把裸 PCM16 little-endian 包成最小 WAV（RIFF/WAVE/fmt/data），MediaPlayer 才认。 */
    fun wrapPcmToWav(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val out = ByteArrayOutputStream(44 + pcm.size)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.writeIntLe(36 + pcm.size)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        out.writeIntLe(16)
        out.writeShortLe(1)
        out.writeShortLe(channels)
        out.writeIntLe(sampleRate)
        out.writeIntLe(byteRate)
        out.writeShortLe(channels * bitsPerSample / 8)
        out.writeShortLe(bitsPerSample)
        out.write("data".toByteArray(Charsets.US_ASCII))
        out.writeIntLe(pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeIntLe(value: Int) {
        write(value and 0xFF)
        write((value shr 8) and 0xFF)
        write((value shr 16) and 0xFF)
        write((value shr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeShortLe(value: Int) {
        write(value and 0xFF)
        write((value shr 8) and 0xFF)
    }
}
