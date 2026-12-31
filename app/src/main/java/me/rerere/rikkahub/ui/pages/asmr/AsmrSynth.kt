package me.rerere.rikkahub.ui.pages.asmr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

private const val SAMPLE_RATE = 44100
private const val CHUNK_SAMPLES = 4096
private const val TWO_PI = 6.283185307179586

/**
 * 四种本地实时合成的助眠声。不联网，也不带任何音频文件。
 */
enum class AsmrSound(val label: String, val blurb: String) {
    RAIN("雨", "细雨落在窗沿"),
    OCEAN("海", "海浪一来一回"),
    FIRE("火", "篝火轻轻噼啪"),
    WIND("风", "晚风慢慢吹过"),
}

/**
 * 用 [AudioTrack] 流模式实时算 PCM 并播放：44100Hz、单声道、16-bit。
 *
 * 只做播放器，不持有界面状态。创建/播放失败通过 onError 回调中文提示，不抛给界面。
 * 使用方必须在离开页面时调用 [release]（内部会先 [stop]）。
 */
class AsmrSynth {

    @Volatile
    private var running = false

    @Volatile
    private var gain = 0.6f

    private var track: AudioTrack? = null

    private var worker: Thread? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 音量增益，0f..1f，实时生效。 */
    fun setGain(value: Float) {
        gain = value.coerceIn(0f, 1f)
    }

    /**
     * 开始播放指定声音。会先停掉上一路。
     * 成功返回 true；失败时通过 [onError] 给中文提示并返回 false。
     */
    fun start(sound: AsmrSound, onError: (String) -> Unit): Boolean {
        stop()
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            reportError(onError, "这台手机开不了声音（音频缓冲初始化失败）")
            return false
        }
        val bufferBytes = max(minBuffer, SAMPLE_RATE / 5 * 2)
        val audioTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (t: Throwable) {
            reportError(onError, "这台手机开不了声音（${t.message ?: "AudioTrack 创建失败"}）")
            return false
        }
        try {
            audioTrack.play()
        } catch (t: Throwable) {
            runCatching { audioTrack.release() }
            reportError(onError, "这台手机开不了声音（${t.message ?: "播放失败"}）")
            return false
        }
        track = audioTrack
        running = true
        val thread = Thread({ renderLoop(audioTrack, sound, onError) }, "asmr-synth")
        thread.isDaemon = true
        worker = thread
        thread.start()
        return true
    }

    /** 停止播放并释放 [AudioTrack]；重复调用安全。 */
    fun stop() {
        running = false
        val thread = worker
        worker = null
        if (thread != null) {
            runCatching { thread.join(800) }
        }
        val audioTrack = track
        track = null
        if (audioTrack != null) {
            runCatching { audioTrack.pause() }
            runCatching { audioTrack.flush() }
            runCatching { audioTrack.release() }
        }
    }

    /** 离开页面时调用；等同于 [stop]，保留独立名字让意图更清楚。 */
    fun release() {
        stop()
    }

    private fun reportError(onError: (String) -> Unit, message: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            onError(message)
        } else {
            mainHandler.post { onError(message) }
        }
    }

    private fun renderLoop(audioTrack: AudioTrack, sound: AsmrSound, onError: (String) -> Unit) {
        val random = Random(System.nanoTime().toInt())
        val generator: NoiseGenerator = when (sound) {
            AsmrSound.RAIN -> RainNoise()
            AsmrSound.OCEAN -> OceanNoise()
            AsmrSound.FIRE -> FireNoise()
            AsmrSound.WIND -> WindNoise()
        }
        val buffer = ShortArray(CHUNK_SAMPLES)
        try {
            while (running) {
                val currentGain = gain
                for (i in 0 until CHUNK_SAMPLES) {
                    val sample = generator.next(random).coerceIn(-1f, 1f)
                    buffer[i] = (sample * currentGain * 0.9f * Short.MAX_VALUE).toInt().toShort()
                }
                var offset = 0
                while (offset < CHUNK_SAMPLES && running) {
                    val written = audioTrack.write(buffer, offset, CHUNK_SAMPLES - offset)
                    if (written < 0) {
                        throw IllegalStateException("AudioTrack.write=$written")
                    }
                    offset += written
                }
            }
        } catch (t: Throwable) {
            if (running) {
                running = false
                reportError(onError, "播放中断了（${t.message ?: "未知原因"}）")
            }
        }
    }

    private interface NoiseGenerator {
        /** 返回 -1f..1f 的单个采样点。 */
        fun next(random: Random): Float
    }

    /** 雨：白噪音过一个低通，再拿慢分量做高通式去隆隆，留下细碎的雨丝。 */
    private class RainNoise : NoiseGenerator {
        private var low = 0f
        private var lowSlow = 0f

        override fun next(random: Random): Float {
            val white = random.nextFloat() * 2f - 1f
            low += 0.35f * (white - low)
            lowSlow += 0.02f * (low - lowSlow)
            return (low - lowSlow) * 1.6f
        }
    }

    /** 海：低通噪音 + 约 7 秒一循环的浪头包络，浪头响、退潮轻。 */
    private class OceanNoise : NoiseGenerator {
        private var low = 0f
        private var low2 = 0f
        private var phase = 0.0

        override fun next(random: Random): Float {
            val white = random.nextFloat() * 2f - 1f
            low += 0.12f * (white - low)
            low2 += 0.01f * (low - low2)
            phase += TWO_PI / (SAMPLE_RATE * 7.0)
            if (phase >= TWO_PI) phase -= TWO_PI
            val swell = (0.5 - 0.5 * cos(phase)).toFloat()
            return (low * 2.2f + low2 * 1.2f) * (0.15f + 0.95f * swell * swell)
        }
    }

    /** 火：薄薄的噪声底 + 随机噼啪短脉冲，脉冲很快衰减。 */
    private class FireNoise : NoiseGenerator {
        private var low = 0f
        private var crackle = 0f

        override fun next(random: Random): Float {
            val white = random.nextFloat() * 2f - 1f
            low += 0.03f * (white - low)
            crackle *= 0.99f
            if (random.nextFloat() < 0.0005f) {
                crackle += (random.nextFloat() * 2f - 1f) * 1.4f
            }
            return low * 6f + crackle * 0.4f
        }
    }

    /** 风：粉噪（Paul Kellet 近似）+ 约 11 秒一次的慢起伏。 */
    private class WindNoise : NoiseGenerator {
        private var b0 = 0f
        private var b1 = 0f
        private var b2 = 0f
        private var phase = 0.0

        override fun next(random: Random): Float {
            val white = random.nextFloat() * 2f - 1f
            b0 = 0.99765f * b0 + white * 0.0990460f
            b1 = 0.96300f * b1 + white * 0.2965164f
            b2 = 0.57000f * b2 + white * 1.0526913f
            val pink = (b0 + b1 + b2 + white * 0.1848f) * 0.2f
            phase += TWO_PI / (SAMPLE_RATE * 11.0)
            if (phase >= TWO_PI) phase -= TWO_PI
            val swell = 0.55f + 0.45f * sin(phase).toFloat()
            return pink * swell
        }
    }
}
