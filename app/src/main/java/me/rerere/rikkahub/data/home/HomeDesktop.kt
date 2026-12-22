package me.rerere.rikkahub.data.home

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * 桌面小组件占的格子数：宽 [cols] 列 × 高 [rows] 行（首页网格固定 4 列）。
 * 写成 2×4 就是宽 2 列、高 4 行；4×2 就是横跨整行、高 2 行。
 */
@Serializable
data class WidgetSpan(val cols: Int = 1, val rows: Int = 1) {
    val cells: Int get() = cols * rows
    val label: String get() = "${cols}×${rows}"
}

/**
 * 首页桌面网格的纯几何（单位 dp，只做算术，不依赖 Android / Compose），桌面与小组件预览共用同一套公式。
 *
 * - 列宽 [cellWidth]：整行可用宽扣掉列间距后四等分；列距 [stepX] = 列宽 + 间距，列宽不随气泡大小变化。
 * - 玻璃气泡是边长 [tile] = 列宽 × tilePercent% 的圆角正方形：1×1 应用在列内水平居中，左右各缩 [insetX]。
 * - 行距 [stepY] = 气泡边长 + 间距：气泡调小后行高随之收紧（与旧版 LazyVerticalGrid 的行高行为一致）。
 * - 任何条目（1×1 应用或 cols×rows 小组件）的最小单元都是这块正方形：左上角 = ([itemX], [itemY])，
 *   宽 = [itemWidth]，高 = [itemHeight]。相邻条目的水平/垂直间距与 span 无关，跨格不会重叠；
 *   条目的布局框就是它的可见热区，不再出现「按格高画、按格宽拉」的扁矩形。
 */
data class HomeGridMetrics(
    /** 1 列的列宽（不随气泡比例缩小）。 */
    val cellWidth: Float,
    /** 格子间距（列与列、行与行之间的额外留白）。 */
    val spacing: Float,
    /** 1×1 玻璃气泡的边长（正方形）。 */
    val tile: Float,
) {
    /** 列距：相邻两列左上角的 x 差。 */
    val stepX: Float get() = cellWidth + spacing

    /** 行距：相邻两行左上角的 y 差；随气泡边长变化，所以调小气泡后整行收紧。 */
    val stepY: Float get() = tile + spacing

    /** 水平内缩：气泡比列窄，在列内居中；列距 − 气泡边长 = 间距 + 2 × 内缩。 */
    val insetX: Float get() = (cellWidth - tile) / 2f

    /** 条目左上角 x：锚定第 [col] 列；1×1 气泡在该列内居中，跨列条目左缘与首列气泡对齐。 */
    fun itemX(col: Int): Float = col * stepX + insetX

    /** 条目左上角 y：锚定第 [row] 行。 */
    fun itemY(row: Int): Float = row * stepY

    /** 跨 [cols] 列的条目宽度：首列气泡左缘到末列气泡右缘。 */
    fun itemWidth(cols: Int): Float = (cols - 1).coerceAtLeast(0) * stepX + tile

    /** 跨 [rows] 行的条目高度：首行气泡上缘到末行气泡下缘。 */
    fun itemHeight(rows: Int): Float = (rows - 1).coerceAtLeast(0) * stepY + tile

    /** [rows] 行网格的总高度（最后一行紧贴底部，不再额外留一行间距）。 */
    fun gridHeight(rows: Int): Float = (rows - 1).coerceAtLeast(0) * stepY + tile
}

/** 网格列宽下限（dp）：极窄窗口/分屏下也保证列宽可计算，沿用旧实现的 24dp。 */
const val HOME_GRID_MIN_CELL_WIDTH = 24f

/**
 * 按整行可用宽 [availableWidth]、气泡比例 [tilePercent]（整数百分比）与 [spacing] 算网格几何。
 *
 * 默认 4 列；[tilePercent] 超出 [HOME_TILE_SIZE_MIN]..[HOME_TILE_SIZE_MAX] 时按边界钳制，
 * 因此「气泡大小」滑杆只会在正方形大小之间变化，不会出现非正方形或负尺寸。
 * 小组件预览传「基准列宽 × cols + 间距 × (cols - 1)」作为可用宽、columns = cols，
 * 解出的列宽正好是基准列宽，后续全部公式与桌面一致。
 */
