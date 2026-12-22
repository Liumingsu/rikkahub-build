package me.rerere.rikkahub.ui.pages.home

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Sun01
import me.rerere.hugeicons.stroke.Undo
import me.rerere.rikkahub.data.home.BACKGROUND_ASSISTANT
import me.rerere.rikkahub.data.home.BACKGROUND_DEFAULT
import me.rerere.rikkahub.data.home.BACKGROUND_IMAGE
import me.rerere.rikkahub.data.home.HOME_APPS_BY_ID
import me.rerere.rikkahub.data.home.HOME_ICON_SIZE_MAX
import me.rerere.rikkahub.data.home.HOME_ICON_SIZE_MIN
import me.rerere.rikkahub.data.home.HOME_THEME_AUTO
import me.rerere.rikkahub.data.home.HOME_THEME_DARK
import me.rerere.rikkahub.data.home.HOME_THEME_LIGHT
import me.rerere.rikkahub.data.home.HOME_TILE_SIZE_MAX
import me.rerere.rikkahub.data.home.HOME_TILE_SIZE_MIN
import me.rerere.rikkahub.data.home.HOME_WIDGETS_BY_ID
import me.rerere.rikkahub.data.home.HomeAddResult
import me.rerere.rikkahub.data.home.HomeLayout
import me.rerere.rikkahub.data.home.addHomeApps
import me.rerere.rikkahub.data.home.addHomeWidget
import kotlin.math.roundToInt

/**
 * 「布置小桌」编辑面板（p4）。
 *
 * 原来的「添加组件」chips 列表已折叠成两个入口：
 * - 【添加应用】打开 [HomeAppPicker]：从 34 个 Elowen 应用里多选，1×1 图标卡入桌；
 * - 【添加小组件】打开 [HomeWidgetPicker]：8 种小组件、真实比例预览 + 规格选择，按占位大小入桌。
 * 其余「首页外观 / 图标大小 / 气泡大小 / 首页背景」与旧版完全一致，仍随页面一起滚动、随编辑态收起。
 * 两个选择器都是全屏 Dialog，同一时间只会开一个，也不会和面板叠成两层。
 */
