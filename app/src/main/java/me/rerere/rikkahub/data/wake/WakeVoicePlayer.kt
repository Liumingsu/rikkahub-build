package me.rerere.rikkahub.data.wake

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.PresetReverb
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import me.rerere.rikkahub.data.voice.VoiceMixStore
import me.rerere.rikkahub.data.voice.VoiceTonePresets

/**
 * 唤醒回应的一次性播放器（全局单实例，只在主线程操作）。
 *
 * 只负责把一条已校验的预合成回应放出来：
 * - 播放前按当前语音台混音 + 条目记录的语调套用与语音气泡一致的参数；
 * - 播完/出错/超时/被停都会释放 MediaPlayer 与混响器，不会留下占用麦克风或音频会话的资源；
 * - 失败时回调 [OnFailed]，让服务把字幕退回到普通提醒文案。
 *
 * 设置页的试听走设置卡自己的 MediaPlayer；这里只服务唤醒命中。
 */
object WakeVoicePlayer {
    fun interface OnFailed {
        fun onFailed()
    }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var reverb: PresetReverb? = null
    private var timeoutRunnable: Runnable? = null
    private var failCallback: OnFailed? = null
    private var finishCallback: (() -> Unit)? = null
    private var playingEntryId: String? = null
    private var deadlineAt: Long = 0L

    /** 是否正在播唤醒回应。 */
    val isPlaying: Boolean
        get() = player != null

    /** 距离兜底超时还有多久（毫秒）；没在播时为 0。服务据此避免在回应还没放完时重开识别。 */
    fun remainingMs(): Long {
        if (player == null) return 0L
        return (deadlineAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    }

    /**
     * 播放一条回应。返回 false 表示这次没能开始（忙、静音/通话中、文件不可读等），
     * 此时不会触发 [OnFailed]，调用方应直接退回普通提醒。
     *
     * @param onFailed 播放出错/超时时回调，调用方把字幕退回普通提醒
     * @param onFinished 正常播完（或主动停掉）时回调，调用方同样把字幕退回普通提醒
     */
    fun play(
        context: Context,
        playback: WakeResponseStore.WakePlayback,
        onFailed: OnFailed,
        onFinished: () -> Unit = {},
    ): Boolean {
        if (player != null) return false
        if (WakeResponseStore.playbackBlockReason(context) != null) return false
        val entry = playback.entry
        val file = playback.file
        if (!file.isFile || file.length() <= 0L) return false

        val p = MediaPlayer()
        try {
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener { finished ->
                if (player === finished) {
                    end(failed = false)
                }
            }
            p.setOnErrorListener { failedPlayer, _, _ ->
                if (player === failedPlayer) {
                    end(failed = true)
                }
                true
            }
            p.prepare()
            val mix = VoiceMixStore.load(context)
            val tuning = VoiceMixStore.tuning(mix, VoiceTonePresets.find(entry.toneId))
            runCatching {
                p.playbackParams = PlaybackParams()
                    .setSpeed(tuning.speed)
                    .setPitch(tuning.pitch)
            }
            runCatching { p.setVolume(tuning.volume, tuning.volume) }
            if (tuning.reverb > 0.01f) {
                runCatching {
                    val effect = PresetReverb(0, p.audioSessionId)
                    effect.preset = when {
                        tuning.reverb >= 0.66f -> PresetReverb.PRESET_LARGEHALL
                        tuning.reverb >= 0.33f -> PresetReverb.PRESET_MEDIUMHALL
                        else -> PresetReverb.PRESET_SMALLROOM
                    }
                    effect.enabled = true
                    reverb = effect
                }
            }
            p.start()
        } catch (t: Throwable) {
            releasePlayer(p)
            return false
        }

        player = p
        playingEntryId = entry.id
        failCallback = onFailed
        finishCallback = onFinished
        // 以条目时长兜底：回调异常/被系统吞掉时，超时也会释放资源并退回普通提醒状态。
        // 上限放宽到 45 秒，慢速 TTS 生成的长句也不会被提前掐断（短句正常在 10 秒内）。
        val timeoutMs = (entry.durationMs + 2500L).coerceIn(2500L, 45_000L)
        deadlineAt = SystemClock.elapsedRealtime() + timeoutMs
        val runnable = Runnable {
            if (player === p) {
                end(failed = true)
            }
        }
        timeoutRunnable = runnable
        handler.postDelayed(runnable, timeoutMs)
        return true
    }

    /**
     * 停止当前播放（服务暂停/关闭/销毁时调用）。
     * @param notifyFailure 为 true 时通知调用方退回普通提醒（清掉字幕），用于服务被暂停/销毁。
     */
    fun stop(notifyFailure: Boolean = false) {
        if (player == null) return
        end(failed = notifyFailure)
    }

    /** 当前正在播的条目 id（没有则 null），仅用于调试/日志。 */
    fun currentEntryId(): String? = playingEntryId

    private fun end(failed: Boolean) {
        val p = player
        val failedCallback = if (failed) failCallback else null
        val finishedCallback = if (!failed) finishCallback else null
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        timeoutRunnable = null
        failCallback = null
        finishCallback = null
        playingEntryId = null
        deadlineAt = 0L
        player = null
        if (p != null) {
            runCatching { p.stop() }
            releasePlayer(p)
        } else {
            reverb?.let { effect ->
                runCatching { effect.enabled = false }
                runCatching { effect.release() }
            }
            reverb = null
        }
        if (failedCallback != null) runCatching { failedCallback.onFailed() }
        if (finishedCallback != null) runCatching { finishedCallback() }
    }

    private fun releasePlayer(p: MediaPlayer) {
        reverb?.let { effect ->
            runCatching { effect.enabled = false }
            runCatching { effect.release() }
        }
        reverb = null
        runCatching { p.release() }
    }
}
