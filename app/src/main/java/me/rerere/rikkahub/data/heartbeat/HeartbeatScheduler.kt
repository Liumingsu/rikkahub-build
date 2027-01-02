package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import kotlin.uuid.Uuid

/** 心跳的对外入口（全部要求显式 assistantId）。 */
object HeartbeatScheduler {
    fun start(context: Context, assistantId: Uuid) {
        HeartbeatWorker.ensureScheduled(context, assistantId)
        HeartbeatStore.setEnabled(context, assistantId, true)
    }

    fun stop(context: Context, assistantId: Uuid) {
        HeartbeatStore.setEnabled(context, assistantId, false)
        HeartbeatWorker.cancel(context, assistantId)
    }

    /** 现在立刻弹一条，用来确认链路通不通；返回通知是否真的发出去。 */
    fun triggerNow(context: Context, assistantId: Uuid, name: String): Boolean {
        return HeartbeatNotifier.show(
            context = context,
            assistantId = assistantId,
            title = name.ifBlank { "助手" },
            text = "在呢。刚才想着你。",
        )
    }

    /** 启动时按已存在的助手列表逐个排期；不猜「当前」或「第一个」助手。 */
    fun ensureAllScheduled(context: Context) {
        val settings = runCatching {
            org.koin.core.context.GlobalContext.get()
                .get<me.rerere.rikkahub.data.datastore.SettingsStore>().settingsFlow.value
        }.getOrNull() ?: return
        settings.assistants.forEach { assistant ->
            if (HeartbeatStore.isEnabled(context, assistant.id) ||
                SentinelStore.load(context, assistant.id).masterEnabled
            ) {
                HeartbeatWorker.ensureScheduled(context, assistant.id)
            }
        }
    }
}
