package me.rerere.rikkahub.data.ears

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.URLDecoder
import java.util.UUID
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 「听声音」的核心：不解码语义、不做语音识别，而是把声音拆成能量帧，离线粗算
 * 时长、哪儿在响（响度曲线）、大概音高、大概语速和停顿。
 *
 * 后半段新增字段参考 ocean-listen（MIT，github.com/ennisaaaaaaaa-stack/ocean-listen）的
 * 浅听思路：节拍 BPM（起音能量自相关）、声音类型粗判、六段能量/亮度走势、停顿占比、
 * 语调起伏、能量动态范围、说话段落规律性。都是离线规则粗估，不做语义/情绪判断。
 *
 * 全部是规则运算，不联网、不需要模型 key；数字是粗估，只适合做「大概印象」，不能当诊断。
 */
internal object EarsAnalyzer {
    private const val FRAME_MS = 30
    private const val HOP_MS = 10
    private const val MIN_SPEECH_MS = 80
    private const val MERGE_GAP_MS = 200
    private const val PAUSE_MS = 250
    private const val PITCH_MIN_HZ = 70
    private const val PITCH_MAX_HZ = 450
    private const val PITCH_FRAME_MS = 40
    private const val MAX_PITCH_FRAMES = 200
    private const val ENVELOPE_BARS = 160

    fun analyze(context: Context, source: String): EarsResult {
        val pcm = EarsAudioDecoder.decode(context, source)
        return analyzePcm(pcm, earsLabel(source))
    }

    /**
     * 对已解码的单声道采样做分析。页面外的地方（测试 / 以后别的入口）也可以直接调它。
     */
    internal fun analyzePcm(pcm: EarsPcm, label: String): EarsResult {
        val samples = pcm.samples
        val rate = pcm.sampleRate.coerceAtLeast(4000)
        val durationMs = ((samples.size.toLong() * 1000L) / rate).toInt()
        val base = EarsResult(
            id = UUID.randomUUID().toString(),
            at = System.currentTimeMillis(),
            label = label.ifBlank { "未命名声音" },
            durationMs = durationMs,
            sampleRate = rate,
            truncated = pcm.truncated,
        )
        if (samples.isEmpty() || durationMs < 100) return base

        val frameLen = max(1, rate * FRAME_MS / 1000)
        val hop = max(1, rate * HOP_MS / 1000)
        val frameCount = if (samples.size <= frameLen) 1 else 1 + (samples.size - frameLen) / hop

        // ---- 响度：每 10ms 算一次 RMS，转 dBFS
        val rmsDb = FloatArray(frameCount)
        var maxDb = -120f
        for (f in 0 until frameCount) {
            val start = f * hop
            val end = min(samples.size, start + frameLen)
            val count = (end - start).coerceAtLeast(1)
            var sum = 0.0
            for (i in start until end) {
                val v = samples[i].toDouble()
                sum += v * v
            }
            val rms = sqrt(sum / count).toFloat()
            val db = if (rms > 1e-7f) (20.0 * log10(rms.toDouble())).toFloat() else -120f
            rmsDb[f] = db
            if (db > maxDb) maxDb = db
        }

        // ---- 自适应有声阈值：比噪声底高 10 dB，至少比峰值低 35 dB，最低 -60 dBFS
        val sortedDb = rmsDb.sortedArray()
        val noiseIndex = ((sortedDb.size - 1) * 0.15f).toInt().coerceIn(0, sortedDb.size - 1)
        val noiseDb = sortedDb[noiseIndex]
        val threshold = max(max(noiseDb + 10f, maxDb - 35f), -60f)
        val active = BooleanArray(frameCount) { rmsDb[it] > threshold }

        val spans = speechSpans(active)
        var activeMs = 0
        for (span in spans) activeMs += spanDurationMs(span, rate)
        activeMs = activeMs.coerceIn(0, durationMs)

        // ---- 停顿：只数「两段说话之间」的静音，头尾不算
        var pauseCount = 0
        var longestPauseMs = 0
        for (i in 1 until spans.size) {
            val gapMs = (spans[i].first - spans[i - 1].last) * HOP_MS - FRAME_MS
            if (gapMs >= PAUSE_MS) {
                pauseCount += 1
                if (gapMs > longestPauseMs) longestPauseMs = gapMs
            }
        }

        // ---- 音节：平滑后的响度局部峰，间隔至少 120ms、突出至少 3dB
        val smooth = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            var s = 0f
            var n = 0
            for (k in max(0, f - 1)..min(frameCount - 1, f + 1)) {
                s += rmsDb[k]
                n += 1
            }
            smooth[f] = s / n
        }
        var syllables = 0
        for (span in spans) {
            var lastPeak = -1000
            val from = max(span.first + 1, 1)
            val to = min(span.last, frameCount - 2)
            if (from > to) continue
            for (f in from..to) {
                val v = smooth[f]
                if (v <= threshold + 4f) continue
                if (v < smooth[f - 1] || v <= smooth[f + 1]) continue
                if ((f - lastPeak) * HOP_MS < 120) continue
                var valley = v
                for (k in max(span.first, f - 15) until f) valley = min(valley, smooth[k])
                if (v - valley < 3f) continue
                syllables += 1
                lastPeak = f
            }
        }
        val syllablesPerMinute = if (activeMs >= 500) {
            (syllables * 60_000.0 / activeMs).roundToInt()
        } else {
            0
        }

