package me.rerere.rikkahub.ui.pages.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.HazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.rikkahub.data.home.HOME_APPS_BY_ID
import me.rerere.rikkahub.data.home.HOME_GRID_COLUMNS
import me.rerere.rikkahub.data.home.HOME_GRID_EXTRA_ROWS
import me.rerere.rikkahub.data.home.HOME_GRID_MAX_ROWS
import me.rerere.rikkahub.data.home.HOME_WIDGETS_BY_ID
import me.rerere.rikkahub.data.home.HomeLayout
import me.rerere.rikkahub.data.home.WidgetSpan
import me.rerere.rikkahub.data.home.clampHomeAnchor
import me.rerere.rikkahub.data.home.gridItems
import me.rerere.rikkahub.data.home.homeGridMetrics
import me.rerere.rikkahub.data.home.withHomeItemMoved
import kotlin.math.roundToInt

/** 首页 4 列网格间距（与旧 LazyVerticalGrid 的 spacedBy(10.dp) 一致）。 */
internal val HOME_DESKTOP_SPACING = 10.dp

/** 1×1 应用格子的圆角；小组件按 span 走 [homeWidgetShape]。 */
internal val HOME_APP_SHAPE = RoundedCornerShape(18.dp)

/**
 * 首页桌面：自己管理 4 列网格（应用 1×1 + 小组件按 span 跨格）。
 *
 * 为什么不用 LazyVerticalGrid：它的 GridItemSpan 只能跨列、不能跨行，2×4 / 4×4 这类竖向小组件摆不出来。
 * 这里用普通 Column + verticalScroll 承载「头部 + 网格 + 编辑面板」，网格里每个条目绝对定位：
 * 几何统一由 [homeGridMetrics] 计算：列宽 = (可用宽 − 3 × 间距) / 4，1×1 气泡是边长 = 列宽 × 气泡比例的正方形，
 * 在列内水平居中；x = col × (列宽 + 间距) + 内缩，y = row × (气泡边长 + 间距)。
 * 小组件按 span 以同一块正方形为最小单元铺开：宽 = (cols − 1) × 列距 + 气泡边长，高 = (rows − 1) × 行距 + 气泡边长。
 * 调小「气泡大小」时气泡宽高同比缩小，行距随之收紧；列宽不变，所以 1×1 始终是正方形，不会横向拉宽。
 *
 * 拖动：长按后本体用 graphicsLayer 跟手（不离开组合，手势协程不会被取消），原格留空；
 * 落点按 span 画一整块金色描边 ghost（位置与尺寸和条目真正落下后完全一致）；松手交给 [withHomeItemMoved]：
 * 空位直接放、压住恰好一个同尺寸条目就互换、其余情况让被压的条目就近让位，让不开就整次回退。
 * 编辑态的空位占位、右上角删除徽标、刚添加/换尺寸后的金色描边高亮都在这里统一画。
 *
 * [header] 固定放在最上面（HomeHeader），[footer] 只在编辑态出现（布置小桌面板）；
 * 滚动由 [scrollState] 交给页面持有，方便底部 dock 的「回主页」滚回顶部。
 */
