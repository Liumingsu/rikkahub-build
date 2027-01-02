package me.rerere.rikkahub.ui.pages.heartbeat

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.theme.MoonlightTokens

/**
 * 心跳时间线专用令牌：ELO-003 起全部代理到共享 [MoonlightTokens]，
 * 保留原有成员名以兼容既有调用方，不再另写一套紫色；语义色（旧点/循环点）保留。
 */
internal object HeartbeatTimelineTokens {
    val BgTop get() = MoonlightTokens.BgTop
    val BgBottom get() = MoonlightTokens.BgBottom
    val Accent get() = MoonlightTokens.Accent
    val AccentDeep get() = MoonlightTokens.AccentDeep
    val AccentInk get() = MoonlightTokens.AccentInk
    val Ink get() = MoonlightTokens.Ink
    val HeadInk get() = MoonlightTokens.HeadInk
    val CardBg get() = MoonlightTokens.CardBg
    val CardBorder get() = MoonlightTokens.CardBorder
    val Divider get() = MoonlightTokens.SoftBorder
    val PillBg get() = MoonlightTokens.TagBg
    val PillBorder get() = MoonlightTokens.ChipBorder
    val LegacyDotBg = Color(0xFFE8F0EC)
    val LegacyDotInk = Color(0xFF4F6B60)
    val LoopDotBg = Color(0x228B6FCE)
    val ArrowInk get() = MoonlightTokens.AccentInk
}
