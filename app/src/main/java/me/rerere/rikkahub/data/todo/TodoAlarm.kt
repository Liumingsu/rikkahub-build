package me.rerere.rikkahub.data.todo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import me.rerere.rikkahub.data.heartbeat.HeartbeatNotifier

/**
 * 提醒精确到分钟。
 *
 * 之前用 WorkManager，最小间隔十五分钟，所以「八点提醒」可能八点零几才响，
 * 也可能拖到八点十五。现在直接挂系统闹钟，到点就响。
 */
object TodoAlarm {
    const val EXTRA_ID = "todo_id"
    private const val REQUEST_BASE = 4200

    private fun alarmManager(context: Context): AlarmManager? =
        context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    private fun pendingIntent(context: Context, id: String, flags: Int): PendingIntent {
        val intent = Intent(context, TodoAlarmReceiver::class.java).apply {
            putExtra(EXTRA_ID, id)
            // 每条提醒一个独立的 action，不然 extras 会被当成同一个
            action = "me.rerere.rikkahub.TODO_ALARM.$id"
        }
        val requestCode = REQUEST_BASE + (id.hashCode() and 0xFFFF)
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    /** 到点前挂上。时间已经过了就不挂，交给 Worker 补。 */
    fun schedule(context: Context, item: TodoItem) {
        val at = item.dueAt ?: return
        if (item.done || item.muted) return
        if (at <= System.currentTimeMillis() + 500) return

        val am = alarmManager(context) ?: return
        val pi = pendingIntent(context, item.id, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        runCatching {
            // 有精确闹钟权限就用精确的；没有就退到「尽量准」，误差在几分钟内
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    fun cancel(context: Context, id: String) {
        val am = alarmManager(context) ?: return
        val pi = pendingIntent(context, id, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching { am.cancel(pi) }
        runCatching { pi.cancel() }
    }

    /** 开机或者改动之后，把所有还没响的重新挂一遍。 */
    fun rescheduleAll(context: Context) {
        runCatching {
            TodoStore.load(context)
            TodoStore.items.value
                .filter { it.isReminder && !it.done && !it.muted && it.notifiedAt == null }
                .forEach { schedule(context, it) }
        }
    }
}

/** 闹钟到点：查这条还在不在，在就弹通知。 */
class TodoAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(TodoAlarm.EXTRA_ID) ?: return

        runCatching { TodoStore.load(context) }
        val item = TodoStore.items.value.firstOrNull { it.id == id } ?: return
        if (item.done || item.muted) return
        if (item.notifiedAt != null) return

        val body = buildString {
            append(item.title)
            if (item.note.isNotBlank()) append(" · ").append(item.note)
        }
        runCatching {
            HeartbeatNotifier.show(
                context = context,
                title = if (item.fromHim) "他给你留了个提醒" else "该你了",
                text = body.take(180),
            )
        }
        TodoStore.markNotified(context, id, System.currentTimeMillis())
    }
}

/** 开机后把闹钟重新挂上，系统重启会把它们清掉。 */
class TodoBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        runCatching { TodoAlarm.rescheduleAll(context) }
    }
}
