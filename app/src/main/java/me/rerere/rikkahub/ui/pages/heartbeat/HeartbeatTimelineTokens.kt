package me.rerere.rikkahub.ui.pages.heartbeat

import androidx.compose.ui.graphics.Color

/**
 * 心跳时间线专用「白色 + 月光紫」只读令牌，色值与 MemoryCloudPage.kt 对齐。
 * 在系统浅色/深色下均固定使用本组色彩，不修改记忆库原令牌。
 */
internal object HeartbeatTimelineTokens {
    val BgTop = Color(0xFFF7F3FB)
    val BgBottom = Color(0xFFEFE9F8)
    val Accent = Color(0xFF8B6FCE)
    val AccentDeep = Color(0xFF7A5FC0)
    val AccentInk = Color(0xFF6B53A8)
    val Ink = Color(0xFF2F2742)
    val HeadInk = Color(0xFF3A2F52)
    val CardBg = Color(0xEBFFFFFF)
    val CardBorder = Color(0x298B6FCE)
    val Divider = Color(0x248B6FCE)
    val PillBg = Color(0x1A8B6FCE)
    val PillBorder = Color(0x388B6FCE)
    val LegacyDotBg = Color(0xFFE8F0EC)
    val LegacyDotInk = Color(0xFF4F6B60)
    val LoopDotBg = Color(0x228B6FCE)
    val ArrowInk = Color(0xFF6B53A8)
}
