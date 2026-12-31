package me.rerere.rikkahub.data.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 80 韵律特征旁路采集。
 *
 * 实时 ASR 的麦克风由 speech 模块的各个识别器独占，只上报音量振幅，拿不到原始 PCM，
 * 也不方便去改 speech 模块，所以这里在「识别已经开始收音」之后另开一路 AudioRecord，
 * 只把最近最多 20 秒的 16k/单声道/PCM16 样本放在内存环形缓冲里，整句结束后在本地粗算档位。
 *
 * 权限：复用通话已有的 RECORD_AUDIO（调用方需已授权），不新增权限、不申请录音焦点。
 * 开销：约 32KB/s 的瞬时内存（上限约 640KB），整句结束时做一次 ≤1 秒的 CPU 分析；不写文件、不联网。
 * 降级：任何一步失败（建不出 AudioRecord、状态非 INITIALIZED、读取报错、连续读到全 0 即被系统静音）
 * 都只把 unavailable 置 true，[finishAndAnalyze] 返回 null，调用方不注入韵律摘要。
 */
class UserProsodyTap {
    companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_BUFFER_SECONDS = 20
        const val CHUNK_SAMPLES = 1024
        const val MIN_SAMPLES = SAMPLE_RATE * 3 / 10
        const val ANALYSIS_TIMEOUT_MS = 1_000L
        private const val ZERO_CHUNKS_TO_GIVE_UP = 6
    }

    private val lock = Any()
    private val ring = ShortArray(SAMPLE_RATE * MAX_BUFFER_SECONDS)
    private var writePos = 0
    private var filled = 0

    @Volatile
    private var record: AudioRecord? = null

    @Volatile
    private var unavailable = false
    private var job: Job? = null

    /** 在 [scope] 里开始旁路采集；重复调用无效果。 */
    fun start(scope: CoroutineScope) {
        if (job?.isCompleted == false) return
        synchronized(lock) {
            writePos = 0
            filled = 0
        }
        unavailable = false
        job = scope.launch(Dispatchers.IO) { capture() }
    }

    @SuppressLint("MissingPermission")
    private suspend fun capture() {
        val recorder = openRecorder()
        if (recorder == null) {
            unavailable = true
            return
        }
        record = recorder
        try {
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                unavailable = true
                return
            }
            val chunk = ShortArray(CHUNK_SAMPLES)
            var zeroChunks = 0
            while (currentCoroutineContext().isActive) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read < 0) {
                    unavailable = true
                    break
                }
                if (read == 0) continue
                if (isDigitalSilence(chunk, read)) {
                    zeroChunks += 1
                    if (zeroChunks >= ZERO_CHUNKS_TO_GIVE_UP) {
                        // 连续读到全 0：多半是系统把这一路旁路采集静音了，直接放弃，别拖累识别那一路。
                        unavailable = true
                        break
                    }
                } else {
                    zeroChunks = 0
                }
                append(chunk, read)
            }
        } catch (e: IllegalStateException) {
            unavailable = true
        } catch (e: SecurityException) {
            unavailable = true
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            record = null
        }
    }

    private fun openRecorder(): AudioRecord? {
        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize <= 0) return null
        val bufferSize = maxOf(minBufferSize, CHUNK_SAMPLES * 2 * 4)
        // 优先未处理信号（保住真实响度/气声），设备不支持时退回普通 MIC。
        val sources = intArrayOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.MIC)
        for (source in sources) {
            val recorder = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .build()
            }.getOrNull() ?: continue
            if (recorder.state == AudioRecord.STATE_INITIALIZED) return recorder
            runCatching { recorder.release() }
        }
        return null
    }

    private fun append(buffer: ShortArray, count: Int) {
        synchronized(lock) {
            for (i in 0 until count) {
                ring[writePos] = buffer[i]
                writePos = (writePos + 1) % ring.size
                if (filled < ring.size) filled += 1
            }
        }
    }

    private fun snapshot(): ShortArray = synchronized(lock) {
        if (filled == 0) {
            ShortArray(0)
        } else {
            val out = ShortArray(filled)
            if (filled < ring.size) {
                ring.copyInto(out, 0, 0, filled)
            } else {
                val first = ring.size - writePos
                ring.copyInto(out, 0, writePos, ring.size)
                ring.copyInto(out, first, 0, writePos)
            }
            out
        }
    }

    private fun isDigitalSilence(buffer: ShortArray, count: Int): Boolean {
        for (i in 0 until count) {
            if (buffer[i].toInt() != 0) return false
        }
        return true
    }

    /**
     * 停止采集并在本地分析这一句的韵律；任何失败都返回 null（不注入）。
     * 由语音会话在识别到「说完了」之后调用。
     */
    suspend fun finishAndAnalyze(): UserProsody? {
        runCatching { record?.stop() }
        job?.cancelAndJoin()
        if (unavailable) return null
        val samples = snapshot()
        if (samples.size < MIN_SAMPLES) return null
        return withTimeoutOrNull(ANALYSIS_TIMEOUT_MS) {
            withContext(Dispatchers.Default) {
                UserProsodyAnalyzer.analyze(samples, SAMPLE_RATE)
            }
        }
    }

    /** 放弃这一句（取消/休眠/出错时收尾），幂等；可在已取消的协程里用 NonCancellable 调。 */
    suspend fun close() {
        runCatching { record?.stop() }
        job?.cancelAndJoin()
        job = null
    }
}

