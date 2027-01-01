package me.rerere.rikkahub.data.heartbeat

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import me.rerere.rikkahub.HEARTBEAT_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.conversationIntent

/**
 * 查岗的"把人拉回对话窗口"：
 *
 * 1. 首选全屏通知（use full-screen intent）：锁屏/息屏时直接亮起并进入 [RouteActivity] 的对应会话；
 *    需要通知总权限；Android 14+ 还要求「全屏通知」（USE_FULL_SCREEN_INTENT）被允许，
 *    没有就用 canUseFullScreenIntent() 探测，降级为高优先级横幅通知。
 * 2. 任何情况下都带点按意图（conversationIntent → Screen.Chat(conversationId)）；通知被关掉则返回失败，
 *    由 SentinelPatrol 再降级到 HeartbeatNotifier / 只写对话。
 *
 * 注意：这里不申请任何新权限，也不弹系统设置页；能否全屏、能否通知都如实返回给调用方记录。
 * 通知文案故意不带信号细节/应用名/截图，锁屏上只显示"Elowen 在等你回来"。
 */
internal object SentinelPatrolNotifier {

    /** 与 HeartbeatNotifier(4101) 错开，避免互相覆盖。 */
    private const val NOTIFICATION_ID = 4102
    private const val TITLE = "Elowen 在等你回来"
    private const val BODY = "点一下回到对话"

    data class Result(
        /** 通知是否真的弹出（高优先级横幅也算）。 */
        val delivered: Boolean,
        /** 是否带上了全屏意图（锁屏时可自动拉起 Activity）。 */
        val fullScreen: Boolean,
        /** 显示给用户/记录的结构化说明，不含用户内容。 */
        val reason: String,
    )

    fun pullBack(
        context: Context,
        conversationId: String?,
        assistantId: kotlin.uuid.Uuid,
        title: String = TITLE,
    ): Result {
        val notificationId = 4102 + kotlin.math.abs(assistantId.hashCode() % 1000)
        val manager = NotificationManagerCompat.from(context)
        if (!runCatching { manager.areNotificationsEnabled() }.getOrDefault(false)) {
            return Result(false, false, "通知权限未开启")
        }

        val intent = if (!conversationId.isNullOrBlank()) {
            conversationIntent(context, conversationId).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(context, RouteActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val canFullScreen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .canUseFullScreenIntent()
            }.getOrDefault(false)
        } else {
            true
        }

        val builder = NotificationCompat.Builder(context, HEARTBEAT_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(BODY)
            .setStyle(NotificationCompat.BigTextStyle().bigText(BODY))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (canFullScreen) {
            builder.setFullScreenIntent(pendingIntent, true)
        }

        val ok = runCatching {
            manager.notify(notificationId, builder.build())
            true
        }.getOrDefault(false)
        if (!ok) return Result(false, false, "通知发送失败")
        return if (canFullScreen) {
            Result(true, true, "已发全屏提醒（锁屏时直接弹出，解锁时显示为横幅，点按回到对话）")
        } else {
            Result(true, false, "未获「全屏通知」权限，已发高优先级横幅通知，点按回到对话")
        }
    }
}
