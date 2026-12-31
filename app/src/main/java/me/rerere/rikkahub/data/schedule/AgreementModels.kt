package me.rerere.rikkahub.data.schedule

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 主动约定的重复方式。一次性指令仍走 FutureInstruction.agreement == null 的旧路径。
 */
@Serializable
enum class AgreementRepeat {
    /** 每天固定本地时刻。 */
    DAILY,

    /** 从开始日期+时刻起，每 N 分钟一个触发点（固定时长网格，按毫秒计算）。 */
    INTERVAL,
}

/** 到期动作：到了结束日期，或次数用完后怎么停。 */
@Serializable
enum class AgreementExpiry {
    /** 停用但保留，可手动恢复（若还没过期/没用完）。 */
    PAUSE,

    /** 直接取消。 */
    CANCEL,
}

@Serializable
enum class AgreementRunStatus {
    /** 已占用触发点，尚未结算（进程被杀时可能残留，重新调度可再次进入）。 */
    CLAIMED,

    /** 已写进原会话或已发出通知。 */
    SUCCESS,

    /** 到点了但按规则没执行：总开关关、静默、每日上限、到期、次数用尽等。 */
    SKIPPED,

    /** 两条投递链都没走通，或原会话已不存在。 */
    FAILED,
}

/**
 * 约定规则本体（不含 id / 状态 / 计数）。日期均为本地日期，时间用当天分钟数表示。
 *
 * [allowedTools]：null = 不限制（沿用助手全部工具）；空集合 = 本次一个工具都不给；
 * 非空 = 只把列出的工具装配进该次请求。
 */
@Serializable
data class AgreementRule(
    val repeat: AgreementRepeat,
    val startDate: String,
    val timeOfDayMinutes: Int,
    val intervalMinutes: Int = AgreementSchedule.DAY_MINUTES,
    val endDate: String? = null,
    val maxExecutions: Int? = null,
    /** 本约定额外的静默时段，HH:mm；留空表示只跟随全局静默。 */
    val quietStart: String = "",
    val quietEnd: String = "",
    val expiryAction: AgreementExpiry = AgreementExpiry.PAUSE,
    val allowedTools: List<String>? = null,
)

/**
 * 一次触发的幂等记录。[triggerKey] 由约定 id + 触发时刻生成；同一触发点重复调度只允许一条终态记录。
 * [scheduledAt] 为计划触发点（手动立即执行时为点击时刻）；[claimedAt] 为占用时间。
 */
@Serializable
data class AgreementRun(
    val triggerKey: String,
    val scheduledAt: Long,
    val claimedAt: Long,
    val finishedAt: Long? = null,
    val status: AgreementRunStatus = AgreementRunStatus.CLAIMED,
    /** 空串 / SUCCESS / 失败原因或跳过原因，见 AgreementReasons。 */
    val reason: String = "",
    val manual: Boolean = false,
)

/** 记录一条约定创建时绑定的原会话与原助手；执行时始终回到这个会话。 */
@Serializable
data class AgreementOrigin(
    val conversationId: String,
    val assistantId: String? = null,
)

object AgreementReasons {
    const val OK = ""
    const val GLOBAL_DISABLED = "总开关已关闭"
    const val QUIET_HOURS = "静默时段"
    const val AUTO_PAUSED = "主动消息被暂停"
    const val DAILY_LIMIT = "已达每日上限"
    const val EXPIRED = "已到结束日期"
    const val EXHAUSTED = "次数已用完"
    const val ORIGIN_MISSING = "原会话已不存在"
    const val DELIVERY_FAILED = "对话和通知都没走通"
    const val UNKNOWN = "未知原因"
}

/** 纯逻辑：给定规则和当前时刻，计算下一个触发点。全部按本地时区计算，不依赖 Android。 */
object AgreementSchedule {
    const val DAY_MINUTES = 24 * 60
    const val MIN_INTERVAL_MINUTES = 1
    const val MAX_INTERVAL_MINUTES = 7 * 24 * 60
    const val MAX_EXECUTIONS_LIMIT = 10_000

    fun parseDate(raw: String): LocalDate? = runCatching { LocalDate.parse(raw.trim()) }.getOrNull()

    fun startDateTime(rule: AgreementRule): LocalDateTime? {
        val date = parseDate(rule.startDate) ?: return null
        if (rule.timeOfDayMinutes !in 0 until DAY_MINUTES) return null
        return date.atTime(LocalTime.ofSecondOfDay(rule.timeOfDayMinutes * 60L))
    }