fun homeGridMetrics(
    availableWidth: Float,
    tilePercent: Int,
    spacing: Float,
    columns: Int = HOME_GRID_COLUMNS,
    minCellWidth: Float = HOME_GRID_MIN_CELL_WIDTH,
): HomeGridMetrics {
    val safeColumns = columns.coerceAtLeast(1)
    val cellWidth = ((availableWidth - spacing * (safeColumns - 1)) / safeColumns).coerceAtLeast(minCellWidth)
    val percent = tilePercent.coerceIn(HOME_TILE_SIZE_MIN, HOME_TILE_SIZE_MAX)
    return HomeGridMetrics(
        cellWidth = cellWidth,
        spacing = spacing,
        tile = cellWidth * percent / 100f,
    )
}

/** 清洗后落在网格上的一个条目：应用 1×1，小组件按 span 占多格。 */
data class HomeGridItem(
    val id: String,
    val col: Int,
    val row: Int,
    val cols: Int,
    val rows: Int,
) {
    /** 左上角格子的序号：row * 4 + col（和旧 positions 的含义一致）。 */
    val anchor: Int get() = row * HOME_GRID_COLUMNS + col
    val endCol: Int get() = col + cols
    val endRow: Int get() = row + rows

    fun overlaps(col: Int, row: Int, cols: Int, rows: Int): Boolean =
        this.col < col + cols && col < endCol && this.row < row + rows && row < endRow
}

/** 这个条目占多大：1×1 应用恒为 1×1；小组件读 spans，缺省或非法时退回它的默认规格。 */
fun HomeLayout.spanOf(id: String): WidgetSpan {
    val def = HOME_WIDGETS_BY_ID[id] ?: return WidgetSpan(1, 1)
    return spans[id]?.takeIf { def.supports(it) } ?: def.defaultSpan
}

/**
 * 把 layout 解析成一一对应、互不重叠、不出界的网格条目（按 widgets 顺序）。
 *
 * - 重复 id 只留第一个；未知 id（应用与小组件里都没有）丢弃；
 * - 旧版 JSON 没有 spans：应用仍是 1×1，小组件（新数据才会有）用默认规格；
 * - 有合法锚点且没有被别人占就先按锚点摆；越界或冲突的按行优先找第一个放得下的空位；
 * - 实在放不下的条目不会摆到网格里；保存时 [sanitizeDesktopLayout] 会把它从 widgets 里清掉。
 */
fun HomeLayout.gridItems(): List<HomeGridItem> {
    val placed = ArrayList<HomeGridItem>(widgets.size)
    val seen = HashSet<String>(widgets.size)
    for (id in widgets) {
        if (!seen.add(id)) continue
        val def = HOME_WIDGETS_BY_ID[id]
        val span = if (def == null) WidgetSpan(1, 1) else (spans[id]?.takeIf { def.supports(it) } ?: def.defaultSpan)
        val cols = span.cols.coerceIn(1, HOME_GRID_COLUMNS)
        val rows = span.rows.coerceIn(1, HOME_GRID_MAX_ROWS)
        val anchor = positions[id]
        val hasAnchor = anchor != null && anchor >= 0
        val rawCol = if (hasAnchor) anchor!! % HOME_GRID_COLUMNS else 0
        val rawRow = if (hasAnchor) anchor!! / HOME_GRID_COLUMNS else -1
        val col = rawCol.coerceIn(0, HOME_GRID_COLUMNS - cols)
        val rowFits = rawRow in 0..(HOME_GRID_MAX_ROWS - rows)
        if (hasAnchor && rowFits && isAreaFree(placed, col, rawRow, cols, rows)) {
            placed += HomeGridItem(id, col, rawRow, cols, rows)
        } else {
            val spot = firstFreeSpot(placed, cols, rows)
            if (spot != null) placed += HomeGridItem(id, spot.first, spot.second, cols, rows)
        }
    }
    return placed
}

