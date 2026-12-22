package me.rerere.rikkahub.ui.pages.games

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 游戏页图标大小可调范围（dp）。默认 20dp：比旧版 34dp 的图标小一圈，4 列排布更轻巧。 */
const val GAMES_ICON_SIZE_MIN = 12
const val GAMES_ICON_SIZE_MAX = 28
const val GAMES_ICON_SIZE_DEFAULT = 20

/**
 * 游戏格圆角气泡相对 4 列网格单元的大小（%）。默认 100% 铺满整格，保持原有外观；
 * 调小只缩小并居中气泡本身，网格仍是 4 列、整格点击热区不变。
 */
const val GAMES_TILE_SIZE_MIN = 75
const val GAMES_TILE_SIZE_MAX = 100
const val GAMES_TILE_SIZE_DEFAULT = 100

/**
 * 游戏页深浅外观（三态）：跟随系统 / 浅色 / 深色。
 *
 * 存字符串而不是枚举：旧版 prefs.json 没有这个字段时用默认值 [GAMES_THEME_AUTO]；
 * 以后手改出空值 / 不认识的写法也统一回退到跟随系统，不会解码失败丢整份配置。
 */
const val GAMES_THEME_AUTO = "auto"
const val GAMES_THEME_LIGHT = "light"
const val GAMES_THEME_DARK = "dark"

/** 把任意来源的深浅偏好规整成三态之一；空值、旧值、脏值一律回退「跟随系统」。 */
fun sanitizeGamesThemeMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
    GAMES_THEME_LIGHT -> GAMES_THEME_LIGHT
    GAMES_THEME_DARK -> GAMES_THEME_DARK
    else -> GAMES_THEME_AUTO
}

/**
 * 游戏页外观偏好。
 *
 * 每个字段都带默认值：旧版本没有 prefs.json 时直接用默认外观；以后再加字段时，
 * 缺少新字段的旧文件也能照常解码（JSON 解析忽略未知字段）。
 */
@Serializable
data class GamesHubPrefs(
    /** 图标大小（dp），范围 [GAMES_ICON_SIZE_MIN]..[GAMES_ICON_SIZE_MAX]。 */
    val iconSize: Int = GAMES_ICON_SIZE_DEFAULT,
    /** 圆角气泡相对网格单元的大小（%），范围 [GAMES_TILE_SIZE_MIN]..[GAMES_TILE_SIZE_MAX]；默认 [GAMES_TILE_SIZE_DEFAULT]。 */
    val tileSize: Int = GAMES_TILE_SIZE_DEFAULT,
    /** 自定义背景在私有目录里的绝对路径；null 表示用随主题的默认玻璃渐变。 */
    val backgroundPath: String? = null,
    /** 深浅外观：见 [GAMES_THEME_AUTO] / [GAMES_THEME_LIGHT] / [GAMES_THEME_DARK]；默认跟随系统。 */
    val themeMode: String = GAMES_THEME_AUTO,
)

/**
 * 游戏页外观的本地存储（只写应用私有目录，不需要存储权限）。
 *
 * - 偏好：`filesDir/games/prefs.json`（先写 .tmp，再替换；替换失败回退直接写）
 * - 背景：`filesDir/games/games_bg_<时间戳>.img`（从相册 Uri 复制进来）
 *
 * 背景路径只有同时满足「在 games 目录下、文件名以 games_bg_ 开头、文件确实存在」才会被采用；
 * 文件丢了（清数据、换机恢复备份）就自动退回默认背景，不会黑屏。
 * 所有写盘 / 删文件操作都在 IO 线程调用，并用对象锁串行化，避免导入、保存、清理互相删错文件。
 */