    /** 结束日期当天仍可触发；返回结束日期次日 00:00 本地时间的毫秒数（开区间上界）。 */
    fun endExclusiveMs(rule: AgreementRule, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val end = rule.endDate?.takeIf { it.isNotBlank() }?.let(::parseDate) ?: return null
        return end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    /**
     * 严格晚于 [afterMs] 的下一个触发点；没有则返回 null。
     * 错过的点不补发：设备关机/停机期间错过的触发点直接跳过，只算后面最近的一个未来点。
     * 每日：按本地日历找下一个 HH:mm（跨夏令时仍保持本地墙上时间）。
     * 间隔：从开始时刻起按 intervalMinutes 的固定毫秒网格推进。
     */
    fun nextTriggerAfter(rule: AgreementRule, afterMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val start = startDateTime(rule) ?: return null
        val endExclusive = endExclusiveMs(rule, zone)
        val candidate = when (rule.repeat) {
            AgreementRepeat.DAILY -> {
                val afterDate = Instant.ofEpochMilli(afterMs).atZone(zone).toLocalDate()
                var date = if (afterDate.isAfter(start.toLocalDate())) afterDate else start.toLocalDate()
                var time = LocalTime.ofSecondOfDay(rule.timeOfDayMinutes * 60L)
                var c = date.atTime(time)
                // 最多找两天；时区/夏令时极端情况多给几天余量。
                var guard = 0
                while ((c.atZone(zone).toInstant().toEpochMilli() <= afterMs || c.isBefore(start)) && guard < 8) {
                    date = date.plusDays(1)
                    c = date.atTime(time)
                    guard++
                }
                c.atZone(zone).toInstant().toEpochMilli()
            }

            AgreementRepeat.INTERVAL -> {
                val interval = rule.intervalMinutes.coerceAtLeast(1).toLong() * 60_000L
                val anchor = start.atZone(zone).toInstant().toEpochMilli()
                if (anchor > afterMs) {
                    anchor
                } else {
                    val steps = (afterMs - anchor) / interval + 1L
                    anchor + steps * interval
                }
            }
        }
        if (candidate <= afterMs) return null
        if (endExclusive != null && candidate >= endExclusive) return null
        return candidate
    }

    /** 第一次触发点：从 now 之后找。 */
    fun firstTriggerAfter(rule: AgreementRule, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long? =
        nextTriggerAfter(rule, nowMs, zone)

    fun isExpiredByDate(rule: AgreementRule, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val endExclusive = endExclusiveMs(rule, zone) ?: return false
        return nowMs >= endExclusive
    }

    /** 恢复时判断这条约定是否还允许继续。 */
    fun canResume(rule: AgreementRule, executions: Int, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (isExpiredByDate(rule, nowMs, zone)) return false
        val max = rule.maxExecutions
        return max == null || executions < max
    }

    fun isIntervalValid(rule: AgreementRule): Boolean = when (rule.repeat) {
        AgreementRepeat.DAILY -> true
        AgreementRepeat.INTERVAL -> rule.intervalMinutes in MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES
    }

    /** 「每 N 分钟」的人话标签；整天按小时显示。 */
    fun formatInterval(minutes: Int): String {
        val m = minutes.coerceAtLeast(1)
        return when {
            m % DAY_MINUTES == 0 -> "每 ${m / DAY_MINUTES} 天"
            m % 60 == 0 && m >= 60 -> "每 ${m / 60} 小时"
            else -> "每 $m 分钟"
        }
    }

    fun formatTimeOfDay(minutes: Int): String {
        val m = minutes.coerceIn(0, DAY_MINUTES - 1)
        return "%02d:%02d".format(m / 60, m % 60)
    }

    /** 解析 HH:mm 为当天分钟数；格式不对或越界返回 null。 */
    fun parseTimeOfDay(raw: String): Int? {
        val parts = raw.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    /** 重复规则的人话摘要，如「每天 09:00」「每 2 小时」。 */
    fun repeatLabel(rule: AgreementRule): String = when (rule.repeat) {
        AgreementRepeat.DAILY -> "每天 ${formatTimeOfDay(rule.timeOfDayMinutes)}"
        AgreementRepeat.INTERVAL -> "${formatInterval(rule.intervalMinutes)}（从 ${formatTimeOfDay(rule.timeOfDayMinutes)} 起）"
    }
}

/** 全局主动消息总闸 + 约定自己的静默时段 + 全局每日上限的判定；纯逻辑，便于单测。 */
object AgreementGate {
    data class Decision(val allowed: Boolean, val reason: String)

    /** 单独判断 HH:mm–HH:mm 是否落在静默时段（支持跨午夜；起止相同视为无效、不静默）。 */
    fun isClockQuiet(start: String, end: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val s = parseClock(start) ?: return false
        val e = parseClock(end) ?: return false
        if (s == e) return false
        val t = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalTime()
        val m = t.hour * 60 + t.minute
        return if (s < e) m in s until e else m >= s || m < e
    }

    private fun parseClock(raw: String): Int? {
        val parts = raw.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    /**
     * 定时触发前的闸门（手动「立即执行」不经过这里）。
     * 顺序：总开关 → 全局静默 → 约定静默 → 全局暂停 → 每日上限。
     * 注意：不沿用 ActiveRuleGate 的「最小间隔 / 正在聊天 / 同日同内容指纹」，
     * 那几条是心跳主动搭话的降噪规则，会误伤用户明确设定的每天/间隔约定。
     */
    fun check(
        globalEnabled: Boolean,
        globalQuietStart: String,
        globalQuietEnd: String,
        globalPausedUntilMs: Long,
        dailyLimit: Int,
        sentToday: Int,
        rule: AgreementRule,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Decision {
        if (!globalEnabled) return Decision(false, AgreementReasons.GLOBAL_DISABLED)
        if (isClockQuiet(globalQuietStart, globalQuietEnd, nowMs, zone)) {
            return Decision(false, AgreementReasons.QUIET_HOURS)
        }
        if (rule.quietStart.isNotBlank() && rule.quietEnd.isNotBlank() &&
            isClockQuiet(rule.quietStart, rule.quietEnd, nowMs, zone)
        ) {
            return Decision(false, AgreementReasons.QUIET_HOURS)
        }
        if (globalPausedUntilMs > nowMs) return Decision(false, AgreementReasons.AUTO_PAUSED)
        if (dailyLimit > 0 && sentToday >= dailyLimit) return Decision(false, AgreementReasons.DAILY_LIMIT)
        return Decision(true, AgreementReasons.OK)
    }
}
