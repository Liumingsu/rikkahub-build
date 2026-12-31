package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.data.home.HOME_DESKTOP_WIDGETS
import me.rerere.rikkahub.data.home.HOME_WIDGET_CATEGORIES
import me.rerere.rikkahub.data.home.HomeLayout
import me.rerere.rikkahub.data.home.HomeWidgetDef
import me.rerere.rikkahub.data.home.WidgetSpan
import me.rerere.rikkahub.data.home.homeGridMetrics
import kotlin.math.roundToInt

/** 预览用的基准列宽：按真实网格 1:1 排版，再整体等比缩到卡片宽度内。 */
private val WIDGET_PREVIEW_CELL = 88.dp

/** 预览里格子之间的间距（与桌面 10.dp 保持一致的观感）。 */
private val WIDGET_PREVIEW_GAP = 10.dp

/**
 * 【添加小组件】全屏选择器（p4）。
 *
 * 列出 8 个液态玻璃小组件：名称 + 一句话说明 + 可选规格；点开一个后显示规格 chips（多规格的）
 * 和「真实比例预览」——直接用 [HomeDesktopWidget] 的 preview 模式绘制，所以预览里的数据、排版与桌面一致。
 * 已在桌面的置灰标「已在桌面」；确认时交给 [HomeDesktopPanel] → [me.rerere.rikkahub.data.home.addHomeWidget]，
 * 没有足够连续空位时 Toast 提示并保持选择器打开，不会覆盖已有内容。
 */
