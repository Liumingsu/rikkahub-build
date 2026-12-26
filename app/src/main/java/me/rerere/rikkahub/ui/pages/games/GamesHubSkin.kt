package me.rerere.rikkahub.ui.pages.games

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.material3.Material3
import dev.chrisbanes.haze.hazeSource
import java.io.File
import kotlin.random.Random
import me.rerere.rikkahub.data.datastore.DisplayMaterialMode
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy

/**
 * 游戏页液态玻璃皮肤。
 *
 * 和首页共用同一套「暖金 / 靛蓝 / 玫瑰 / 月白」光晕语言，但游戏页是独立调色：
 * 浅色像晨光里的冰蓝玻璃，深色像暮色里的深靛玻璃。颜色全部集中在这里，
 * 页面里不出现硬编码色值；玻璃本身用 Haze 实时模糊游戏页背景层（层叠在背景之上的
 * 所有玻璃卡片只模糊背景，不互相串色）。
 */
@Immutable
internal data class GamesHubSkin(
    val dark: Boolean,
    val bgTop: Color,
    val bgMid: Color,
    val bgBottom: Color,
    val warmGlow: Color,
    val coolGlow: Color,
    val roseGlow: Color,
    val moonGlow: Color,
    val vignette: Color,
    val starDust: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val gold: Color,
    val warning: Color,
    val hairline: Color,
    val tileFillTop: Color,
    val tileFillBottom: Color,
    val tileHighlight: Color,
    val tileIcon: Color,
    val tileLabel: Color,
    val tileHint: Color,
    val panelFillTop: Color,
    val panelFillBottom: Color,
    val dialogFill: Color,
    val pillFill: Color,
    val pillFillActive: Color,
    val pillText: Color,
    val pillTextActive: Color,
    val edgeGlint: Color,
    val edgeBase: Color,
    val topBarScrolled: Color,
)

private val DarkGamesSkin = GamesHubSkin(
    dark = true,
    bgTop = Color(0xFF03050C),
    bgMid = Color(0xFF081022),
    bgBottom = Color(0xFF111A3A),
    warmGlow = Color(0xFFF3D697),
    coolGlow = Color(0xFF5B78D6),
    roseGlow = Color(0xFFA586C8),
    moonGlow = Color(0xFFB9CDF0),
    vignette = Color(0xFF010309).copy(alpha = 0.58f),
    starDust = Color(0xFFE6EEFF),
    textPrimary = Color(0xFFF2F2F6),
    textSecondary = Color(0xFFD9DCE6),
    textTertiary = Color.White.copy(alpha = 0.62f),
    gold = Color(0xFFF3D697),
    warning = Color(0xFFFFB4A8),
    hairline = Color(0xFFC6A769).copy(alpha = 0.22f),
    tileFillTop = Color.White.copy(alpha = 0.11f),
    tileFillBottom = Color(0xFF8EA2CC).copy(alpha = 0.06f),
    tileHighlight = Color.White.copy(alpha = 0.16f),
    tileIcon = Color.White.copy(alpha = 0.95f),
    tileLabel = Color(0xFFF6F6FA),
    tileHint = Color.White.copy(alpha = 0.72f),
    panelFillTop = Color(0xFF101A30).copy(alpha = 0.86f),
    panelFillBottom = Color(0xFF070C18).copy(alpha = 0.90f),
    dialogFill = Color(0xFF0D1526),
    pillFill = Color.White.copy(alpha = 0.09f),
    pillFillActive = Color(0xFFF3D697).copy(alpha = 0.22f),
    pillText = Color(0xFFF2F2F5),
    pillTextActive = Color(0xFFFBE8BC),
    edgeGlint = Color(0xFFFFF4DC),
    edgeBase = Color.White.copy(alpha = 0.16f),
    topBarScrolled = Color(0xFF070C18).copy(alpha = 0.88f),
)