        // ---- 音高：只挑有声段里的帧，40ms 一帧，最多 200 帧，自相关找 70–450Hz
        val pitchFrameLen = max(64, rate * PITCH_FRAME_MS / 1000)
        val pitchHop = max(1, rate * PITCH_FRAME_MS / 1000)
        val candidates = ArrayList<Int>()
        for (span in spans) {
            val spanEnd = min(samples.size, span.last * hop + frameLen)
            var p = span.first * hop
            while (p + pitchFrameLen <= spanEnd) {
                candidates.add(p)
                p += pitchHop
            }
        }
        val pitchList = ArrayList<Float>()
        if (candidates.isNotEmpty()) {
            val stride = max(1, (candidates.size + MAX_PITCH_FRAMES - 1) / MAX_PITCH_FRAMES)
            val frame = FloatArray(pitchFrameLen)
            var i = 0
            while (i < candidates.size) {
                val start = candidates[i]
                for (k in 0 until pitchFrameLen) frame[k] = samples[start + k]
                val hz = estimatePitch(frame, rate)
                if (hz > 0f) pitchList.add(hz)
                i += stride
            }
        }

        // ---- 响度曲线：160 根柱子，每根是 RMS 相对最大值的开方（让小声也看得见）
        val envelope = buildEnvelope(samples, rate)

        // ---- 汇总
        var meanDb = 0f
        if (activeMs > 0 && spans.isNotEmpty()) {
            var sumDb = 0.0
            var count = 0
            for (span in spans) {
                for (f in span.first..span.last) {
                    if (f in 0 until frameCount) {
                        sumDb += rmsDb[f]
                        count += 1
                    }
                }
            }
            meanDb = if (count > 0) round1((sumDb / count).toFloat()) else 0f
        }
        val peakDb = round1(maxDb)

        val pitches = pitchList.toFloatArray().also { it.sort() }
        val medianHz = if (pitches.isNotEmpty()) pitches[pitches.size / 2].roundToInt() else 0
        val lowHz = if (pitches.isNotEmpty()) pitches[((pitches.size - 1) * 0.10f).toInt().coerceIn(0, pitches.size - 1)].roundToInt() else 0
        val highHz = if (pitches.isNotEmpty()) pitches[((pitches.size - 1) * 0.90f).toInt().coerceIn(0, pitches.size - 1)].roundToInt() else 0

        // ---- ocean-listen 浅听思路的离线粗估字段
        val segments = analyzeSegments(samples, rmsDb, rate, durationMs)
        val energyTrend = energyTrendOf(segments)
        val brightnessTrend = brightnessTrendOf(segments)
        val tempo = estimateTempo(rmsDb, activeMs)
        val vocalPercent = if (durationMs > 0) {
            (activeMs.toLong() * 100L / durationMs).toInt().coerceIn(0, 100)
        } else {
            0
        }
        val soundKind = classifySound(tempo.bpm, tempo.strength, vocalPercent)
        val soundKindConfidence = when (soundKind) {
            "music" -> 85
            "mixed" -> 80
            "voice" -> 80
            else -> 35
        }
        val soundKindReason = soundKindReason(soundKind, tempo.bpm, tempo.strength, vocalPercent)