/** 新用户 / 「恢复默认」用的桌面：仍是原来那六个 1×1 应用，不塞额外小组件。 */
fun defaultDesktopLayout(): HomeLayout = sanitizeDesktopLayout(HomeLayout(widgets = DEFAULT_DESKTOP_APPS))

/**
 * 清洗布局：丢弃未知项与重复项、把越界/重叠的条目补到最近的空位、span 归一、数值范围纠偏、写上最新 schemaVersion。
 * 读档后与每次改动后都可以安全调用；对已经干净的布局是幂等的。
 */
fun sanitizeDesktopLayout(layout: HomeLayout): HomeLayout {
    val items = layout.gridItems()
    val positions = LinkedHashMap<String, Int>(items.size)
    val spans = LinkedHashMap<String, WidgetSpan>()
    for (item in items) {
        positions[item.id] = item.anchor
        if (item.id in HOME_WIDGETS_BY_ID) spans[item.id] = WidgetSpan(item.cols, item.rows)
    }
    val backgroundMode = layout.backgroundMode.takeIf {
        it == BACKGROUND_DEFAULT || it == BACKGROUND_IMAGE || it == BACKGROUND_ASSISTANT
    } ?: BACKGROUND_DEFAULT
    val themeMode = layout.themeMode.takeIf {
        it == HOME_THEME_AUTO || it == HOME_THEME_LIGHT || it == HOME_THEME_DARK
    } ?: HOME_THEME_AUTO
    return layout.copy(
        widgets = items.map { it.id },
        positions = positions,
        spans = spans,
        backgroundMode = backgroundMode,
        backgroundPath = layout.backgroundPath.takeIf { backgroundMode == BACKGROUND_IMAGE },
        themeMode = themeMode,
        iconSize = layout.iconSize.coerceIn(HOME_ICON_SIZE_MIN, HOME_ICON_SIZE_MAX),
        tileSize = layout.tileSize.coerceIn(HOME_TILE_SIZE_MIN, HOME_TILE_SIZE_MAX),
        schemaVersion = HOME_LAYOUT_SCHEMA_VERSION,
    )
}

/** 添加应用 / 小组件的结果：成功带回新布局与新增的 id；失败带一句能直接展示给用户的话。 */
sealed interface HomeAddResult {
    data class Success(val layout: HomeLayout, val addedIds: List<String>) : HomeAddResult
    data class Failure(val message: String, val missingCells: Int = 0) : HomeAddResult
}

/**
 * 把选中的应用（1×1）加入桌面：逐个行优先找空位；只要有一个放不下就整单不写（不半途覆盖已有内容），
 * 提示里说明差几个；全部已在桌面或已经在桌面上的自动跳过。
 */
fun addHomeApps(layout: HomeLayout, appIds: List<String>): HomeAddResult {
    val base = sanitizeDesktopLayout(layout)
    val items = base.gridItems().toMutableList()
    val present = base.widgets.toHashSet()
    val added = ArrayList<String>()
    var missing = 0
    for (id in appIds) {
        if (id !in HOME_APPS_BY_ID) continue
        if (id in present) continue
        val spot = firstFreeSpot(items, 1, 1)
        if (spot == null) {
            missing++
            continue
        }
        val item = HomeGridItem(id, spot.first, spot.second, 1, 1)
        items += item
        present += id
        added += id
    }
    if (missing > 0) {
        val message = if (added.isEmpty()) {
            "桌面已经排满了，先收起一些图标再添加"
        } else {
            "桌面空位不够，只能再放下 ${added.size} 个；先收起一些图标，或一次少选几个"
        }
        return HomeAddResult.Failure(message = message, missingCells = missing)
    }
    if (added.isEmpty()) return HomeAddResult.Failure("这些应用都已经在桌面上了")
    return HomeAddResult.Success(layoutWithItems(base, items, added), added)
}

