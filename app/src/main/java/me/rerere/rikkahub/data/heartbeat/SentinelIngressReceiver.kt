package me.rerere.rikkahub.data.heartbeat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 外部事件入口（按助手 UUID 校验口令）。
 *
 * 别的程序（Tasker、自动化、脚本）发一条广播，就能把一件事推进来，
 * 让它像自己醒一样收到。口令从设置页对应助手处读取；不猜助手。
 */
class SentinelIngressReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val settings = runCatching {
            org.koin.core.context.GlobalContext.get()
                .get<me.rerere.rikkahub.data.datastore.SettingsStore>().settingsFlow.value
        }.getOrNull() ?: return
        val token = intent.getStringExtra(EXTRA_TOKEN).orEmpty()
        val matched = settings.assistants.firstOrNull {
            val expected = SentinelStore.ingressToken(context, it.id)
            expected.isNotBlank() && token == expected
        }
        if (matched == null) {
            Log.w(TAG, "忽略一条入口事件：口令不对或无匹配助手")
            return
        }
        val assistantId = matched.id
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { matched.name.ifBlank { "助手" } }
        val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().ifBlank { "有件事。" }

        if (HeartbeatTriggers.isOn(context, assistantId, HeartbeatTriggers.INGRESS) &&
            HeartbeatStore.isEnabled(context, assistantId)
        ) {
            HeartbeatTriggers.fire(context, assistantId, HeartbeatTriggers.INGRESS, "$title：$text")
            Log.i(TAG, "入口事件已交给助手 $assistantId：$title / $text")
        } else {
            HeartbeatNotifier.show(context = context, assistantId = assistantId, title = title, text = text)
            SentinelStore.recordWake(context, assistantId, ruleName = "外部事件", text = text)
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
