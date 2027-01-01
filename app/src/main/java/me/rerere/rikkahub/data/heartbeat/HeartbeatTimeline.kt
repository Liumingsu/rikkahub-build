package me.rerere.rikkahub.data.heartbeat

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.max

/** 时间线条目的来源。旧心跳册与心跳循环各自独立，缺字段不互相假造。 */
enum class TimelineSource {
    LEGACY,
    LOOP,
}

/** 日期精度：EXACT 来自真实时间戳，DAY 只到日，UNKNOWN 无法解析。 */
enum class TimelineDatePrecision {
    EXACT,
    DAY,
    UNKNOWN,
}

/** Timeline 的统一只读展示条目。由纯逻辑从两套数据构造，不改写任何原文。 */
data class HeartbeatTimelineEntry(
    val stableId: String,
    val source: TimelineSource,
    /** 真实发生时刻；旧记录仅到日或未知时为 null。 */
    val occurredAtMs: Long?,
    /** 排序用时刻，UNKNOWN 取 Long.MIN_VALUE 使其在降序中排到最后；不用于展示成真实时刻。 */
    val sortAtMs: Long,
    /** 主时间文本：旧记录为日期标签＋约数语义，新记录为相对时间。 */
    val title: String,
    /** 可读时间：旧记录为日期文本，新记录为绝对日期时间。 */
    val dateLabel: String,
    val datePrecision: TimelineDatePrecision,
    val dateEstimated: Boolean,
    val preview: String,
    /** 旧记录为原始 text，新记录为剥离 sleep 标记后的可读正文。 */
    val rawText: String,
    val sections: List<HeartbeatSection>,
    val outcome: String? = null,
    val note: String = "",
    val message: String = "",
    val nextMinutes: Int = 0,
    val modelName: String = "",
    val legacyIndex: Int = 0,
    val importedAtMs: Long = 0L,
)

data class TimelineMergeResult(
    val entries: List<HeartbeatTimelineEntry>,
    val conflictCount: Int,
)

data class LoopMergeResult(
    val beats: List<HeartbeatLoopBeat>,
    val added: Int,
    val conflictCount: Int,
    val changed: Boolean,
)

/**
 * 心跳 Timeline 的纯逻辑：合并、排序、去重、日期解析与展示文本。
 * 不依赖 Android、Compose 或网络，可直接在 JVM 单测中验证。
 */
object HeartbeatTimeline {
    const val OUTCOME_SPOKE = "spoke"
    const val OUTCOME_SILENT = "silent"
    const val OUTCOME_ERROR = "error"