object GamesHubPrefsStore {
    private const val TAG = "GamesHubPrefsStore"
    const val DIR = "games"
    const val PREFS_FILE = "prefs.json"
    const val BACKGROUND_PREFIX = "games_bg_"
    const val BACKGROUND_SUFFIX = ".img"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR).apply { mkdirs() }

    private fun prefsFile(context: Context): File = File(dir(context), PREFS_FILE)

    private fun isOwnedBackground(context: Context, path: String): Boolean = runCatching {
        val base = dir(context).canonicalFile
        val file = File(path).canonicalFile
        file.parentFile == base && file.name.startsWith(BACKGROUND_PREFIX)
    }.getOrDefault(false)

    /** 图标大小、气泡大小夹到合法范围；无效 / 丢失的背景路径退回 null；深浅偏好规整成三态之一（未知值回退跟随系统）。 */
    fun sanitize(context: Context, prefs: GamesHubPrefs): GamesHubPrefs {
        val size = prefs.iconSize.coerceIn(GAMES_ICON_SIZE_MIN, GAMES_ICON_SIZE_MAX)
        val tile = prefs.tileSize.coerceIn(GAMES_TILE_SIZE_MIN, GAMES_TILE_SIZE_MAX)
        val rawPath = prefs.backgroundPath?.trim().orEmpty()
        val path = rawPath.takeIf { it.isNotEmpty() && isOwnedBackground(context, it) && File(it).isFile }
        return GamesHubPrefs(
            iconSize = size,
            tileSize = tile,
            backgroundPath = path,
            themeMode = sanitizeGamesThemeMode(prefs.themeMode),
        )
    }

    /** 读外观配置；文件不存在、损坏或字段非法时安全回退到默认值，不抛异常。 */
    @Synchronized
    fun load(context: Context): GamesHubPrefs {
        val file = prefsFile(context)
        if (!file.isFile) return GamesHubPrefs()
        val decoded = runCatching { json.decodeFromString<GamesHubPrefs>(file.readText()) }
            .onFailure { Log.w(TAG, "游戏页外观配置解码失败，改用默认外观", it) }
            .getOrNull() ?: return GamesHubPrefs()
        return sanitize(context, decoded)
    }

    /**
     * 保存外观配置。成功返回 true，并在写盘后清掉不再被引用的旧背景（含历史孤儿文件）；
     * 写盘失败返回 false（调用方据此回滚内存状态），此时不删除任何背景文件。
     */
    @Synchronized
    fun save(context: Context, prefs: GamesHubPrefs): Boolean {
        val normalized = sanitize(context, prefs)
        val file = prefsFile(context)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        val text = json.encodeToString(normalized)
        return try {
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                // 个别文件系统不允许 rename 覆盖已存在目标：删掉临时文件后直接覆盖写入
                runCatching { tmp.delete() }
                file.writeText(text)
            }
            pruneBackgroundsLocked(context, keep = normalized.backgroundPath)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "游戏页外观配置保存失败", t)
            runCatching { tmp.delete() }
            false
        }
    }

    /** 把相册选中的图复制进 filesDir/games/；成功返回新文件绝对路径，失败返回 null 且不留残文件。 */
    @Synchronized
    fun importBackground(context: Context, uri: Uri): String? {
        val base = dir(context)
        val stamp = System.currentTimeMillis()
        var target = File(base, "$BACKGROUND_PREFIX$stamp$BACKGROUND_SUFFIX")
        var seq = 1
        while (target.exists()) {
            target = File(base, "$BACKGROUND_PREFIX$stamp-${seq++}$BACKGROUND_SUFFIX")
        }
        val ok = runCatching {
            val input = context.applicationContext.contentResolver.openInputStream(uri)
                ?: return@runCatching false
            input.use { source ->
                target.outputStream().use { sink -> source.copyTo(sink) }
            }
            if (target.length() <= 0L) return@runCatching false
            // 只读图片头确认确实是一张能解码的图，避免把文本 / 坏文件当背景
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(target.absolutePath, bounds)
            bounds.outWidth > 0 && bounds.outHeight > 0
        }.onFailure { Log.w(TAG, "导入游戏页背景失败", it) }.getOrDefault(false)
        if (!ok) {
            runCatching { target.delete() }
            return null
        }
        return target.absolutePath
    }

    /** 删除一张还没提交的背景（取消编辑 / 草稿里换图时用）；只删 games 目录下自己的 games_bg_* 文件。 */
    @Synchronized
    fun deleteBackground(context: Context, path: String?) {
        val raw = path?.trim().orEmpty()
        if (raw.isEmpty()) return
        if (!isOwnedBackground(context, raw)) return
        runCatching {
            if (File(raw).exists() && !File(raw).delete()) Log.w(TAG, "未提交的背景删除失败：$raw")
        }
    }

    /** 清掉不再被引用的背景文件（由 [save] 写盘成功后调用）；keep 是当前生效的自定义背景路径，null 表示默认背景。 */
    private fun pruneBackgroundsLocked(context: Context, keep: String?) {
        val base = runCatching { dir(context).canonicalFile }.getOrNull() ?: return
        val keepCanonical = keep?.let { runCatching { File(it).canonicalPath }.getOrNull() }
        base.listFiles { f -> f.isFile && f.name.startsWith(BACKGROUND_PREFIX) }
            ?.forEach { file ->
                val canonical = runCatching { file.canonicalPath }.getOrNull()
                if (canonical != null && canonical != keepCanonical) {
                    if (!file.delete()) Log.w(TAG, "旧背景清理失败：${file.name}")
                }
            }
    }
}
