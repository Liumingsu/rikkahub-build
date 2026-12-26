package me.rerere.rikkahub.data.notice

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * 监听别的应用弹的通知。
 *
 * 只在系统允许（通知使用权）且用户在本机「通知」页打开记录开关、未暂停时才收到东西；
 * 默认关闭状态下一律安静，不采集、不写盘、不外发（也不碰系统通知本身：不点击、不回复、不删除）。
 *
 * 入库前统一交给 [NoticePostFactory]：隐藏疑似验证码、清洗/截断、按 `包名|id|tag` 生成去重键；
 * 同一通知的更新/重复回调、60 秒内同内容的重复通知由 [NoticeStore] 合并成一条；
 * 命中包名屏蔽列表的直接丢弃。清空后查询返回空（由 NoticeStore / NoticeQueryEngine 保证）。
 */
class NoticeListenerService : android.service.notification.NotificationListenerService() {

    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        val n = sbn ?: return
        val ctx = applicationContext

        // 默认关闭 / 已暂停：不采集。旧版本升级后默认也是关的（NoticePrefs 默认 false）。
        if (!NoticePrefs.isCollecting(ctx)) return
        // 自己弹的通知不算，不然会自己喂自己
        if (n.packageName == packageName) return
        if (n.packageName.isBlank()) return
        // 按包名屏蔽（忽略大小写）；命中就不读标题正文
        if (NoticePolicy.isBlocked(n.packageName, NoticePrefs.blockedPackages(ctx))) return

        val extras = n.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE).nonBlankText()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG).nonBlankText()
            ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT).nonBlankText()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT).nonBlankText()
            ?: extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT).nonBlankText()
            ?: ""
        if (title.isBlank() && text.isBlank()) return

        val post = NoticePostFactory.build(
            packageName = n.packageName,
            appLabel = appLabel(ctx, n.packageName),
            rawTitle = title,
            rawText = text,
            at = n.postTime,
            id = n.id,
            tag = n.tag,
            now = System.currentTimeMillis(),
        ) ?: return
        NoticeStore.record(ctx, post)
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

        /** 有些通知 EXTRA_TEXT 是空字符串而不是 null；空串也要继续回退到 BIG_TEXT。 */
        private fun CharSequence?.nonBlankText(): String? = this?.toString()?.takeIf { it.isNotBlank() }
    }
}
