package me.rerere.rikkahub.data.ears

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 解码后的单声道浮点采样。所有值归一化到 [-1, 1]，采样率是降采样后的分析采样率。
 */
internal data class EarsPcm(
    val samples: FloatArray,
    val sampleRate: Int,
    val truncated: Boolean,
)

internal class EarsDecodeException(message: String) : Exception(message)

/**
 * 把一段本地声音解成单声道浮点采样，纯本地、不联网。
 *
 * 两条路：
 * 1. 自己流式解析 8-bit / 16-bit PCM 的 WAV（Android 的 MediaExtractor 不认 WAV）；
 * 2. 其余交给 MediaExtractor + MediaCodec（mp3 / m4a / aac / ogg / flac 等系统支持的格式）。
 *
 * 为控制内存与耗时，最多分析前 [MAX_SECONDS] 秒；采样率降到不低于 [MIN_ANALYSIS_RATE] Hz
 * （16k/12k 反而可能更常见），足够估响度、基频和停顿即可。
 */
internal object EarsAudioDecoder {
    const val MAX_SECONDS = 300
    const val MIN_ANALYSIS_RATE = 12000

    fun decode(context: Context, source: String): EarsPcm {
        val clean = source.trim()
        if (clean.isEmpty()) throw EarsDecodeException("没有可分析的声音地址")
        val wav = runCatching { decodeWav(context, clean) }.getOrNull()
        if (wav != null) return wav
        return try {
            decodeByExtractor(context, clean)
        } catch (e: EarsDecodeException) {
            throw e
        } catch (e: Exception) {
            throw EarsDecodeException("声音解码失败：${e.javaClass.simpleName}")
        }
    }

    // ---------------------------------------------------------------- WAV

    private fun decodeWav(context: Context, source: String): EarsPcm? {
        val uri = Uri.parse(source)
        val raw: InputStream = when {
            uri.scheme == "content" || uri.scheme == "android.resource" ->
                runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() ?: return null
            uri.scheme == "file" -> uri.path?.let { path -> runCatching { File(path).inputStream() }.getOrNull() } ?: return null
            uri.scheme == null -> runCatching { File(source).inputStream() }.getOrNull() ?: return null
            else -> return null
        }
        return raw.use { stream -> parseWav(BufferedInputStream(stream)) }
    }

