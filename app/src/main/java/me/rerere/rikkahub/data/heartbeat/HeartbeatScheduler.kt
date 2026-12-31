package me.rerere.rikkahub.data.heartbeat

import android.content.Context

/**
 * 心跳的对外入口。
 */
object HeartbeatScheduler {
    fun start(context: Context) {
        HeartbeatWorker.ensureScheduled(context)
        HeartbeatStore.setEnabled(context, true)
    }

    fun stop(context: Context) {
        HeartbeatStore.setEnabled(context, false)
    }

    /** 现在立刻弹一条，用来确认链路通不通；返回通知是否真的发出去。 */
    fun triggerNow(context: Context): Boolean {
        return HeartbeatNotifier.show(
            context = context,
            title = "先生",
            text = "在呢。刚才想着你。",
        )
    }
}