        // 停顿占比：只看说话段之间，不把开头/结尾的空白算进去
        var betweenPauseMs = 0
        for (i in 1 until spans.size) {
            val gapMs = (spans[i].first - spans[i - 1].last) * HOP_MS - FRAME_MS
            if (gapMs > 0) betweenPauseMs += gapMs
        }
        val speakRegionMs = activeMs + betweenPauseMs
        val pauseRatioPercent = if (speakRegionMs > 0) {
            (betweenPauseMs.toLong() * 100L / speakRegionMs).toInt().coerceIn(0, 100)
        } else {
            0
        }
        val pauseLabel = when {
            activeMs <= 0 -> ""
            pauseRatioPercent > 30 -> "frequent_pauses"
            pauseRatioPercent > 10 -> "natural_pauses"
            else -> "continuous"
        }

        // 语调起伏：基频 10%–90% 分位的半音跨度
        val pitchRangeSemitones = if (lowHz > 0 && highHz > lowHz) {
            round1((12.0 * ln(highHz.toDouble() / lowHz) / ln(2.0)).toFloat())
        } else {
            0f
        }
        val intonationLabel = when {
            pitchRangeSemitones > 8f -> "expressive"
            pitchRangeSemitones > 3f -> "varied"
            pitchRangeSemitones > 0f -> "monotone"
            else -> ""
        }

        // 能量动态范围：说话帧响度的 p90 - p10（dB）
        val activeDb = ArrayList<Float>()
        for (span in spans) {
            for (f in span.first..span.last) {
                if (f in 0 until frameCount) activeDb.add(rmsDb[f])
            }
        }
        val energyDynamicRangeDb = if (activeDb.size >= 3) {
            val sortedActive = activeDb.sorted()
            val p10 = sortedActive[((sortedActive.size - 1) * 0.10f).toInt().coerceIn(0, sortedActive.size - 1)]
            val p90 = sortedActive[((sortedActive.size - 1) * 0.90f).toInt().coerceIn(0, sortedActive.size - 1)]
            round1((p90 - p10).coerceAtLeast(0f))
        } else {
            0f
        }

        // 说话段落长短规律性：各段时长的变异系数（< 0.5 算规律）
        val rhythmRegularityLabel = if (spans.size > 2) {
            val durations = spans.map { spanDurationMs(it, rate).toDouble() }
            val mean = durations.sum() / durations.size
            if (mean > 0.0) {
                val variance = durations.sumOf { (it - mean) * (it - mean) } / durations.size
                val cv = sqrt(variance) / mean
                if (cv < 0.5) "regular" else "irregular"
            } else {
                ""
            }
        } else {
            ""
        }

