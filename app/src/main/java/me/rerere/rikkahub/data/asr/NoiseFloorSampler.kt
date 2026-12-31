package me.rerere.rikkahub.data.asr

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 环境声 / 底噪采样：录约 3 秒麦克风，按约 32ms 一帧计算 RMS（dBFS），取第 20 百分位作为底噪基线。
 *
 * 思路来自 ai-companion-voice-architecture 的 src/turn_tracker.py（MIT）：
 * 每帧 512 采样、噪声底噪取最近若干帧 RMS 的第 20 百分位；这里简化成一次性校准采样，
 * 不做语音活动检测。不新增依赖，只用 Android 自带 AudioRecord。
 */
object NoiseFloorSampler {
    const val SAMPLE_RATE = 16000
    const val FRAME_SAMPLES = 512 // 约 32ms，与 turn_tracker.py 的 VAD_WINDOW=512 一致
    const val DEFAULT_DURATION_MS = 3000
    private const val NOISE_PERCENTILE = 0.2f
    private const val MAX_EMPTY_READS = 100

    data class Result(
        val noiseFloorDb: Float,
        val frames: Int,
        val sampleSeconds: Float,
    )

    /**
     * 采样并计算底噪。调用前需要保证已拿到 RECORD_AUDIO 权限；
     * 失败（没有权限、麦克风被占用、设备不支持）会抛出带中文消息的异常。
     */
    @SuppressLint("MissingPermission")
    suspend fun sample(durationMs: Int = DEFAULT_DURATION_MS): Result = withContext(Dispatchers.IO) {
        val safeDurationMs = durationMs.coerceIn(500, 10000)
        val totalFrames = ((safeDurationMs.toLong() * SAMPLE_RATE) / 1000 / FRAME_SAMPLES)
            .toInt()
            .coerceAtLeast(1)
        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize <= 0) {
            throw IllegalStateException("这台设备的麦克风不支持 16kHz 单声道录音")
        }
        val bufferSize = max(minBufferSize, FRAME_SAMPLES * 2 * 8)
        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .build()
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("麦克风初始化失败，可能正被别的应用占用")
            }
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("麦克风启动失败，可能没有录音权限")
            }
            val levels = ArrayList<Float>(totalFrames)
            val frame = ShortArray(FRAME_SAMPLES)
            var emptyReads = 0
            while (levels.size < totalFrames) {
                val read = record.read(frame, 0, frame.size)
                if (read < 0) {
                    throw IllegalStateException("读取麦克风失败（错误码 $read）")
                }
                if (read == 0) {
                    emptyReads++
                    if (emptyReads >= MAX_EMPTY_READS) {
                        throw IllegalStateException("一直读不到麦克风声音，请稍后再试")
                    }
                    continue
                }
                emptyReads = 0
                levels += frameLevelDb(frame, read)
            }
            val sorted = levels.sorted()
            val index = ((sorted.size - 1) * NOISE_PERCENTILE).toInt()
                .coerceIn(0, sorted.size - 1)
            Result(
                noiseFloorDb = sorted[index].coerceIn(-120f, 0f),
                frames = sorted.size,
                sampleSeconds = sorted.size * FRAME_SAMPLES / SAMPLE_RATE.toFloat(),
            )
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    private fun frameLevelDb(frame: ShortArray, length: Int): Float {
        var sum = 0.0
        for (i in 0 until length) {
            val sample = frame[i] / 32768.0
            sum += sample * sample
        }
        val rms = sqrt(sum / length)
        // 全 0 的静音帧记成 -120 dBFS，避免 log10(0) 得到 -Infinity
        return if (rms <= 1e-6) -120f else (20.0 * log10(rms)).toFloat()
    }
}
