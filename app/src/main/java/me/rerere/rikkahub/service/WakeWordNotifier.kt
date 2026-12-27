package me.rerere.rikkahub.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.WAKE_WORD_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.data.wake.WakePromptIntentFactory

/**
 * 听到唤醒词时弹的那一条。
 *
 * 全屏小窗的 Intent 不再由这里直接引用 UI 的 Activity：交给 [WakePromptIntentFactory]
 * 在 UI 层构造后传入；为 null（DI 未接线）时退回普通通知，只保留点击进聊天。
 */
internal object WakeWordNotifier {
    private const val NOTIFICATION_ID = 4202

    fun show(context: Context, phrase: String, promptIntentFactory: WakePromptIntentFactory?) {
        val intent = Intent(context, RouteActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // 全屏意图：让系统直接把小窗顶出来，而不是只放通知栏。
        // 指向哪个 Activity、带什么 flags 由 UI 层的 WakePromptIntentFactory 决定；
        // requestCode 与 PendingIntent flags 仍与改造前逐项一致。
        val fullScreenPending = promptIntentFactory?.createPromptIntent(context)?.let { promptIntent ->
            PendingIntent.getActivity(
                context,
                NOTIFICATION_ID + 1,
                promptIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val builder = NotificationCompat.Builder(context, WAKE_WORD_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("在")
            .setContentText("听见你叫「$phrase」了")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
        if (fullScreenPending != null) {
            builder.setFullScreenIntent(fullScreenPending, true)
        }
        val notification = builder
            .setContentIntent(pending)
            .build()

        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification) }
    }
}
