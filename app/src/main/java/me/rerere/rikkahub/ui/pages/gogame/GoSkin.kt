package me.rerere.rikkahub.ui.pages.gogame

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.ui.theme.MoonlightTokens
import android.content.Context

/**
 * 皮肤。
 *
 * 带 bg 的那几套用真实图片当底，程序只在上面叠一层会闪的星点和慢走的点，
 * 不带 bg 的照旧全靠画。
 */
enum class GoSkin(
    val id: String,
    val label: String,
    val hint: String,
    /** assets/gobg 下的文件名，没有就是 null */
    val bg: String? = null,
) {
    Moon("moon", "月相罗盘", "浅紫米白"),
    Galaxy("galaxy", "银河星轨", "深靛夜空"),
    Astrolabe("astrolabe", "星盘指针", "古典仪器"),
    StarWindow("window", "星窗柔光", "蓝紫夜色"),

    // 她给的三张豆包图，去掉了右下角水印
    VeilOrbit("veil_orbit", "环轨浅紫", "浅紫大圆环", "veil_orbit.jpg"),
    DarkOrbit("dark_orbit", "磁场轨道", "深空弧线", "dark_orbit.jpg"),
    DarkAstrolabe("dark_astrolabe", "深空星盘", "罗马刻度", "dark_astrolabe.jpg"),

    /** 照她喜欢的那张图做的：一颗球，外面套一圈圈斜着的轨道。 */
    Orrery("orrery", "轨道仪", "球心与斜轨"),
    ;

    companion object {
        fun ofId(id: String?): GoSkin = entries.firstOrNull { it.id == id } ?: Moon
    }
}

private const val KEY_GO_SKIN = "go_skin"

fun loadGoSkin(context: Context): GoSkin =
    GoSkin.ofId(GamePrefs.get(context, KEY_GO_SKIN, GoSkin.Moon.id))

fun saveGoSkin(context: Context, skin: GoSkin) =
    GamePrefs.put(context, KEY_GO_SKIN, skin.id)

private const val KEY_BOARD_ALPHA = "go_board_alpha"

/** 棋盘透不透：1.0 是实心，越小越能看见背后的星轨。 */
fun loadBoardAlpha(context: Context): Float =
    (GamePrefs.get(context, KEY_BOARD_ALPHA, "0.88")?.toFloatOrNull() ?: 0.88f)
        .coerceIn(0.45f, 1f)

fun saveBoardAlpha(context: Context, value: Float) =
    GamePrefs.put(context, KEY_BOARD_ALPHA, value.coerceIn(0.45f, 1f).toString())

/**
 * 一套皮肤用到的所有颜色。
 *
 * 棋盘、网格、棋子、坐标、轨道环、按钮全从这里取，
 * 换肤就是换这一张表。
 */
data class GoSkinPalette(
    /** 背景上下渐变 */
    val bgTop: Color,
    val bgBottom: Color,
    /** 背景上的星点 */
    val starColor: Color,
    /** 轨道环 */
    val orbitColor: Color,
    /** 罗盘刻度 */
    val dialColor: Color,
    /** 月相圆点 */
    val moonDot: Color,
    /** 是否深色，深色时状态栏文字要反过来 */
    val dark: Boolean,
    /** 棋盘 */
    val boardFill: Color,
    val boardFillAlt: Color,
    val boardEdge: Color,
    val boardGlow: Color,
    /** 网格 */
    val gridLine: Color,
    val gridStar: Color,
    /** 坐标字 */
    val coord: Color,
    /** 棋子 */
    val stoneBlack: Color,
    val stoneBlackEdge: Color,
    val stoneWhite: Color,
    val stoneWhiteEdge: Color,
    /** 刚落子 */
    val lastRing: Color,
    /** 选了点还没确认 */
    val pendingRing: Color,
    /** 顶部信息卡 */
    val chipBg: Color,
    val chipBorder: Color,
    val chipText: Color,
    val chipSub: Color,
    /** 底部按钮 */
    val buttonBg: Color,
    val buttonBorder: Color,
    val buttonText: Color,
    /** 强调色：主按钮和提示 */
    val accent: Color,
)

