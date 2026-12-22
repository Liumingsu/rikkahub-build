package me.rerere.rikkahub.data.home

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页桌面布局引擎的纯 JVM 单测（不碰 Android / Compose）：
 * 旧 JSON 迁移、first-fit 放置、多格占用、拖动交换与让位、边界钳制、清洗幂等；
 * 以及桌面网格几何（1×1 气泡恒为正方形、气泡大小滑杆只缩放正方形不拉伸、多 span 条目按格铺开且互不重叠）。
 *
 * 运行：./gradlew :app:testGithubDebugUnitTest --tests "me.rerere.rikkahub.data.home.HomeDesktopTest"
 */
class HomeDesktopTest {
    /** 与 HomeLayoutStore 相同的 Json 配置，保证编解码行为和线上一致。 */
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun anchors(layout: HomeLayout): Map<String, Int> =
        layout.gridItems().associate { it.id to it.anchor }

    private fun HomeAddResult.success(): HomeLayout = (this as HomeAddResult.Success).layout

    private fun assertClose(message: String, expected: Float, actual: Float) {
        assertEquals(message, expected.toDouble(), actual.toDouble(), 1e-3)
    }

    /** 页面与存储依赖的不变量：一一对应、互不重叠、不出界、锚点/尺寸表一致、再清洗不变。 */
    private fun assertValid(layout: HomeLayout) {
        val items = layout.gridItems()
        assertEquals(layout.widgets, items.map { it.id })
        assertEquals(items.size, items.map { it.id }.toSet().size)
        assertEquals(items.map { it.id }.toSet(), layout.positions.keys)
        assertEquals(0, layout.positions.size - items.size)
        for (item in items) {
            assertTrue("out of cols: $item", item.col >= 0 && item.endCol <= HOME_GRID_COLUMNS)
            assertTrue("out of rows: $item", item.row >= 0 && item.endRow <= HOME_GRID_MAX_ROWS)
            assertEquals("anchor for ${item.id}", item.anchor, layout.positions[item.id] ?: -1)
            if (item.id in HOME_WIDGETS_BY_ID) {
                val def = HOME_WIDGETS_BY_ID.getValue(item.id)
                assertTrue("bad span for ${item.id}: $item", def.supports(WidgetSpan(item.cols, item.rows)))
                assertEquals("span map for ${item.id}", WidgetSpan(item.cols, item.rows), layout.spans[item.id])
            } else {
                assertEquals("app must be 1×1: $item", 1, item.cols)
                assertEquals("app must be 1×1: $item", 1, item.rows)
            }
        }
        assertTrue("spans must only hold widgets", layout.spans.keys.all { it in HOME_WIDGETS_BY_ID })
        for (i in items.indices) {
            for (j in i + 1 until items.size) {
                val a = items[i]
                val b = items[j]
                assertTrue("overlap: $a vs $b", !a.overlaps(b.col, b.row, b.cols, b.rows))
            }
        }
        assertEquals("sanitize must be idempotent", layout, sanitizeDesktopLayout(layout))
    }

    @Test
    fun legacyLayoutDecodesWithDefaultsAndMigratesRowMajor() {
        // 旧版 home_layout.json：没有 spans / schemaVersion；widgets 是旧 34 项里的 6 个默认应用。
        val legacy = """{"widgets":["chat","homestead","lorebooks","memory","games","setting"],"positions":{},"backgroundMode":"default","backgroundPath":null,"themeMode":"dark","iconSize":20,"tileSize":90}"""
        val decoded = json.decodeFromString(HomeLayout.serializer(), legacy)
        assertEquals(listOf("chat", "homestead", "lorebooks", "memory", "games", "setting"), decoded.widgets)
        assertEquals("旧字段原样读出", 20, decoded.iconSize)
        assertEquals(90, decoded.tileSize)
        assertEquals(HOME_THEME_DARK, decoded.themeMode)
        assertEquals("旧 JSON 没有的新字段用默认值", emptyMap<String, WidgetSpan>(), decoded.spans)
        assertEquals(1, decoded.schemaVersion)

        val migrated = sanitizeDesktopLayout(decoded)
        assertValid(migrated)
        assertEquals(HOME_LAYOUT_SCHEMA_VERSION, migrated.schemaVersion)
        assertEquals("旧数据按 widgets 顺序补成 0..5", (0..5).toList(), migrated.widgets.map { migrated.positions[it] })
        assertTrue("旧数据不会被凭空塞小组件", migrated.spans.isEmpty())

        // 写回的新 JSON 带 defaults，再读回来完全一致（下次打开不漂移）。
        val encoded = json.encodeToString(HomeLayout.serializer(), migrated)
        assertTrue("encoded should contain schemaVersion: $encoded", encoded.contains("\"schemaVersion\":2"))
        assertTrue("encoded should contain spans: $encoded", encoded.contains("\"spans\":{}"))
        assertEquals(migrated, json.decodeFromString(HomeLayout.serializer(), encoded))
    }

