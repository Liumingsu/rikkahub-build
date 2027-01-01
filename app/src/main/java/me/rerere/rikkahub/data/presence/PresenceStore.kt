package me.rerere.rikkahub.data.presence

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore

/**
 * 提醒类型。存成字符串而不是枚举：以后加类型时，旧存档里不会出现解不出来的值。
 */
object PresenceKind {
    const val DAILY = "daily"
    const val INTERVAL = "interval"
    const val IDLE = "idle"
    const val MEETING = "meeting"
    const val WAKE = "wake"
    const val SLEEP = "sleep"

    fun isMoment(kind: String): Boolean = kind == MEETING || kind == WAKE || kind == SLEEP

    fun label(kind: String): String = when (kind) {
        MEETING -> "约见"
        WAKE -> "起床"
        SLEEP -> "睡前"
        else -> "见面"
    }
}

const val PRESENCE_DEFAULT_MEETING_PROMPT = "我来见你啦，今天也想和你说说话。"
const val PRESENCE_DEFAULT_WAKE_PROMPT = "早安，我醒啦，今天也一起开始吧。"
const val PRESENCE_DEFAULT_SLEEP_PROMPT = "晚安，今天辛苦啦，陪我一会儿再睡。"

/**
 * 想见你 / Presence 的全部设置。
 *
 * 时间一律是本地时间 HH:mm；间隔 / 安静阈值内部用分钟存，界面按小时或分钟展示。
 * 四个 *At 字段是运行时锚点，写进同一份 JSON，跨进程 / 重启后还能接着算下一次：
 * - intervalAnchorAt：打开间隔规则那一刻，没有 lastIntervalAt 时从这里起算
 * - idleAnchorAt：打开「多久没说话」那一刻的兜底起点（她从没说过话时用）
 * - idleNotifiedFor：这一轮安静已经提醒过哪个锚点，避免同一段安静重复提醒
 * - lastIntervalAt / lastDailyAt / lastFiredAt / lastFiredKind：最近一次真的响了的时间和类型
 */
@Serializable
data class PresenceSettings(
    val enabled: Boolean = false,
    // 44：定时推送
    val dailyEnabled: Boolean = false,
    val dailyAt: String = "21:30",
    val intervalEnabled: Boolean = false,
    val intervalMinutes: Int = 180,
    val idleEnabled: Boolean = false,
    val idleMinutes: Int = 180,
    val quietEnabled: Boolean = true,
    val quietStart: String = "23:00",
    val quietEnd: String = "07:30",
    // 50：见面模式
    val meetingModeEnabled: Boolean = false,
    val meetingEnabled: Boolean = false,
    val meetingAt: String = "20:00",
    val wakeEnabled: Boolean = false,
    val wakeAt: String = "07:30",
    val sleepEnabled: Boolean = false,
    val sleepAt: String = "23:00",
    val meetingPrompt: String = PRESENCE_DEFAULT_MEETING_PROMPT,
    val wakePrompt: String = PRESENCE_DEFAULT_WAKE_PROMPT,
    val sleepPrompt: String = PRESENCE_DEFAULT_SLEEP_PROMPT,
    // 运行时锚点
    val intervalAnchorAt: Long = 0L,
    val idleAnchorAt: Long = 0L,
    val idleNotifiedFor: Long = 0L,
    val lastIntervalAt: Long = 0L,
    val lastDailyAt: Long = 0L,
    val lastFiredAt: Long = 0L,
    val lastFiredKind: String = "",
)

/** 下一次见面：给首页 / 设置页显示倒数用。 */
data class PresenceMoment(
    val kind: String,
    val label: String,
    val atMs: Long,
    val prompt: String,
)

/**
 * 本地存档：filesDir/presence/state.json。
 *
 * 缺失或损坏都回落默认设置，不崩；坏档先另存为 state.json.bad-<毫秒>（最多留最近两份），
 * 不直接盖掉。写入走「同目录 .tmp + rename」原子替换。
 */
