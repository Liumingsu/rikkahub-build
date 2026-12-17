package me.rerere.rikkahub.data.notice

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * 监听别的应用弹的通知。
 *
 * 只在系统允许之后才收到东西；用户没给权限它就是安静的。
 */
class NoticeListenerService : android.service.notification.NotificationListenerService() {

    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        val n = sbn ?: return
        // 自己弹的通知不算，不然会自己喂自己
        if (n.packageName == packageName) return

        val extras = n.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val post = NoticedPost(
            packageName = n.packageName,
            appLabel = runCatching {
                val pm = packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(n.packageName, 0)).toString()
            }.getOrDefault(n.packageName),
            title = title.take(80),
            text = text.take(200),
            at = n.postTime.takeIf { it > 0 } ?: System.currentTimeMillis(),
            id = n.id,
        )
        NoticeStore.record(applicationContext, post)
    }

    companion object {
        /** 系统设置里有没有把权限给小机。 */
        fun isEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ) ?: return false
            val me = ComponentName(context, NoticeListenerService::class.java)
            return flat.split(':').any { part ->
                ComponentName.unflattenFromString(part) == me
            }
        }

        /** 跳去系统那个授权页。 */
        fun openSettings(context: Context) {
            runCatching {
                context.startActivity(
                    android.content.Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        fun appLabel(context: Context, pkg: String): String = runCatching {
            val pm: PackageManager = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }
}