    @Test
    fun legacyPositionsAndPreferencesSurviveMigration() {
        val legacy = """{"widgets":["chat","homestead","lorebooks","memory","games","setting"],"positions":{"chat":8,"homestead":0,"lorebooks":2,"memory":3,"games":1,"setting":9},"backgroundMode":"image","backgroundPath":"/data/x.jpg","themeMode":"light","iconSize":22,"tileSize":78}"""
        val migrated = sanitizeDesktopLayout(json.decodeFromString(HomeLayout.serializer(), legacy))
        assertValid(migrated)
        assertEquals(
            mapOf("chat" to 8, "homestead" to 0, "lorebooks" to 2, "memory" to 3, "games" to 1, "setting" to 9),
            anchors(migrated),
        )
        assertEquals(BACKGROUND_IMAGE, migrated.backgroundMode)
        assertEquals("/data/x.jpg", migrated.backgroundPath)
        assertEquals(HOME_THEME_LIGHT, migrated.themeMode)
        assertEquals(22, migrated.iconSize)
        assertEquals(78, migrated.tileSize)
    }

    @Test
    fun corruptedLayoutIsRepairedWithoutOverlap() {
        val legacy = """{"widgets":["chat","homestead","lorebooks","memory","games","setting"],"positions":{"chat":0,"homestead":0,"lorebooks":99,"memory":-5,"games":2,"setting":1},"backgroundMode":"weird","themeMode":"purple","iconSize":999,"tileSize":1}"""
        val repaired = sanitizeDesktopLayout(json.decodeFromString(HomeLayout.serializer(), legacy))
        assertValid(repaired)
        // chat 占 0；homestead 的 0 被占 → 行优先第一个空位 1；lorebooks 的 99（第 24 行）合法保留；
        // memory 的 -5 非法 → 第一个空位 2；games 的 2 被 memory 占了 → 3；setting 的 1 被 homestead 占了 → 4。
        assertEquals(
            mapOf("chat" to 0, "homestead" to 1, "lorebooks" to 99, "memory" to 2, "games" to 3, "setting" to 4),
            anchors(repaired),
        )
        assertEquals(BACKGROUND_DEFAULT, repaired.backgroundMode)
        assertEquals(HOME_THEME_AUTO, repaired.themeMode)
        assertEquals(HOME_ICON_SIZE_MAX, repaired.iconSize)
        assertEquals(HOME_TILE_SIZE_MIN, repaired.tileSize)
    }

    @Test
    fun defaultDesktopIsStillTheOriginalSixApps() {
        val layout = defaultDesktopLayout()
        assertValid(layout)
        assertEquals(listOf("chat", "homestead", "lorebooks", "memory", "games", "setting"), layout.widgets)
        assertEquals((0..5).toList(), layout.widgets.map { layout.positions[it] })
        assertEquals(HOME_LAYOUT_SCHEMA_VERSION, layout.schemaVersion)
        assertEquals(15, layout.iconSize)
        assertEquals(84, layout.tileSize)
    }

    @Test
    fun addWidgetsUsesFirstFitAndRejectsDuplicates() {
        val base = defaultDesktopLayout()
        val moment = addHomeWidget(base, "w_moment")
        assertTrue(moment is HomeAddResult.Success)
        val withMoment = moment.success()
        assertValid(withMoment)
        assertEquals("4×4 落在第 3、4 行的整宽空位", 8, anchors(withMoment)["w_moment"])
        assertEquals(WidgetSpan(4, 4), withMoment.spans["w_moment"])
        assertEquals(listOf("w_moment"), (moment as HomeAddResult.Success).addedIds)

        val again = addHomeWidget(withMoment, "w_moment")
        assertTrue(again is HomeAddResult.Failure)
        assertTrue((again as HomeAddResult.Failure).message.contains("已经在桌面上"))

        val clock = addHomeWidget(withMoment, "w_clock", WidgetSpan(2, 2))
        assertTrue(clock is HomeAddResult.Success)
        val withClock = clock.success()
        assertValid(withClock)
        val clockItem = withClock.gridItems().first { it.id == "w_clock" }
        assertEquals("2×2 时钟让开 4×4 后落在第 7 行开头", 0 to 6, clockItem.col to clockItem.row)
        assertEquals(WidgetSpan(2, 2), withClock.spans["w_clock"])

        // 不支持的规格回退成默认规格：2×1 的「继续聊」传 1×3 → 仍按 2×1 放。
        val cont = addHomeWidget(withClock, "w_continue", WidgetSpan(1, 3))
        assertTrue(cont is HomeAddResult.Success)
        val withCont = cont.success()
        assertValid(withCont)
        val contItem = withCont.gridItems().first { it.id == "w_continue" }
        assertEquals(2 to 1, contItem.cols to contItem.rows)
        assertEquals("行 1 右侧的空位", 2 to 1, contItem.col to contItem.row)
    }