        return base.copy(
            activeMs = activeMs,
            pitchHz = medianHz,
            pitchLowHz = lowHz,
            pitchHighHz = highHz,
            syllables = syllables,
            syllablesPerMinute = if (activeMs >= 500) syllablesPerMinute else 0,
            pauseCount = pauseCount,
            longestPauseMs = longestPauseMs,
            meanDb = meanDb,
            peakDb = peakDb,
            envelope = envelope,
            bpm = tempo.bpm,
            beatStrength = tempo.strength,
            soundKind = soundKind,
            soundKindConfidence = soundKindConfidence,
            soundKindReason = soundKindReason,
            vocalCoveragePercent = vocalPercent,
            segments = segments,
            energyTrend = energyTrend,
            brightnessTrend = brightnessTrend,
            pauseRatioPercent = pauseRatioPercent,
            pauseLabel = pauseLabel,
            intonationLabel = intonationLabel,
            pitchRangeSemitones = pitchRangeSemitones,
            energyDynamicRangeDb = energyDynamicRangeDb,
            rhythmRegularityLabel = rhythmRegularityLabel,
        )
    }

    // ------------------------------------------------------- 浅听粗估字段

    private data class TempoEstimate(val bpm: Int, val strength: Int)

    /**
     * 把声音平均分成 6 段，算每段平均/峰值响度 + 过零率（明亮度粗估）。
     * 对应 ocean-listen modules/structure.py 的六段能量与亮度趋势（librosa 版我们用轻量规则近似）。
     */
    private fun analyzeSegments(
        samples: FloatArray,
        rmsDb: FloatArray,
        rate: Int,
        durationMs: Int,
    ): List<EarsSegment> {
        val frameCount = rmsDb.size
        if (frameCount < 6) return emptyList()
        val out = ArrayList<EarsSegment>(6)
        for (s in 0 until 6) {
            val from = s * frameCount / 6
            val to = ((s + 1) * frameCount / 6).coerceAtLeast(from + 1).coerceAtMost(frameCount)
            if (from >= to) continue
            var sum = 0.0
            var peak = -120f
            for (f in from until to) {
                sum += rmsDb[f].toDouble()
                if (rmsDb[f] > peak) peak = rmsDb[f]
            }
            val meanDb = round1((sum / (to - from)).toFloat())
            val startMs = (from.toLong() * HOP_MS).toInt().coerceIn(0, durationMs)
            val endMs = (to.toLong() * HOP_MS).toInt().coerceIn(startMs, durationMs)
            val startSample = (from.toLong() * samples.size / frameCount).toInt().coerceIn(0, (samples.size - 1).coerceAtLeast(0))
            val endSample = (to.toLong() * samples.size / frameCount).toInt().coerceIn(startSample + 1, samples.size)
            val brightness = if (samples.isEmpty()) 0 else zeroCrossingRate(samples, startSample, endSample, rate)
            out.add(
                EarsSegment(
                    startMs = startMs,
                    endMs = endMs,
                    meanDb = meanDb,
                    peakDb = round1(peak),
                    brightness = brightness,
                )
            )
        }
        return out
    }

    /** 过零率（每秒穿过零点的次数）：不是频谱质心，只当「亮不亮」的相对指标。 */
    private fun zeroCrossingRate(samples: FloatArray, start: Int, end: Int, rate: Int): Int {
        if (end <= start + 1) return 0
        var crossings = 0
        var prev = samples[start]
        for (i in start + 1 until end) {
            val v = samples[i]
            if ((prev >= 0f && v < 0f) || (prev < 0f && v >= 0f)) crossings += 1
            prev = v
        }
        val seconds = (end - start).toDouble() / rate
        if (seconds <= 0.0) return 0
        return (crossings / seconds).roundToInt()
    }

    /** 能量走势：后两段比前两段（阈值 ±1.2dB，对应约 1.15 / 0.87 的幅度比）。 */
    private fun energyTrendOf(segments: List<EarsSegment>): String {
        if (segments.size < 6) return ""
        val first = (segments[0].meanDb + segments[1].meanDb) / 2f
        val last = (segments[4].meanDb + segments[5].meanDb) / 2f
        if (first <= -80f && last <= -80f) return "flat"
        val diff = last - first
        return when {
            diff > 1.2f -> "rising"
            diff < -1.2f -> "falling"
            else -> "flat"
        }
    }

    /** 明亮度走势：后两段比前两段，阈值同 ocean-listen structure.py（>1.15 升 / <0.87 降）。 */
    private fun brightnessTrendOf(segments: List<EarsSegment>): String {
        if (segments.size < 6) return ""
        val first = (segments[0].brightness + segments[1].brightness).toDouble() / 2.0
        val last = (segments[4].brightness + segments[5].brightness).toDouble() / 2.0
        if (first <= 0.0) return "flat"
        val ratio = last / first
        return when {
            ratio > 1.15 -> "rising"
            ratio < 0.87 -> "falling"
            else -> "flat"
        }
    }

    /**
     * 节拍粗估：对起音包络（10ms 一帧的响度正向差分）做自相关，在 60–200 BPM 的
     * 周期范围里找最明显的重复。比 ocean-listen 的 librosa.beat.beat_track 粗糙得多，
     * 只适合「节奏大概偏快/偏慢」的印象，听不出稳定节拍时返回 bpm=0。
     */
    private fun estimateTempo(rmsDb: FloatArray, activeMs: Int): TempoEstimate {
        if (rmsDb.size < 200 || activeMs < 1500) return TempoEstimate(0, 0)
        val onset = FloatArray(rmsDb.size)
        var prev = 0f
        for (f in rmsDb.indices) {
            val amp = if (rmsDb[f] > -90f) 10.0.pow(rmsDb[f] / 20.0).toFloat() else 0f
            val diff = amp - prev
            onset[f] = if (diff > 0f) diff else 0f
            prev = amp
        }
        val smooth = FloatArray(onset.size)
        for (f in onset.indices) {
            var s = 0f
            var n = 0
            for (k in max(0, f - 1)..min(onset.size - 1, f + 1)) {
                s += onset[k]
                n += 1
            }
            smooth[f] = s / n
        }
        val minLag = 30   // 200 BPM
        val maxLag = 100  // 60 BPM
        if (smooth.size <= maxLag + 1) return TempoEstimate(0, 0)
        val corr = FloatArray(maxLag - minLag + 1)
        var bestCorr = 0f
        var bestLag = -1
        for (lag in minLag..maxLag) {
            var num = 0.0
            var left = 0.0
            var right = 0.0
            for (f in 0 until smooth.size - lag) {
                val a = smooth[f].toDouble()
                val b = smooth[f + lag].toDouble()
                num += a * b
                left += a * a
                right += b * b
            }
            val den = sqrt(left * right)
            if (den <= 1e-9) continue
            val c = (num / den).toFloat()
            corr[lag - minLag] = c
            if (c > bestCorr) {
                bestCorr = c
                bestLag = lag
            }
        }
        if (bestLag < 0 || bestCorr < 0.25f) return TempoEstimate(0, 0)
        // 优先取更短周期的局部峰，避免把一拍听成两拍（半速）
        var chosen = bestLag
        for (lag in minLag until bestLag) {
            val c = corr[lag - minLag]
            if (c >= bestCorr * 0.9f) {
                val prevC = if (lag > minLag) corr[lag - minLag - 1] else -1f
                val nextC = corr[lag - minLag + 1]
                if (c >= prevC && c >= nextC) {
                    chosen = lag
                    break
                }
            }
        }
        return TempoEstimate(
            bpm = (6000.0 / chosen).roundToInt().coerceIn(60, 200),
            strength = (bestCorr * 100f).roundToInt().coerceIn(0, 100),
        )
    }

    /**
     * 声音类型粗判，参考 ocean-listen modules/classifier.py 的判定树，
     * 但把「打击乐比例」换成起音自相关强度、「人声占比」换成说话/有声段占比。
     */
    private fun classifySound(bpm: Int, beatStrength: Int, vocalPercent: Int): String {
        val hasPercussion = bpm > 0 && beatStrength >= 35
        val hasVocals = vocalPercent > 15
        val vocalsDominant = vocalPercent > 50
        return when {
            hasPercussion && vocalsDominant -> "mixed"
            hasPercussion -> "music"
            hasVocals -> "voice"
            else -> "solo"
        }
    }

    private fun soundKindReason(kind: String, bpm: Int, strength: Int, vocalPercent: Int): String = when (kind) {
        "mixed" -> "听到较稳的节拍（约 $bpm BPM，节拍明显程度 $strength%）且说话/有声段占 $vocalPercent%：可能是人声配伴奏"
        "music" -> if (bpm > 0) {
            "听到较稳的节拍（约 $bpm BPM，节拍明显程度 $strength%）而说话段不多（$vocalPercent%）：可能是音乐"
        } else {
            "节拍较稳（约 $bpm BPM）：可能是音乐"
        }
        "voice" -> "没听出稳定节拍，说话/有声段占 $vocalPercent%：可能是人声或口述"
        else -> "没听出稳定节拍，说话段也很少（$vocalPercent%）：可能是纯乐器、环境音或很安静的声音"
    }

    // ------------------------------------------------------------ speech spans

    private data class Span(val first: Int, val last: Int)

    private fun speechSpans(active: BooleanArray): List<Span> {
        val raw = ArrayList<Span>()
        var i = 0
        while (i < active.size) {
            if (!active[i]) {
                i += 1
                continue
            }
            var j = i
            while (j + 1 < active.size && active[j + 1]) j += 1
            raw.add(Span(i, j))
            i = j + 1
        }
        if (raw.isEmpty()) return emptyList()

        // 把不到 200ms 的小空隙并进同一段，避免把字和字之间当成停顿
        val merged = ArrayList<Span>()
        for (span in raw) {
            if (merged.isEmpty()) {
                merged.add(span)
                continue
            }
            val last = merged[merged.size - 1]
            val gapMs = (span.first - last.last - 1) * HOP_MS
            if (gapMs < MERGE_GAP_MS) {
                merged[merged.size - 1] = Span(last.first, span.last)
            } else {
                merged.add(span)
            }
        }
        // 丢掉太短的（< 80ms）的突发噪声
        val result = ArrayList<Span>()
        for (span in merged) {
            val ms = (span.last - span.first) * HOP_MS + FRAME_MS
            if (ms >= MIN_SPEECH_MS) result.add(span)
        }
        return result
    }

    /** 一个 span 覆盖的时长：帧长 + 额外跳数 * hop。 */
    private fun spanDurationMs(span: Span, rate: Int): Int {
        val frameMs = frameLenMs(rate)
        return (span.last - span.first) * HOP_MS + frameMs
    }

    private fun frameLenMs(rate: Int): Int = max(1, rate * FRAME_MS / 1000) * 1000 / rate

    // ---------------------------------------------------------------- pitch

    /**
     * 自相关估基频。去直流后先在 70–450Hz 对应的 lag 里找最大相关，再优先取
     * 较早的强峰（避免把周期误判成两倍、音高低八度）。
     */
    private fun estimatePitch(frame: FloatArray, rate: Int): Float {
        val minLag = max(2, rate / PITCH_MAX_HZ)
        val maxLag = min(frame.size - 2, rate / PITCH_MIN_HZ)
        if (maxLag <= minLag) return 0f
        val usable = frame.size - maxLag
        if (usable <= 0) return 0f

        var mean = 0f
        for (v in frame) mean += v
        mean /= frame.size

        var energy = 0.0
        for (i in 0 until usable) {
            val v = (frame[i] - mean).toDouble()
            energy += v * v
        }
        if (energy / usable < 6e-5) return 0f

        val corrs = FloatArray(maxLag - minLag + 1)
        var bestCorr = 0f
        var bestLag = -1
        for (lag in minLag..maxLag) {
            var num = 0.0
            var denB = 0.0
            for (i in 0 until usable) {
                val a = (frame[i] - mean).toDouble()
                val b = (frame[i + lag] - mean).toDouble()
                num += a * b
                denB += b * b
            }
            val den = sqrt(energy * denB)
            if (den <= 1e-9) continue
            val corr = (num / den).toFloat()
            corrs[lag - minLag] = corr
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }
        if (bestLag < 0 || bestCorr < 0.5f) return 0f

        var chosen = bestLag
        for (lag in minLag until bestLag) {
            val c = corrs[lag - minLag]
            if (c >= bestCorr * 0.88f && c >= 0.45f) {
                val prev = if (lag > minLag) corrs[lag - minLag - 1] else -1f
                val next = corrs[lag - minLag + 1]
                if (c >= prev && c >= next) {
                    chosen = lag
                    break
                }
            }
        }
        return rate / chosen.toFloat()
    }

    // -------------------------------------------------------------- envelope

    private fun buildEnvelope(samples: FloatArray, rate: Int): List<Float> {
        val barCount = min(ENVELOPE_BARS, max(1, samples.size / 64))
        val values = FloatArray(barCount)
        var maxRms = 0f
        for (b in 0 until barCount) {
            val start = (b.toLong() * samples.size / barCount).toInt()
            val end = (((b + 1).toLong() * samples.size) / barCount).toInt().coerceAtLeast(start + 1).coerceAtMost(samples.size)
            var sum = 0.0
            for (i in start until end) {
                val v = samples[i].toDouble()
                sum += v * v
            }
            val rms = sqrt(sum / (end - start).coerceAtLeast(1)).toFloat()
            values[b] = rms
            if (rms > maxRms) maxRms = rms
        }
        if (maxRms <= 1e-6f) return values.map { 0f }
        return values.map { raw ->
            val normalized = sqrt((raw / maxRms).coerceIn(0f, 1f))
            (normalized * 100f).roundToInt() / 100f
        }
    }

    // --------------------------------------------------------------- label

    internal fun earsLabel(source: String): String {
        val clean = source.trim()
        if (clean.isEmpty()) return "未命名声音"
        return runCatching {
            val uri = Uri.parse(clean)
            val raw = when {
                uri.scheme == null -> File(clean).name
                uri.scheme == "file" -> File(uri.path ?: clean).name
                else -> runCatching { URLDecoder.decode(uri.lastPathSegment ?: "", "UTF-8") }
                    .getOrDefault(uri.lastPathSegment ?: "")
                    .substringAfterLast('/')
            }
            raw.ifBlank { "未命名声音" }
        }.getOrDefault("未命名声音")
    }

    private fun round1(value: Float): Float = (value * 10f).roundToInt() / 10f
}
