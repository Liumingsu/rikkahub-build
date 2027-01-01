package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/** 判断一条规则现在该不该醒。 */
enum class SentinelCondition { DUE, WAITING, DONE }

/** 判断时需要的事实。现在只用到时间，以后加屏幕、电量、位置。 */
data class SentinelFacts(
    val nowMs: Long,
    val lastUserMessageMs: Long,
    val lastAssistantMessageMs: Long,
)

object SentinelEngine {

    fun facts(context: Context, assistantId: kotlin.uuid.Uuid): SentinelFacts {
        val lastUser = HeartbeatStore.lastUserMessageAt(context, assistantId)
        return SentinelFacts(
            nowMs = System.currentTimeMillis(),
            lastUserMessageMs = lastUser,
            lastAssistantMessageMs = SentinelStore.load(context, assistantId).recentWakes.lastOrNull()?.atMs ?: 0L,
        )
    }

    fun evaluate(rule: SentinelRule, facts: SentinelFacts): SentinelCondition {
        if (!rule.enabled) return SentinelCondition.DONE

        // 免打扰时段里，一律不醒
        if (inQuietHours(rule, facts.nowMs)) return SentinelCondition.WAITING

        // 两次之间至少隔 cooldown
        val last = rule.lastFiredAtMs ?: 0L
        if (last > 0 && facts.nowMs - last < rule.cooldownMs) return SentinelCondition.WAITING

        // 一天上限
        val firedToday = rule.firedByDay[SentinelStore.dayKey(facts.nowMs)] ?: 0
        if (firedToday >= rule.maxPerDay) return SentinelCondition.DONE

        return when (rule.type) {
            SentinelType.ONCE -> {
                val due = rule.dueAtMs ?: return SentinelCondition.WAITING
                when {
                    rule.lastFiredAtMs != null -> SentinelCondition.DONE
                    facts.nowMs >= due -> SentinelCondition.DUE
                    else -> SentinelCondition.WAITING
                }
            }

            SentinelType.INTERVAL -> {
                val interval = rule.intervalMs ?: return SentinelCondition.WAITING
                // 第一次从"创建时间"起算，否则这条规则永远不响
                val anchor = if (last > 0L) last else rule.createdAtMs
                if (facts.nowMs - anchor >= interval) SentinelCondition.DUE else SentinelCondition.WAITING
            }

            SentinelType.CHAT_IDLE -> {
                val threshold = rule.thresholdMs ?: return SentinelCondition.WAITING
                val since = when {
                    facts.lastUserMessageMs > 0L -> facts.lastUserMessageMs
                    rule.createdAtMs > 0L -> rule.createdAtMs
                    else -> return SentinelCondition.WAITING
                }
                if (facts.nowMs - since >= threshold) SentinelCondition.DUE else SentinelCondition.WAITING
            }

            SentinelType.DAILY -> {
                val hhmm = rule.dailyAt ?: return SentinelCondition.WAITING
                val occurrence = todayOccurrence(hhmm, facts.nowMs) ?: return SentinelCondition.WAITING
                when {
                    facts.nowMs < occurrence -> SentinelCondition.WAITING
                    // 今天已经因为这条醒过
                    (rule.lastFiredAtMs ?: 0L) >= occurrence -> SentinelCondition.DONE
                    else -> SentinelCondition.DUE
                }
            }
        }
    }

    /** 到点了，但还有概率没掷。 */
    fun roll(rule: SentinelRule): Boolean {
        val p = rule.probabilityPercent.coerceIn(0, 100)
        if (p >= 100) return true
        if (p <= 0) return false
        return Random.nextInt(100) < p
    }

    fun inQuietHours(rule: SentinelRule, nowMs: Long): Boolean {
        val start = rule.quietStart ?: return false
        val end = rule.quietEnd ?: return false
        val nowMinutes = minutesOfDay(nowMs)
        val s = parseMinutes(start) ?: return false
        val e = parseMinutes(end) ?: return false
        return if (s <= e) {
            nowMinutes in s until e
        } else {
            // 跨午夜，比如 23:30 到 08:00
            nowMinutes >= s || nowMinutes < e
        }
    }

    private fun minutesOfDay(ms: Long): Int {
        val cal = Calendar.getInstance().apply { timeInMillis = ms }
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    private fun parseMinutes(hhmm: String): Int? {
        val parts = hhmm.split(":")
        if (parts.size != 2) return null
        val h = parts[0].trim().toIntOrNull() ?: return null
        val m = parts[1].trim().toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    private fun todayOccurrence(hhmm: String, nowMs: Long): Long? {
        val minutes = parseMinutes(hhmm) ?: return null
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    fun nowText(nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", Locale.CHINA).format(Date(nowMs))

    /** 多少毫秒说成人话：3 小时 20 分 */
    fun durationText(ms: Long): String {
        if (ms <= 0) return "0 分钟"
        val minutes = ms / 60_000
        return when {
            minutes < 60 -> "$minutes 分钟"
            minutes % 60 == 0L -> "${minutes / 60} 小时"
            else -> "${minutes / 60} 小时 ${minutes % 60} 分"
        }
    }
}
