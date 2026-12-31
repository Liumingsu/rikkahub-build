package me.rerere.rikkahub.data.home

import android.content.Context
import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 主页桌面上的条目（1×1 应用 + 多格小组件）与外观设置。
 *
 * widgets 决定顺序（也是旧版布局的迁移依据），实际摆放位置见 positions，小组件尺寸见 spans。
 */
@Serializable
data class HomeLayout(
    val widgets: List<String> = emptyList(),
    /**
     * 每个组件在 4 列网格里的格子序号：row * HOME_GRID_COLUMNS + col，从 0 开始，0 是网格第一行第一列。
     *
     * 旧版 JSON 没有这个字段，解码后是空表，由 [gridItems] 按 widgets 的顺序补成 0,1,2…；
     * 未知 id、越界格位和重复占用的格位都会在 [sanitizeDesktopLayout] 里清洗掉。
     */
    val positions: Map<String, Int> = emptyMap(),
    /** default / image / assistant */
    val backgroundMode: String = BACKGROUND_DEFAULT,
    /** 仅 backgroundMode == image 时有效，指向 filesDir/home/ 下的图片 */
    val backgroundPath: String? = null,
    /** auto / light / dark：首页自己的深浅切换，auto 跟随 App 当前主题 */
    val themeMode: String = HOME_THEME_AUTO,
    /** 首页应用图标卡的图标视觉大小（dp），范围 HOME_ICON_SIZE_MIN..HOME_ICON_SIZE_MAX */
    val iconSize: Int = HOME_ICON_SIZE_DEFAULT,
    /**
     * 首页 1×1 玻璃气泡的边长占一列格宽的百分比（气泡大小，范围 HOME_TILE_SIZE_MIN..HOME_TILE_SIZE_MAX）。
     * 气泡始终是圆角正方形（宽 = 高 = 列宽 × 该百分比），调小时气泡宽高同比缩小、行距同步收紧，列宽不变。
     */
    val tileSize: Int = HOME_TILE_SIZE_DEFAULT,
    /**
     * 只有桌面小组件（id 以 w_ 开头）才会写进来：占多少格（宽 cols × 高 rows）。
     * 1×1 的应用不写，缺省即 1×1，也不会动旧数据。
     */
    val spans: Map<String, WidgetSpan> = emptyMap(),
    /**
     * 布局格式版本：旧版 JSON 没有这个字段，解码后是 1；从本版（2）起带多格小组件。
     * 写新版本前把旧文件原样备份到 filesDir/home_layout.json.bak。
     */
    val schemaVersion: Int = 1,
)

const val BACKGROUND_DEFAULT = "default"
const val BACKGROUND_IMAGE = "image"
const val BACKGROUND_ASSISTANT = "assistant"
const val HOME_THEME_AUTO = "auto"
const val HOME_THEME_LIGHT = "light"
const val HOME_THEME_DARK = "dark"
const val HOME_ICON_SIZE_MIN = 12
const val HOME_ICON_SIZE_MAX = 28
const val HOME_ICON_SIZE_DEFAULT = 15
const val HOME_TILE_SIZE_MIN = 75
const val HOME_TILE_SIZE_MAX = 100
const val HOME_TILE_SIZE_DEFAULT = 84
/** 首页图标网格的列数（位置序号 = row * HOME_GRID_COLUMNS + col）。 */
const val HOME_GRID_COLUMNS = 4
/** 编辑态在已占用行数之外额外留出的空行数，方便把图标拖到下面的空位。 */
const val HOME_GRID_EXTRA_ROWS = 1
/** positions 里允许的最大行数（行号 0 until 这个值）；防止损坏的数据把网格撑到离谱的高度。 */
const val HOME_GRID_MAX_ROWS = 64
/** 当前写入的布局格式版本：2 = 应用（1×1）+ 桌面小组件（[WidgetSpan] 多格）。 */
const val HOME_LAYOUT_SCHEMA_VERSION = 2