@Composable
internal fun HomeDesktopBoard(
    layout: HomeLayout,
    editing: Boolean,
    skin: HomeSkin,
    hazeState: HazeState,
    memoryId: String,
    actions: HomeDesktopActions,
    scrollState: ScrollState,
    highlightId: String?,
    contentPadding: PaddingValues,
    onLayoutChange: (HomeLayout) -> Unit,
    onRemoveItem: (String) -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    footer: @Composable () -> Unit = {},
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    // 一次拖动会话：只有跟手浮层 / 落点高亮读 offset、targetCell，其余部分不随手指移动重组
    var dragSession by remember { mutableStateOf<HomeDragSession?>(null) }
    // 编辑态被收起/切换时放弃残留的拖动会话：正常情况下 pointerInput 离开组合会回调 onDragCancel，这里兜底
    LaunchedEffect(editing) { dragSession = null }
    val items = remember(layout.widgets, layout.positions, layout.spans) { layout.gridItems() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(contentPadding),
    ) {
        header()
        Spacer(Modifier.height(if (editing) 12.dp else 16.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 列宽只由可用宽决定；气泡边长 = 列宽 × tileSize%（正方形），行距 = 气泡边长 + 间距。
            // 「气泡大小」调小时气泡宽高同比缩小、整行收紧；列宽不变，1×1 气泡在列内水平居中，不再被拉成扁矩形。
            val metrics = homeGridMetrics(
                availableWidth = maxWidth.value,
                tilePercent = layout.tileSize,
                spacing = HOME_DESKTOP_SPACING.value,
            )
            val stepXPx = with(density) { metrics.stepX.dp.toPx() }
            val stepYPx = with(density) { metrics.stepY.dp.toPx() }
            val occupiedRows = items.maxOfOrNull { it.endRow } ?: 0
            val boardRows = (occupiedRows + if (editing) HOME_GRID_EXTRA_ROWS else 0)
                .coerceAtLeast(1)
                .coerceAtMost(HOME_GRID_MAX_ROWS)
            val gridHeight = metrics.gridHeight(boardRows)
            val active = dragSession
            val dragTarget = active
                ?.takeIf { it.targetCell != it.fromCell }
                ?.let { session -> items.firstOrNull { it.id == session.id } }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(gridHeight.dp),
            ) {
                // 1) 编辑态空位占位：只画没有任何条目覆盖的格子（多格组件盖住的格子不再露底）。
                //    占位框与 1×1 气泡同位置同尺寸（内缩 4dp 做描边留白），所以也是圆角正方形。
                if (editing) {
                    for (r in 0 until boardRows) {
                        for (c in 0 until HOME_GRID_COLUMNS) {
                            val covered = items.any { it.col <= c && c < it.endCol && it.row <= r && r < it.endRow }
                            if (!covered) {
                                Box(
                                    modifier = Modifier
                                        .offset(x = metrics.itemX(c).dp, y = metrics.itemY(r).dp)
                                        .size(metrics.tile.dp)
                                        .padding(4.dp)
                                        .clip(HOME_APP_SHAPE)
                                        .background(skin.tileFillTop.copy(alpha = 0.25f))
                                        .border(1.dp, skin.hairline, HOME_APP_SHAPE),
                                )
                            }
                        }
                    }
                }

                // 2) 落点提示：按被拖条目的 span 画一整块淡金描边（旧版是逐格高亮，多格组件用整块更准确）；
                //    位置与宽高直接用该条目落下后的几何，1×1 是正方形、小组件与真实占位完全重合。
                if (dragTarget != null && active != null) {
                    val targetCol = active.targetCell % HOME_GRID_COLUMNS
                    val targetRow = active.targetCell / HOME_GRID_COLUMNS
                    val targetShape = homeItemShape(dragTarget.id, dragTarget.cols, dragTarget.rows)
                    Box(
                        modifier = Modifier
                            .offset(x = metrics.itemX(targetCol).dp, y = metrics.itemY(targetRow).dp)
                            .size(
                                width = metrics.itemWidth(dragTarget.cols).dp,
                                height = metrics.itemHeight(dragTarget.rows).dp,
                            )
                            .zIndex(1f)
                            .clip(targetShape)
                            .background(skin.gold.copy(alpha = 0.12f))
                            .border(1.5.dp, skin.gold.copy(alpha = 0.9f), targetShape),
                    )
                }

                // 3) 桌面上的应用与小组件
                items.forEach { item ->
                    val isDragging = active?.id == item.id
                    val isWidget = item.id in HOME_WIDGETS_BY_ID
                    val shape = homeItemShape(item.id, item.cols, item.rows)
                    val highlight by animateFloatAsState(
                        targetValue = if (highlightId != null && highlightId == item.id) 1f else 0f,
                        animationSpec = tween(durationMillis = 450),
                        label = "homeItemHighlight",
                    )
                    // 检测器挂在 tile 内部（clickable 之后）：clickable 消费按下事件也不影响这里收到事件。
                    // layout / boardRows 变了下一次手势用新的值；拖动期间 layout 不变，协程不会被重启。
                    val dragModifier = Modifier.pointerInput(item.id, boardRows, stepXPx, stepYPx, layout, editing) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                dragSession = HomeDragSession(
                                    id = item.id,
                                    fromCell = item.anchor,
                                    targetCell = item.anchor,
                                )
                                haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            },
                            onDrag = { change, dragAmount ->
                                val current = dragSession?.takeIf { it.id == item.id }
                                    ?: return@detectDragGesturesAfterLongPress
                                change.consume()
                                current.offset = current.offset + dragAmount
                                val next = clampHomeAnchor(
                                    layout = layout,
                                    id = item.id,
                                    rawCol = item.col + (current.offset.x / stepXPx).roundToInt(),
                                    rawRow = item.row + (current.offset.y / stepYPx).roundToInt(),
                                    maxRows = boardRows,
                                )
                                if (next != current.targetCell) current.targetCell = next
                            },
                            onDragEnd = {
                                val current = dragSession?.takeIf { it.id == item.id }
                                if (current != null) {
                                    dragSession = null
                                    haptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                    if (current.targetCell != current.fromCell) {
                                        val moved = withHomeItemMoved(layout, item.id, current.targetCell, boardRows)
                                        if (moved != layout) onLayoutChange(moved)
                                    }
                                }
                            },
                            onDragCancel = {
                                // 手指没移动就松开、或手势被别处接管：放弃这一次拖动，位置保持不动
                                if (dragSession?.id == item.id) dragSession = null
                            },
                        )
                    }

                    Box(
                        modifier = Modifier
                            .offset(x = metrics.itemX(item.col).dp, y = metrics.itemY(item.row).dp)
                            .size(
                                width = metrics.itemWidth(item.cols).dp,
                                height = metrics.itemHeight(item.rows).dp,
                            )
                            .zIndex(if (isDragging) 2f else 0f)
                            .graphicsLayer {
                                if (isDragging && active != null) {
                                    translationX = active.offset.x
                                    translationY = active.offset.y
                                    scaleX = 1.04f
                                    scaleY = 1.04f
                                    alpha = 0.97f
                                }
                            },
                    ) {
                        if (isWidget) {
                            HomeDesktopWidget(
                                id = item.id,
                                span = WidgetSpan(item.cols, item.rows),
                                skin = skin,
                                hazeState = hazeState,
                                memoryId = memoryId,
                                interactive = !editing,
                                actions = actions,
                                modifier = Modifier.fillMaxSize(),
                                dragModifier = dragModifier,
                            )
                        } else {
                            HomeAppTile(
                                id = item.id,
                                iconSize = layout.iconSize.dp,
                                editing = editing,
                                skin = skin,
                                hazeState = hazeState,
                                dragModifier = dragModifier,
                                onOpen = { actions.openApp(item.id) },
                            )
                        }

                        // 编辑态删除：右上角 48dp 热区 + 22dp 圆形徽标（沿用旧版样式与尺寸）
                        if (editing) {
                            val title = HOME_WIDGETS_BY_ID[item.id]?.title ?: HOME_APPS_BY_ID[item.id]?.title ?: item.id
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable { onRemoveItem(item.id) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(skin.badgeFill)
                                        .border(1.dp, skin.pillBorder, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = HugeIcons.Cancel01,
                                        contentDescription = "收起$title",
                                        tint = skin.badgeIcon,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }

                        // 刚添加 / 刚换尺寸的条目：金色描边淡出，提示「放这里了」
                        if (highlight > 0.01f) {
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .clip(shape)
                                    .border(2.dp, skin.gold.copy(alpha = 0.85f * highlight), shape),
                            )
                        }
                    }
                }
            }
        }
        if (editing) {
            Spacer(Modifier.height(14.dp))
            footer()
        }
    }
}

