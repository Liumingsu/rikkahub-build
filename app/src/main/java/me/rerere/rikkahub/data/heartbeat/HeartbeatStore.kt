package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import kotlin.random.Random
import kotlin.uuid.Uuid

/**
 * 旧心跳的设置和计时状态（按助手 UUID 独立 SharedPreferences）。
 * 跨进程只需要记三个数：开关、她最后一条消息的时间、下一次该醒的时间。
 */
object HeartbeatStore {
    private const val PREFS_PREFIX = "heartbeat_prefs_"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAST_USER = "last_user_message_at"
    private const val KEY_NEXT_WAKE = "next_wake_at"
    private const val KEY_MIN = "min_minutes"
    private const val KEY_MAX = "max_minutes"

    private fun prefs(context: Context, assistantId: Uuid) =
        context.applicationContext.getSharedPreferences("$PREFS_PREFIX$assistantId", Context.MODE_PRIVATE)

    fun isEnabled(context: Context, assistantId: Uuid): Boolean =
        prefs(context, assistantId).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, assistantId: Uuid, value: Boolean) {
        prefs(context, assistantId).edit().putBoolean(KEY_ENABLED, value).apply()
        if (value) resetTimer(context, assistantId)
    }

    fun lastUserMessageAt(context: Context, assistantId: Uuid): Long =
        prefs(context, assistantId).getLong(KEY_LAST_USER, 0L)

    /**
     * 仅供全局降噪/桌面只读展示：读取用户显式选中的助手最后一次发言时间。
     * 未选中或助手已不存在时返回 0L，绝不回退到第一个助手，也不用于任何数据归属或写入。
     */
    fun lastUserMessageAtOfSelected(context: Context): Long {
        val settings = runCatching {
            org.koin.core.context.GlobalContext.get()
                .get<me.rerere.rikkahub.data.datastore.SettingsStore>().settingsFlow.value
        }.getOrNull() ?: return 0L
        val id = settings.assistants.firstOrNull { it.id == settings.assistantId }?.id ?: return 0L
        return lastUserMessageAt(context, id)
    }

    /** 她开口了：记时间，并且把下一次唤醒往后推（只作用于该助手）。 */
    fun recordUserMessage(context: Context, assistantId: Uuid) {
        val now = System.currentTimeMillis()
        prefs(context, assistantId).edit().putLong(KEY_LAST_USER, now).apply()
        resetTimer(context, assistantId)
        HeartbeatLoopStore.onUserMessage(context, assistantId, now)
    }

    fun nextWakeAt(context: Context, assistantId: Uuid): Long =
        prefs(context, assistantId).getLong(KEY_NEXT_WAKE, 0L)

    fun minMinutes(context: Context, assistantId: Uuid): Int =
        prefs(context, assistantId).getInt(KEY_MIN, 120)

    fun maxMinutes(context: Context, assistantId: Uuid): Int =
        prefs(context, assistantId).getInt(KEY_MAX, 240)

    fun resetTimer(context: Context, assistantId: Uuid) {
        val min = minMinutes(context, assistantId).coerceAtLeast(10)
        val max = maxMinutes(context, assistantId).coerceAtLeast(min)
        val minutes = Random.nextInt(min, max + 1)
        val next = System.currentTimeMillis() + minutes * 60_000L
        prefs(context, assistantId).edit().putLong(KEY_NEXT_WAKE, next).apply()
    }

    /** 她已经多久没说话了（分钟）。从来没说过话时返回 -1。 */
    fun silenceMinutes(context: Context, assistantId: Uuid): Long {
        val last = lastUserMessageAt(context, assistantId)
        if (last == 0L) return -1
        return (System.currentTimeMillis() - last) / 60_000L
    }
}