object PresenceStore {
    private const val DIR_NAME = "presence"
    private const val FILE_NAME = "state.json"
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val clockRegex = Regex("^(\\d{1,2}):(\\d{2})$")

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "$DIR_NAME/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context, assistantId: Uuid): PresenceSettings {
        val f = file(context, assistantId)
        if (!f.exists()) return PresenceSettings()
        return runCatching {
            json.decodeFromString<PresenceSettings>(f.readText())
        }.getOrElse {
            runCatching {
                val bad = File(f.parentFile, "state.json.bad-${System.currentTimeMillis()}")
                f.copyTo(bad, overwrite = true)
                f.parentFile?.listFiles { child -> child.name.startsWith("state.json.bad-") }
                    ?.sortedByDescending { it.name }
                    ?.drop(2)
                    ?.forEach { old -> old.delete() }
            }
            PresenceSettings()
        }
    }

    @Synchronized
    fun save(context: Context, assistantId: Uuid, settings: PresenceSettings) {
        runCatching {
            val target = file(context, assistantId)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(json.encodeToString(settings))
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    /** 读 → 改 → 写 一步做完，避免页面上拿到旧快照把别的字段写丢。 */
    @Synchronized
    fun update(context: Context, assistantId: Uuid, transform: (PresenceSettings) -> PresenceSettings): PresenceSettings {
        val next = transform(load(context, assistantId))
        save(context, assistantId, next)
        return next
    }

    /** 解析 HH:mm；格式不对或越界都返回 null。 */
    fun parseClockMinutes(raw: String): Int? {
        val match = clockRegex.matchEntire(raw.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    fun formatClock(minutes: Int): String {
        val safe = ((minutes % 1440) + 1440) % 1440
        return String.format(Locale.ROOT, "%02d:%02d", safe / 60, safe % 60)
    }

    /** 当天这个时刻如果已经过去（或正好等于 now），就顺延到明天。 */
    fun nextDailyAtMs(nowMs: Long, minuteOfDay: Int, zone: ZoneId = ZoneId.systemDefault()): Long {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val safe = ((minuteOfDay % 1440) + 1440) % 1440
        var candidate = now.toLocalDate().atTime(safe / 60, safe % 60).atZone(zone)
        if (!candidate.toInstant().isAfter(now.toInstant())) {
            candidate = candidate.plusDays(1)
        }
        return candidate.toInstant().toEpochMilli()
    }

    /**
     * 落在免打扰时段里就顺延到这段免打扰结束；不在里面原样返回。
     * 跨午夜（如 23:00–07:30）和起止相同（视为没开）都按这里的规则处理。
     */
    fun adjustForQuiet(
        settings: PresenceSettings,
        atMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long {
        if (!settings.quietEnabled) return atMs
        val start = parseClockMinutes(settings.quietStart) ?: return atMs
        val end = parseClockMinutes(settings.quietEnd) ?: return atMs
        if (start == end) return atMs
        val zdt = Instant.ofEpochMilli(atMs).atZone(zone)
        val minute = zdt.hour * 60 + zdt.minute
        val inQuiet = if (start < end) {
            minute in start until end
        } else {
            minute >= start || minute < end
        }
        if (!inQuiet) return atMs
        var endZdt = zdt.toLocalDate().atTime(end / 60, end % 60).atZone(zone)
        if (!endZdt.isAfter(zdt)) endZdt = endZdt.plusDays(1)
        return endZdt.toInstant().toEpochMilli()
    }

    /** 下一次已约好的见面（约见 / 起床 / 睡前三者里最早的那个），没开就返回 null。 */
    fun nextMeeting(
        settings: PresenceSettings,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): PresenceMoment? {
        if (!settings.meetingModeEnabled) return null
        val candidates = mutableListOf<PresenceMoment>()
        if (settings.meetingEnabled) {
            val minute = parseClockMinutes(settings.meetingAt)
            if (minute != null) {
                candidates += PresenceMoment(
                    kind = PresenceKind.MEETING,
                    label = PresenceKind.label(PresenceKind.MEETING),
                    atMs = nextDailyAtMs(nowMs, minute, zone),
                    prompt = settings.meetingPrompt.ifBlank { PRESENCE_DEFAULT_MEETING_PROMPT },
                )
            }
        }
        if (settings.wakeEnabled) {
            val minute = parseClockMinutes(settings.wakeAt)
            if (minute != null) {
                candidates += PresenceMoment(
                    kind = PresenceKind.WAKE,
                    label = PresenceKind.label(PresenceKind.WAKE),
                    atMs = nextDailyAtMs(nowMs, minute, zone),
                    prompt = settings.wakePrompt.ifBlank { PRESENCE_DEFAULT_WAKE_PROMPT },
                )
            }
        }
        if (settings.sleepEnabled) {
            val minute = parseClockMinutes(settings.sleepAt)
            if (minute != null) {
                candidates += PresenceMoment(
                    kind = PresenceKind.SLEEP,
                    label = PresenceKind.label(PresenceKind.SLEEP),
                    atMs = nextDailyAtMs(nowMs, minute, zone),
                    prompt = settings.sleepPrompt.ifBlank { PRESENCE_DEFAULT_SLEEP_PROMPT },
                )
            }
        }
        return candidates.minByOrNull { it.atMs }
    }

    /** 倒数文案：向上取整到分钟，例如 1 小时 30 分钟 / 45 分钟 / 不到 1 分钟。 */
    fun formatCountdown(remainingMs: Long): String {
        val totalMin = (remainingMs.coerceAtLeast(0L) + 59_999L) / 60_000L
        if (totalMin <= 0L) return "不到 1 分钟"
        val days = totalMin / 1440
        val hours = (totalMin % 1440) / 60
        val mins = totalMin % 60
        return buildString {
            if (days > 0) append("$days 天")
            if (hours > 0) {
                if (isNotEmpty()) append(' ')
                append("$hours 小时")
            }
            if (mins > 0) {
                if (isNotEmpty()) append(' ')
                append("$mins 分钟")
            }
        }
    }
}