private val LightGamesSkin = GamesHubSkin(
    dark = false,
    bgTop = Color(0xFFF8FBFF),
    bgMid = Color(0xFFEDF4FD),
    bgBottom = Color(0xFFDDE9FB),
    warmGlow = Color(0xFFFFE3C4),
    coolGlow = Color(0xFFADC6F0),
    roseGlow = Color(0xFFD3C9F3),
    moonGlow = Color.White,
    vignette = Color(0xFF93A9CE).copy(alpha = 0.20f),
    starDust = Color.White,
    textPrimary = Color(0xFF182131),
    textSecondary = Color(0xFF2A3446).copy(alpha = 0.82f),
    textTertiary = Color(0xFF2A3446).copy(alpha = 0.66f),
    gold = Color(0xFF7D5F29),
    warning = Color(0xFFB3261E),
    hairline = Color(0xFF91A7CB).copy(alpha = 0.30f),
    tileFillTop = Color.White.copy(alpha = 0.44f),
    tileFillBottom = Color(0xFFE3EEFF).copy(alpha = 0.26f),
    tileHighlight = Color.White.copy(alpha = 0.58f),
    tileIcon = Color(0xFF1E2A3D).copy(alpha = 0.92f),
    tileLabel = Color(0xFF1B2638),
    tileHint = Color(0xFF2A3446).copy(alpha = 0.80f),
    panelFillTop = Color.White.copy(alpha = 0.82f),
    panelFillBottom = Color(0xFFEDF4FF).copy(alpha = 0.76f),
    dialogFill = Color(0xFFF5F8FF),
    pillFill = Color.White.copy(alpha = 0.44f),
    pillFillActive = Color.White.copy(alpha = 0.80f),
    pillText = Color(0xFF223044),
    pillTextActive = Color(0xFF6B4F20),
    edgeGlint = Color.White,
    edgeBase = Color.White.copy(alpha = 0.64f),
    topBarScrolled = Color(0xFFF3F7FF).copy(alpha = 0.90f),
)

internal fun gamesHubSkin(dark: Boolean): GamesHubSkin = if (dark) DarkGamesSkin else LightGamesSkin

/** 沿玻璃卡片描边流动的一圈流光角度（0..360）。页面 rememberInfiniteTransition 提供，卡片只读。 */
internal val LocalGamesEdgeFlow = compositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

/**
 * 液态玻璃流光边：圆角描边 + 一段绕边慢慢转的暖金高光（与首页 homeFlowingEdge 同一手法）。
 * 只画描边，不改变内容；圆角自动跟随 [shape]（非 RoundedCornerShape 时退回 24dp）。
 */
@Composable
internal fun Modifier.gamesFlowingEdge(
    shape: Shape,
    skin: GamesHubSkin,
    width: Dp = 1.dp,
): Modifier {
    val flow = LocalGamesEdgeFlow.current
    return drawWithCache {
        val center = Offset(size.width / 2f, size.height / 2f)
        val strokeWidth = width.toPx()
        val inset = strokeWidth / 2f
        val corner = ((shape as? RoundedCornerShape)?.topStart?.toPx(size, this) ?: 24.dp.toPx())
            .let { (it - inset).coerceAtLeast(0f) }
        val radius = CornerRadius(corner, corner)
        val topLeft = Offset(inset, inset)
        val drawSize = Size(
            (size.width - strokeWidth).coerceAtLeast(0f),
            (size.height - strokeWidth).coerceAtLeast(0f),
        )
        val stroke = Stroke(width = strokeWidth)
        val glint = Brush.sweepGradient(
            colorStops = arrayOf(
                0.00f to Color.Transparent,
                0.13f to Color.Transparent,
                0.20f to skin.edgeGlint.copy(alpha = if (skin.dark) 0.62f else 0.88f),
                0.235f to Color.White.copy(alpha = if (skin.dark) 0.96f else 1f),
                0.275f to skin.edgeGlint.copy(alpha = if (skin.dark) 0.45f else 0.62f),
                0.35f to Color.Transparent,
                0.78f to Color.Transparent,
                0.86f to skin.edgeGlint.copy(alpha = 0.20f),
                1.00f to Color.Transparent,
            ),
            center = center,
        ) as ShaderBrush
        onDrawWithContent {
            glint.transform = Matrix().apply {
                translate(center.x, center.y)
                rotateZ(flow.value)
                translate(-center.x, -center.y)
            }
            drawContent()
            drawRoundRect(
                brush = SolidColor(skin.edgeBase),
                topLeft = topLeft,
                size = drawSize,
                cornerRadius = radius,
                style = stroke,
            )
            drawRoundRect(
                brush = glint,
                topLeft = topLeft,
                size = drawSize,
                cornerRadius = radius,
                style = stroke,
            )
        }
    }
}

/**
 * 玻璃小卡片（游戏入口、小按钮）：实时模糊背景 + 竖向玻璃渐变 + 顶部高光 + 流光边。
 * 只应配合 `hazeState`（页面主背景的 hazeSource）使用。
 */
