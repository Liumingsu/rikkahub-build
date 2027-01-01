package me.rerere.rikkahub.data.heartbeat

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import me.rerere.rikkahub.HEARTBEAT_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.RouteActivity

/**
 * 心跳到点时弹的那条通知。点开直接进聊天。
 */
internal object HeartbeatNotifier {
    private const val NOTIFICATION_ID = 4101

    fun show(context: Context, assistantId: kotlin.uuid.Uuid, title: String, text: String): Boolean {
        val notificationId = 4101 + kotlin.math.abs(assistantId.hashCode() % 1000)
        val manager = NotificationManagerCompat.from(context)
        if (runCatching { manager.areNotificationsEnabled() }.getOrDefault(false).not()) {
            return false
        }
        val intent = Intent(context, RouteActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, HEARTBEAT_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            // 消息类 + 高优先级，系统才会像微信那样横幅弹出来
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setOnlyAlertOnce(false)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        return runCatching {
            manager.notify(notificationId, notification)
            true
        }.getOrDefault(false)
    }
}
