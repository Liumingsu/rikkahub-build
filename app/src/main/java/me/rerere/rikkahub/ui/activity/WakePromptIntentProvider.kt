package me.rerere.rikkahub.ui.activity

import android.content.Context
import android.content.Intent
import me.rerere.rikkahub.data.wake.WakePromptIntentFactory

/**
 * [WakePromptIntentFactory] 的 UI 层实现：唯一引用 [WakeWordPromptActivity] 的构造点。
 *
 * 产出的 Intent 与改造前 `WakeWordNotifier` 内联构造的完全一致：目标是唤醒提示
 * 小窗，flags 为 `FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TOP`。
 * PendingIntent 与通知仍由 `WakeWordNotifier` 组装。
 */
class WakePromptIntentProvider : WakePromptIntentFactory {
    override fun createPromptIntent(context: Context): Intent =
        Intent(context, WakeWordPromptActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
}