    @Test
    fun addAppsFillsFirstFreeCellsSkipsExistingAndUnknown() {
        val base = defaultDesktopLayout()
        val result = addHomeApps(base, listOf("garden", "music", "chat", "garden", "nope"))
        assertTrue(result is HomeAddResult.Success)
        result as HomeAddResult.Success
        assertValid(result.layout)
        assertEquals(listOf("garden", "music"), result.addedIds)
        assertEquals("garden → 行 1 第 3 格", 6, anchors(result.layout)["garden"])
        assertEquals("music → 行 1 第 4 格", 7, anchors(result.layout)["music"])
        assertEquals(base.widgets, result.layout.widgets.take(6))
        assertEquals(8, result.layout.widgets.size)

        val none = addHomeApps(base, listOf("chat", "nope"))
        assertTrue(none is HomeAddResult.Failure)
        assertTrue((none as HomeAddResult.Failure).message.contains("已经在桌面上"))
    }

    @Test
    fun draggingOneByOneOntoAnotherSwapsAnchors() {
        val moved = withHomeItemMoved(defaultDesktopLayout(), "homestead", 4)
        assertValid(moved)
        val map = anchors(moved)
        assertEquals(4, map["homestead"])
        assertEquals(1, map["games"])
        // 拖回同一格：什么都没变。
        assertEquals(moved, withHomeItemMoved(moved, "homestead", 4))
    }

    @Test
    fun draggingAppOntoBiggerWidgetDisplacesTheWidgetWithoutOverlap() {
        // 6 个应用 + 4×4「此刻」（第 3..6 行）；把 chat 拖到「此刻」上。
        val base = addHomeWidget(defaultDesktopLayout(), "w_moment").success()
        assertEquals(8, anchors(base)["w_moment"])
        val moved = withHomeItemMoved(base, "chat", 8)
        assertValid(moved)
        val after = anchors(moved)
        assertEquals(8, after["chat"])
        assertEquals("4×4 让到最近的完整空位（第 4 行）", 12, after["w_moment"])
        assertEquals(base.widgets.toSet(), moved.widgets.toSet())
        assertEquals("小组件让位后尺寸不变", WidgetSpan(4, 4), moved.spans["w_moment"])
        val others = listOf("homestead", "lorebooks", "memory", "games", "setting")
        for (id in others) assertEquals(id, anchors(base)[id], after[id])
    }

    @Test
    fun draggingAppOntoWideShortWidgetMovesItToNearestHole() {
        val withCont = addHomeWidget(defaultDesktopLayout(), "w_continue", WidgetSpan(2, 1)).success()
        assertEquals(6, anchors(withCont)["w_continue"])
        val moved = withHomeItemMoved(withCont, "chat", 7)
        assertValid(moved)
        val after = anchors(moved)
        assertEquals(7, after["chat"])
        // 2×1 让到正下方：第 3 行第 3 格（anchor 10），离原位 (2,1) 只有一格。
        assertEquals(10, after["w_continue"])
        assertEquals(2 to 2, moved.gridItems().first { it.id == "w_continue" }.let { it.col to it.row })
        for (id in listOf("homestead", "lorebooks", "memory", "games", "setting")) {
            assertEquals(anchors(withCont)[id], after[id])
        }
    }

