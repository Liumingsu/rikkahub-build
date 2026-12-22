package me.rerere.rikkahub.data.heartbeat

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import me.rerere.rikkahub.data.ai.tools.local.PHONE_USE_BLOCKED_APPS
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.gadgetbridge.GadgetbridgeReader
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.isPhoneUseCheckedInSystem
import me.rerere.rikkahub.utils.hasUsageStatsPermission

/**
 * 自主查岗用到的全部"感知"能力：只读取项目里已经存在、用户已经授权的数据源。
 *
 * - 使用时长：UsageStats（需要「使用情况访问」权限，没授权就静默跳过，不伪造）
 * - 手环：Gadgetbridge 的本地数据库（用户在设置里接入过才有；没接入返回 no_source）
 * - 截屏：Phone Use 无障碍服务（github 渠道 + Android 11+ + 用户开启并连接服务）
 *
 * 这里不写任何日志：读到的使用情况、健康数值和截图地址都不落 logcat。
 */

/** 使用时长里"桌面 / 自己"不算在玩手机。 */
private const val USAGE_LOOKBACK_MS = 12L * 60 * 60 * 1000

/** 深夜信号的窗口最长回看 2 小时，避免把下午的使用算进深夜。 */
private const val LATE_NIGHT_LOOKBACK_MS = 120L * 60 * 1000

/** 与 PhoneUseTool 保持一致：截屏前让 Phone Use 的悬浮窗先让出屏幕。 */
private const val OVERLAY_HIDE_MS = 150L
private const val SCREENSHOT_MAX_SIDE = 1568

/** 手环数据"最近"的宽松边界：晚到 5 分钟的采样仍算新鲜。 */
private const val HEALTH_FUTURE_TOLERANCE_MS = 5L * 60 * 1000

internal data class HealthProbe(
    val observation: PatrolObservation?,
    /** ok / disabled / no_source / no_data / stale / read_failed */
    val status: String,
)

internal data class PatrolScreenshot(
    /** 截到图时是保存到本应用私有目录后的 URI 字符串；没截到为 null。 */
    val url: String?,
    /** attached / disabled / unsupported / no_permission / not_connected / privacy_blocked / self_screen / empty / save_failed / failed */
    val status: String,
    /** 给 Agent 看的一句人话说明，不含任何屏幕内容。 */
    val note: String,
)

internal object SentinelPatrolSignals {

    fun hasUsageAccess(context: Context): Boolean =
        runCatching { context.hasUsageStatsPermission() }.getOrDefault(false)

    /**
     * 手环健康信号：只看 Gadgetbridge 最近一次采样，且要求采样足够新（默认 20 分钟内）。
     * 心率偏高只在夜间（22:00–07:00）当作异常，白天可能是运动，避免误报；
     * 血氧偏低、压力偏高不分时段。没有数据源 / 数据过期都只是"没信号"，不编造。
     */
    fun probeHealth(cfg: SentinelPatrolConfig, nowMs: Long): HealthProbe {
        if (!cfg.healthEnabled) return HealthProbe(null, "disabled")
        val hasDb = runCatching { GadgetbridgeReader.dbFileExists("") }.getOrDefault(false)
        if (!hasDb) return HealthProbe(null, "no_source")
        val sample = runCatching { GadgetbridgeReader.readLatestActivitySample("") }.getOrNull()
            ?: return HealthProbe(null, "no_data")
        val ageMs = nowMs - sample.timestamp
        if (ageMs < -HEALTH_FUTURE_TOLERANCE_MS || ageMs > cfg.healthFreshMinutes * 60_000L) {
            return HealthProbe(null, "stale")
        }

        val hour = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).hour
        val night = hour >= 22 || hour < 7
        val heartRate = sample.heartRate?.takeIf { it > 0 }
        val spo2 = sample.spo2?.takeIf { it in 1..100 }
        // 华为的活动表没有 stress 字段，压力取今天压力表的最新值；只在活动采样新鲜时一并采用。
        val stress = runCatching { GadgetbridgeReader.readLatestSpo2AndStress("").second }.getOrNull()
            ?.takeIf { it > 0 }

        val findings = buildList {
            if (heartRate != null && heartRate >= cfg.healthHighHeartRate && night) {
                add("夜间心率偏高 $heartRate bpm（阈值 ${cfg.healthHighHeartRate}）")
            }
            if (spo2 != null && spo2 <= cfg.healthLowSpo2) {
                add("血氧偏低 $spo2%（阈值 ${cfg.healthLowSpo2}%）")
            }
            if (stress != null && stress >= cfg.healthHighStress) {
                add("压力值偏高 $stress（阈值 ${cfg.healthHighStress}）")
            }
        }
        if (findings.isEmpty()) return HealthProbe(null, "ok")

