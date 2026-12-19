package me.rerere.rikkahub.data.heartbeat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 心跳的外部触发。
 *
 * 四个由头：解锁、电量低、打开 Elowen、碰一下手机。
 * 每个都有自己的开关和冷却时间，不然一天能被叫醒几十次。
 */
object HeartbeatTriggers {
    const val UNLOCK = "unlock"
    const val BATTERY = "battery"
    const val CHARGE = "charging"
    const val OPEN = "open"
    const val TOUCH = "touch"
    const val INGRESS = "ingress"

    val senses = listOf(UNLOCK, BATTERY, CHARGE, OPEN, TOUCH, INGRESS)

    /** 同一个由头最短隔这么久才允许再叫一次。 */
    private const val COOLDOWN_MS = 30L * 60 * 1000

    private const val PREF = "heartbeat_triggers"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isOn(context: Context, reason: String): Boolean =
        prefs(context).getBoolean("on_$reason", reason != TOUCH)

    fun setOn(context: Context, reason: String, on: Boolean) {
        prefs(context).edit().putBoolean("on_$reason", on).apply()
    }

    private fun lastAt(context: Context, reason: String): Long =
        prefs(context).getLong("at_$reason", 0L)

    fun label(reason: String): String = when (reason) {
        UNLOCK -> "解锁手机"
        BATTERY -> "电量低"
        CHARGE -> "插上电源"
        OPEN -> "打开 Elowen"
        TOUCH -> "碰一下手机"
        INGRESS -> "外部口令"
        else -> reason
    }

    /**
     * 想叫醒他就走这里。没开总开关、没开这个由头、或者还在冷却，都安静地跳过。
     */
    fun fire(context: Context, reason: String, detail: String = "") {
        if (!HeartbeatStore.isEnabled(context)) return
        if (!isOn(context, reason)) return

        val now = System.currentTimeMillis()
        val cooldown = if (reason == INGRESS) 60_000L else COOLDOWN_MS
        if (now - lastAt(context, reason) < cooldown) return

        prefs(context).edit().putLong("at_$reason", now).apply()
        runCatching { HeartbeatWorker.runOnceNow(context, reason, detail) }
    }
}

/** 系统广播转成心跳由头。 */
class HeartbeatTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reason = when (intent.action) {
            Intent.ACTION_USER_PRESENT -> HeartbeatTriggers.UNLOCK
            Intent.ACTION_BATTERY_LOW -> HeartbeatTriggers.BATTERY
            Intent.ACTION_POWER_CONNECTED -> HeartbeatTriggers.CHARGE
            Intent.ACTION_SCREEN_ON -> HeartbeatTriggers.TOUCH
            else -> return
        }
        runCatching { HeartbeatTriggers.fire(context, reason) }
    }
}
