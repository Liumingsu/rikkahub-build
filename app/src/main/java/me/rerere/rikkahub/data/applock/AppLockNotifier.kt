package me.rerere.rikkahub.data.applock

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import me.rerere.rikkahub.RouteActivity

/** 被锁应用被打开时，发一条高优先级通知；点通知回到对话主界面（并非解锁页，解除仍由模型或用户自行决定）。 */
object AppLockNotifier {
    private const val CHANNEL = "app_lock"

    fun notifyLocked(context: Context, pkg: String) {
        val app = context.applicationContext
        val mgr = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL,
                "应用锁",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = "有应用被锁时提醒" }
            mgr.createNotificationChannel(ch)
        }

        val label = runCatching {
            val info = app.packageManager.getApplicationInfo(pkg, 0)
            app.packageManager.getApplicationLabel(info).toString()
        }.getOrDefault("这个应用")

        val intent = Intent(app, RouteActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            app,
            pkg.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("$label 锁着呢")
            .setContentText("要用的话，回 Elowen 跟我说一声")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .build()

        runCatching { mgr.notify(pkg.hashCode(), notification) }
        AppLockLog.d(app, "被锁通知已发出：" + pkg)
    }
}
