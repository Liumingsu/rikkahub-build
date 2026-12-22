package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Home01

/**
 * 底部 dock 从导航栏安全区往上占的高度：48dp 胶囊 + 8dp 底边距 + 14dp 与内容之间的呼吸。
 * 首页网格的底部 contentPadding 要额外让出这段，滚到底时最后一行和编辑面板才不会被 dock 盖住。
 */
internal val HOME_DOCK_CLEARANCE = 70.dp

/**
 * 主页底部的小玻璃胶囊：只有「主页」和「对话」两枚 20dp 细线图标，每枚各占 48dp 热区。
 * 当前就在主页，所以主页图标用暖金点明位置；胶囊与顶栏同用 [homeGlassPill] 的真实模糊和流动细边。
 * 由调用方叠在根布局底部中央；胶囊外不拦截触摸，系统导航栏安全区在这里自己留。
 */
@Composable
internal fun HomeBottomDock(
    skin: HomeSkin,
    hazeState: HazeState,
    onHomeClick: () -> Unit,
    onChatClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .navigationBarsPadding()
            .padding(bottom = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(48.dp)
                .homeGlassPill(shape = shape, skin = skin, hazeState = hazeState)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HomeDockButton(
                icon = HugeIcons.Home01,
                label = "主页",
                active = true,
                skin = skin,
                onClick = onHomeClick,
            )
            HomeDockButton(
                icon = HugeIcons.BubbleChat,
                label = "对话",
                active = false,
                skin = skin,
                onClick = onChatClick,
            )
        }
    }
}

@Composable
private fun HomeDockButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    skin: HomeSkin,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (active) {
            // 当前页只垫一层 36dp 的半透明玻璃底，靠图标暖金区分；不加常驻描边，不抢内容
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(skin.pillFillActive),
            )
        }
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) skin.gold else skin.pillText,
            modifier = Modifier.size(20.dp),
        )
    }
}
