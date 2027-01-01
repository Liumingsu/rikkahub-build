package me.rerere.rikkahub.data.heartbeat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.uuid.Uuid

/**
 * 心跳的外部触发（按助手 UUID 独立开关与冷却）。
 *
 * 四个由头：解锁、电量低、打开 Elowen、碰一下手机。
 * 系统广播没有助手上下文，会按助手列表逐个以显式 id 调用 [fire]，
 * 每个助手按自己的开关与冷却决定是否唤醒，绝不串到别的助手。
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

    private const val PREF_PREFIX = "heartbeat_triggers_"

    private fun prefs(context: Context, assistantId: Uuid) =
        context.applicationContext.getSharedPreferences("$PREF_PREFIX$assistantId", Context.MODE_PRIVATE)

    fun isOn(context: Context, assistantId: Uuid, reason: String): Boolean =
        prefs(context, assistantId).getBoolean("on_$reason", reason != TOUCH)

    fun setOn(context: Context, assistantId: Uuid, reason: String, on: Boolean) {
        prefs(context, assistantId).edit().putBoolean("on_$reason", on).apply()
    }

    private fun lastAt(context: Context, assistantId: Uuid, reason: String): Long =
        prefs(context, assistantId).getLong("at_$reason", 0L)

    fun label(reason: String): String = when (reason) {
        UNLOCK -> "解锁手机"
        BATTERY -> "电量低"
        CHARGE -> "插上电源"
        OPEN -> "打开 Elowen"
        TOUCH -> "碰一下手机"
        INGRESS -> "外部口令"
        else -> reason
    }

    /** 想叫醒指定助手就走这里；开关/冷却/总开关都只作用于该助手。 */
    fun fire(context: Context, assistantId: Uuid, reason: String, detail: String = "") {
        if (!HeartbeatStore.isEnabled(context, assistantId)) return
        if (!isOn(context, assistantId, reason)) return

        val now = System.currentTimeMillis()
        val cooldown = if (reason == INGRESS) 60_000L else COOLDOWN_MS
        if (now - lastAt(context, assistantId, reason) < cooldown) return

        prefs(context, assistantId).edit().putLong("at_$reason", now).apply()
        runCatching { HeartbeatWorker.runOnceNow(context, assistantId, reason, detail) }
    }

    /** 广播入口：逐个助手按显式 id 触发，不猜「当前助手」。 */
    fun fireForAllAssistants(context: Context, reason: String) {
        val settings = runCatching {
            org.koin.core.context.GlobalContext.get()
                .get<me.rerere.rikkahub.data.datastore.SettingsStore>().settingsFlow.value
        }.getOrNull() ?: return
        settings.assistants.forEach { assistant ->
            fire(context, assistant.id, reason)
        }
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
        runCatching { HeartbeatTriggers.fireForAllAssistants(context, reason) }
    }
}