/**
 * 把某个小组件按指定规格放到桌面：用行优先的 first-fit 找连续空位（不覆盖、不挪动已有条目）；
 * 找不到就失败并给出差多少格；同一种小组件只允许放一个。
 */
fun addHomeWidget(layout: HomeLayout, widgetId: String, span: WidgetSpan? = null): HomeAddResult {
    val def = HOME_WIDGETS_BY_ID[widgetId] ?: return HomeAddResult.Failure("这个小组件不存在")
    val base = sanitizeDesktopLayout(layout)
    if (widgetId in base.widgets) return HomeAddResult.Failure("「${def.title}」已经在桌面上了")
    val target = span?.takeIf { def.supports(it) } ?: def.defaultSpan
    val items = base.gridItems()
    val spot = firstFreeSpot(items, target.cols, target.rows) ?: return HomeAddResult.Failure(
        message = "桌面没有能放下 ${target.label} 的连续空位（需要 ${target.cells} 格），先收起一些图标或换个尺寸",
        missingCells = target.cells,
    )
    val item = HomeGridItem(widgetId, spot.first, spot.second, target.cols, target.rows)
    return HomeAddResult.Success(layoutWithItems(base, items + item, listOf(widgetId)), listOf(widgetId))
}

/** 把条目从桌面收起：widgets / positions / spans 三处一起清，不留下幽灵数据。 */
fun removeHomeItem(layout: HomeLayout, id: String): HomeLayout = layout.copy(
    widgets = layout.widgets.filterNot { it == id },
    positions = layout.positions - id,
    spans = layout.spans - id,
)

/**
 * 把拖动中的条目想落的原始格位钳到合法范围：横向不能超出 4 列，纵向不能超出 [maxRows]（编辑态可拖的行数）。
 */
fun clampHomeAnchor(layout: HomeLayout, id: String, rawCol: Int, rawRow: Int, maxRows: Int = HOME_GRID_MAX_ROWS): Int {
    val limit = maxRows.coerceIn(1, HOME_GRID_MAX_ROWS)
    val item = layout.gridItems().firstOrNull { it.id == id }
    val span = if (item != null) WidgetSpan(item.cols, item.rows) else layout.spanOf(id)
    val cols = span.cols.coerceIn(1, HOME_GRID_COLUMNS)
    val rows = span.rows.coerceIn(1, limit)
    val col = rawCol.coerceIn(0, HOME_GRID_COLUMNS - cols)
    val row = rawRow.coerceIn(0, (limit - rows).coerceAtLeast(0))
    return row * HOME_GRID_COLUMNS + col
}

/**
 * 长按拖动后把 [id] 放到 [targetCell]（锚点格序号）：
 * - 目标区域为空 → 直接落过去；
 * - 恰好压住一个同尺寸的条目 → 两个互换锚点（原来的 1×1 ↔ 1×1，2×2 ↔ 2×2 同理）；
 * - 压住更大的小组件或好几个条目 → 被压住的条目按原顺序依次让位到离自己最近的空位，
 *   有一个让不开就整次不动（返回原布局），不会出现重叠或丢失。
 */