@Composable
internal fun HomeDesktopPanel(
    layout: HomeLayout,
    skin: HomeSkin,
    hazeState: HazeState,
    memoryId: String,
    actions: HomeDesktopActions,
    onLayoutChange: (HomeLayout) -> Unit,
    onAdded: (List<String>) -> Unit,
    onBackgroundDefault: () -> Unit,
    onBackgroundAssistant: () -> Unit,
    onThemeMode: (String) -> Unit,
    onIconSize: (Int) -> Unit,
    onTileSize: (Int) -> Unit,
    onPickBackground: () -> Unit,
    onReset: () -> Unit,
    onClearBackground: () -> Unit,
) {
    val context = LocalContext.current
    var picker by remember { mutableStateOf(HomePicker.None) }
    val appCount = remember(layout.widgets) { layout.widgets.count { it in HOME_APPS_BY_ID } }
    val widgetCount = remember(layout.widgets) { layout.widgets.count { it in HOME_WIDGETS_BY_ID } }
    val shape = RoundedCornerShape(28.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .homeGlassPanel(shape = shape, skin = skin, hazeState = hazeState)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "布置小桌",
                    color = skin.textPrimary,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "长按条目拖到任意空位；多格小组件按整块占位，压住同尺寸的会互换、压住别的会就近让位；点 × 收起。",
                    color = skin.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            HomeChip(text = "恢复默认", icon = HugeIcons.Undo, skin = skin, onClick = onReset)
        }

        Spacer(Modifier.height(18.dp))
        HomePanelLabel(text = "添点东西到桌面", skin = skin)
        Spacer(Modifier.height(9.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HomeAddEntry(
                title = "添加应用",
                subtitle = "1×1 图标卡 · 已有 $appCount 个",
                icon = HugeIcons.GridView,
                skin = skin,
                onClick = { picker = HomePicker.Apps },
                modifier = Modifier.weight(1f),
            )
            HomeAddEntry(
                title = "添加小组件",
                subtitle = "按尺寸占格 · 已有 $widgetCount 个",
                icon = HugeIcons.Sparkles,
                skin = skin,
                onClick = { picker = HomePicker.Widgets },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "应用是 1×1 小图标卡；小组件有 4×4、4×2、2×4、2×2、2×1、1×2 这些尺寸，会按自己的格子数找空位，放不下会提示，不会盖掉已有内容。",
            color = skin.textTertiary,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
        )

        Spacer(Modifier.height(18.dp))
        HomePanelLabel(text = "首页外观", skin = skin)
        Spacer(Modifier.height(9.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeChip(
                text = "跟随主题",
                icon = HugeIcons.Sparkles,
                selected = layout.themeMode == HOME_THEME_AUTO,
                skin = skin,
                onClick = { onThemeMode(HOME_THEME_AUTO) },
            )
            HomeChip(
                text = "浅色",
                icon = HugeIcons.Sun01,
                selected = layout.themeMode == HOME_THEME_LIGHT,
                skin = skin,
                onClick = { onThemeMode(HOME_THEME_LIGHT) },
            )
            HomeChip(
                text = "深色",
                icon = HugeIcons.Moon02,
                selected = layout.themeMode == HOME_THEME_DARK,
                skin = skin,
                onClick = { onThemeMode(HOME_THEME_DARK) },
            )
        }

        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            HomePanelLabel(text = "图标大小", skin = skin)
            Spacer(Modifier.weight(1f))
            Text(
                text = "${layout.iconSize} dp",
                color = skin.textSecondary,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
        }
        Spacer(Modifier.height(2.dp))
        Slider(
            value = layout.iconSize.toFloat(),
            onValueChange = { onIconSize(it.roundToInt()) },
            valueRange = HOME_ICON_SIZE_MIN.toFloat()..HOME_ICON_SIZE_MAX.toFloat(),
            steps = HOME_ICON_SIZE_MAX - HOME_ICON_SIZE_MIN - 1,
            colors = SliderDefaults.colors(
                thumbColor = skin.gold,
                activeTrackColor = skin.gold.copy(alpha = 0.85f),
                inactiveTrackColor = skin.hairline,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            HomePanelLabel(text = "气泡大小", skin = skin)
            Spacer(Modifier.weight(1f))
            Text(
                text = "${layout.tileSize}%",
                color = skin.textSecondary,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
        }
        Spacer(Modifier.height(2.dp))
        Slider(
            value = layout.tileSize.toFloat(),
            onValueChange = { onTileSize(it.roundToInt()) },
            valueRange = HOME_TILE_SIZE_MIN.toFloat()..HOME_TILE_SIZE_MAX.toFloat(),
            steps = HOME_TILE_SIZE_MAX - HOME_TILE_SIZE_MIN - 1,
            colors = SliderDefaults.colors(
                thumbColor = skin.gold,
                activeTrackColor = skin.gold.copy(alpha = 0.85f),
                inactiveTrackColor = skin.hairline,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(18.dp))
        HomePanelLabel(text = "首页背景", skin = skin)
        Spacer(Modifier.height(9.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeChip(
                text = "一滴泪",
                icon = HugeIcons.Sparkles,
                selected = layout.backgroundMode == BACKGROUND_DEFAULT,
                skin = skin,
                onClick = onBackgroundDefault,
            )
            HomeChip(
                text = "跟随对话",
                icon = HugeIcons.BubbleChat,
                selected = layout.backgroundMode == BACKGROUND_ASSISTANT,
                skin = skin,
                onClick = onBackgroundAssistant,
            )
            HomeChip(
                text = "从相册选",
                icon = HugeIcons.Image01,
                selected = layout.backgroundMode == BACKGROUND_IMAGE,
                skin = skin,
                onClick = onPickBackground,
            )
            if (layout.backgroundMode != BACKGROUND_DEFAULT) {
                HomeChip(
                    text = "清除自定义",
                    icon = HugeIcons.Cancel01,
                    skin = skin,
                    onClick = onClearBackground,
                )
            }
        }
    }

    when (picker) {
        HomePicker.None -> Unit
        HomePicker.Apps -> HomeAppPicker(
            layout = layout,
            skin = skin,
            onDismiss = { picker = HomePicker.None },
            onConfirm = { ids ->
                when (val result = addHomeApps(layout, ids)) {
                    is HomeAddResult.Success -> {
                        picker = HomePicker.None
                        onLayoutChange(result.layout)
                        onAdded(result.addedIds)
                    }
                    is HomeAddResult.Failure -> {
                        Toast.makeText(context, result.message, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
        HomePicker.Widgets -> HomeWidgetPicker(
            layout = layout,
            skin = skin,
            hazeState = hazeState,
            memoryId = memoryId,
            actions = actions,
            onDismiss = { picker = HomePicker.None },
            onConfirm = { widgetId, span ->
                when (val result = addHomeWidget(layout, widgetId, span)) {
                    is HomeAddResult.Success -> {
                        picker = HomePicker.None
                        onLayoutChange(result.layout)
                        onAdded(result.addedIds)
                    }
                    is HomeAddResult.Failure -> {
                        Toast.makeText(context, result.message, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }
}

private enum class HomePicker { None, Apps, Widgets }

/** 编辑面板里的两个添加入口卡片：图标 + 标题 + 一行说明 + 右上角加号。 */
@Composable
private fun HomeAddEntry(
    title: String,
    subtitle: String,
    icon: ImageVector,
    skin: HomeSkin,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(skin.pillFill)
            .border(1.dp, skin.pillBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(skin.pillFillActive.copy(alpha = 0.9f))
                    .border(1.dp, skin.gold.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = skin.gold,
                    modifier = Modifier.size(15.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Icon(
                imageVector = HugeIcons.Add01,
                contentDescription = null,
                tint = skin.pillText.copy(alpha = 0.72f),
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.height(9.dp))
        Text(
            text = title,
            color = skin.textPrimary,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.5.sp,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            color = skin.textTertiary,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 面板分会话标题：金色小圆点 + 字距放宽的金色小标（沿用旧版样式）。 */
@Composable
internal fun HomePanelLabel(text: String, skin: HomeSkin) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(skin.gold.copy(alpha = 0.85f)),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = skin.gold.copy(alpha = 0.92f),
            fontSize = 11.sp,
            lineHeight = 14.sp,
            letterSpacing = 1.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * 液态玻璃胶囊 chip（沿用旧版样式）：外圈至少 48dp 热区，视觉仍是小胶囊。
 * 编辑面板和两个选择器里的筛选 chip 共用这一份。
 */
@Composable
internal fun HomeChip(
    text: String,
    skin: HomeSkin,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    selected: Boolean = false,
) {
    val shape = RoundedCornerShape(50)
    val fill = if (selected) skin.pillFillActive else skin.pillFill
    val borderColor = if (selected) skin.gold.copy(alpha = 0.62f) else skin.pillBorder
    val contentColor = if (selected) skin.pillTextActive else skin.pillText
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .background(fill, shape)
                .border(1.dp, borderColor, shape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = 0.88f),
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = text,
                color = contentColor,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                letterSpacing = 0.4.sp,
                maxLines = 1,
            )
        }
    }
}
