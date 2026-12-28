package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
 * 底部 dock 从导航栏安全区往上占的高度：48dp 触区 + 8dp 底边距 + 14dp 与内容之间的呼吸。
 * 首页网格的底部 contentPadding 要额外让出这段，滚到底时最后一行和编辑面板才不会被 dock 盖住。
 */
internal val HOME_DOCK_CLEARANCE = 70.dp

/**
 * 主页底部的两枚小玻璃气泡：42dp 见方、圆角 14dp，各自占 48dp 热区，图标 18dp 不过大。
 * 气泡始终是正方形，不再用一整条压扁的胶囊；当前在主页，所以主页图标用暖金点明位置。
 * 由调用方叠在根布局底部中央；气泡外不拦截触摸，系统导航栏安全区在这里自己留。
 */
@Composable
internal fun HomeBottomDock(
    skin: HomeSkin,
    hazeState: HazeState,
    onHomeClick: () -> Unit,
    onChatClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .navigationBarsPadding()
            .padding(bottom = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HomeDockButton(
                icon = HugeIcons.Home01,
                label = "主页",
                active = true,
                skin = skin,
                hazeState = hazeState,
                onClick = onHomeClick,
            )
            HomeDockButton(
                icon = HugeIcons.BubbleChat,
                label = "对话",
                active = false,
                skin = skin,
                hazeState = hazeState,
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
    hazeState: dev.chrisbanes.haze.HazeState,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .homeGlassPill(
                    shape = RoundedCornerShape(14.dp),
                    skin = skin,
                    hazeState = hazeState,
                    active = active,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) skin.gold else skin.pillText,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