fun withHomeItemMoved(
    layout: HomeLayout,
    id: String,
    targetCell: Int,
    maxRows: Int = HOME_GRID_MAX_ROWS,
): HomeLayout {
    val base = sanitizeDesktopLayout(layout)
    val items = base.gridItems()
    val moving = items.firstOrNull { it.id == id } ?: return base
    val anchor = clampHomeAnchor(base, id, targetCell % HOME_GRID_COLUMNS, targetCell / HOME_GRID_COLUMNS, maxRows)
    val targetCol = anchor % HOME_GRID_COLUMNS
    val targetRow = anchor / HOME_GRID_COLUMNS
    if (targetCol == moving.col && targetRow == moving.row) return base
    val others = items.filter { it.id != id }
    val blockers = others.filter { it.overlaps(targetCol, targetRow, moving.cols, moving.rows) }
    if (blockers.isEmpty()) {
        return base.copy(positions = LinkedHashMap(base.positions).apply { put(id, anchor) })
    }
    if (blockers.size == 1 && blockers[0].cols == moving.cols && blockers[0].rows == moving.rows) {
        val other = blockers[0]
        return base.copy(
            positions = LinkedHashMap(base.positions).apply {
                put(id, anchor)
                put(other.id, moving.anchor)
            },
        )
    }
    val blockerIds = blockers.mapTo(HashSet()) { it.id }
    val fixed = others.filter { it.id !in blockerIds }
    val occupied = ArrayList<HomeGridItem>(items.size)
    occupied += fixed
    occupied += HomeGridItem(id, targetCol, targetRow, moving.cols, moving.rows)
    val positions = LinkedHashMap(base.positions)
    for (blocker in blockers.sortedBy { it.anchor }) {
        val spot = nearestFreeSpot(occupied, blocker.cols, blocker.rows, blocker.col, blocker.row) ?: return base
        val moved = blocker.copy(col = spot.first, row = spot.second)
        occupied += moved
        positions[blocker.id] = moved.anchor
    }
    positions[id] = anchor
    return base.copy(positions = positions)
}

/** 在某块区域里是否没有任何已摆条目。 */
internal fun isAreaFree(items: List<HomeGridItem>, col: Int, row: Int, cols: Int, rows: Int): Boolean =
    items.none { it.overlaps(col, row, cols, rows) }

/** 行优先找第一个能放下 cols×rows 的空位（左上角坐标）；放不下返回 null。 */
internal fun firstFreeSpot(
    items: List<HomeGridItem>,
    cols: Int,
    rows: Int,
    maxRows: Int = HOME_GRID_MAX_ROWS,
): Pair<Int, Int>? {
    if (cols !in 1..HOME_GRID_COLUMNS || rows !in 1..maxRows) return null
    for (row in 0..(maxRows - rows)) {
        for (col in 0..(HOME_GRID_COLUMNS - cols)) {
            if (isAreaFree(items, col, row, cols, rows)) return col to row
        }
    }
    return null
}

/** 找离 (originCol, originRow) 曼哈顿距离最近的空位；距离相同取更靠上、更靠左的。用于让位。 */
internal fun nearestFreeSpot(
    occupied: List<HomeGridItem>,
    cols: Int,
    rows: Int,
    originCol: Int,
    originRow: Int,
    maxRows: Int = HOME_GRID_MAX_ROWS,
): Pair<Int, Int>? {
    if (cols !in 1..HOME_GRID_COLUMNS || rows !in 1..maxRows) return null
    var best: Pair<Int, Int>? = null
    var bestDistance = Int.MAX_VALUE
    for (row in 0..(maxRows - rows)) {
        for (col in 0..(HOME_GRID_COLUMNS - cols)) {
            if (!isAreaFree(occupied, col, row, cols, rows)) continue
            val distance = abs(col - originCol) + abs(row - originRow)
            if (distance < bestDistance) {
                bestDistance = distance
                best = col to row
            }
        }
    }
    return best
}

/** 用新的条目表重建 widgets / positions / spans：已摆好的原有条目在前，[added] 按选中顺序接在后面。 */
private fun layoutWithItems(base: HomeLayout, items: List<HomeGridItem>, added: List<String>): HomeLayout {
    val positions = LinkedHashMap<String, Int>(items.size)
    val spans = LinkedHashMap<String, WidgetSpan>()
    for (item in items) {
        positions[item.id] = item.anchor
        if (item.id in HOME_WIDGETS_BY_ID) spans[item.id] = WidgetSpan(item.cols, item.rows)
    }
    return base.copy(
        widgets = base.widgets + added,
        positions = positions,
        spans = spans,
        schemaVersion = HOME_LAYOUT_SCHEMA_VERSION,
    )
}