/** 条目外形：小组件按 span 走 [homeWidgetShape]；1×1 应用恒用 [HOME_APP_SHAPE]（正方形玻璃小格）。 */
private fun homeItemShape(id: String, cols: Int, rows: Int): Shape =
    if (id in HOME_WIDGETS_BY_ID) homeWidgetShape(WidgetSpan(cols, rows)) else HOME_APP_SHAPE

/**
 * 1×1 应用图标卡：沿用旧 HomeWidgetTile 的玻璃小格（图标 + 名称），
 * 只是数据从旧的 WIDGET_CATALOG 换成了「应用」目录 [HOME_APPS_BY_ID]。
 * 父容器在网格里就是正方形（宽高都 = 气泡边长），这里 fillMaxSize 铺满即可，不在内部再做任何比例缩放。
 */
@Composable
private fun HomeAppTile(
    id: String,
    iconSize: Dp,
    editing: Boolean,
    skin: HomeSkin,
    hazeState: HazeState,
    dragModifier: Modifier,
    onOpen: () -> Unit,
) {
    val def = HOME_APPS_BY_ID[id] ?: return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .homeGlassTile(shape = HOME_APP_SHAPE, skin = skin, hazeState = hazeState)
            .clickable { if (!editing) onOpen() }
            .then(dragModifier)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = def.icon,
                contentDescription = "${def.title}：${def.hint}",
                tint = skin.tileIcon,
                modifier = Modifier.size(iconSize),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = def.title,
                color = skin.tileLabel,
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                letterSpacing = 0.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

/**
 * 一次拖拽会话。offset / targetCell 是会话内的 State：
 * 只有跟手条目和落点高亮会读它们，其他条目与首页其余部分不受手指移动影响。
 */
private class HomeDragSession(
    val id: String,
    val fromCell: Int,
    targetCell: Int,
) {
    var offset by mutableStateOf(Offset.Zero)
    var targetCell by mutableStateOf(targetCell)
}
