package me.rerere.rikkahub.ui.pages.chat

import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 实时通话语音闭环的脱敏诊断（#129）。
 *
 * 隐私边界（由类型系统 + 序列化白名单共同保证）：
 * - 事件字段只接受本文件定义的枚举、布尔值、序号、耗时和短 token（`code`）；
 * - **没有**自由文本字段：调用方无法把转写、提示词、模型回复、设备名、手机号、密钥写进来；
 * - `code` 若不符合 `[A-Za-z0-9_+.:-]{1,64}` 会被整项丢弃（不落盘、不进内存事件）；
 * - 不含原始音频、振幅采样、转写文本、密钥或认证头。
 *
 * 存储：
 * - 内存 ring（默认 240 条）经 [events] 暴露给 UI/测试；
 * - 可选 JSONL 文件 sink（见 [attachFileSink]），单文件上限默认 64 KiB，超出轮转到 `.1`，
 *   磁盘最多约 128 KiB；写失败静默，绝不打断通话。
 */
enum class VoiceDiagKind {
    CALL_BEGIN,
    CALL_END,
    FOREGROUND_ON,
    FOREGROUND_OFF,
    FOCUS_GRANTED,
    FOCUS_DENIED,
    FOCUS_TRANSIENT_LOSS,
    FOCUS_PERMANENT_LOSS,
    FOCUS_RESTORED,
    FOCUS_RESUME_GRANTED,
    FOCUS_RESUME_DENIED,
    FOCUS_LATE_GAIN_IGNORED,
    PLAYBACK_START,
    PLAYBACK_END,
    PLAYBACK_TAIL_START,
    ROUTE_CHANGE,
    ACOUSTIC_PROBE,
    BARGE_IN_MODE,
    CAPTURE_OPEN,
    CAPTURE_OPENED,
    CAPTURE_CLOSED,
    CAPTURE_BLOCKED,
    INTERRUPT_TAP,
    INTERRUPTION,
    BARGE_IN_DETECTED,
    RECONNECT_SCHEDULED,
    RECONNECT_RECOVERED,
    RECONNECT_EXHAUSTED,
    WAKE_HANDOFF_ACQUIRE,
    WAKE_HANDOFF_RELEASE,
    VERIFY_GRANTED,
    VERIFY_REVOKED,
    ERROR,
}

/** 仅含白名单字段的脱敏事件；`toJsonLine()` 是它唯一的持久化形式。 */
data class VoiceLoopEvent(
    val seq: Long,
    val atMs: Long,
    val kind: VoiceDiagKind,
    val phase: VoicePhase? = null,
    val route: VoiceOutputRoute? = null,
    val source: VoiceCaptureSource? = null,
    val focus: VoiceFocusState? = null,
    val bargeIn: VoiceBargeInMode? = null,
    val holds: List<VoiceGateHold> = emptyList(),
    val code: String? = null,
    val count: Int? = null,
    val durationMs: Long? = null,
    val verified: Boolean? = null,
    val aecSupported: Boolean? = null,
    val aecActive: Boolean? = null,
    val nsSupported: Boolean? = null,
    val nsActive: Boolean? = null,
) {
    fun toJsonLine(): String = buildString {
        append("{\"schema\":1")
        append(",\"seq\":").append(seq)
        append(",\"atMs\":").append(atMs)
        append(",\"kind\":\"").append(kind.name).append('"')
        phase?.let { append(",\"phase\":\"").append(it.name).append('"') }
        route?.let { append(",\"route\":\"").append(it.name).append('"') }
        source?.let { append(",\"source\":\"").append(it.name).append('"') }
        focus?.let { append(",\"focus\":\"").append(it.name).append('"') }
        bargeIn?.let { append(",\"bargeIn\":\"").append(it.name).append('"') }
        if (holds.isNotEmpty()) {
            append(",\"holds\":\"").append(holds.joinToString("+") { it.name }).append('"')
        }
        safeToken(code)?.let { append(",\"code\":\"").append(it).append('"') }
        count?.let { append(",\"count\":").append(it) }
        durationMs?.let { append(",\"durationMs\":").append(it) }
        verified?.let { append(",\"verified\":").append(if (it) "true" else "false") }
        aecSupported?.let { append(",\"aecSupported\":").append(if (it) "true" else "false") }
        aecActive?.let { append(",\"aecActive\":").append(if (it) "true" else "false") }
        nsSupported?.let { append(",\"nsSupported\":").append(if (it) "true" else "false") }
        nsActive?.let { append(",\"nsActive\":").append(if (it) "true" else "false") }
        append('}')
    }

    companion object {
        private val TOKEN = Regex("[A-Za-z0-9_+.:-]{1,64}")

        /**
         * 把调用方给的短码限制在白名单字符集内；含空格、引号、中文、换行等一律丢弃。
         * 这是防「调用方误传转写/密钥」的最后一道闸，不是可读性格式化。
         */
        fun safeToken(raw: String?): String? = raw?.takeIf { TOKEN.matches(it) }
    }
}

