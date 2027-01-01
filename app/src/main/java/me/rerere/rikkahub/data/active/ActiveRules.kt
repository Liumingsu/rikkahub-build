package me.rerere.rikkahub.data.active

import android.content.Context
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import java.io.File
import java.security.MessageDigest
import java.util.Calendar
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.data.heartbeat.SentinelEngine
import me.rerere.rikkahub.data.heartbeat.SentinelStore

/**
 * 「先生」主动消息的全局克制规则。
 *
 * 和 heartbeat/rules.json 里每条哨兵规则自己的 quiet/cooldown/maxPerDay 是两层：
 * 规则决定「该不该醒」，这里决定「醒之前这一下能不能真的送到她眼前」。
 * 所有判定都在本机做，不调用模型、不联网。
 */
@Serializable
data class ActiveRuleSettings(
    /** 主动消息总闸：关掉后心跳、哨兵规则、外部事件提醒都不会发出 */
    val enabled: Boolean = true,
    /** 静默时段起止，HH:mm；跨午夜（如 23:00–07:00）也支持；起止相同视为不启用 */
    val quietStart: String = "23:00",
    val quietEnd: String = "07:00",
    /** 每日主动消息上限；<=0 表示不限制 */
    val dailyLimit: Int = 6,
    /** 两条主动消息之间的最小间隔（分钟）；<=0 表示不限制 */
    val minIntervalMinutes: Int = 45,
    /** 她刚说过话的多少分钟内算「正在聊天」，不打扰 */
    val chattingWindowMinutes: Int = 5,
    /** 可单次暂停：跳过下一次本应发出的主动消息（用一次就自动恢复） */
    val skipNextOnce: Boolean = false,
    /** 暂停到某个时间点（毫秒）；0 表示未暂停 */
    val pausedUntilMs: Long = 0L,
)

@Serializable
data class ActiveRuleState(
    val settings: ActiveRuleSettings = ActiveRuleSettings(),
    val lastSentAtMs: Long = 0L,
    /** 每天已经主动发了几条，yyyyMMdd -> 次数（只保留最近 7 天） */
    val sentByDay: Map<String, Int> = emptyMap(),
    /** 内容指纹 -> 最近一次发出的日期 yyyyMMdd，用于同一天内相同内容不重复发 */
    val fingerprintDay: Map<String, String> = emptyMap(),
)

internal val activeRuleJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

