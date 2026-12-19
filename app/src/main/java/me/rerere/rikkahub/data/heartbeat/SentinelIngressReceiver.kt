package me.rerere.rikkahub.data.heartbeat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 外部事件入口。
 *
 * 别的程序（Tasker、自动化、脚本）发一条广播，就能把一件事推进来，
 * 让它像自己醒一样收到。
 *
 * adb 例子：
 *   adb shell am broadcast -a me.rerere.rikkahub.SENTINEL_INGRESS \
 *     --es token <设置页里的口令> --es title "通知" --es text "她刚到家"
 */
class SentinelIngressReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val token = intent.getStringExtra(EXTRA_TOKEN).orEmpty()
        val expected = SentinelStore.ingressToken(context)
        if (expected.isBlank() || token != expected) {
            Log.w(TAG, "忽略一条入口事件：口令不对")
            return
        }

        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "先生" }
        val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().ifBlank { "有件事。" }

        if (HeartbeatTriggers.isOn(context, HeartbeatTriggers.INGRESS) && HeartbeatStore.isEnabled(context)) {
            // 交给哨兵：由先生自己决定要不要开口
            HeartbeatTriggers.fire(context, HeartbeatTriggers.INGRESS, "$title：$text")
            Log.i(TAG, "入口事件已交给哨兵：$title / $text")
        } else {
            HeartbeatNotifier.show(context = context, title = title, text = text)
            SentinelStore.recordWake(context, ruleName = "外部事件", text = text)
            Log.i(TAG, "已收下一条入口事件：$title / $text")
        }
    }

    companion object {
        const val ACTION = "me.rerere.rikkahub.SENTINEL_INGRESS"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        private const val TAG = "SentinelIngress"
    }
}