    @Test
    fun clampKeepsMultiCellWidgetsInsideTheGrid() {
        val base = addHomeWidget(defaultDesktopLayout(), "w_moment").success()
        // 4×4 在 8 行的可见区里最多从第 5 行（行号 4）开始 → 16。
        assertEquals(16, clampHomeAnchor(base, "w_moment", 99, 999, 8))
        assertEquals(0, clampHomeAnchor(base, "w_moment", -3, -3, 8))

        val year = addHomeWidget(base, "w_year").success() // 默认 1×2
        // 1×2：col 夹到 3，row 夹到 8-2=6 → 6*4+3。
        assertEquals(27, clampHomeAnchor(year, "w_year", 9, 9, 8))

        val moved = withHomeItemMoved(year, "w_year", 999, maxRows = 8)
        assertValid(moved)
        val y = moved.gridItems().first { it.id == "w_year" }
        assertEquals(3, y.col)
        assertEquals(6, y.row)
        assertTrue(y.endRow <= 8)
    }

    @Test
    fun removingWidgetClearsWidgetsPositionsAndSpans() {
        val layout = addHomeWidget(defaultDesktopLayout(), "w_todo").success()
        val removed = removeHomeItem(layout, "w_todo")
        assertValid(removed)
        assertTrue("w_todo" !in removed.widgets)
        assertTrue("w_todo" !in removed.positions)
        assertTrue("w_todo" !in removed.spans)
        assertEquals(removed, sanitizeDesktopLayout(removed))
    }

    @Test
    fun newLayoutWithWidgetsRoundTripsThroughJson() {
        var layout: HomeLayout = defaultDesktopLayout()
        layout = addHomeWidget(layout, "w_moment").success()
        layout = addHomeWidget(layout, "w_clock", WidgetSpan(4, 2)).success()
        layout = addHomeApps(layout, listOf("garden", "music")).success()
        assertValid(layout)

        val encoded = json.encodeToString(HomeLayout.serializer(), layout)
        val decoded = json.decodeFromString(HomeLayout.serializer(), encoded)
        assertEquals(layout, decoded)
        assertEquals(WidgetSpan(4, 2), decoded.spans["w_clock"])
        assertEquals(HOME_LAYOUT_SCHEMA_VERSION, decoded.schemaVersion)
        assertEquals("重新读档再清洗也不漂移", layout, sanitizeDesktopLayout(decoded))
    }

    @Test
    fun everyWidgetSpecFitsAndCanBePlacedOnAnEmptyDesktop() {
        for (def in HOME_DESKTOP_WIDGETS) {
            for (spec in def.specs) {
                val result = addHomeWidget(HomeLayout(), def.id, spec)
                assertTrue("${def.id} ${spec.label} should fit", result is HomeAddResult.Success)
                val layout = result.success()
                assertValid(layout)
                val item = layout.gridItems().single()
                assertEquals(def.id, item.id)
                assertEquals(spec, WidgetSpan(item.cols, item.rows))
                assertEquals(0 to 0, item.col to item.row)
            }
        }
    }

    @Test
    fun appCatalogAndWidgetCatalogDoNotOverlap() {
        val appIds = HOME_APPLICATIONS.map { it.id }.toSet()
        val widgetIds = HOME_DESKTOP_WIDGETS.map { it.id }.toSet()
        assertEquals("应用 id 不能重复", HOME_APPLICATIONS.size, appIds.size)
        assertEquals("小组件 id 不能重复", HOME_DESKTOP_WIDGETS.size, widgetIds.size)
        assertTrue("应用与小组件不能共用 id", (appIds intersect widgetIds).isEmpty())
        for (def in HOME_DESKTOP_WIDGETS) {
            assertTrue("${def.id} 至少要有一个规格", def.specs.isNotEmpty())
            assertTrue("${def.id} 默认规格必须在 specs 里", def.defaultSpan in def.specs)
            for (spec in def.specs) {
                assertTrue("${def.id} 规格越界: ${spec.label}", spec.cols in 1..HOME_GRID_COLUMNS && spec.rows in 1..HOME_GRID_MAX_ROWS)
            }
        }
        // 6 个默认应用都在应用表里。
        assertTrue(HOME_APPLICATIONS.map { it.id }.containsAll(listOf("chat", "homestead", "lorebooks", "memory", "games", "setting")))
        // 规格覆盖 4×4、4×2、2×4、2×2、1×2、2×1。
        val allSpecs = HOME_DESKTOP_WIDGETS.flatMap { it.specs }.toSet()
        assertTrue(
            "missing specs: " + (setOf(WidgetSpan(4, 4), WidgetSpan(4, 2), WidgetSpan(2, 4), WidgetSpan(2, 2), WidgetSpan(1, 2), WidgetSpan(2, 1)) - allSpecs),
            allSpecs.containsAll(listOf(WidgetSpan(4, 4), WidgetSpan(4, 2), WidgetSpan(2, 4), WidgetSpan(2, 2), WidgetSpan(1, 2), WidgetSpan(2, 1))),
        )
    }