    /** 解析 RIFF/WAVE；不是 WAV（或格式不支持）返回 null，交给 MediaExtractor。 */
    private fun parseWav(input: InputStream): EarsPcm? {
        val header = ByteArray(12)
        if (!readFully(input, header)) return null
        if (!header.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) ||
            !header.copyOfRange(8, 12).contentEquals("WAVE".toByteArray())
        ) {
            return null
        }
        var format = 0
        var channels = 0
        var sampleRate = 0
        var bits = 0
        val chunkHeader = ByteArray(8)
        while (true) {
            if (!readFully(input, chunkHeader)) return null
            val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
            val chunkSize = leInt(chunkHeader, 4)
            if (chunkSize < 0) return null
            when (chunkId) {
                "fmt " -> {
                    val fmtBytes = ByteArray(minOf(chunkSize, 40))
                    if (!readFully(input, fmtBytes)) return null
                    if (chunkSize > fmtBytes.size) skipFully(input, (chunkSize - fmtBytes.size).toLong())
                    if (chunkSize % 2 == 1) skipFully(input, 1)
                    if (fmtBytes.size < 16) return null
                    format = leShort(fmtBytes, 0)
                    channels = leShort(fmtBytes, 2)
                    sampleRate = leInt(fmtBytes, 4)
                    bits = leShort(fmtBytes, 14)
                }
                "data" -> {
                    if (format != 1 || channels < 1 || sampleRate < 4000 || (bits != 16 && bits != 8)) {
                        return null
                    }
                    return decodeWavData(input, channels, sampleRate, bits, chunkSize.toLong())
                }
                else -> {
                    skipFully(input, chunkSize.toLong())
                    if (chunkSize % 2 == 1) skipFully(input, 1)
                }
            }
        }
    }

    private fun decodeWavData(
        input: InputStream,
        channels: Int,
        sampleRate: Int,
        bits: Int,
        dataSize: Long,
    ): EarsPcm {
        val builder = PcmBuilder(sampleRate, maxSeconds = MAX_SECONDS)
        val frameBytes = channels * bits / 8
        val frameCount = (frameBytes.coerceAtLeast(1) * 1024) / frameBytes
        val buffer = ByteArray(frameBytes * frameCount)
        var remaining = dataSize
        while (remaining >= frameBytes && !builder.isFull) {
            val want = (minOf(remaining, buffer.size.toLong()).toInt() / frameBytes) * frameBytes
            if (want <= 0) break
            val got = readUpTo(input, buffer, want)
            if (got <= 0) break
            val frames = got / frameBytes
            var off = 0
            for (f in 0 until frames) {
                var sum = 0f
                for (c in 0 until channels) {
                    if (bits == 16) {
                        val lo = buffer[off].toInt() and 0xFF
                        val hi = buffer[off + 1].toInt()
                        val v = (hi shl 8) or lo
                        sum += v / 32768f
                        off += 2
                    } else {
                        sum += ((buffer[off].toInt() and 0xFF) - 128) / 128f
                        off += 1
                    }
                }
                builder.appendMono(sum / channels)
            }
            remaining -= got.toLong()
            if (got < want) break
        }
        if (builder.isFull && remaining >= frameBytes) builder.markTruncated()
        if (builder.isEmpty) throw EarsDecodeException("声音内容是空的")
        return builder.build()
    }

    // ------------------------------------------------- MediaExtractor / Codec

    private fun decodeByExtractor(context: Context, source: String): EarsPcm {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            openSource(context, source, extractor)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) throw EarsDecodeException("没有找到音频轨道")
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw EarsDecodeException("音频格式未知")
            val inputRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                44100
            }
            val inputChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                1
            }
            // 明确要求 16-bit PCM 输出，避免部分解码器默认吐 float。
            runCatching {
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            }
            val builder = PcmBuilder(inputRate.coerceAtLeast(8000), maxSeconds = MAX_SECONDS)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            while (!outputDone && !builder.isFull) {
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(10_000L)
                    if (inIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inIndex)
                        val sampleSize = if (inputBuffer == null) -1 else extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        runCatching {
                            val outFormat = decoder.outputFormat
                            if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                pcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                    }
                    outIndex >= 0 -> {
                        val outBuffer = decoder.getOutputBuffer(outIndex)
                        if (outBuffer != null && info.size > 0) {
                            feedBuffer(outBuffer, info, inputChannels, pcmEncoding, builder)
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            if (builder.isFull && !outputDone) builder.markTruncated()
            if (builder.isEmpty) throw EarsDecodeException("声音内容是空的")
            return builder.build()
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun openSource(context: Context, source: String, extractor: MediaExtractor) {
        val uri = Uri.parse(source)
        val scheme = uri.scheme?.lowercase()
        when {
            scheme == "content" || scheme == "android.resource" -> extractor.setDataSource(context, uri, null)
            scheme == "file" -> {
                val path = uri.path
                if (path.isNullOrBlank()) throw EarsDecodeException("声音文件地址无效")
                extractor.setDataSource(path)
            }
            scheme == null -> extractor.setDataSource(source)
            else -> throw EarsDecodeException("不支持的声音来源")
        }
    }

    private fun feedBuffer(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        encoding: Int,
        builder: PcmBuilder,
    ) {
        val dup = buffer.duplicate()
        dup.position(info.offset)
        dup.limit((info.offset + info.size).coerceAtMost(buffer.capacity()))
        dup.order(ByteOrder.LITTLE_ENDIAN)
        when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = dup.asFloatBuffer()
                while (floats.remaining() >= channels) {
                    var sum = 0f
                    for (c in 0 until channels) sum += floats.get()
                    builder.appendMono(sum / channels)
                }
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                while (dup.remaining() >= channels) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        val b = dup.get().toInt() and 0xFF
                        sum += (b - 128) / 128f
                    }
                    builder.appendMono(sum / channels)
                }
            }
            else -> {
                val shorts = dup.asShortBuffer()
                while (shorts.remaining() >= channels) {
                    var sum = 0f
                    for (c in 0 until channels) sum += shorts.get() / 32768f
                    builder.appendMono(sum / channels)
                }
            }
        }
    }

    // ------------------------------------------------------------- helpers

    /** 边解码边混成单声道，并按整数倍降到不小于 12 kHz，减少后面分析的计算量。 */
    private class PcmBuilder(sourceRate: Int, maxSeconds: Int) {
        val factor: Int = maxOf(1, sourceRate / MIN_ANALYSIS_RATE)
        val sampleRate: Int = sourceRate / factor
        private val maxSamples: Int = sampleRate * maxSeconds
        private var data: FloatArray = FloatArray(128 * 1024)
        private var size: Int = 0
        private var acc: Float = 0f
        private var accCount: Int = 0
        var truncated: Boolean = false
            private set

        val isEmpty: Boolean get() = size == 0
        val isFull: Boolean get() = size >= maxSamples

        fun markTruncated() {
            truncated = true
        }

        fun appendMono(value: Float) {
            if (size >= maxSamples) {
                truncated = true
                return
            }
            acc += value
            accCount += 1
            if (accCount >= factor) {
                if (size >= data.size) data = data.copyOf(data.size * 2)
                data[size++] = acc / accCount
                acc = 0f
                accCount = 0
            }
        }

        fun build(): EarsPcm = EarsPcm(
            samples = data.copyOf(size),
            sampleRate = sampleRate,
            truncated = truncated,
        )
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var off = 0
        while (off < buffer.size) {
            val n = input.read(buffer, off, buffer.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    private fun readUpTo(input: InputStream, buffer: ByteArray, want: Int): Int {
        var off = 0
        while (off < want) {
            val n = input.read(buffer, off, want - off)
            if (n < 0) break
            off += n
        }
        return off
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        val scratch = ByteArray(8 * 1024)
        while (left > 0) {
            val want = minOf(left, scratch.size.toLong()).toInt()
            val n = input.read(scratch, 0, want)
            if (n < 0) return
            left -= n
        }
    }

    private fun leInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun leShort(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
}
