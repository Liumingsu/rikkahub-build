package me.rerere.rikkahub.data.wake

import android.content.Context
import android.content.Intent

/**
 * 唤醒提示小窗的 Intent 构造契约（依赖倒置：data 定义，ui 实现，service 消费）。
 *
 * 唤醒命中且无法显示悬浮窗时，VoiceWakeService 会经 WakeWordNotifier 发一条带
 * FullScreenIntent 的通知；FullScreenIntent 指向哪个 Activity、使用什么 flags，
 * 属于 UI 层的决定。service 层只依赖本接口，不再 import `ui.*`。
 *
 * 实现应返回与改造前等价的 Intent：组件为唤醒提示 Activity，flags 为
 * `FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TOP`。PendingIntent 的
 * requestCode、`FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE` 以及通知本身仍由
 * WakeWordNotifier 统一负责。若 DI 未提供实现，通知不发 FullScreenIntent，
 * 只保留普通通知与点击进聊天。
 */
fun interface WakePromptIntentFactory {
    /** 构造打开唤醒提示小窗的 Intent，仅用于通知的 FullScreenIntent。 */
    fun createPromptIntent(context: Context): Intent
}
