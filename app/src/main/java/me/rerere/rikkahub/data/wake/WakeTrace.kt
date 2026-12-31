package me.rerere.rikkahub.data.wake

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.active.parseClockMinutes
import me.rerere.rikkahub.data.heartbeat.SentinelStore

/**
 * 一次醒来最终落到哪一档。
 *
 * 顺序就是打扰程度：SILENT 小于 TRACE 小于 MESSAGE。设置里选的是「最多允许到哪一档」，
 * 每一条记录记的是「这一下实际是哪一档」。
 */
@Serializable
enum class WakeTraceMode {
    /** 醒了但没打扰：不弹通知、不写对话，只在本机记一笔。 */
    SILENT,

    /** 只留痕：时间线上多一句可回看的话，不弹通知、不写对话。 */
    TRACE,

    /** 真的送到她眼前：通知，或者写进对话。 */
    MESSAGE,
}

/**
 * 醒来这摊事的设置。
 *
 * 默认关闭。关着的时候什么都不接管，仍由 active_rules.json 那套克制规则管；
 * 打开之后，静默时段、每日上限、最小间隔就按这里的数走，避免两套数打架。
 */
@Serializable
data class WakeTraceSettings(
    /** 总开关，默认关，免得一装上就开始打扰。 */
    val enabled: Boolean = false,
    /** 最多允许醒到哪一档。 */
    val mode: WakeTraceMode = WakeTraceMode.TRACE,
    /** 静默时段起止，HH:mm；跨午夜也行，起止相同视为不启用。 */
    val quietStart: String = "23:00",
    val quietEnd: String = "07:00",
    /** 每天最多真正送到眼前几条；0 表示不限制。 */
    val dailyLimit: Int = 15,
    /** 两条之间至少隔多少分钟，只在 [MIN_INTERVAL_FLOOR] 到 [MIN_INTERVAL_CEIL] 之间。 */
    val minIntervalMinutes: Int = 60,
    /** 下次醒来时，把前几次记下的短事实带进提示里（只给它自己看）。 */
    val factIntoWake: Boolean = true,
)

/** 最小间隔允许的下限（分钟）。 */
const val MIN_INTERVAL_FLOOR: Int = 30

/** 最小间隔允许的上限（分钟）。 */
const val MIN_INTERVAL_CEIL: Int = 120

/**
 * 一次醒来的记录。
 *
 * 两条通道分开存：fact 是内部短事实，只喂给下一次醒来；content 是它当时本来要说、
 * 或者说出口的那句人话，只有时间线上才看得见。
 */
@Serializable
data class WakeTraceEntry(
    val id: String = java.util.UUID.randomUUID().toString(),
    val atMs: Long = System.currentTimeMillis(),
    val outcome: WakeTraceMode = WakeTraceMode.SILENT,
    /** 谁醒的：心跳 / 规则。 */
    val source: String = "",
    /** 规则名；心跳自己醒的时候留空。 */
    val ruleName: String = "",
    /** 内部短事实：给下一次醒来读，不展示给她。 */
    val fact: String = "",
    /** 可展示的那一句：时间线上看到的就是它。 */
    val content: String = "",
    /** 为什么没打扰（只有 SILENT 有），已经写成一句人话。 */
    val suppressedReason: String = "",
    /** 是否真的送到她眼前。 */
    val delivered: Boolean = false,
)

/** 磁盘上那一整份：设置 + 记录 + 记账。 */
@Serializable
data class WakeTraceState(
    val settings: WakeTraceSettings = WakeTraceSettings(),
    /** 最近的醒来记录，新的在后面。 */
    val entries: List<WakeTraceEntry> = emptyList(),
    /** 上一条真正送到眼前的时刻；0 表示还没送过。 */
    val lastMessageAtMs: Long = 0L,
    /** 每天真正送到眼前几条，yyyyMMdd 到次数；只留最近 30 天。 */
    val sentByDay: Map<String, Int> = emptyMap(),
)

internal val wakeTraceJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 醒来记录的本地存档。
 *
 * 单独一个文件 wake/wake_trace.json，不往 rules.json 里塞：规则是「什么时候醒」，
 * 这里是「醒了之后发生了什么」，两者生命周期不一样，混在一起容易写坏。
 */
object WakeTraceStore {
    private const val DIR = "wake"
    private const val FILE_NAME = "wake_trace.json"
    private const val MAX_ENTRIES = 200
    private const val KEEP_DAYS_MS = 30L * 24 * 60 * 60 * 1000