/**
 * 80 韵律特征的本地规则分析器（纯函数，只依赖 PCM 样本，无 Android API）。
 *
 * 所有阈值都是规则粗算，只为「语气感觉」服务，不做声学诊断：
 * - 能量门限：先求每 30ms 帧的 dBFS，取第 15 百分位当底噪，门限 = max(底噪+10dB, 最大帧-35dB, -60dB)；
 * - 语音段：能量过门限的帧合并（间隔 ≤200ms 合并，段长 <80ms 丢弃），有效语音 <300ms 直接放弃；
 * - 响度：有效帧平均 dBFS 按 -60..0dB → 0..1 映射，分档阈值与 VoiceTone 一致（0.34 / 0.67）；
 * - 音高：对有效帧抽最多 200 个 40ms 窗做归一化自相关（70–450Hz），相关 ≥0.5 的帧算浊音，
 *   取最早一个 ≥0.9×最高峰的局部峰当基频（避免两倍周期），浊音帧中位数 <120Hz 偏低、<210Hz 适中、其余偏高；
 * - 语速：平滑 dB 曲线的局部峰 + 回落 ≥3dB 计一个「音节核」，相邻 ≥120ms，按有效语音时长折算每分钟，
 *   <200 偏慢、<330 适中、其余偏快（有效语音 ≥600ms 且 ≥3 个核才判定）；
 * - 停顿：语音段之间 ≥250ms 的空白占总时长比例，<8% 较少、<22% 适中、其余较多（总时长 ≥800ms 才判定）；
 * - 气声：有效帧平均归一化自相关（最高的那个峰），<0.35 明显、<0.6 中等、其余少（至少 5 帧才判定）。
 */
internal object UserProsodyAnalyzer {
    private const val FRAME_MS = 30
    private const val HOP_MS = 10
    private const val PITCH_FRAME_MS = 40
    private const val MAX_PITCH_FRAMES = 200
    private const val PITCH_MIN_HZ = 70.0
    private const val PITCH_MAX_HZ = 450.0
    private const val MIN_VOICED_CORRELATION = 0.5f
    private const val MIN_PITCH_FRAMES = 3
    private const val MIN_CORR_FRAMES = 5
    private const val PITCH_LOW_HZ = 120f
    private const val PITCH_HIGH_HZ = 210f
    private const val BREATHY_CORRELATION = 0.35f
    private const val CLEAR_CORRELATION = 0.6f
    private const val SPEECH_GATE_DB = 10f
    private const val SPEECH_RANGE_DB = 35f
    private const val DB_FLOOR = -60f
    private const val DB_SILENCE = -100f
    private const val MIN_ACTIVE_MS = 300
    private const val MERGE_GAP_MS = 200
    private const val MIN_SPAN_MS = 80
    private const val PAUSE_MS = 250
    private const val MIN_PAUSE_SPAN_MS = 800
    private const val PAUSE_FEW_RATIO = 0.08f
    private const val PAUSE_MANY_RATIO = 0.22f
    private const val MIN_RATE_MS = 600
    private const val MIN_RATE_SYLLABLES = 3
    private const val RATE_SLOW_PER_MIN = 200f
    private const val RATE_FAST_PER_MIN = 330f
    private const val MIN_SYLLABLE_GAP_MS = 120
    private const val SYLLABLE_DIP_DB = 3f

    private data class Span(val startMs: Int, val endMs: Int)

    private data class PitchEstimate(
        val hz: Float,
        val correlation: Float,
        val valid: Boolean,
    )