/**
 * ELO-003：棋盘与星轨美术保留各套皮肤原色，但外壳（背景渐变、信息卡、按钮、强调色）
 * 统一收敛到共享月光紫 token，确保系统深色下不会变回旧黑底。
 */
fun paletteOf(skin: GoSkin): GoSkinPalette = rawPaletteOf(skin).copy(
    bgTop = MoonlightTokens.BgTop,
    bgBottom = MoonlightTokens.BgBottom,
    dark = false,
    chipBg = MoonlightTokens.CardBg,
    chipBorder = MoonlightTokens.CardBorder,
    chipText = MoonlightTokens.HeadInk,
    chipSub = MoonlightTokens.MutedInk,
    buttonBg = Color(0xCCFFFFFF),
    buttonBorder = MoonlightTokens.ChipBorder,
    buttonText = MoonlightTokens.AccentInk,
    accent = MoonlightTokens.AccentDeep,
)

private fun rawPaletteOf(skin: GoSkin): GoSkinPalette = when (skin) {
    // 图当底的那几套，颜色沿用最接近的那一套
    GoSkin.VeilOrbit -> paletteOf(GoSkin.Moon)
    GoSkin.DarkOrbit -> paletteOf(GoSkin.Galaxy)
    GoSkin.DarkAstrolabe -> paletteOf(GoSkin.Astrolabe)
    GoSkin.Orrery -> paletteOf(GoSkin.Astrolabe)

    // 浅色月相罗盘：低饱和薰衣草紫 + 米白
    GoSkin.Moon -> GoSkinPalette(
        bgTop = Color(0xFFF6F2FC),
        bgBottom = Color(0xFFE7DFF6),
        starColor = Color(0xFFB9A9DA),
        orbitColor = Color(0xFFCFC2E8),
        dialColor = Color(0xFFBFB0DB),
        moonDot = Color(0xFFD8C9EE),
        dark = false,
        boardFill = Color(0xFFFCF8F3),
        boardFillAlt = Color(0xFFF6EFE7),
        boardEdge = Color(0xFFE3D8EA),
        boardGlow = Color(0x33B9A0E0),
        gridLine = Color(0xFF8B7EA6),
        gridStar = Color(0xFF6F6091),
        coord = Color(0xFF6B5F85),
        stoneBlack = Color(0xFF443C55),
        stoneBlackEdge = Color(0xFF1E1828),
        stoneWhite = Color(0xFFFFFDF9),
        stoneWhiteEdge = Color(0xFFD9D0E4),
        lastRing = Color(0xFFB39DDB),
        pendingRing = Color(0xFF7E6BB5),
        chipBg = Color(0xF2FFFFFF),
        chipBorder = Color(0x33A896C9),
        chipText = Color(0xFF40365A),
        chipSub = Color(0xFF7B6E96),
        buttonBg = Color(0xFFEFE8FA),
        buttonBorder = Color(0xFFD9CDEE),
        buttonText = Color(0xFF4E4270),
        accent = Color(0xFF7E6BB5),
    )

    // 深色银河星轨：深靛紫夜空
    GoSkin.Galaxy -> GoSkinPalette(
        bgTop = Color(0xFF0D0A1C),
        bgBottom = Color(0xFF221A3E),
        starColor = Color(0xFFE8DEFF),
        orbitColor = Color(0x66C4AEF5),
        dialColor = Color(0x559C8ACB),
        moonDot = Color(0xFFDDD2F5),
        dark = true,
        boardFill = Color(0xE6EAE4F5),
        boardFillAlt = Color(0xD9DFD7F0),
        boardEdge = Color(0x884E4270),
        boardGlow = Color(0x66A87CF0),
        gridLine = Color(0xFF7C6EA0),
        gridStar = Color(0xFF5E4F84),
        coord = Color(0xFF3D3355),
        stoneBlack = Color(0xFF3A3350),
        stoneBlackEdge = Color(0xFF0B0818),
        stoneWhite = Color(0xFFFFFFFF),
        stoneWhiteEdge = Color(0xFFC9BFE0),
        lastRing = Color(0xFFB388FF),
        pendingRing = Color(0xFF8E6BE0),
        chipBg = Color(0x2EFFFFFF),
        chipBorder = Color(0x4DB9A8E8),
        chipText = Color(0xFFF1EBFF),
        chipSub = Color(0xFFB0A4CC),
        buttonBg = Color(0x24FFFFFF),
        buttonBorder = Color(0x4DB9A8E8),
        buttonText = Color(0xFFEDE6FF),
        accent = Color(0xFFB388FF),
    )

    // 古典星盘指针：深灰紫 + 线描仪器
    GoSkin.Astrolabe -> GoSkinPalette(
        bgTop = Color(0xFF241F30),
        bgBottom = Color(0xFF3A3450),
        starColor = Color(0xFFE6DFF5),
        orbitColor = Color(0x59C0B4DE),
        dialColor = Color(0x66AFA3CE),
        moonDot = Color(0xFFD6CBE8),
        dark = true,
        boardFill = Color(0xFFC3BCD2),
        boardFillAlt = Color(0xFFB6AEC8),
        boardEdge = Color(0xFF6B6288),
        boardGlow = Color(0x33D8CFF0),
        gridLine = Color(0xFF6E6588),
        gridStar = Color(0xFF554A70),
        coord = Color(0xFF2F2842),
        stoneBlack = Color(0xFF342D46),
        stoneBlackEdge = Color(0xFF100C1A),
        stoneWhite = Color(0xFFF9F6FF),
        stoneWhiteEdge = Color(0xFFBEB4D4),
        lastRing = Color(0xFFE4D9FF),
        pendingRing = Color(0xFF8F7DC4),
        chipBg = Color(0x33FFFFFF),
        chipBorder = Color(0x4DB4A8D6),
        chipText = Color(0xFFF0EAFA),
        chipSub = Color(0xFFB6AAD0),
        buttonBg = Color(0x2BFFFFFF),
        buttonBorder = Color(0x4DB4A8D6),
        buttonText = Color(0xFFF0EAFA),
        accent = Color(0xFFC9BAF0),
    )

    // 梦幻星窗柔光：蓝紫夜色 + 白色圆角盘
    GoSkin.StarWindow -> GoSkinPalette(
        bgTop = Color(0xFF232446),
        bgBottom = Color(0xFF4B4E7C),
        starColor = Color(0xFFEDEBFF),
        orbitColor = Color(0x4DD8D4FF),
        dialColor = Color(0x3DADA8DA),
        moonDot = Color(0xFFE3DFFF),
        dark = true,
        boardFill = Color(0xFFFFFFFF),
        boardFillAlt = Color(0xFFF6F4FE),
        boardEdge = Color(0xFFD6D2EC),
        boardGlow = Color(0x66B9A8FF),
        gridLine = Color(0xFFB7B0D2),
        gridStar = Color(0xFF8C84AD),
        coord = Color(0xFF6B6590),
        stoneBlack = Color(0xFF3B3555),
        stoneBlackEdge = Color(0xFF12102A),
        stoneWhite = Color(0xFFFEFDFF),
        stoneWhiteEdge = Color(0xFFD3CEEA),
        lastRing = Color(0xFF9C7BFF),
        pendingRing = Color(0xFF7B62D8),
        chipBg = Color(0x40FFFFFF),
        chipBorder = Color(0x59D8D4FF),
        chipText = Color(0xFFF4F1FF),
        chipSub = Color(0xFFC0BCE0),
        buttonBg = Color(0xF2FFFFFF),
        buttonBorder = Color(0x33B9B2E0),
        buttonText = Color(0xFF5B4E86),
        accent = Color(0xFF8E74E8),
    )
}