    private fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR), FILE_NAME)

    @Synchronized
    fun load(context: Context): WakeTraceState {
        val f = file(context)
        if (!f.exists()) return WakeTraceState()
        return runCatching {
            wakeTraceJson.decodeFromString(WakeTraceState.serializer(), f.readText())
        }.getOrElse { WakeTraceState() }
    }

    @Synchronized
    fun save(context: Context, state: WakeTraceState) {
        runCatching {
            val f = file(context)
            f.parentFile?.mkdirs()
            val text = wakeTraceJson.encodeToString(WakeTraceState.serializer(), state)
            // 先写 .tmp 再改名，写到一半断电也不会把时间线写坏
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.writeText(text)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun update(context: Context, transform: (WakeTraceState) -> WakeTraceState): WakeTraceState {
        val next = transform(load(context))
        save(context, next)
        return next
    }

    /** 记一条醒来记录，顺手把 30 天以前的和超出 200 条的剪掉。 */
    @Synchronized
    fun record(context: Context, entry: WakeTraceEntry): WakeTraceState = update(context) { state ->
        val keepFrom = entry.atMs - KEEP_DAYS_MS
        val kept = state.entries.filter { it.atMs >= keepFrom }
        state.copy(entries = (kept + entry).takeLast(MAX_ENTRIES))
    }

    /** 真正送到眼前之后记账：时间和当天条数。被拦下的不记账。 */
    @Synchronized
    fun markMessage(context: Context, atMs: Long = System.currentTimeMillis()) {
        val day = SentinelStore.dayKey(atMs)
        val keepFrom = SentinelStore.dayKey(atMs - KEEP_DAYS_MS)
        update(context) { state ->
            state.copy(
                lastMessageAtMs = atMs,
                sentByDay = (state.sentByDay + (day to ((state.sentByDay[day] ?: 0) + 1)))
                    .filterKeys { it >= keepFrom },
            )
        }
    }

    fun sentToday(state: WakeTraceState, nowMs: Long = System.currentTimeMillis()): Int =
        state.sentByDay[SentinelStore.dayKey(nowMs)] ?: 0

    /** 时间线上最近几条，新的在前面。 */
    fun recent(context: Context, limit: Int): List<WakeTraceEntry> =
        load(context).entries.takeLast(limit.coerceAtLeast(0)).reversed()

    /** 最近几条内部短事实，喂给下一次醒来；可以展示的那些不进来。 */
    fun recentFacts(context: Context, limit: Int): List<String> =
        load(context).entries
            .filter { it.fact.isNotBlank() }
            .takeLast(limit.coerceAtLeast(0))
            .map { it.fact }

    fun setEnabled(context: Context, value: Boolean): WakeTraceState =
        update(context) { it.copy(settings = it.settings.copy(enabled = value)) }

    fun setMode(context: Context, mode: WakeTraceMode): WakeTraceState =
        update(context) { it.copy(settings = it.settings.copy(mode = mode)) }

    fun setQuiet(context: Context, start: String, end: String): WakeTraceState =
        update(context) {
            it.copy(settings = it.settings.copy(quietStart = start.trim(), quietEnd = end.trim()))
        }

    fun setDailyLimit(context: Context, limit: Int): WakeTraceState =
        update(context) { it.copy(settings = it.settings.copy(dailyLimit = limit.coerceIn(0, 99))) }

    /** 最小间隔只收 30 到 120，落在外面的夹回来。 */
    fun setMinInterval(context: Context, minutes: Int): WakeTraceState =
        update(context) {
            it.copy(settings = it.settings.copy(minIntervalMinutes = minutes.coerceIn(MIN_INTERVAL_FLOOR, MIN_INTERVAL_CEIL)))
        }

    fun setFactIntoWake(context: Context, value: Boolean): WakeTraceState =
        update(context) { it.copy(settings = it.settings.copy(factIntoWake = value)) }

    /** 清空时间线，设置不动。 */
    fun clearHistory(context: Context): WakeTraceState =
        update(context) { it.copy(entries = emptyList()) }
}

/**
 * 醒来三态的闸门。
 *
 * 只判三件本机就能算的事：静默时段、每日上限、最小间隔。总闸、暂停、「她正在聊天」、
 * 同一天重复内容仍然由 ActiveRuleGate 管，这里不重复判断。
 */
data class WakeTraceDecision(
    /** Wake-Trace 是否接管了这一下；关着的时候是 false，调用方照旧走原路径。 */
    val managed: Boolean,
    /** 这一下实际允许到的档位；被拦下时是 SILENT。 */
    val outcome: WakeTraceMode,
    /** 为什么被降档；空字符串表示没降。 */
    val reason: String,
)

object WakeTraceGate {

    /**
     * [ignoreQuietHours] 只给哨兵自主查岗用：夜间行为信号本身就落在静默时段里，
     * 绕开静默降档，但每日上限、最小间隔和档位照常生效。
     */
    fun check(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        ignoreQuietHours: Boolean = false,
    ): WakeTraceDecision {
        val state = WakeTraceStore.load(context)
        val settings = state.settings
        if (!settings.enabled) return WakeTraceDecision(false, WakeTraceMode.MESSAGE, "")

        if (!ignoreQuietHours && isQuietTime(settings, nowMs)) {
            return WakeTraceDecision(
                managed = true,
                outcome = WakeTraceMode.SILENT,
                reason = "静默时段 ${settings.quietStart}–${settings.quietEnd}",
            )
        }

        val sentToday = WakeTraceStore.sentToday(state, nowMs)
        if (settings.dailyLimit > 0 && sentToday >= settings.dailyLimit) {
            return WakeTraceDecision(
                managed = true,
                outcome = WakeTraceMode.SILENT,
                reason = "今天已经主动 $sentToday 次（上限 ${settings.dailyLimit}）",
            )
        }

        val interval = settings.minIntervalMinutes.coerceIn(MIN_INTERVAL_FLOOR, MIN_INTERVAL_CEIL)
        if (state.lastMessageAtMs > 0L && nowMs - state.lastMessageAtMs < interval * 60_000L) {
            return WakeTraceDecision(
                managed = true,
                outcome = WakeTraceMode.SILENT,
                reason = "距上次主动消息不足 $interval 分钟",
            )
        }

        return WakeTraceDecision(true, settings.mode, "")
    }

    /** 现在是否落在静默时段；起止相同或格式不对视为没设静默。 */
    fun isQuietTime(settings: WakeTraceSettings, nowMs: Long): Boolean {
        val start = parseClockMinutes(settings.quietStart) ?: return false
        val end = parseClockMinutes(settings.quietEnd) ?: return false
        if (start == end) return false
        val calendar = java.util.Calendar.getInstance()
        calendar.timeInMillis = nowMs
        val minutes = calendar.get(java.util.Calendar.HOUR_OF_DAY) * 60 + calendar.get(java.util.Calendar.MINUTE)
        return if (start < end) minutes in start until end else minutes >= start || minutes < end
    }
}

/** 三种结局的构造器：截断长度、填默认值，省得每个调用点各写一遍。 */
object WakeTrace {
    private const val MAX_FACT = 160
    private const val MAX_CONTENT = 400

    fun silent(
        source: String,
        ruleName: String = "",
        reason: String,
        fact: String = "",
        atMs: Long = System.currentTimeMillis(),
    ): WakeTraceEntry = WakeTraceEntry(
        atMs = atMs,
        outcome = WakeTraceMode.SILENT,
        source = source,
        ruleName = ruleName,
        fact = clip(fact, MAX_FACT),
        content = "",
        suppressedReason = reason,
        delivered = false,
    )

    fun trace(
        source: String,
        ruleName: String = "",
        content: String,
        fact: String = "",
        atMs: Long = System.currentTimeMillis(),
    ): WakeTraceEntry = WakeTraceEntry(
        atMs = atMs,
        outcome = WakeTraceMode.TRACE,
        source = source,
        ruleName = ruleName,
        fact = clip(fact.ifBlank { content }, MAX_FACT),
        content = clip(content, MAX_CONTENT),
        suppressedReason = "",
        delivered = false,
    )

    fun message(
        source: String,
        ruleName: String = "",
        content: String,
        fact: String = "",
        atMs: Long = System.currentTimeMillis(),
    ): WakeTraceEntry = WakeTraceEntry(
        atMs = atMs,
        outcome = WakeTraceMode.MESSAGE,
        source = source,
        ruleName = ruleName,
        fact = clip(fact.ifBlank { content }, MAX_FACT),
        content = clip(content, MAX_CONTENT),
        suppressedReason = "",
        delivered = true,
    )

    /** 截断到 max 个字，超了用省略号收尾；空串原样返回。 */
    fun clip(text: String, max: Int): String {
        val trimmed = text.trim()
        if (trimmed.length <= max) return trimmed
        if (max <= 1) return trimmed.take(max)
        return trimmed.take(max - 1) + "…"
    }
}
