package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.heartbeat.SentinelEngine
import me.rerere.rikkahub.data.heartbeat.SentinelPatrol
import me.rerere.rikkahub.data.heartbeat.SentinelPatrolConfig
import kotlin.uuid.Uuid

/**
 * 哨兵自主查岗的配置/状态工具（给模型用；设置页入口后续由 UI 接同一份 Store）。
 *
 * 注意：这里只读写配置与查岗状态，不直接触发查岗——查岗由 [SentinelPatrolWorker] 每 15 分钟评估一次，
 * 避免模型在生成途中调用工具又往同一会话里塞一条查岗通知造成自我递归。
 */
internal fun buildSentinelPatrolTools(context: Context, assistantId: Uuid?): List<Tool> = listOf(
    sentinelPatrolStatusTool(context, assistantId),
    sentinelPatrolConfigTool(context, assistantId),
)

private fun sentinelPatrolStatusTool(context: Context, assistantId: Uuid?): Tool = Tool(
    name = "sentinel_patrol_status",
    description = """
        Check the sentinel's autonomous patrol ("自主查岗") setup and what it last saw.
        Patrol wakes on real behaviour signals even without a scheduled rule: hand-ring health anomaly,
        still using the phone after saying goodnight, long late-night screen use, or one app used too long.
        Returns current config, cooldown/daily usage, last observation (signal names only, no private content),
        last skip reason and whether the needed permissions/data sources are available.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val now = System.currentTimeMillis()
        val status = assistantId?.let { SentinelPatrol.runtimeStatus(context, it) }
            ?: return@Tool listOf(UIMessagePart.Text("{\"success\":false,\"error\":\"没有绑定助手，不能读取查岗状态\"}"))
        val state = status.state
        fun ago(atMs: Long): String = if (atMs > 0L) SentinelEngine.durationText(now - atMs) else "从未"
        val payload = buildJsonObject {
            put("success", true)
            put("master_enabled", status.masterEnabled)
            put("patrol_enabled", status.config.enabled)
            put("config", patrolConfigJson(status.config))
            put("state", buildJsonObject {
                put("last_fired_ago", ago(state.lastFiredAtMs))
                val dayKey = me.rerere.rikkahub.data.heartbeat.SentinelStore.dayKey(now)
                put("fired_today", state.firedByDay[dayKey] ?: 0)
                put("max_per_day", status.config.maxPerDay)
                put("last_observation_ago", ago(state.lastObservationAtMs))
                put("last_observation", state.lastObservationSummary)
                put("last_skip_reason", state.lastSkipReason)
                put("last_skip_ago", ago(state.lastSkipAtMs))
                put("last_result", state.lastResult)
                put("last_result_ago", ago(state.lastResultAtMs))
            })
            put("runtime", buildJsonObject {
                put("usage_access", status.usageAccess)
                put("screenshot_supported", status.screenshotSupported)
                put("screenshot_accessibility_on", status.screenshotPermission)
                put("health_source_available", status.healthSourceAvailable)
            })
            put(
                "hint",
                "查岗每 15 分钟评估一次，默认两查至少隔 90 分钟、每天最多 3 次、同一信号隔 180 分钟；" +
                    "夜晚信号可绕开静默时段但其余规则（暂停/上限/间隔/正在聊天）照旧。截图需要 GitHub 渠道 + Android 11+ + 无障碍 Phone Use，没有就只发文字。",
            )
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun sentinelPatrolConfigTool(context: Context, assistantId: Uuid?): Tool = Tool(
    name = "sentinel_patrol_config",
    description = """
        Read or change autonomous patrol ("自主查岗") settings. All fields are optional; pass only what to change.
        enabled (master patrol on/off), pull_to_app (use full-screen notification to pull her back to chat),
        cooldown_minutes (between patrols, 15-360), max_per_day (1-6), signal_cooldown_minutes (same signal, 30-720),
        app_overuse_enabled / app_overuse_minutes (10-240) / app_overuse_window_minutes (15-360),
        goodnight_enabled / goodnight_grace_minutes (10-120),
        late_night_enabled / late_night_start_hour / late_night_end_hour / late_night_minutes (10-240),
        health_enabled / health_fresh_minutes (5-60) / health_high_heart_rate (80-200) /
        health_high_stress (40-100) / health_low_spo2 (70-99), screenshot_enabled.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                fun bool(name: String, desc: String) = put(name, buildJsonObject {
                    put("type", "boolean"); put("description", desc)
                })
                fun int(name: String, desc: String) = put(name, buildJsonObject {
                    put("type", "integer"); put("description", desc)
                })
                bool("enabled", "是否开启自主查岗（还需哨兵总开关打开）")
                bool("pull_to_app", "查岗时是否用全屏通知把人拉回对话窗口")
                int("cooldown_minutes", "两次查岗的最小间隔（分钟，15-360；默认 90）")
                int("max_per_day", "每天最多查岗几次（1-6；默认 3）")
                int("signal_cooldown_minutes", "同一信号两次触发的最小间隔（分钟，30-720；默认 180）")
                bool("app_overuse_enabled", "是否用「某个应用用得过久」信号")
                int("app_overuse_minutes", "最近窗口内某应用用多少分钟算过久（10-240；默认 45）")
                int("app_overuse_window_minutes", "应用使用时长的回看窗口（分钟，15-360；默认 60）")
                bool("goodnight_enabled", "是否用「道晚安后还在玩」信号")
                int("goodnight_grace_minutes", "道晚安后还用了多少分钟才算（10-120；默认 20）")
                bool("late_night_enabled", "是否用「深夜持续用机」信号")
                int("late_night_start_hour", "深夜时段开始整点（0-23；默认 0）")
                int("late_night_end_hour", "深夜时段结束整点，不含（0-23；默认 5；与开始相同视为关闭）")
                int("late_night_minutes", "深夜窗口内累计亮屏多少分钟算持续用机（10-240；默认 40）")
                bool("health_enabled", "是否读手环健康数据（Gadgetbridge 本地库）")
                int("health_fresh_minutes", "手环采样超过多少分钟算过期（5-60；默认 20）")
                int("health_high_heart_rate", "夜间心率达到多少 bpm 算异常（80-200；默认 115）")
                int("health_high_stress", "压力值达到多少算异常（40-100；默认 80）")
                int("health_low_spo2", "血氧低于等于多少算异常（70-99；默认 90）")
                bool("screenshot_enabled", "查岗时是否尝试后台截屏（没权限自动降级为纯文字）")
            },
        )
    },
    execute = {
        val args = it.jsonObject
        fun bool(name: String): Boolean? {
            val raw = args[name]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: return null
            return when (raw) {
                "true", "1", "on", "yes" -> true
                "false", "0", "off", "no" -> false
                else -> null
            }
        }
        fun int(name: String): Int? = args[name]?.jsonPrimitive?.contentOrNull?.trim()?.toIntOrNull()
        val assistant = assistantId ?: return@Tool listOf(UIMessagePart.Text("{\"success\":false,\"error\":\"没有绑定助手，不能修改查岗配置\"}"))
        val updated = SentinelPatrol.updateConfig(context, assistant) { c ->
            c.copy(
                enabled = bool("enabled") ?: c.enabled,
                pullToApp = bool("pull_to_app") ?: c.pullToApp,
                cooldownMinutes = int("cooldown_minutes") ?: c.cooldownMinutes,
                maxPerDay = int("max_per_day") ?: c.maxPerDay,
                signalCooldownMinutes = int("signal_cooldown_minutes") ?: c.signalCooldownMinutes,
                appOveruseEnabled = bool("app_overuse_enabled") ?: c.appOveruseEnabled,
                appOveruseMinutes = int("app_overuse_minutes") ?: c.appOveruseMinutes,
                appOveruseWindowMinutes = int("app_overuse_window_minutes") ?: c.appOveruseWindowMinutes,
                goodnightEnabled = bool("goodnight_enabled") ?: c.goodnightEnabled,
                goodnightGraceMinutes = int("goodnight_grace_minutes") ?: c.goodnightGraceMinutes,
                lateNightEnabled = bool("late_night_enabled") ?: c.lateNightEnabled,
                lateNightStartHour = int("late_night_start_hour") ?: c.lateNightStartHour,
                lateNightEndHour = int("late_night_end_hour") ?: c.lateNightEndHour,
                lateNightMinutes = int("late_night_minutes") ?: c.lateNightMinutes,
                healthEnabled = bool("health_enabled") ?: c.healthEnabled,
                healthFreshMinutes = int("health_fresh_minutes") ?: c.healthFreshMinutes,
                healthHighHeartRate = int("health_high_heart_rate") ?: c.healthHighHeartRate,
                healthHighStress = int("health_high_stress") ?: c.healthHighStress,
                healthLowSpo2 = int("health_low_spo2") ?: c.healthLowSpo2,
                screenshotEnabled = bool("screenshot_enabled") ?: c.screenshotEnabled,
            )
        }
        val payload = buildJsonObject {
            put("success", true)
            put("config", patrolConfigJson(updated))
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun patrolConfigJson(c: SentinelPatrolConfig): kotlinx.serialization.json.JsonObject = buildJsonObject {
    put("enabled", c.enabled)
    put("pull_to_app", c.pullToApp)
    put("cooldown_minutes", c.cooldownMinutes)
    put("max_per_day", c.maxPerDay)
    put("signal_cooldown_minutes", c.signalCooldownMinutes)
    put("app_overuse_enabled", c.appOveruseEnabled)
    put("app_overuse_minutes", c.appOveruseMinutes)
    put("app_overuse_window_minutes", c.appOveruseWindowMinutes)
    put("goodnight_enabled", c.goodnightEnabled)
    put("goodnight_grace_minutes", c.goodnightGraceMinutes)
    put("late_night_enabled", c.lateNightEnabled)
    put("late_night_start_hour", c.lateNightStartHour)
    put("late_night_end_hour", c.lateNightEndHour)
    put("late_night_minutes", c.lateNightMinutes)
    put("health_enabled", c.healthEnabled)
    put("health_fresh_minutes", c.healthFreshMinutes)
    put("health_high_heart_rate", c.healthHighHeartRate)
    put("health_high_stress", c.healthHighStress)
    put("health_low_spo2", c.healthLowSpo2)
    put("screenshot_enabled", c.screenshotEnabled)
}
