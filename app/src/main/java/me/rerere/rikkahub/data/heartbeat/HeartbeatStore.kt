package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import kotlin.random.Random

/**
 * 心跳的设置和计时状态。
 *
 * 跨进程只需要记三个数：开关、她最后一条消息的时间、下一次该醒的时间。
 */
object HeartbeatStore {
    private const val PREFS = "heartbeat_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAST_USER = "last_user_message_at"
    private const val KEY_NEXT_WAKE = "next_wake_at"
    private const val KEY_MIN = "min_minutes"
    private const val KEY_MAX = "max_minutes"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
        if (value) resetTimer(context)
    }

    fun lastUserMessageAt(context: Context): Long = prefs(context).getLong(KEY_LAST_USER, 0L)

    /** 她开口了：记时间，并且把下一次唤醒往后推。 */
    fun recordUserMessage(context: Context) {
        val now = System.currentTimeMillis()
        prefs(context).edit().putLong(KEY_LAST_USER, now).apply()
        resetTimer(context)
        HeartbeatLoopStore.onUserMessage(context, now)
    }

    fun nextWakeAt(context: Context): Long = prefs(context).getLong(KEY_NEXT_WAKE, 0L)

    fun minMinutes(context: Context): Int = prefs(context).getInt(KEY_MIN, 120)

    fun maxMinutes(context: Context): Int = prefs(context).getInt(KEY_MAX, 240)

    fun resetTimer(context: Context) {
        val min = minMinutes(context).coerceAtLeast(10)
        val max = maxMinutes(context).coerceAtLeast(min)
        val minutes = Random.nextInt(min, max + 1)
        val next = System.currentTimeMillis() + minutes * 60_000L
        prefs(context).edit().putLong(KEY_NEXT_WAKE, next).apply()
    }

    /** 她已经多久没说话了（分钟）。从来没说过话时返回 -1。 */
    fun silenceMinutes(context: Context): Long {
        val last = lastUserMessageAt(context)
        if (last == 0L) return -1
        return (System.currentTimeMillis() - last) / 60_000L
    }
}