@Composable
internal fun Modifier.gamesGlassTile(
    shape: Shape,
    skin: GamesHubSkin,
    hazeState: HazeState,
    blurRadius: Dp = 10.dp,
): Modifier {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    val base = material.interfaceBlurRadius
    val radius = material.capBlurRadius(
        when {
            material.mode == DisplayMaterialMode.FOLLOW_THEME -> if (skin.dark) blurRadius else blurRadius - 1.dp
            // 其它档位由统一滑杆决定；预览小卡传更小的 blurRadius，按相对偏移跟着缩
            material.glassMode -> base + 2.dp + (blurRadius - 10.dp)
            else -> base + (blurRadius - 10.dp)
        }
    )
    if (!material.pageRealtime) {
        // 纯色 / 实时渲染关闭 / 系统降级：不挂 Haze，改为不透明合成底色 + 静态描边
        return this
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(skin.tileFillTop.compositeOver(skin.bgMid), skin.tileFillBottom.compositeOver(skin.bgMid)),
                ),
                shape,
            )
            .border(1.dp, skin.edgeBase, shape)
    }
    return this
        .clip(shape)
        .hazeBlur(
            input = HazeInput.Sources(hazeState),
            style = HazeBlurStyle.Material3 { blurRadius(radius) },
        )
        .background(Brush.verticalGradient(listOf(skin.tileFillTop, skin.tileFillBottom)), shape)
        .background(
            Brush.verticalGradient(
                0f to skin.tileHighlight,
                0.42f to Color.Transparent,
                1f to Color.Transparent,
            ),
            shape,
        )
        .gamesFlowingEdge(shape = shape, skin = skin, width = 1.15.dp)
}

/** 玻璃胶囊按钮 / 选项（取消、完成、标签、相册选择等）。active 时底色和描边更亮。 */
@Composable
internal fun Modifier.gamesGlassPill(
    shape: Shape,
    skin: GamesHubSkin,
    hazeState: HazeState,
    active: Boolean = false,
): Modifier {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    val base = material.interfaceBlurRadius
    val radius = material.capBlurRadius(
        when {
            material.mode == DisplayMaterialMode.FOLLOW_THEME -> if (skin.dark) 10.dp else 9.dp
            material.glassMode -> base + 2.dp
            else -> base
        }
    )
    val fill = if (active) skin.pillFillActive else skin.pillFill
    if (!material.pageRealtime) {
        return this
            .clip(shape)
            .background(fill.compositeOver(skin.bgMid), shape)
            .border(1.dp, skin.edgeBase, shape)
    }
    return this
        .clip(shape)
        .hazeBlur(
            input = HazeInput.Sources(hazeState),
            style = HazeBlurStyle.Material3 { blurRadius(radius) },
        )
        .background(fill, shape)
        .gamesFlowingEdge(shape = shape, skin = skin, width = if (active) 1.25.dp else 1.dp)
}

/** 大块玻璃面板（账户卡、编辑面板）：更强的背景模糊 + 面板渐变 + 流光边。 */
@Composable
internal fun Modifier.gamesGlassPanel(
    shape: Shape,
    skin: GamesHubSkin,
    hazeState: HazeState,
    blurRadius: Dp = 18.dp,
): Modifier {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    val base = material.interfaceBlurRadius
    val radius = material.capBlurRadius(
        when {
            material.mode == DisplayMaterialMode.FOLLOW_THEME -> blurRadius
            material.glassMode -> base + 8.dp
            else -> base + 6.dp
        }
    )
    if (!material.pageRealtime) {
        return this
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(skin.panelFillTop.compositeOver(skin.bgMid), skin.panelFillBottom.compositeOver(skin.bgMid)),
                ),
                shape,
            )
            .border(1.dp, skin.edgeBase, shape)
    }
    return this
        .clip(shape)
        .hazeBlur(
            input = HazeInput.Sources(hazeState),
            style = HazeBlurStyle.Material3 { blurRadius(radius) },
        )
        .background(Brush.verticalGradient(listOf(skin.panelFillTop, skin.panelFillBottom)), shape)
        .gamesFlowingEdge(shape = shape, skin = skin, width = 1.1.dp)
}

/**
 * 整页背景层：默认玻璃渐变 + 光晕 + 星尘；选了相册图时原图铺满，再叠可读性蒙层。
 * 这里就是 Haze 的采样源（hazeSource），所有玻璃卡片盖在它上面做实时模糊。
 */
@Composable
internal fun GamesHubBackdrop(
    prefs: GamesHubPrefs,
    skin: GamesHubSkin,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
) {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(if (material.pageRealtime) Modifier.hazeSource(hazeState) else Modifier),
    ) {
        GamesBackdropArtwork(prefs = prefs, skin = skin)
    }
}

/**
 * 背景画面本体（不含 hazeSource）。默认背景与预览卡共用这一份，保证「预览 = 实际」；
 * 预览卡在自己的 hazeSource Box 里调用它。
 */