    @Test
    fun defaultBubblesAreSquaresInsteadOfWideRectangles() {
        val layout = defaultDesktopLayout()
        val available = 360f
        val spacing = 10f
        val metrics = homeGridMetrics(available, layout.tileSize, spacing)
        val oldCellWidth = (available - spacing * (HOME_GRID_COLUMNS - 1)) / HOME_GRID_COLUMNS
        assertClose("列宽仍按整行四等分", oldCellWidth, metrics.cellWidth)
        assertClose("默认气泡边长 = 列宽 × 84%", oldCellWidth * 0.84f, metrics.tile)
        val inset = (metrics.cellWidth - metrics.tile) / 2f
        assertClose("气泡在列内水平居中", inset, metrics.insetX)
        assertTrue("默认气泡必须比旧扁矩形窄（旧宽 = 整列宽）", metrics.tile < metrics.cellWidth)
        assertClose("整行左右留白对称", available - (metrics.itemX(3) + metrics.itemWidth(1)), metrics.itemX(0))
        for (item in layout.gridItems()) {
            val w = metrics.itemWidth(item.cols)
            val h = metrics.itemHeight(item.rows)
            assertClose("${item.id} 的 1×1 卡片宽高必须相等", w, h)
            assertClose("${item.id} 的宽度 = 气泡边长", metrics.tile, w)
            assertClose("${item.id} 的 x = 列起点 + 居中内缩", item.col * metrics.stepX + inset, metrics.itemX(item.col))
            assertClose("${item.id} 的 y = 行号 × 行距", item.row * metrics.stepY, metrics.itemY(item.row))
        }
        // 行距 = 气泡边长 + 间距，网格总高最后一行贴底：与旧版「行距 = 格高 + 间距、总高 = 行数 × 格高 + 间距」数值一致，行高不回归。
        assertClose("行距", metrics.tile + spacing, metrics.stepY)
        val rows = 4
        assertClose("总高 = 首行到末行", (rows - 1) * metrics.stepY + metrics.tile, metrics.gridHeight(rows))
        assertClose("总高公式与旧版一致", rows * oldCellWidth * 0.84f + spacing * (rows - 1), metrics.gridHeight(rows))
    }

    @Test
    fun bubbleSliderResizesSquaresWithoutStretchingOrChangingColumns() {
        val available = 360f
        val spacing = 10f
        val reference = homeGridMetrics(available, HOME_TILE_SIZE_MIN, spacing)
        var previousTile = 0f
        for (percent in HOME_TILE_SIZE_MIN..HOME_TILE_SIZE_MAX) {
            val m = homeGridMetrics(available, percent, spacing)
            assertClose("滑块不应改列宽 ($percent%)", reference.cellWidth, m.cellWidth)
            assertClose("1×1 宽 ($percent%)", m.tile, m.itemWidth(1))
            assertClose("1×1 高 ($percent%)", m.tile, m.itemHeight(1))
            assertClose("单行总高 ($percent%)", m.tile, m.gridHeight(1))
            assertClose("气泡边长 = 列宽 × 比例 ($percent%)", m.cellWidth * percent / 100f, m.tile)
            assertClose("行距 = 气泡 + 间距 ($percent%)", m.tile + spacing, m.stepY)
            assertTrue("气泡必须为正且不超过列宽 ($percent%)", m.tile > 0f && m.tile <= m.cellWidth)
            assertTrue("左右留白不为负 ($percent%)", m.insetX >= 0f)
            assertTrue("所占宽度不超过所在列 ($percent%)", m.itemWidth(1) <= m.cellWidth)
            assertTrue("气泡随百分比单调增大 ($percent%)", m.tile > previousTile)
            previousTile = m.tile
        }
        val min = homeGridMetrics(available, HOME_TILE_SIZE_MIN, spacing)
        val max = homeGridMetrics(available, HOME_TILE_SIZE_MAX, spacing)
        assertTrue("调小气泡 → 卡片与行距同步变小", min.tile < max.tile && min.stepY < max.stepY)
        assertClose("滑杆只改尺寸不改形状（最小）", min.itemWidth(1), min.itemHeight(1))
        assertClose("滑杆只改尺寸不改形状（最大）", max.itemWidth(1), max.itemHeight(1))
        // 历史/损坏数据里的越界比例钳制到 75..100：不会出现负尺寸、宽扁矩形或超过列宽。
        for ((input, expected) in listOf(1 to HOME_TILE_SIZE_MIN, 0 to HOME_TILE_SIZE_MIN, 74 to HOME_TILE_SIZE_MIN, 101 to HOME_TILE_SIZE_MAX, 999 to HOME_TILE_SIZE_MAX)) {
            val m = homeGridMetrics(available, input, spacing)
            assertClose("越界比例 $input 钳制到 $expected", homeGridMetrics(available, expected, spacing).tile, m.tile)
            assertClose("越界比例 $input 仍为正方形", m.itemWidth(1), m.itemHeight(1))
        }
    }