    fun analyze(samples: ShortArray, sampleRate: Int): UserProsody? {
        if (sampleRate <= 0) return null
        val frameSize = (sampleRate * FRAME_MS / 1000).coerceAtLeast(1)
        val hop = (sampleRate * HOP_MS / 1000).coerceAtLeast(1)
        if (samples.size < frameSize) return null
        val frameCount = (samples.size - frameSize) / hop + 1
        if (frameCount <= 0) return null

        val levels = FloatArray(frameCount) { index -> levelDb(samples, index * hop, frameSize) }
        val sortedLevels = levels.sortedArray()
        val noiseDb = sortedLevels[(frameCount * 0.15f).toInt().coerceIn(0, frameCount - 1)]
        val maxDb = levels.maxOrNull() ?: return null
        val threshold = max(max(noiseDb + SPEECH_GATE_DB, maxDb - SPEECH_RANGE_DB), DB_FLOOR)

        val spans = mutableListOf<Span>()
        var spanStart = -1
        var spanEnd = -1
        for (i in 0 until frameCount) {
            if (levels[i] <= threshold) continue
            val start = i * hop * 1000 / sampleRate
            val end = (i * hop + frameSize) * 1000 / sampleRate
            if (spanStart < 0) {
                spanStart = start
                spanEnd = end
            } else if (start - spanEnd <= MERGE_GAP_MS) {
                spanEnd = end
            } else {
                if (spanEnd - spanStart >= MIN_SPAN_MS) spans += Span(spanStart, spanEnd)
                spanStart = start
                spanEnd = end
            }
        }
        if (spanStart >= 0 && spanEnd - spanStart >= MIN_SPAN_MS) spans += Span(spanStart, spanEnd)
        if (spans.isEmpty()) return null

        val activeMs = spans.sumOf { it.endMs - it.startMs }
        if (activeMs < MIN_ACTIVE_MS) return null

        var activeSum = 0f
        var activeCount = 0
        for (i in 0 until frameCount) {
            if (levels[i] > threshold) {
                activeSum += levels[i]
                activeCount += 1
            }
        }
        if (activeCount == 0) return null
        val meanDb = activeSum / activeCount
        val loudness = ((meanDb - DB_FLOOR) / 60f).coerceIn(0f, 1f)
        val volume = when {
            loudness < 0.34f -> UserProsody.VolumeBand.Soft
            loudness < 0.67f -> UserProsody.VolumeBand.Normal
            else -> UserProsody.VolumeBand.Loud
        }

        val pitchFrameSize = (sampleRate * PITCH_FRAME_MS / 1000).coerceAtLeast(1)
        val activeIndices = ArrayList<Int>(activeCount)
        for (i in 0 until frameCount) {
            if (levels[i] > threshold) activeIndices += i
        }
        val stride = max(1, activeIndices.size / MAX_PITCH_FRAMES)
        val pitches = ArrayList<Float>()
        var correlationSum = 0f
        var correlationCount = 0
        var cursor = 0
        while (cursor < activeIndices.size) {
            val index = activeIndices[cursor]
            val offset = index * hop
            if (offset + pitchFrameSize <= samples.size) {
                val estimate = estimatePitch(samples, offset, pitchFrameSize, sampleRate)
                if (estimate.valid) {
                    correlationSum += estimate.correlation
                    correlationCount += 1
                    if (estimate.correlation >= MIN_VOICED_CORRELATION) pitches += estimate.hz
                }
            }
            cursor += stride
        }
        val pitch = if (pitches.size >= MIN_PITCH_FRAMES) {
            val median = median(pitches)
            when {
                median < PITCH_LOW_HZ -> UserProsody.PitchBand.Low
                median < PITCH_HIGH_HZ -> UserProsody.PitchBand.Normal
                else -> UserProsody.PitchBand.High
            }
        } else {
            null
        }
        val breath = if (correlationCount >= MIN_CORR_FRAMES) {
            val meanCorrelation = correlationSum / correlationCount
            when {
                meanCorrelation < BREATHY_CORRELATION -> UserProsody.BreathBand.Breathy
                meanCorrelation < CLEAR_CORRELATION -> UserProsody.BreathBand.Normal
                else -> UserProsody.BreathBand.Clear
            }
        } else {
            null
        }

        val smoothed = FloatArray(frameCount) { i ->
            var sum = 0f
            var n = 0
            for (j in max(0, i - 1)..min(frameCount - 1, i + 1)) {
                sum += levels[j]
                n += 1
            }
            sum / n
        }
        var syllables = 0
        var lastPeakIndex = -1
        for (i in 1 until frameCount - 1) {
            val value = smoothed[i]
            if (value <= threshold + 2f) continue
            if (value < smoothed[i - 1] || value <= smoothed[i + 1]) continue
            if (lastPeakIndex < 0) {
                lastPeakIndex = i
                syllables += 1
                continue
            }
            val gapMs = (i - lastPeakIndex) * hop * 1000 / sampleRate
            if (gapMs < MIN_SYLLABLE_GAP_MS) continue
            var valley = Float.MAX_VALUE
            for (j in lastPeakIndex..i) {
                if (smoothed[j] < valley) valley = smoothed[j]
            }
            if (valley <= value - SYLLABLE_DIP_DB) {
                lastPeakIndex = i
                syllables += 1
            }
        }
        val rate = if (activeMs >= MIN_RATE_MS && syllables >= MIN_RATE_SYLLABLES) {
            val perMinute = syllables * 60_000f / activeMs
            when {
                perMinute < RATE_SLOW_PER_MIN -> UserProsody.RateBand.Slow
                perMinute < RATE_FAST_PER_MIN -> UserProsody.RateBand.Normal
                else -> UserProsody.RateBand.Fast
            }
        } else {
            null
        }

        val pause = run {
            val first = spans.first().startMs
            val last = spans.last().endMs
            val totalSpan = last - first
            if (totalSpan < MIN_PAUSE_SPAN_MS) return@run null
            var pauseTotal = 0
            for (i in 1 until spans.size) {
                val gap = spans[i].startMs - spans[i - 1].endMs
                if (gap >= PAUSE_MS) pauseTotal += gap
            }
            val ratio = pauseTotal.toFloat() / totalSpan
            when {
                ratio < PAUSE_FEW_RATIO -> UserProsody.PauseBand.Few
                ratio < PAUSE_MANY_RATIO -> UserProsody.PauseBand.Normal
                else -> UserProsody.PauseBand.Many
            }
        }

        return UserProsody(
            pitch = pitch,
            volume = volume,
            rate = rate,
            pause = pause,
            breath = breath,
        )
    }