@Composable
internal fun GamesBackdropArtwork(
    prefs: GamesHubPrefs,
    skin: GamesHubSkin,
) {
    val imageFile = remember(prefs.backgroundPath) {
        prefs.backgroundPath?.let { File(it) }?.takeIf { it.isFile }
    }
    Box(Modifier.fillMaxSize()) {
        // 兜底底色：相册图还在解码 / 已丢失时也不会露白
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to skin.bgTop,
                        0.48f to skin.bgMid,
                        1f to skin.bgBottom,
                    ),
                ),
        )
        if (imageFile != null) {
            // 相册大图：交给 Coil 在 IO 线程按目标尺寸解码（比 BitmapFactory 整图更稳），只读文件路径
            AsyncImage(
                model = imageFile,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // 有图时减弱默认光晕和星尘，只保留一点游戏页的呼吸感
            GamesGlowField(skin = skin, strength = 0.55f)
            if (skin.dark) GamesStarDust(skin = skin, strength = 0.55f)
            GamesPhotoScrim(skin = skin)
        } else {
            GamesGlowField(skin = skin, strength = 1f)
            if (skin.dark) GamesStarDust(skin = skin, strength = 1f)
        }
        GamesVignette(skin = skin, strength = if (imageFile != null) 1f else 0.85f)
    }
}

/** 相册背景上的可读性蒙层：顶部/底部稍重（顶栏和说明文字区），中段轻一点让画面透出来。 */
@Composable
private fun GamesPhotoScrim(skin: GamesHubSkin) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                if (skin.dark) {
                    Brush.verticalGradient(
                        0f to Color(0xFF03060D).copy(alpha = 0.58f),
                        0.22f to Color(0xFF03060D).copy(alpha = 0.26f),
                        0.62f to Color(0xFF03060D).copy(alpha = 0.30f),
                        1f to Color(0xFF03060D).copy(alpha = 0.70f),
                    )
                } else {
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.64f),
                        0.24f to Color.White.copy(alpha = 0.34f),
                        0.66f to Color.White.copy(alpha = 0.38f),
                        1f to Color.White.copy(alpha = 0.66f),
                    )
                },
            ),
    )
}

/** 默认背景的光晕：暖金余晖（右上）、靛蓝水色（左侧）、月白（中部）、玫瑰紫（右下）。 */
@Composable
private fun GamesGlowField(skin: GamesHubSkin, strength: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        fun glow(center: Offset, radius: Float, color: Color, alpha: Float) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = alpha * strength), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }
        glow(Offset(w * 0.94f, h * 0.08f), w * 0.78f, skin.warmGlow, if (skin.dark) 0.26f else 0.34f)
        glow(Offset(w * 0.02f, h * 0.50f), w * 0.92f, skin.coolGlow, if (skin.dark) 0.26f else 0.30f)
        glow(Offset(w * 0.50f, h * 0.34f), w * 0.66f, skin.moonGlow, if (skin.dark) 0.16f else 0.24f)
        glow(Offset(w * 0.96f, h * 0.88f), w * 0.76f, skin.roseGlow, if (skin.dark) 0.18f else 0.26f)
        if (skin.dark) {
            glow(Offset(w * 0.44f, h * 1.03f), w * 0.86f, Color(0xFF3A5AA8), 0.26f)
        } else {
            glow(Offset(w * 0.44f, h * 1.03f), w * 0.86f, Color(0xFFB9CEF2), 0.22f)
        }
    }
}

private data class StarDust(val x: Float, val y: Float, val radius: Float, val alpha: Float)

/** 深色模式的细小星尘（固定种子，每次进入位置一致，不做逐帧动画以省电）。 */
@Composable
private fun GamesStarDust(skin: GamesHubSkin, strength: Float) {
    val stars = remember {
        val random = Random(20261221)
        List(64) {
            StarDust(
                x = random.nextFloat(),
                y = random.nextFloat(),
                radius = 0.5f + random.nextFloat() * 1.05f,
                alpha = 0.16f + random.nextFloat() * 0.42f,
            )
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        stars.forEach { star ->
            drawCircle(
                color = skin.starDust.copy(alpha = star.alpha * strength),
                radius = star.radius.dp.toPx(),
                center = Offset(w * star.x, h * star.y),
            )
        }
    }
}

/** 暗角：把视线收在页面中部，同时压住四角让顶栏与底部说明更清楚。 */
@Composable
private fun GamesVignette(skin: GamesHubSkin, strength: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to Color.Transparent,
                    0.56f to Color.Transparent,
                    1f to skin.vignette.copy(alpha = skin.vignette.alpha * strength),
                ),
                center = Offset(w * 0.5f, h * 0.38f),
                radius = h * 0.72f,
            ),
            topLeft = Offset.Zero,
            size = size,
        )
    }
}