    private val DAY_DATE = Regex("""^(\d{4})[-/](\d{1,2})[-/](\d{1,2})$""")
    private val SLEEP_MARKER = Regex(
        """\[\s*sleep\s*[:：]\s*(\d+)\s*(?:min|分钟|分)?\s*\]""",
        RegexOption.IGNORE_CASE,
    )
    private val TIME_FORMAT = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)
    private val DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.SIMPLIFIED_CHINESE)
    private val ORDER = compareByDescending<HeartbeatTimelineEntry> { it.sortAtMs }
        .thenBy { it.source.ordinal }
        .thenBy { it.legacyIndex }
        .thenByDescending { it.importedAtMs }
        .thenBy { it.stableId }

    /** 读时规范化：历史 quiet 是 silent 的别名；不改写用户已有的 loop.json。 */
    fun normalizeOutcome(raw: String?): String = when (raw) {
        OUTCOME_SPOKE -> OUTCOME_SPOKE
        OUTCOME_ERROR -> OUTCOME_ERROR
        OUTCOME_SILENT, "quiet", "", null -> OUTCOME_SILENT
        else -> OUTCOME_SILENT
    }

    /** 心跳页与 Timeline 共用的中文文案，skipped 从未落盘，不保留假状态。 */
    fun outcomeLabel(outcome: String?): String = when (normalizeOutcome(outcome)) {
        OUTCOME_SPOKE -> "说了一句话"
        OUTCOME_SILENT -> "只是安静着"
        OUTCOME_ERROR -> "醒来时出了点差错"
        else -> "一次心跳"
    }

    /** 只解析日期到当地零点，用于排序；不伪装成真实发生时刻。 */
    fun parseLegacyDate(date: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val match = DAY_DATE.matchEntire(date.trim()) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val day = match.groupValues[3].toIntOrNull() ?: return null
        val parsed = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return null
        return parsed.atStartOfDay(zone).toInstant().toEpochMilli()
    }

    fun extractSleepMarker(text: String): Int? =
        SLEEP_MARKER.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

    fun stripSleepMarker(text: String): String =
        text.replace(SLEEP_MARKER, "").trim()

    /** 抗碰撞的新心跳 id，保留 loop- 前缀；只影响新写入。 */
    fun newBeatId(nowMs: Long, suffix: String? = null): String =
        "loop-$nowMs-${(suffix ?: UUID.randomUUID().toString().replace("-", "")).take(8)}"

    /** 新心跳内容指纹，覆盖 HeartbeatLoopBeat 全部业务字段（不含 id）。 */
    fun contentFingerprint(beat: HeartbeatLoopBeat): String {
        val payload = listOf(
            beat.at.toString(),
            beat.outcome,
            beat.note,
            beat.message,
            beat.nextMinutes.toString(),
            beat.modelName,
        ).joinToString("\u0000")
        return sha256(payload).take(8)
    }

    /** 旧心跳内容指纹，覆盖 HeartbeatRecord 全部来源字段（不含 id）。 */
    fun contentFingerprint(record: HeartbeatRecord): String {
        val payload = listOf(
            record.index.toString(),
            record.dateLabel,
            record.date,
            record.dateEstimated.toString(),
            record.text,
            record.importedAt.toString(),
        ).joinToString("\u0000")
        return sha256(payload).take(8)
    }

    /** 文本指纹，用于冲突后缀二次区分；公开以便 Store 复用同一规范化标准。 */
    fun contentFingerprint(text: String): String = sha256(text).take(8)

    private fun sha256(payload: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (byte in digest) append("%02x".format(byte.toInt() and 0xFF))
        }
    }

    fun relativeTimeText(atMs: Long, nowMs: Long): String {
        if (atMs <= 0L) return "时间未记录"
        val minutes = max(0L, (nowMs - atMs) / 60_000L)
        return when {
            minutes < 1 -> "刚刚"
            minutes < 60 -> "$minutes 分钟前"
            minutes < 24 * 60 -> "${minutes / 60} 小时前"
            minutes < 30 * 24 * 60 -> "${minutes / (24 * 60)} 天前"
            else -> DATE_FORMAT.format(Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()))
        }
    }

    fun absoluteTimeText(atMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        if (atMs <= 0L) "时间未记录"
        else TIME_FORMAT.format(Instant.ofEpochMilli(atMs).atZone(zone))

    fun buildLegacyEntry(record: HeartbeatRecord, zone: ZoneId = ZoneId.systemDefault()): HeartbeatTimelineEntry {
        val parsed = parseLegacyDate(record.date, zone)
        val precision = if (parsed != null) TimelineDatePrecision.DAY else TimelineDatePrecision.UNKNOWN
        val label = record.dateLabel.ifBlank {
            if (parsed != null) DATE_FORMAT.format(Instant.ofEpochMilli(parsed).atZone(zone)) else "日期未记录"
        }
        val estimated = record.dateEstimated || precision == TimelineDatePrecision.DAY
        val displayLabel = if (estimated && !label.startsWith("约")) "约 $label" else label
        val dateText = if (parsed != null) {
            val text = DATE_FORMAT.format(Instant.ofEpochMilli(parsed).atZone(zone))
            if (estimated) "约 $text" else text
        } else {
            "日期未记录"
        }
        val sections = heartbeatSections(record.text)
        return HeartbeatTimelineEntry(
            stableId = "legacy:${record.id}",
            source = TimelineSource.LEGACY,
            occurredAtMs = null,
            sortAtMs = parsed ?: Long.MIN_VALUE,
            title = displayLabel,
            dateLabel = dateText,
            datePrecision = precision,
            dateEstimated = estimated,
            preview = heartbeatPreview(record.text),
            rawText = record.text,
            sections = sections,
            outcome = null,
            legacyIndex = record.index,
            importedAtMs = record.importedAt,
        )
    }

    fun buildLoopEntry(
        beat: HeartbeatLoopBeat,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): HeartbeatTimelineEntry {
        val cleanMessage = stripSleepMarker(beat.message)
        val minutes = if (beat.nextMinutes > 0) beat.nextMinutes else (extractSleepMarker(beat.message) ?: 0)
        val outcome = normalizeOutcome(beat.outcome)
        val preview = cleanMessage.ifBlank { beat.note }.ifBlank { outcomeLabel(outcome) }
        return HeartbeatTimelineEntry(
            stableId = "loop:${beat.id}",
            source = TimelineSource.LOOP,
            occurredAtMs = beat.at.takeIf { it > 0L },
            sortAtMs = beat.at.takeIf { it > 0L } ?: Long.MIN_VALUE,
            title = if (beat.at > 0L) relativeTimeText(beat.at, nowMs) else "时间未记录",
            dateLabel = absoluteTimeText(beat.at, zone),
            datePrecision = if (beat.at > 0L) TimelineDatePrecision.EXACT else TimelineDatePrecision.UNKNOWN,
            dateEstimated = false,
            preview = preview,
            rawText = cleanMessage,
            sections = emptyList(),
            outcome = outcome,
            note = beat.note,
            message = beat.message,
            nextMinutes = minutes,
            modelName = beat.modelName,
        )
    }

    /**
     * 合并旧心跳册与新心跳留存，按「来源 + id」幂等去重。
     * 冲突判定使用覆盖完整源记录字段的内容指纹：同 id 任意字段变化都保留为确定性冲突后缀，
     * 原样重放只留一条，不静默覆盖或丢弃。
     */
    fun mergeEntries(
        legacy: List<HeartbeatRecord>,
        loops: List<HeartbeatLoopBeat>,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): TimelineMergeResult {
        val byKey = LinkedHashMap<String, HeartbeatTimelineEntry>()
        val legacyFingerprints = HashMap<String, String>()
        val loopFingerprints = HashMap<String, String>()
        var conflicts = 0
        legacy.forEach { record ->
            val baseKey = "legacy:${record.id}"
            val hash = contentFingerprint(record)
            val firstHash = legacyFingerprints[baseKey]
            if (firstHash == null) {
                legacyFingerprints[baseKey] = hash
                byKey[baseKey] = buildLegacyEntry(record, zone)
                return@forEach
            }
            if (firstHash == hash) return@forEach
            val conflictKey = "$baseKey#$hash"
            if (!byKey.containsKey(conflictKey)) {
                conflicts += 1
                byKey[conflictKey] = buildLegacyEntry(record, zone).copy(stableId = conflictKey)
            }
        }
        loops.forEach { beat ->
            val baseKey = "loop:${beat.id}"
            val hash = contentFingerprint(beat)
            val firstHash = loopFingerprints[baseKey]
            if (firstHash == null) {
                loopFingerprints[baseKey] = hash
                byKey[baseKey] = buildLoopEntry(beat, nowMs, zone)
                return@forEach
            }
            if (firstHash == hash) return@forEach
            val conflictKey = "$baseKey#$hash"
            if (!byKey.containsKey(conflictKey)) {
                conflicts += 1
                byKey[conflictKey] = buildLoopEntry(beat, nowMs, zone).copy(stableId = conflictKey)
            }
        }
        return TimelineMergeResult(byKey.values.sortedWith(ORDER), conflicts)
    }

    /** 合并留存 beats、loop.json 当前窗口与新写入，保证按 id 幂等且冲突不丢。 */
    fun mergeLoopBeats(
        existing: List<HeartbeatLoopBeat>,
        incoming: List<HeartbeatLoopBeat>,
        window: List<HeartbeatLoopBeat> = emptyList(),
    ): LoopMergeResult {
        val byId = LinkedHashMap<String, HeartbeatLoopBeat>()
        var conflicts = 0
        fun add(beat: HeartbeatLoopBeat) {
            val id = beat.id.ifBlank { return }
            val current = byId[id]
            if (current == null) {
                byId[id] = beat
                return
            }
            if (current == beat) return
            val hash = contentFingerprint(beat)
            val conflictId = "$id#$hash"
            val conflictCurrent = byId[conflictId]
            if (conflictCurrent == null) {
                conflicts += 1
                byId[conflictId] = beat.copy(id = conflictId)
            } else if (conflictCurrent != beat.copy(id = conflictId)) {
                conflicts += 1
                val extra = contentFingerprint(beat.message + "\u0000" + beat.note)
                byId["$id#$hash-$extra"] = beat.copy(id = "$id#$hash-$extra")
            }
        }
        existing.forEach(::add)
        window.forEach(::add)
        incoming.forEach(::add)
        val sorted = byId.values.sortedWith(
            compareByDescending<HeartbeatLoopBeat> { it.at }.thenBy { it.id }
        )
        return LoopMergeResult(
            beats = sorted,
            added = sorted.size - existing.size,
            conflictCount = conflicts,
            changed = sorted != existing,
        )
    }
}
