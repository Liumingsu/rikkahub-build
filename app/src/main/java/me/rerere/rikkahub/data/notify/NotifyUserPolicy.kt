package me.rerere.rikkahub.data.notify

import kotlinx.serialization.Serializable

/**
 * 主动通知的频率 / 去重 / 每日上限策略（纯逻辑，JVM 单测覆盖）。
 *
 * 顺序：先看全局限速（20 秒 1 条），再看 3 分钟内重复内容，最后看每个助手每日上限。
 * 只有真正发出（系统通知或聊天内轻提示）才计入配额；被拒绝、静默抑制、缺权限不计，
 * 但每一种都会由 Notifier 写审计。
 */
@Serializable
data class NotifyUserQuota(
    val dayKey: String = "",
    val countsByAssistant: Map<String, Int> = emptyMap(),
    val lastSentAtMillis: Long = 0L,
    val recent: Map<String, Long> = emptyMap(),
)

data class NotifyUserPolicyVerdict(
    val allowed: Boolean,
    val code: String = NotifyUserCodes.OK,
    val message: String = "",
)

object NotifyUserPolicy {
    private const val MIN_INTERVAL_MS = NotifyUserLimits.MIN_INTERVAL_SECONDS * 1000L
    private const val DEDUPE_WINDOW_MS = NotifyUserLimits.DEDUPE_WINDOW_SECONDS * 1000L

    private fun assistantKey(assistantId: String): String =
        assistantId.trim().ifBlank { "unknown_assistant" }

    fun check(
        state: NotifyUserQuota,
        assistantId: String,
        fingerprint: String,
        nowMillis: Long,
        localDayKey: String,
        localMinuteOfDay: Int,
    ): NotifyUserPolicyVerdict {
        val elapsed = nowMillis - state.lastSentAtMillis
        if (state.lastSentAtMillis > 0L && elapsed in 0 until MIN_INTERVAL_MS) {
            val waitSeconds = ((MIN_INTERVAL_MS - elapsed) + 999L) / 1000L
            return NotifyUserPolicyVerdict(
                allowed = false,
                code = NotifyUserCodes.RATE_LIMITED,
                message = "发得太频繁：${NotifyUserLimits.MIN_INTERVAL_SECONDS} 秒内最多 1 条，请约 ${waitSeconds} 秒后再试",
            )
        }

        val lastSame = state.recent[fingerprint]
        if (lastSame != null && nowMillis - lastSame in 0 until DEDUPE_WINDOW_MS) {
            return NotifyUserPolicyVerdict(
                allowed = false,
                code = NotifyUserCodes.DUPLICATE,
                message = "重复内容：${NotifyUserLimits.DEDUPE_WINDOW_SECONDS / 60} 分钟内已经发过相同的通知，这次不重复发",
            )
        }

        val countToday =
            if (state.dayKey == localDayKey) state.countsByAssistant[assistantKey(assistantId)] ?: 0 else 0
        if (countToday >= NotifyUserLimits.MAX_PER_ASSISTANT_PER_DAY) {
            return NotifyUserPolicyVerdict(
                allowed = false,
                code = NotifyUserCodes.DAILY_LIMIT,
                message = "这个助手今天已经发了 $countToday 条通知，达到每日上限 ${NotifyUserLimits.MAX_PER_ASSISTANT_PER_DAY} 条；明天再试或由用户手动查看",
            )
        }
        return NotifyUserPolicyVerdict(allowed = true)
    }

    /** 记录一次真正发出（系统通知或聊天内轻提示）。跨天后计数清零，但不清理 lastSentAt，限速仍跨午夜生效。 */
    fun recordSent(
        state: NotifyUserQuota,
        assistantId: String,
        fingerprint: String,
        nowMillis: Long,
        localDayKey: String,
    ): NotifyUserQuota {
        val assistant = assistantKey(assistantId)
        val counts = if (state.dayKey == localDayKey) state.countsByAssistant else emptyMap()
        val recent = state.recent
            .filterValues { at -> nowMillis - at in 0 until DEDUPE_WINDOW_MS }
            .toMutableMap()
        recent[fingerprint] = nowMillis
        return NotifyUserQuota(
            dayKey = localDayKey,
            countsByAssistant = counts + (assistant to ((counts[assistant] ?: 0) + 1)),
            lastSentAtMillis = nowMillis,
            recent = recent,
        )
    }

    /** 静默时段：默认本地时间 23:00–07:00（含起点不含终点），支持跨午夜。 */
    fun isQuiet(
        localMinuteOfDay: Int,
        startMinute: Int = NotifyUserLimits.QUIET_START_MINUTE,
        endMinute: Int = NotifyUserLimits.QUIET_END_MINUTE,
    ): Boolean {
        if (startMinute == endMinute) return false
        val minute = ((localMinuteOfDay % 1440) + 1440) % 1440
        return if (startMinute < endMinute) {
            minute in startMinute until endMinute
        } else {
            minute >= startMinute || minute < endMinute
        }
    }
}