/**
 * 主页布局与主页背景图的本地存储。
 *
 * 布局是一个小 JSON（filesDir/home_layout.json），背景图拷进 filesDir/home/，
 * 选新图时顺手删掉旧图，不往 SharedPreferences 里塞大字符串。
 */
object HomeLayoutStore {
    private const val FILE_NAME = "home_layout.json"
    private const val DIR_NAME = "home"
    private const val BG_PREFIX = "home_bg_"
    private const val PREFS_NAME = "home_layout_store"
    private const val KEY_APPS_WIDGET_SEEDED = "apps_widget_seeded_v1"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(context: Context): HomeLayout? = runCatching {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return@runCatching null
        json.decodeFromString(HomeLayout.serializer(), file.readText())
    }.getOrElse {
        // 读不出来的旧文件先留一份现场，下一次保存才不会把它无声覆盖掉；返回 null 让首页用默认布局。
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists()) {
                val bad = File(context.filesDir, "$FILE_NAME.bad")
                if (!bad.exists()) file.copyTo(bad, overwrite = true)
            }
        }
        null
    }

    /**
     * 首页读取布局：在保留用户原有摆放的前提下，只补一次「应用」小组件。
     *
     * 老用户的 home_layout.json 里没有这个新组件；这里用一次性的偏好标记补到第一个空位，
     * 以后她把它从桌面删掉也不会再长回来。桌面已满或标记已写过时原样返回。
     */
    fun loadWithAppsWidget(context: Context): HomeLayout {
        val base = sanitizeDesktopLayout(load(context) ?: defaultDesktopLayout())
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_APPS_WIDGET_SEEDED, false)) return base
        val next = if (WIDGET_APPS_ID in base.widgets) {
            base
        } else {
            when (val added = addHomeWidget(base, WIDGET_APPS_ID)) {
                is HomeAddResult.Success -> added.layout
                is HomeAddResult.Failure -> base
            }
        }
        prefs.edit().putBoolean(KEY_APPS_WIDGET_SEEDED, true).apply()
        return next
    }

    fun save(context: Context, layout: HomeLayout) {
        runCatching {
            val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
            val tmp = File(dir, "$FILE_NAME.tmp")
            val target = File(context.filesDir, FILE_NAME)
            backupBeforeUpgrade(target)
            tmp.writeText(json.encodeToString(HomeLayout.serializer(), layout))
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    /**
     * 升级到带多格小组件的新格式前，把旧版（schemaVersion < 2，或根本没有该字段）的布局原文备份一次：
     * filesDir/home_layout.json.bak。只备份第一次，后续保存不覆盖这份原始现场；旧用户回退旧版本也能照常读旧 JSON。
     */
    private fun backupBeforeUpgrade(target: File) {
        if (!target.exists()) return
        val backup = File(target.parentFile, "$FILE_NAME.bak")
        if (backup.exists()) return
        val oldVersion = runCatching {
            json.decodeFromString(HomeLayout.serializer(), target.readText()).schemaVersion
        }.getOrDefault(0)
        if (oldVersion < HOME_LAYOUT_SCHEMA_VERSION) {
            target.copyTo(backup, overwrite = false)
        }
    }

    /** 把用户选的图片拷到应用私有目录，成功返回绝对路径。 */
    fun importBackground(context: Context, uri: Uri): String? = runCatching {
        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        val file = File(dir, "$BG_PREFIX${System.currentTimeMillis()}.img")
        val input = context.contentResolver.openInputStream(uri) ?: return@runCatching null
        input.use { source ->
            file.outputStream().use { sink -> source.copyTo(sink) }
        }
        if (file.length() <= 0L) {
            file.delete()
            return@runCatching null
        }
        dir.listFiles()
            ?.filter { it.name.startsWith(BG_PREFIX) && it != file }
            ?.forEach { it.delete() }
        file.absolutePath
    }.getOrNull()

    fun deleteBackgroundFiles(context: Context) {
        runCatching {
            File(context.filesDir, DIR_NAME)
                .listFiles()
                ?.filter { it.name.startsWith(BG_PREFIX) }
                ?.forEach { it.delete() }
        }
    }
}