        val ageMinutes = (ageMs / 60_000L).coerceAtLeast(0)
        val detail = "手环最近一次记录约 $ageMinutes 分钟前：${findings.joinToString("；")}。"
        return HealthProbe(PatrolObservation(PatrolSignalKind.HEALTH_ANOMALY, detail), "ok")
    }

    /**
     * 基于 UsageStats 的三类行为信号，按"越具体越优先"排序：
     * 道晚安后还在玩 > 深夜持续用机 > 某个应用最近用得过久。
     * 没有使用情况访问权限、或读不到事件时返回空列表。
     */
    @Suppress("DEPRECATION")
    fun collectUsageSignals(
        context: Context,
        cfg: SentinelPatrolConfig,
        nowMs: Long,
        goodnightAtMs: Long?,
        goodnightText: String,
    ): List<PatrolObservation> {
        if (!context.hasUsageStatsPermission()) return emptyList()
        val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return emptyList()
        val pm = context.packageManager
        val excluded = resolveLauncherPackages(pm) + context.packageName
        val out = ArrayList<PatrolObservation>()

        // 1) 道晚安之后还在用手机
        if (cfg.goodnightEnabled && goodnightAtMs != null && goodnightAtMs in (nowMs - GOODNIGHT_MAX_AGE_MS)..nowMs) {
            val graceMs = cfg.goodnightGraceMinutes * 60_000L
            val usage = computeForegroundTime(usageStatsManager, goodnightAtMs, nowMs, excluded)
            val top = usage.maxByOrNull { it.value }
            if (top != null && top.value >= graceMs) {
                val at = Instant.ofEpochMilli(goodnightAtMs).atZone(ZoneId.systemDefault())
                val said = "%02d:%02d".format(at.hour, at.minute)
                out += PatrolObservation(
                    kind = PatrolSignalKind.GOODNIGHT_SCROLL,
                    detail = "她 $said 说过晚安（“${patrolClip(goodnightText, 20)}”），之后又在「${appLabel(pm, top.key)}」用了约 ${top.value / 60_000} 分钟。",
                )
            }
        }

        // 2) 深夜持续亮屏/使用
        if (cfg.lateNightEnabled) {
            val windowStart = lateNightWindowStart(nowMs, cfg)
            if (windowStart != null) {
                val usage = computeForegroundTime(usageStatsManager, windowStart, nowMs, excluded)
                val total = usage.values.sum()
                if (total >= cfg.lateNightMinutes * 60_000L) {
                    val mainApp = usage.maxByOrNull { it.value }?.let { appLabel(pm, it.key) }
                    val span = ((nowMs - windowStart) / 60_000L).coerceAtLeast(1)
                    out += PatrolObservation(
                        kind = PatrolSignalKind.LATE_NIGHT,
                        detail = "现在是深夜，最近 $span 分钟里手机亮屏使用约 ${total / 60_000} 分钟" +
                            (mainApp?.let { "（主要在用「$it」）" } ?: "") + "。",
                    )
                }
            }
        }

        // 3) 某个应用最近用得过久
        if (cfg.appOveruseEnabled) {
            val windowMs = cfg.appOveruseWindowMinutes * 60_000L
            val usage = computeForegroundTime(usageStatsManager, nowMs - windowMs, nowMs, excluded)
            val top = usage.maxByOrNull { it.value }
            if (top != null && top.value >= cfg.appOveruseMinutes * 60_000L) {
                out += PatrolObservation(
                    kind = PatrolSignalKind.APP_OVERUSE,
                    detail = "最近 ${cfg.appOveruseWindowMinutes} 分钟里，「${appLabel(pm, top.key)}」在前台用了约 ${top.value / 60_000} 分钟。",
                )
            }
        }
        return out
    }

    /**
     * 后台截屏：复用 Phone Use 无障碍服务（不是 MediaProjection，不需要每次弹授权）。
     * 仅在有权限、服务已连接、当前不在支付/银行类应用、也不在本应用自己时才截；
     * 否则返回 null + 原因，由上层降级为"不附图，只发文字"。
     */
    suspend fun captureScreenshot(
        context: Context,
        manager: PhoneUseManager,
        filesManager: FilesManager,
        nowMs: Long,
    ): PatrolScreenshot {
        if (!PhoneUseManager.isSupported) {
            return PatrolScreenshot(null, "unsupported", "当前版本或系统不支持无障碍截屏（需 GitHub 渠道且 Android 11+）")
        }
        if (!isPhoneUseCheckedInSystem(context)) {
            return PatrolScreenshot(null, "no_permission", "系统里没开启无障碍「Phone Use」，无法截屏")
        }
        val controller = manager.controller.value
            ?: return PatrolScreenshot(null, "not_connected", "无障碍服务未连接（可能被系统停掉了），无法截屏")
        val packages = runCatching { controller.visiblePackages() }.getOrDefault(emptySet())
        if (packages.any { it in PHONE_USE_BLOCKED_APPS }) {
            return PatrolScreenshot(null, "privacy_blocked", "此刻屏幕是支付/银行类应用，按隐私策略不截屏")
        }
        if (packages.isNotEmpty() && packages.all { it == context.packageName }) {
            return PatrolScreenshot(null, "self_screen", "此刻已经在本应用的界面里，不需要截屏")
        }

        manager.setActing(true)
        return try {
            delay(OVERLAY_HIDE_MS)
            val bytes = controller.screenshot(SCREENSHOT_MAX_SIDE)
            if (bytes.isEmpty()) {
                PatrolScreenshot(null, "empty", "截屏返回了空内容")
            } else {
                // 存进应用私有目录（与聊天图片同一处），只给这一次查岗的 Notice 引用。
                val uri = filesManager.createChatFilesByByteArrays(
                    byteArrays = listOf(bytes),
                    displayName = "sentinel_patrol_$nowMs.jpg",
                    mimeType = "image/jpeg",
                ).firstOrNull()
                if (uri != null) {
                    PatrolScreenshot(uri.toString(), "attached", "已附上此刻屏幕的截图")
                } else {
                    PatrolScreenshot(null, "save_failed", "截屏保存失败")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PatrolScreenshot(null, "failed", "截屏失败（${e.javaClass.simpleName}）")
        } finally {
            manager.setActing(false)
        }
    }

    /**
     * 深夜窗口：[lateNightStartHour, lateNightEndHour) 内返回本次深夜窗口的起点（不早于 now - 2h），
     * 不在窗口内返回 null。start == end 视为关闭该信号。
     */
    private fun lateNightWindowStart(nowMs: Long, cfg: SentinelPatrolConfig): Long? {
        val zone = ZoneId.systemDefault()
        val zdt = Instant.ofEpochMilli(nowMs).atZone(zone)
        val hour = zdt.hour
        val start = cfg.lateNightStartHour
        val end = cfg.lateNightEndHour
        if (start == end) return null
        val inRange = if (start < end) hour in start until end else (hour >= start || hour < end)
        if (!inRange) return null
        val startDate = if (start < end || hour >= start) zdt.toLocalDate() else zdt.toLocalDate().minusDays(1)
        val startMs = startDate.atStartOfDay(zone).plusHours(start.toLong()).toInstant().toEpochMilli()
        return maxOf(startMs, nowMs - LATE_NIGHT_LOOKBACK_MS)
    }

    // ---- 以下两个是从 ScreenTimeTool 复制过来的私有实现（全局单一前台模型），口径保持一致 ----

    @Suppress("DEPRECATION", "NewApi")
    private fun computeForegroundTime(
        usageStatsManager: UsageStatsManager,
        startMs: Long,
        endMs: Long,
        excludedPackages: Set<String>,
    ): Map<String, Long> {
        val foregroundMs = HashMap<String, Long>()
        val events = usageStatsManager.queryEvents(startMs - USAGE_LOOKBACK_MS, endMs)
        val event = UsageEvents.Event()
        var currentPkg: String? = null
        var currentStart = 0L

        fun settle(until: Long) {
            val pkg = currentPkg
            currentPkg = null
            if (pkg == null || pkg in excludedPackages) return
            val from = maxOf(currentStart, startMs)
            val duration = until - from
            if (duration > 0) foregroundMs[pkg] = (foregroundMs[pkg] ?: 0L) + duration
        }

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                    if (event.packageName != currentPkg) {
                        settle(event.timeStamp)
                        currentPkg = event.packageName
                        currentStart = event.timeStamp
                    }
                }

                UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                    if (event.packageName == currentPkg) settle(event.timeStamp)
                }

                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> settle(event.timeStamp)
            }
        }
        settle(endMs)
        return foregroundMs
    }

    @Suppress("DEPRECATION")
    private fun resolveLauncherPackages(pm: PackageManager): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return runCatching {
            pm.queryIntentActivities(intent, 0).mapNotNull { it.activityInfo?.packageName }.toSet()
        }.getOrDefault(emptySet())
    }

    @Suppress("DEPRECATION")
    private fun appLabel(pm: PackageManager, packageName: String): String = runCatching {
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)
}
