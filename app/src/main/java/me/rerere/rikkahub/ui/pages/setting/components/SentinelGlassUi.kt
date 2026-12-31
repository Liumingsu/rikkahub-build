package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.rikkahub.ui.pages.home.HomeSkin
import me.rerere.rikkahub.ui.pages.home.homeGlassPanel

/**
 * 哨兵页的液态玻璃小件：和首页共用同一份 [HomeSkin] / [HazeState]。
 *
 * 这里只放视觉零件，不改任何业务状态；页面用「分区标题 + 玻璃卡片 + 卡片内条目」分层，
 * 让总开关、规则、主动陪伴和进阶记录一眼分得清。
 */

@Composable
internal fun SentinelSectionLabel(
    title: String,
    skin: HomeSkin,
    modifier: Modifier = Modifier,
    hint: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = skin.gold.copy(alpha = 0.92f),
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.2.sp,
        )
        if (!hint.isNullOrBlank()) {
            Spacer(Modifier.weight(1f))
            Text(
                text = hint,
                color = skin.textTertiary,
                fontSize = 9.5.sp,
                lineHeight = 12.sp,
            )
        }
    }
}

@Composable
internal fun SentinelGlassCard(
    skin: HomeSkin,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .homeGlassPanel(shape = shape, skin = skin, hazeState = hazeState),
        content = content,
    )
}

@Composable
internal fun SentinelGlassDivider(skin: HomeSkin) {
    Box(
        modifier = Modifier
            .padding(horizontal = 14.dp)
            .fillMaxWidth()
            .height(1.dp)
            .background(skin.hairline.copy(alpha = 0.45f)),
    )
}

@Composable
internal fun SentinelGlassIcon(
    icon: ImageVector,
    skin: HomeSkin,
    modifier: Modifier = Modifier,
    tint: Color = skin.gold,
    boxSize: Dp = 34.dp,
    iconSize: Dp = 16.dp,
) {
    val shape = RoundedCornerShape(11.dp)
    Box(
        modifier = modifier
            .size(boxSize)
            .clip(shape)
            .background(skin.pillFill)
            .border(1.dp, skin.hairline.copy(alpha = 0.7f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
internal fun SentinelGlassRow(
    skin: HomeSkin,
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    iconTint: Color = skin.gold,
    onClick: (() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        if (icon != null) {
            SentinelGlassIcon(icon = icon, skin = skin, tint = iconTint)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = skin.textPrimary,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    color = skin.textTertiary,
                    fontSize = 10.5.sp,
                    lineHeight = 14.5.sp,
                )
            }
        }
        if (trailingContent != null) trailingContent()
    }
}

@Composable
internal fun SentinelGlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    skin: HomeSkin,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = skin.gold,
            checkedBorderColor = skin.gold,
            uncheckedThumbColor = skin.textSecondary,
            uncheckedTrackColor = skin.pillFill,
            uncheckedBorderColor = skin.pillBorder,
        ),
    )
}

@Composable
internal fun SentinelStatusPill(
    text: String,
    skin: HomeSkin,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (highlighted) skin.pillFillActive else skin.pillFill)
            .border(1.dp, skin.pillBorder.copy(alpha = 0.65f), shape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (highlighted) skin.gold else skin.textSecondary,
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** 折叠/展开用的小箭头：同一枚图标旋转 90°，不额外引入图标。 */
@Composable
internal fun SentinelChevron(expanded: Boolean, skin: HomeSkin) {
    Icon(
        imageVector = HugeIcons.ArrowRight01,
        contentDescription = if (expanded) "收起" else "展开",
        tint = skin.textTertiary,
        modifier = Modifier
            .size(14.dp)
            .then(
                Modifier.graphicsLayer { rotationZ = if (expanded) 90f else 0f },
            ),
    )
}
