package me.rerere.rikkahub.data.active

import android.content.Context
import kotlin.uuid.Uuid
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import java.io.File
import java.util.Calendar
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.data.heartbeat.SentinelEngine

/**
 * 「此刻状态」里用户能手动填的那部分；自动部分（时间、距上次说话、规则状态）在
 * [PresenceEngine.render] 里按本地规则现算，不存盘、不调模型。
 */
@Serializable
data class PresenceState(
    val enabled: Boolean = true,
    /** 用户手填的当前心情/状态，空串表示没填 */
    val manualMood: String = "",
    /** 精力 1..5 */
    val manualEnergy: Int = 3,
    /** 用户想让「先生」记住的一句备注 */
    val manualNote: String = "",
    val updatedAtMs: Long = 0L,
)

internal val presenceJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

object PresenceStore {
    private const val DIR = "active"
    private const val FILE_NAME = "presence.json"

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "$DIR/$FILE_NAME")

    @Synchronized
    fun load(context: Context, assistantId: Uuid): PresenceState {
        val f = file(context, assistantId)
        if (!f.exists()) return PresenceState()
        return runCatching {
            presenceJson.decodeFromString(PresenceState.serializer(), f.readText())
        }.getOrElse { PresenceState() }
    }

    @Synchronized
    fun save(context: Context, state: PresenceState) {
        val f = file(context, assistantId)
        runCatching {
            f.parentFile?.mkdirs()
            val text = presenceJson.encodeToString(PresenceState.serializer(), state)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.writeText(text)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun update(context: Context, assistantId: Uuid, transform: (PresenceState) -> PresenceState): PresenceState {
        val next = transform(load(context, assistantId))
        save(context, assistantId, next)
        return next
    }

    fun setEnabled(context: Context, assistantId: Uuid, value: Boolean): PresenceState = update(context, assistantId) {
        it.copy(enabled = value, updatedAtMs = System.currentTimeMillis())
    }

    fun setManual(context: Context, assistantId: Uuid, mood: String, energy: Int, note: String): PresenceState = update(context, assistantId) {
        it.copy(
            manualMood = mood.trim().take(40),
            manualEnergy = energy.coerceIn(1, 5),
            manualNote = note.trim().take(80),
            updatedAtMs = System.currentTimeMillis(),
        )
    }
}

/** 本地规则算出来的此刻状态；不调用模型、不联网。 */
object PresenceEngine {
    /** 0–4 深夜 / 5–8 早上 / 9–11 上午 / 12–13 中午 / 14–17 下午 / 18–19 傍晚 / 20–22 晚上 / 23 深夜 */
    fun periodOf(nowMs: Long): String {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = nowMs
        return when (calendar.get(Calendar.HOUR_OF_DAY)) {
            in 0..4 -> "深夜"
            in 5..8 -> "早上"
            in 9..11 -> "上午"
            in 12..13 -> "中午"
            in 14..17 -> "下午"
            in 18..19 -> "傍晚"
            in 20..22 -> "晚上"
            else -> "深夜"
        }
    }

    /**
     * 渲染注入提示词的 <now_state> 块；状态块被关掉时返回 null。
     * 时间按 10 分钟取整，避免同一轮多次请求里时间跳动把提示词缓存打散。
     */
    fun render(context: Context, assistantId: Uuid, nowMs: Long = System.currentTimeMillis()): String? {
        val state = PresenceStore.load(context, assistantId)
        if (!state.enabled) return null
        val ruleState = ActiveRuleStore.load(context, assistantId)
        val settings = ruleState.settings
        val bucketMs = nowMs / 600_000L * 600_000L
        val timeText = SentinelEngine.nowText(bucketMs)
        val period = periodOf(nowMs)

        val lastUser = HeartbeatStore.lastUserMessageAt(context, assistantId)
        val gapText = when {
            lastUser <= 0L -> "距离她上次说话：不清楚（还没记录）"
            else -> {
                val minutes = (nowMs - lastUser) / 60_000L
                when {
                    minutes < 1 -> "距离她上次说话：她刚刚还在说话"
                    minutes < 60 -> "距离她上次说话：$minutes 分钟前"
                    minutes < 24 * 60 -> "距离她上次说话：${minutes / 60} 小时 ${minutes % 60} 分前"
                    else -> "距离她上次说话：${minutes / (24 * 60)} 天 ${(minutes % (24 * 60)) / 60} 小时前"
                }
            }
        }

        val ruleText = buildString {
            if (!settings.enabled) {
                append("主动消息：已关闭（按规则现在不会主动找她）")
            } else {
                append("主动消息：开启")
                if (isQuietTime(settings, nowMs)) {
                    append("；现在处于静默时段（${settings.quietStart}–${settings.quietEnd}）")
                } else {
                    append("；现在不在静默时段（静默 ${settings.quietStart}–${settings.quietEnd}）")
                }
                val sent = ActiveRuleStore.sentToday(ruleState, nowMs)
                val limitText = if (settings.dailyLimit > 0) "${settings.dailyLimit}" else "不限"
                append("；今天已主动 $sent/$limitText 次")
                if (settings.pausedUntilMs > nowMs) {
                    append("；已暂停到 ${SentinelEngine.nowText(settings.pausedUntilMs)}")
                } else if (settings.skipNextOnce) {
                    append("；下一次主动消息会被跳过")
                }
                if (settings.minIntervalMinutes > 0 && ruleState.lastSentAtMs > 0L &&
                    nowMs - ruleState.lastSentAtMs < settings.minIntervalMinutes * 60_000L
                ) {
                    append("；冷却中")
                }
            }
        }

        val manualLine = if (state.manualMood.isBlank() && state.manualNote.isBlank()) {
            "手动状态：未填写（以时间和最近聊天为准）"
        } else {
            "手动状态：${state.manualMood.ifBlank { "未填写" }}｜精力 ${state.manualEnergy}/5"
        }

        return buildString {
            appendLine("<now_state>")
            appendLine("此刻状态（本地规则判定，不是模型推测；不需要向她解释或逐条复述这一块）")
            appendLine("时间：$timeText 前后（$period）")
            appendLine(manualLine)
            if (state.manualNote.isNotBlank()) appendLine("备注：${state.manualNote}")
            appendLine(gapText)
            appendLine(ruleText)
            append("</now_state>")
        }
    }
}