/** 诊断落盘槽；测试可替换。实现必须吞掉自身异常。 */
interface VoiceDiagSink {
    fun append(line: String)
}

/** 追加式 JSONL 文件 sink；超过 [maxBytes] 时轮转到 `<name>.1`（只保留一份旧文件）。 */
class VoiceDiagFileSink(
    val file: File,
    private val maxBytes: Long = VoiceLoopDiagnostics.MAX_FILE_BYTES,
) : VoiceDiagSink {
    @Synchronized
    override fun append(line: String) {
        runCatching {
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            if (file.exists() && file.length() + bytes.size > maxBytes) {
                val backup = File(parent, file.name + ".1")
                runCatching { if (backup.exists()) backup.delete() }
                if (!file.renameTo(backup)) runCatching { file.delete() }
            }
            FileOutputStream(file, true).use { it.write(bytes) }
        }
    }
}

/**
 * 诊断记录器：线程安全、容量固定、永不抛出。
 * 默认时钟是 epoch 毫秒（落盘可读）；测试可注入。
 */
class VoiceLoopDiagnostics(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val lock = Any()
    private val ring = ArrayDeque<VoiceLoopEvent>()
    private var seq: Long = 0L

    @Volatile
    private var sink: VoiceDiagSink? = null

    private val _events = MutableStateFlow<List<VoiceLoopEvent>>(emptyList())
    val events: StateFlow<List<VoiceLoopEvent>> = _events.asStateFlow()

    fun attachFileSink(file: File, maxBytes: Long = MAX_FILE_BYTES) {
        sink = VoiceDiagFileSink(file, maxBytes)
    }

    fun detachSink() {
        sink = null
    }

    /** 替换 sink（测试或宿主自定义落盘用）。 */
    fun setSink(newSink: VoiceDiagSink?) {
        sink = newSink
    }

    /**
     * 记录一条事件。`gate` 非空时自动带上门控快照（路线/音源/焦点/声学/验证），
     * 既减少调用点遗漏，也避免手写字段泄密。
     */
    fun record(
        kind: VoiceDiagKind,
        phase: VoicePhase? = null,
        gate: VoiceGateState? = null,
        holds: List<VoiceGateHold> = emptyList(),
        code: String? = null,
        count: Int? = null,
        durationMs: Long? = null,
        verifiedOverride: Boolean? = null,
    ) {
        val safeCode = VoiceLoopEvent.safeToken(code)
        val event: VoiceLoopEvent
        synchronized(lock) {
            seq += 1
            event = VoiceLoopEvent(
                seq = seq,
                atMs = clock(),
                kind = kind,
                phase = phase,
                route = gate?.route,
                source = gate?.captureSource,
                focus = gate?.focus,
                bargeIn = gate?.bargeInMode,
                holds = holds,
                code = safeCode,
                count = count,
                durationMs = durationMs,
                verified = verifiedOverride ?: gate?.deviceVerified,
                aecSupported = gate?.echoCancelerSupported,
                aecActive = gate?.echoCancelerActive,
                nsSupported = gate?.noiseSuppressorSupported,
                nsActive = gate?.noiseSuppressorActive,
            )
            ring.addLast(event)
            while (ring.size > capacity) ring.removeFirst()
            _events.value = ring.toList()
        }
        // 落盘在锁外，慢 IO 不阻塞状态更新；sink 自身吞异常。
        runCatching { sink?.append(event.toJsonLine()) }
    }

    /** 只清内存 ring（不删磁盘文件）；测试隔离用。 */
    fun clear() {
        synchronized(lock) {
            ring.clear()
            _events.value = emptyList()
        }
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 240
        const val MAX_FILE_BYTES: Long = 64L * 1024L
    }
}