@Composable
internal fun HomeWidgetPicker(
    layout: HomeLayout,
    skin: HomeSkin,
    hazeState: HazeState,
    memoryId: String,
    actions: HomeDesktopActions,
    onDismiss: () -> Unit,
    onConfirm: (String, WidgetSpan) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<String?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var selectedSpan by remember { mutableStateOf<WidgetSpan?>(null) }
    val addedIds = remember(layout.widgets) { layout.widgets.toSet() }
    val tileFraction = layout.tileSize / 100f
    val keyword = query.trim()
    val filtered = remember(keyword, category) {
        HOME_DESKTOP_WIDGETS.filter { def ->
            val inCategory = category == null || def.category == category
            val matches = keyword.isEmpty() ||
                def.title.contains(keyword, ignoreCase = true) ||
                def.hint.contains(keyword, ignoreCase = true) ||
                def.category.contains(keyword, ignoreCase = true)
            inCategory && matches
        }
    }
    val categoryCounts = remember { HOME_DESKTOP_WIDGETS.groupingBy { it.category }.eachCount() }
    val selectedDef = HOME_DESKTOP_WIDGETS.firstOrNull { it.id == selectedId }
    val effectiveSpan = selectedSpan ?: selectedDef?.defaultSpan

    HomePickerDialog(skin = skin, onDismiss = onDismiss) {
        HomePickerTopBar(
            title = "添加小组件",
            subtitle = "选一个小组件和它占的格子 · 放不下会提示，不会盖掉已有内容",
            skin = skin,
            onBack = onDismiss,
        )
        HomePickerSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = "搜小组件，比如 时钟、待办、星盘",
            skin = skin,
            modifier = Modifier
                .padding(horizontal = 14.dp)
                .padding(top = 2.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp)
                .padding(top = 8.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HomeChip(
                text = "全部 ${HOME_DESKTOP_WIDGETS.size}",
                selected = category == null,
                skin = skin,
                onClick = { category = null },
            )
            HOME_WIDGET_CATEGORIES.forEach { cat ->
                HomeChip(
                    text = "$cat ${categoryCounts[cat] ?: 0}",
                    selected = category == cat,
                    skin = skin,
                    onClick = { category = if (category == cat) null else cat },
                )
            }
        }
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (filtered.isEmpty()) {
                item(key = "widget_picker_empty") {
                    HomePickerEmptyHint(text = "没有找到「$keyword」相关的小组件，换个词试试", skin = skin)
                }
            }
            items(items = filtered, key = { "widget_pick_${it.id}" }) { def ->
                val added = def.id in addedIds
                val selected = def.id == selectedId
                HomeWidgetPickCard(
                    def = def,
                    added = added,
                    selected = selected,
                    selectedSpan = if (selected) effectiveSpan else null,
                    tileFraction = tileFraction,
                    skin = skin,
                    hazeState = hazeState,
                    memoryId = memoryId,
                    actions = actions,
                    onSelect = {
                        if (selected) {
                            selectedId = null
                            selectedSpan = null
                        } else {
                            selectedId = def.id
                            selectedSpan = def.defaultSpan
                        }
                    },
                    onSpanChange = { span ->
                        if (def.supports(span)) selectedSpan = span
                    },
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .padding(top = 6.dp, bottom = 10.dp),
        ) {
            if (selectedDef != null && effectiveSpan != null) {
                Text(
                    text = "「${selectedDef.title}」· 占 ${effectiveSpan.label}（${effectiveSpan.cells} 格）",
                    color = skin.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
            }
            HomePickerConfirmButton(
                text = when {
                    selectedDef == null || effectiveSpan == null -> "选择要添加的小组件"
                    else -> "放到桌面 · ${effectiveSpan.label}"
                },
                enabled = selectedDef != null && effectiveSpan != null,
                skin = skin,
                onClick = {
                    val def = selectedDef ?: return@HomePickerConfirmButton
                    onConfirm(def.id, effectiveSpan ?: def.defaultSpan)
                },
            )
        }
    }
}

/** 一张小组件卡：点头部选中/取消；选中后展开规格 chips + 真实比例预览。 */
@Composable
private fun HomeWidgetPickCard(
    def: HomeWidgetDef,
    added: Boolean,
    selected: Boolean,
    selectedSpan: WidgetSpan?,
    tileFraction: Float,
    skin: HomeSkin,
    hazeState: HazeState,
    memoryId: String,
    actions: HomeDesktopActions,
    onSelect: () -> Unit,
    onSpanChange: (WidgetSpan) -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val fill = when {
        selected -> skin.pillFillActive
        added -> skin.pillFill.copy(alpha = 0.55f)
        else -> skin.pillFill
    }
    val borderColor = if (selected) skin.gold.copy(alpha = 0.85f) else skin.pillBorder
    val iconShape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fill)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !added, onClick = onSelect),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(iconShape)
                    .background(def.tint.copy(alpha = if (added) 0.08f else 0.16f))
                    .border(1.dp, def.tint.copy(alpha = if (added) 0.18f else 0.35f), iconShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = def.icon,
                    contentDescription = null,
                    tint = if (added) def.tint.copy(alpha = 0.45f) else def.tint,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = def.title,
                    color = if (added) skin.textTertiary else skin.textPrimary,
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (added) "已在桌面" else def.hint,
                    color = if (added) skin.gold.copy(alpha = 0.8f) else skin.textTertiary,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(skin.pillFill)
                    .border(1.dp, skin.pillBorder, RoundedCornerShape(50))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = def.specLabel,
                    color = skin.gold.copy(alpha = 0.92f),
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (selected) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(skin.gold),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = HugeIcons.Tick01,
                        contentDescription = "已选中",
                        tint = Color(0xFF1E1608),
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        if (selected && !added) {
            val span = selectedSpan ?: def.defaultSpan
            if (def.specs.size > 1) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "尺寸",
                        color = skin.textTertiary,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        modifier = Modifier.padding(start = 2.dp),
                    )
                    def.specs.forEach { spec ->
                        HomeChip(
                            text = spec.label,
                            selected = span == spec,
                            skin = skin,
                            onClick = { onSpanChange(spec) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            HomeWidgetPreview(
                def = def,
                span = span,
                skin = skin,
                hazeState = hazeState,
                memoryId = memoryId,
                actions = actions,
                tileFraction = tileFraction,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "真实比例预览 · 按当前桌面格子比例缩放；放上桌面后按空位自动落座",
                color = skin.textTertiary,
                fontSize = 9.5.sp,
                lineHeight = 13.sp,
            )
        }
    }
}

/**
 * 真实比例预览：用与桌面同一份 [HomeDesktopWidget]（preview = true，不依赖 Haze 附着）
 * 按桌面同一套 [homeGridMetrics] 在「基准列宽 + 当前气泡比例」的虚拟画布上排好，再整体等比缩到卡片宽度内。
 * 所以预览里的 1×1 也是正方形、跨 span 的组件宽高比与放上桌面后一致，不会再用旧版「宽按整列、高按比例」的扁画布。
 */
@Composable
private fun HomeWidgetPreview(
    def: HomeWidgetDef,
    span: WidgetSpan,
    skin: HomeSkin,
    hazeState: HazeState,
    memoryId: String,
    actions: HomeDesktopActions,
    tileFraction: Float,
) {
    // 传「基准列宽 × cols + 间距 × (cols - 1)」作为整行可用宽、columns = cols，解出的列宽正好是 WIDGET_PREVIEW_CELL；
    // 其余（气泡边长 = 列宽 × 比例、列距、行距、跨 span 宽高）全部复用桌面几何。
    val metrics = homeGridMetrics(
        availableWidth = WIDGET_PREVIEW_CELL.value * span.cols + WIDGET_PREVIEW_GAP.value * (span.cols - 1),
        tilePercent = (tileFraction * 100f).roundToInt(),
        spacing = WIDGET_PREVIEW_GAP.value,
        columns = span.cols,
    )
    val naturalWidth = metrics.itemWidth(span.cols)
    val naturalHeight = metrics.itemHeight(span.rows)
    val baseDensity = LocalDensity.current
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val scale = (maxWidth.value / naturalWidth).coerceIn(0.3f, 1f)
        val heightDp = (naturalHeight * scale).dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(heightDp),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density * scale, baseDensity.fontScale),
            ) {
                Box(modifier = Modifier.size(naturalWidth.dp, naturalHeight.dp)) {
                    HomeDesktopWidget(
                        id = def.id,
                        span = span,
                        skin = skin,
                        hazeState = hazeState,
                        memoryId = memoryId,
                        interactive = false,
                        actions = actions,
                        preview = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