    private fun levelDb(samples: ShortArray, offset: Int, count: Int): Float {
        var sum = 0.0
        for (i in 0 until count) {
            val value = samples[offset + i] / 32768f
            sum += value * value
        }
        val rms = sqrt(sum / count).toFloat()
        if (rms <= 1e-6f) return DB_SILENCE
        return (20f * log10(rms)).coerceAtLeast(DB_SILENCE)
    }

    private fun estimatePitch(
        samples: ShortArray,
        offset: Int,
        count: Int,
        sampleRate: Int,
    ): PitchEstimate {
        var mean = 0.0
        for (i in 0 until count) mean += samples[offset + i]
        mean /= count
        var energyA = 0.0
        for (i in 0 until count) {
            val value = samples[offset + i] - mean
            energyA += value * value
        }
        val minLag = max(1, (sampleRate / PITCH_MAX_HZ).toInt())
        val maxLag = min((sampleRate / PITCH_MIN_HZ).toInt(), count - 1)
        if (minLag >= maxLag || energyA <= 0.0) return PitchEstimate(0f, 0f, false)
        val window = count - maxLag
        if (window <= 0) return PitchEstimate(0f, 0f, false)
        var energyWindow = 0.0
        for (i in 0 until window) {
            val value = samples[offset + i] - mean
            energyWindow += value * value
        }
        if (energyWindow <= 0.0) return PitchEstimate(0f, 0f, false)

        val correlations = FloatArray(maxLag + 1)
        var bestCorrelation = -1f
        var bestLag = -1
        for (lag in minLag..maxLag) {
            var dot = 0.0
            var energyB = 0.0
            for (i in 0 until window) {
                val a = samples[offset + i] - mean
                val b = samples[offset + i + lag] - mean
                dot += a * b
                energyB += b * b
            }
            val denominator = sqrt(energyWindow * energyB)
            if (denominator <= 0.0) continue
            val correlation = (dot / denominator).toFloat()
            correlations[lag] = correlation
            if (correlation > bestCorrelation) {
                bestCorrelation = correlation
                bestLag = lag
            }
        }
        if (bestLag < 0) return PitchEstimate(0f, 0f, false)
        // 取最早一个足够像的局部峰值当周期，避免把两倍周期（低八度）当基频。
        var chosenLag = bestLag
        val peakThreshold = bestCorrelation * 0.9f
        for (lag in minLag..bestLag) {
            val previous = if (lag > minLag) correlations[lag - 1] else Float.NEGATIVE_INFINITY
            val next = if (lag < maxLag) correlations[lag + 1] else Float.NEGATIVE_INFINITY
            if (correlations[lag] >= peakThreshold && correlations[lag] >= previous && correlations[lag] >= next) {
                chosenLag = lag
                break
            }
        }
        return PitchEstimate(
            hz = sampleRate.toFloat() / chosenLag,
            correlation = bestCorrelation.coerceIn(0f, 1f),
            valid = true,
        )
    }

    private fun median(values: List<Float>): Float {
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) {
            (sorted[middle - 1] + sorted[middle]) / 2f
        } else {
            sorted[middle]
        }
    }
}