    @Test
    fun multiSpanWidgetsKeepSpanProportionsAndNeverOverlap() {
        val spans = listOf(WidgetSpan(2, 2), WidgetSpan(2, 4), WidgetSpan(4, 2), WidgetSpan(4, 4), WidgetSpan(1, 2), WidgetSpan(2, 1))
        val spacing = 10f
        for (available in listOf(288f, 360f, 411f)) {
            for (percent in listOf(HOME_TILE_SIZE_MIN, HOME_TILE_SIZE_DEFAULT, HOME_TILE_SIZE_MAX)) {
                val m = homeGridMetrics(available, percent, spacing)
                for (span in spans) {
                    val w = m.itemWidth(span.cols)
                    val h = m.itemHeight(span.rows)
                    // 以正方形气泡为最小单元按 span 铺开：宽 = cols 个气泡 + (cols−1) 个间距；高 = rows 个气泡 + (rows−1) 个间距。
                    assertClose("${span.label} 宽", (span.cols - 1) * m.stepX + m.tile, w)
                    assertClose("${span.label} 高", (span.rows - 1) * m.stepY + m.tile, h)
                    assertClose("${span.label} 左缘与首列气泡对齐", m.insetX, m.itemX(0))
                    assertTrue("${span.label} 不得超出整行 ($available/$percent%)", m.itemX(0) + w <= available + 1e-3f)
                    // 同列纵向相邻两块之间至少留出 间距（不是压在一起）。
                    val nextRowY = m.itemY(span.rows)
                    assertTrue("${span.label} 纵向间隙", nextRowY - (m.itemY(0) + h) >= spacing - 1e-3f)
                    // 横向相邻：首块跨 cols 列，下一块从 col = cols 起，间隙 = 间距 + 2 × 居中内缩，恒大于 0。
                    val nextColX = m.itemX(span.cols)
                    assertTrue("${span.label} 横向间隙", nextColX - (m.itemX(0) + w) >= spacing - 1e-3f)
                }
            }
        }
        // 真实布局上混放 1×1 应用与 2×2 / 4×2 / 2×4 小组件，按几何算出的可见矩形两两不重叠，也不出整行。
        val available = 360f
        var layout = defaultDesktopLayout()
        for ((id, span) in listOf("w_clock" to WidgetSpan(2, 2), "w_memory" to WidgetSpan(4, 2), "w_todo" to WidgetSpan(2, 4), "w_astro" to WidgetSpan(4, 2))) {
            layout = addHomeWidget(layout, id, span).success()
        }
        assertValid(layout)
        for (percent in listOf(HOME_TILE_SIZE_MIN, HOME_TILE_SIZE_DEFAULT, HOME_TILE_SIZE_MAX)) {
            val m = homeGridMetrics(available, percent, spacing)
            val boxes = layout.gridItems().map { item ->
                val left = m.itemX(item.col)
                val top = m.itemY(item.row)
                item to floatArrayOf(left, top, left + m.itemWidth(item.cols), top + m.itemHeight(item.rows))
            }
            for ((item, rect) in boxes) {
                assertTrue("${item.id} 左缘越界 ($percent%)", rect[0] >= -1e-3f)
                assertTrue("${item.id} 右缘越界 ($percent%)", rect[2] <= available + 1e-3f)
            }
            for (i in boxes.indices) {
                for (j in i + 1 until boxes.size) {
                    val (a, ra) = boxes[i]
                    val (b, rb) = boxes[j]
                    val separated = ra[2] <= rb[0] + 1e-3f || rb[2] <= ra[0] + 1e-3f || ra[3] <= rb[1] + 1e-3f || rb[3] <= ra[1] + 1e-3f
                    assertTrue("${a.id} 与 ${b.id} 的可见矩形重叠 ($percent%)", separated)
                }
            }
        }
    }
}