object ActiveRuleStore {
    private const val DIR = "active"
    private const val FILE_NAME = "active_rules.json"
    private const val KEEP_DAYS_MS = 7L * 24 * 60 * 60 * 1000

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "$DIR/$FILE_NAME")

    @Synchronized
    fun load(context: Context, assistantId: Uuid): ActiveRuleState {
        val f = file(context, assistantId)
        if (!f.exists()) return ActiveRuleState()
        return runCatching {
            activeRuleJson.decodeFromString(ActiveRuleState.serializer(), f.readText())
        }.getOrElse { ActiveRuleState() }
    }

    @Synchronized
    fun save(context: Context, assistantId: Uuid, state: ActiveRuleState) {
        val f = file(context, assistantId)
        runCatching {
            f.parentFile?.mkdirs()
            val text = activeRuleJson.encodeToString(ActiveRuleState.serializer(), state)
            // 先写 .tmp 再改名，写到一半断电也不会把规则表写坏
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.writeText(text)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun update(context: Context, assistantId: Uuid, transform: (ActiveRuleState) -> ActiveRuleState): ActiveRuleState {
        val next = transform(load(context, assistantId))
        save(context, assistantId, next)
        return next
    }

    fun setEnabled(context: Context, assistantId: Uuid, value: Boolean): ActiveRuleState =
        update(context, assistantId) { it.copy(settings = it.settings.copy(enabled = value)) }

    fun setQuiet(context: Context, assistantId: Uuid, start: String, end: String): ActiveRuleState =
        update(context, assistantId) { it.copy(settings = it.settings.copy(quietStart = start.trim(), quietEnd = end.trim())) }

    fun setDailyLimit(context: Context, assistantId: Uuid, limit: Int): ActiveRuleState =
        update(context, assistantId) { it.copy(settings = it.settings.copy(dailyLimit = limit.coerceIn(0, 99))) }

    fun setMinInterval(context: Context, assistantId: Uuid, minutes: Int): ActiveRuleState =
        update(context, assistantId) { it.copy(settings = it.settings.copy(minIntervalMinutes = minutes.coerceIn(0, 1440))) }

    /** 跳过下一次主动消息（只跳一次，下次判定自动恢复） */
    fun skipNextOnce(context: Context, assistantId: Uuid): ActiveRuleState =
        update(context, assistantId) { it.copy(settings = it.settings.copy(skipNextOnce = true, pausedUntilMs = 0L)) }

    /** 暂停到指定时间点 */
    fun pauseUntil(context: Context, assistantId: Uuid, untilMs: Long): ActiveRuleState =
        update(context, assistantId) { it.copy(settings = it.settings.copy(pausedUntilMs = untilMs, skipNextOnce = false)) }

    fun resume(context: Context, assistantId: Uuid): ActiveRuleState =
        update(context, assistantId) { it.copy(settings = it.settings.copy(pausedUntilMs = 0L, skipNextOnce = false)) }

    fun sentToday(state: ActiveRuleState, nowMs: Long = System.currentTimeMillis()): Int =
        state.sentByDay[SentinelStore.dayKey(nowMs)] ?: 0

    /** 真正发出去之后记账：条数、时间、内容指纹。 */
    fun markSent(context: Context, assistantId: Uuid, fingerprint: String, nowMs: Long = System.currentTimeMillis()) {
        val day = SentinelStore.dayKey(nowMs)
        val keepFrom = SentinelStore.dayKey(nowMs - KEEP_DAYS_MS)
        update(context, assistantId) { state ->
            val days = (state.sentByDay + (day to ((state.sentByDay[day] ?: 0) + 1)))
                .filterKeys { it >= keepFrom }
            val prints = (state.fingerprintDay + (fingerprint to day))
                .filterValues { it >= keepFrom }
            state.copy(
                lastSentAtMs = nowMs,
                sentByDay = days,
                fingerprintDay = prints,
            )
        }
    }
}

/** "HH:mm" -> 当天第几分钟；格式不对返回 null。 */
fun parseClockMinutes(text: String): Int? {
    val parts = text.trim().split(":")
    if (parts.size != 2) return null
    val hour = parts[0].toIntOrNull() ?: return null
    val minute = parts[1].toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour * 60 + minute
}

/** 现在是否处在静默时段；起止相同或格式不对视为没设静默。 */
fun isQuietTime(settings: ActiveRuleSettings, nowMs: Long): Boolean {
    val start = parseClockMinutes(settings.quietStart) ?: return false
    val end = parseClockMinutes(settings.quietEnd) ?: return false
    if (start == end) return false
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = nowMs
    val minutes = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
    return if (start < end) {
        minutes in start until end
    } else {
        minutes >= start || minutes < end
    }
}

/** 闸门的判定结果；[fingerprint] 在通过时用于记账，被拒时可用于日志。 */
data class ActiveGateDecision(
    val allowed: Boolean,
    val reason: String,
    val fingerprint: String,
)

/**
 * 主动消息发出前的统一闸门（本地规则判定）。
 *
 * 判定顺序固定：总闸关 -> 静默时段 -> 暂停 -> 每日上限 -> 最小间隔
 * -> 她正在聊天 -> 同一天重复内容。
 */
object ActiveRuleGate {
    /** 内容指纹：空白归一化后取 SHA-256，同一句话换个排版也算同一句。 */
    fun fingerprint(text: String): String {
        val normalized = text.trim().replace(Regex("\\s+"), " ")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * [bypass] 用于用户手动点「试一下」：只跳过这条闸门，方便确认链路还通。
     *
     * [ignoreRateLimits] 给 Wake-Trace 接管时用：静默时段、每日上限、最小间隔改由
     * data/wake 那套自己的数判（每日 15 条、间隔 30 到 120 分钟），这里只留总闸、
     * 暂停、「她正在聊天」和同日重复，免得两套数各管一半、互相打架。
     * [ignoreQuietHours] 只给哨兵自主查岗用：深夜持续玩手机 / 道晚安后仍不睡这类信号
     * 本身就发生在静默时段，绕开静默但仍受暂停、每日上限、最小间隔和去重约束。
     */
    fun check(
        context: Context,
        assistantId: Uuid,
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        bypass: Boolean = false,
        ignoreRateLimits: Boolean = false,
        ignoreQuietHours: Boolean = false,
    ): ActiveGateDecision {
        val fp = fingerprint(text)
        if (bypass) return ActiveGateDecision(true, "手动触发，不受规则限制", fp)
        val state = ActiveRuleStore.load(context, assistantId)
        val settings = state.settings
        if (!settings.enabled) return deny("主动消息已关闭", fp)
        if (!ignoreQuietHours && !ignoreRateLimits && isQuietTime(settings, nowMs)) {
            return deny("静默时段 ${settings.quietStart}–${settings.quietEnd}", fp)
        }
        if (settings.pausedUntilMs > nowMs) {
            return deny("已暂停到 ${SentinelEngine.nowText(settings.pausedUntilMs)}", fp)
        }
        if (settings.skipNextOnce) {
            // 单次暂停：这一下被拦掉后立刻恢复，不留下永久暂停
            ActiveRuleStore.update(context, assistantId) { it.copy(settings = it.settings.copy(skipNextOnce = false)) }
            return deny("跳过了下一次主动消息", fp)
        }
        if (!ignoreRateLimits) {
            val sentToday = ActiveRuleStore.sentToday(state, nowMs)
            if (settings.dailyLimit > 0 && sentToday >= settings.dailyLimit) {
                return deny("今天已经主动 $sentToday 次（上限 ${settings.dailyLimit}）", fp)
            }
            if (settings.minIntervalMinutes > 0 && state.lastSentAtMs > 0L &&
                nowMs - state.lastSentAtMs < settings.minIntervalMinutes * 60_000L
            ) {
                return deny("距上次主动消息不足 ${settings.minIntervalMinutes} 分钟", fp)
            }
        }
        val lastUser = HeartbeatStore.lastUserMessageAt(context, assistantId)
        if (settings.chattingWindowMinutes > 0 && lastUser > 0L &&
            nowMs - lastUser < settings.chattingWindowMinutes * 60_000L
        ) {
            return deny("她正在聊天（${settings.chattingWindowMinutes} 分钟内说过话）", fp)
        }
        if (state.fingerprintDay[fp] == SentinelStore.dayKey(nowMs)) {
            return deny("今天已经发过同样的内容", fp)
        }
        return ActiveGateDecision(true, "", fp)
    }

    /** 真正发出去之后记账：条数、时间、内容指纹。被拒的决定不记账。 */
    fun markSent(context: Context, assistantId: Uuid, decision: ActiveGateDecision, nowMs: Long = System.currentTimeMillis()) {
        if (!decision.allowed) return
        ActiveRuleStore.markSent(context, assistantId, decision.fingerprint, nowMs)
    }

    private fun deny(reason: String, fingerprint: String) =
        ActiveGateDecision(allowed = false, reason = reason, fingerprint = fingerprint)
}
