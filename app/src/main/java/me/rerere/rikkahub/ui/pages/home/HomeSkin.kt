package me.rerere.rikkahub.ui.pages.home

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.material3.Material3
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.glass.OpticalSizeValue
import dev.chrisbanes.haze.glass.RefractionProfile
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.DisplayMaterialMode
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.ResolvedMaterial
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy

/** 内置默认底图：用户提供的 Aru 美化包「一滴泪」resource-2 的夜色版，放在 assets/home/ 下。 */
internal const val HOME_BACKDROP_ASSET = "home/yidilei_bg.jpg"

/** 浅色版底图：由同一张「一滴泪」派生的雾蓝纸面 + 墨色涟漪，避免浅色模式整屏刷白看不见底图。 */
internal const val HOME_BACKDROP_LIGHT_ASSET = "home/yidilei_light.jpg"

/** 首页边框流光进度（0..360°），整页共用一条无限动画，避免每个玻璃片各开一份动画。 */
internal val LocalHomeEdgeFlow = compositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

/** 底图里水滴 + 涟漪的纵向下沿位置（1045..1254 / 2194 px ≈ 47.6%..57.2%）。 */
internal const val HOME_ARTWORK_DROP_BOTTOM = 0.572f

/**
 * 首页「一滴泪」皮肤色板。
 *
 * - 深色取自 Aru 包的 dark 方案：夜蓝底（#04070D → #0C1430）、暖金 atmosphere（#F3D696）、
 *   浅灰文字（#D6D6D6）；玻璃片是压在深色半透明上的暖白细描边。
 * - 浅色取自 Aru 包的 light 方案：雾蓝纸面、暖棕描边、墨色文字，同样是浅色玻璃片。
 */
@Immutable
internal data class HomeSkin(
    val dark: Boolean,
    // 页面底色与水彩光晕
    val bgTop: Color,
    val bgMid: Color,
    val bgBottom: Color,
    val warmGlow: Color,
    val coolGlow: Color,
    val roseGlow: Color,
    val moonGlow: Color,
    val vignette: Color,
    // 文字与点缀
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val gold: Color,
    val hairline: Color,
    // 身份主卡（Haze 液态玻璃）
    val heroTint: Color,
    val heroBorder: Color,
    // 组件玻璃片
    val tileFillTop: Color,
    val tileFillBottom: Color,
    val tileBorder: Color,
    val tileHighlight: Color,
    val tileIcon: Color,
    val tileLabel: Color,
    // 编辑面板
    val panelFillTop: Color,
    val panelFillBottom: Color,
    val panelBorder: Color,
    // 胶囊按钮 / 编辑标签
    val pillFill: Color,
    val pillFillActive: Color,
    val pillBorder: Color,
    val pillText: Color,
    val pillTextActive: Color,
    // 头像
    val avatarHalo: Color,
    val avatarPlateTop: Color,
    val avatarPlateBottom: Color,
    val avatarInitial: Color,
    val avatarRing: Color,
    // 编辑态收起角标
    val badgeFill: Color,
    val badgeIcon: Color,
    // 液态玻璃：流动高光边 + 暗色星尘
    val edgeGlint: Color,
    val edgeBase: Color,
    val starDust: Color,
)

private val DarkHomeSkin = HomeSkin(
    dark = true,
    bgTop = Color(0xFF03050B),
    bgMid = Color(0xFF070D1B),
    bgBottom = Color(0xFF0C1430),
    warmGlow = Color(0xFFF3D697),
    coolGlow = Color(0xFF5B78D6),
    roseGlow = Color(0xFFA586C8),
    moonGlow = Color(0xFFB9CDF0),
    vignette = Color(0xFF02040B).copy(alpha = 0.55f),
    // 夜色水面上的玻璃：底图看得见，正文保持亮而不刺
    textPrimary = Color(0xFFF1F1F4),
    textSecondary = Color(0xFFDDDDE4),
    textTertiary = Color(0xFFFFFFFF).copy(alpha = 0.66f),
    gold = Color(0xFFF3D697),
    hairline = Color(0xFFC6A769).copy(alpha = 0.20f),
    // 液态玻璃要清透：tint 只留薄薄一层，折射与模糊让底图透出来
    heroTint = Color(0xFF0A1020).copy(alpha = 0.22f),
    heroBorder = Color(0xFFD6C08E).copy(alpha = 0.30f),
    tileFillTop = Color(0xFFFFFFFF).copy(alpha = 0.10f),
    tileFillBottom = Color(0xFF8EA2CC).copy(alpha = 0.055f),
    tileBorder = Color(0xFFFFFFFF).copy(alpha = 0.20f),
    tileHighlight = Color(0xFFFFFFFF).copy(alpha = 0.14f),
    tileIcon = Color(0xFFFFFFFF).copy(alpha = 0.94f),
    tileLabel = Color(0xFFF4F4F7).copy(alpha = 0.92f),
    panelFillTop = Color(0xFF0E1528).copy(alpha = 0.84f),
    panelFillBottom = Color(0xFF070B16).copy(alpha = 0.88f),
    panelBorder = Color(0xFFFFFFFF).copy(alpha = 0.18f),
    pillFill = Color(0xFFFFFFFF).copy(alpha = 0.085f),
    pillFillActive = Color(0xFFF3D697).copy(alpha = 0.20f),
    pillBorder = Color(0xFFFFFFFF).copy(alpha = 0.22f),
    pillText = Color(0xFFF2F2F5),
    pillTextActive = Color(0xFFF8E4B4),
    avatarHalo = Color(0xFFF3D697).copy(alpha = 0.28f),
    avatarPlateTop = Color(0xFF26314D),
    avatarPlateBottom = Color(0xFF101728),
    avatarInitial = Color(0xFFF3E4C4),
    avatarRing = Color(0xFFF6E7C8).copy(alpha = 0.75f),
    badgeFill = Color(0xFF0A101E).copy(alpha = 0.92f),
    badgeIcon = Color(0xFFF3D697),
    edgeGlint = Color(0xFFFFF4DC),
    edgeBase = Color(0xFFFFFFFF).copy(alpha = 0.15f),
    starDust = Color(0xFFE6EEFF),
)

private val LightHomeSkin = HomeSkin(
    dark = false,
    bgTop = Color(0xFFF8FBFF),
    bgMid = Color(0xFFEEF5FD),
    bgBottom = Color(0xFFE1ECFA),
    warmGlow = Color(0xFFFFE2C2),
    coolGlow = Color(0xFFAFC6F0),
    roseGlow = Color(0xFFCFC6F1),
    moonGlow = Color(0xFFFFFFFF),
    vignette = Color(0xFF9FB3D6).copy(alpha = 0.16f),
    // 「昼雾」：纸白里透出淡蓝水色；文字用深墨蓝，玻璃片半透明不清漆
    textPrimary = Color(0xFF182131),
    textSecondary = Color(0xFF1B2433).copy(alpha = 0.76f),
    textTertiary = Color(0xFF1B2433).copy(alpha = 0.70f),
    gold = Color(0xFF7D5F29),
    hairline = Color(0xFF91A7CB).copy(alpha = 0.26f),
    heroTint = Color(0xFFFFFFFF).copy(alpha = 0.20f),
    heroBorder = Color(0xFFFFFFFF).copy(alpha = 0.82f),
    tileFillTop = Color(0xFFFFFFFF).copy(alpha = 0.26f),
    tileFillBottom = Color(0xFFDCE9FF).copy(alpha = 0.14f),
    tileBorder = Color(0xFFFFFFFF).copy(alpha = 0.72f),
    tileHighlight = Color(0xFFFFFFFF).copy(alpha = 0.42f),
    tileIcon = Color(0xFF1E2A3D).copy(alpha = 0.90f),
    tileLabel = Color(0xFF1E2A3D).copy(alpha = 0.86f),
    panelFillTop = Color(0xFFFFFFFF).copy(alpha = 0.76f),
    panelFillBottom = Color(0xFFE9F2FF).copy(alpha = 0.68f),
    panelBorder = Color(0xFFFFFFFF).copy(alpha = 0.90f),
    pillFill = Color(0xFFFFFFFF).copy(alpha = 0.32f),
    pillFillActive = Color(0xFFFFFFFF).copy(alpha = 0.62f),
    pillBorder = Color(0xFFFFFFFF).copy(alpha = 0.82f),
    pillText = Color(0xFF223044),
    pillTextActive = Color(0xFF6B4F20),
    avatarHalo = Color(0xFFFFE8C5).copy(alpha = 0.85f),
    avatarPlateTop = Color(0xFFD7E5FF),
    avatarPlateBottom = Color(0xFFFFFFFF),
    avatarInitial = Color(0xFF182131),
    avatarRing = Color(0xFFFFFFFF).copy(alpha = 0.98f),
    badgeFill = Color(0xFFFFFFFF).copy(alpha = 0.92f),
    badgeIcon = Color(0xFF7D5F29),
    edgeGlint = Color(0xFFFFFFFF),
    edgeBase = Color(0xFFFFFFFF).copy(alpha = 0.58f),
    starDust = Color(0xFFFFFFFF),
)

internal fun homeSkin(dark: Boolean): HomeSkin = if (dark) DarkHomeSkin else LightHomeSkin

/** 从 assets 异步读入当前深浅模式的内置底图；读不到时返回 null，页面仍有渐变 + 光晕兜底。 */
@Composable
internal fun rememberHomeArtwork(dark: Boolean): ImageBitmap? {
    val context = LocalContext.current
    val asset = if (dark) HOME_BACKDROP_ASSET else HOME_BACKDROP_LIGHT_ASSET
    val artwork by produceState<ImageBitmap?>(initialValue = null, context, asset) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(asset).use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    return artwork
}

/**
 * 顶部身份主卡的 Haze 液态玻璃样式：真实模糊 + 边缘折射 + 镜面高光。
 * 构造方式与 `LiquidGlass.kt` 的 `liquidGlassBubble` 保持一致（2.1.0 起样式按实例比较，需要 remember）。
 */
@Composable
internal fun rememberHeroGlassStyle(
    heroShape: RoundedCornerShape,
    skin: HomeSkin,
    material: ResolvedMaterial,
): GlassStyle = remember(heroShape, skin, material) {
        val base = material.interfaceBlurRadius
        // 跟随主题保留旧皮半径（暗 9 / 亮 7）；玻璃档由滑杆决定并略增一档；其余档位用统一半径
        val glassBlur = material.capBlurRadius(
            if (material.glassMode) base + 2.dp else base + if (skin.dark) (-3).dp else (-5).dp
        )
        GlassStyle.clear.then {
            shape(heroShape)
            backgroundColor(Color.Transparent)
            tint(skin.heroTint.copy(alpha = skin.heroTint.alpha.coerceIn(0.16f, 0.42f)))
            optics(
                GlassOptics.clear.copy(
                    refractionStrength = if (material.glassMode) 1.0f else 0.92f,
                    refractionHeightFraction = 0.34f,
                    refractionDisplacement = 20.dp,
                    refractionProfile = RefractionProfile.Edge(16.dp),
                    depth = OpticalSizeValue.Fixed(if (material.glassMode) 0.92f else 0.86f),
                    // 玻璃要清透：模糊只做薄薄一层，保留底图里的水纹与星点
                    blurRadius = OpticalSizeValue.Fixed(glassBlur),
                    refractionDetailIntensity = 0.90f,
                )
            )
            edgeShadow(Color.Black.copy(alpha = if (skin.dark) 0.30f else 0.12f))
            edgeSoftness(0.7.dp)
            ambientResponse(if (skin.dark) 0.18f else 0.30f)
            specularIntensity(if (skin.dark) 0.58f else 0.72f)
            specularExponent(24f)
            fresnelExponent(2.8f)
            lightPosition(Alignment.TopStart)
            if (skin.dark) {
                contrast(0.06f)
                whitePoint(-0.18f)
            }
        }
    }

/**
 * 首页主卡的统一材质入口。
 * - 玻璃档（含「跟随主题」启用实时渲染时的旧皮肤）：hazeGlass 折射 + 流光边。
 * - 半透明/磨砂档：只做实时 hazeBlur，不做折射高光。
 * - 纯色档、或用户关闭页面实时渲染/系统降级：不挂 Haze，回退到不透明合成底色 + 静态描边。
 */
@Composable
internal fun Modifier.homeHeroGlass(
    heroShape: RoundedCornerShape,
    skin: HomeSkin,
    hazeState: HazeState,
): Modifier {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    val base = material.interfaceBlurRadius
    val legacyGlass = material.mode == DisplayMaterialMode.FOLLOW_THEME && material.enabled
    val glassLook = material.glassMode || legacyGlass
    val frostedBlur = material.capBlurRadius(
        if (material.glassMode) base + 2.dp else base + if (skin.dark) (-3).dp else (-5).dp
    )
    val staticFill = skin.heroTint.compositeOver(skin.bgMid)
    return when {
        material.pageRealtime && glassLook -> {
            val style = rememberHeroGlassStyle(heroShape, skin, material)
            this
                .hazeGlass(
                    input = HazeInput.Sources(hazeState),
                    style = style,
                )
                .clip(heroShape)
                .homeFlowingEdge(shape = heroShape, skin = skin, width = 1.4.dp)
        }
        material.pageRealtime -> this
            .clip(heroShape)
            .hazeBlur(
                input = HazeInput.Sources(hazeState),
                style = HazeBlurStyle.Material3 { blurRadius(frostedBlur) },
            )
            .background(skin.heroTint, heroShape)
            .homeFlowingEdge(shape = heroShape, skin = skin, width = 1.4.dp)
        else -> this
            .clip(heroShape)
            .background(staticFill, heroShape)
            .border(1.dp, skin.heroBorder, heroShape)
    }
}

/**
 * 液态玻璃的流动高光边：一圈细描边，底边常亮，另有一小段白/暖金流光沿边框慢慢旋转。
 * 角度来自整页共用的 [LocalHomeEdgeFlow]；在绘制阶段读取，不触发重组。
 */
@Composable
internal fun Modifier.homeFlowingEdge(
    shape: Shape,
    skin: HomeSkin,
    width: Dp = 1.dp,
): Modifier {
    val flow = LocalHomeEdgeFlow.current
    return drawWithCache {
        val center = Offset(size.width / 2f, size.height / 2f)
        val strokeWidth = width.toPx()
        val inset = strokeWidth / 2f
        val corner = ((shape as? RoundedCornerShape)?.topStart?.toPx(size, this) ?: 24.dp.toPx())
            .let { (it - inset).coerceAtLeast(0f) }
        val radius = CornerRadius(corner, corner)
        val topLeft = Offset(inset, inset)
        val drawSize = Size((size.width - strokeWidth).coerceAtLeast(0f), (size.height - strokeWidth).coerceAtLeast(0f))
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
            // 只转 sweep 渐变本身，不能转画布：转画布会把圆角矩形的轮廓一起转歪，
            // 流光就会变成卡片里划过的一条斜线。几何形状保持静止，高光角度绕中心走。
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

/** 玻璃组件片的修饰符：真实模糊（Haze blur）+ 清透半透明渐变 + 顶部高光 + 流光细边。 */
@Composable
internal fun Modifier.homeGlassTile(shape: Shape, skin: HomeSkin, hazeState: HazeState): Modifier {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    val base = material.interfaceBlurRadius
    val radius = material.capBlurRadius(
        when {
            // 玻璃档多给一点模糊；跟随主题沿用旧皮（暗 10 / 亮 9）
            material.glassMode -> base + 2.dp
            material.mode == DisplayMaterialMode.FOLLOW_THEME -> base + if (skin.dark) (-2).dp else (-3).dp
            else -> base
        }
    )
    if (!material.pageRealtime) {
        // 纯色 / 关闭实时渲染 / 系统降级：不再挂 Haze，用不透明合成底色 + 静态描边保住可读性
        return this
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(skin.tileFillTop.compositeOver(skin.bgMid), skin.tileFillBottom.compositeOver(skin.bgMid)),
                ),
                shape,
            )
            .border(1.dp, skin.tileBorder, shape)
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
                colorStops = arrayOf(
                    0f to skin.tileHighlight,
                    0.42f to Color.Transparent,
                    1f to Color.Transparent,
                ),
            ),
            shape,
        )
        .homeFlowingEdge(shape = shape, skin = skin, width = 1.15.dp)
}

/** 顶栏胶囊（编辑按钮）：真实模糊 + 半透明底 + 细描边。 */
@Composable
internal fun Modifier.homeGlassPill(
    shape: Shape,
    skin: HomeSkin,
    hazeState: HazeState,
    active: Boolean = false,
): Modifier {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    val base = material.interfaceBlurRadius
    val radius = material.capBlurRadius(
        when {
            material.glassMode -> base + 2.dp
            material.mode == DisplayMaterialMode.FOLLOW_THEME -> base - 2.dp
            else -> base
        }
    )
    val fill = if (active) skin.pillFillActive else skin.pillFill
    if (!material.pageRealtime) {
        return this
            .clip(shape)
            .background(fill.compositeOver(skin.bgMid), shape)
            .border(1.dp, skin.pillBorder, shape)
    }
    return this
        .clip(shape)
        .hazeBlur(
            input = HazeInput.Sources(hazeState),
            style = HazeBlurStyle.Material3 { blurRadius(radius) },
        )
        .background(fill, shape)
        .homeFlowingEdge(shape = shape, skin = skin, width = if (active) 1.25.dp else 1.0.dp)
}

/** 编辑面板：深色半透明玻璃 + 真模糊，保证菜单文字可读。 */
@Composable
internal fun Modifier.homeGlassPanel(shape: Shape, skin: HomeSkin, hazeState: HazeState): Modifier {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    val base = material.interfaceBlurRadius
    val radius = material.capBlurRadius(if (material.glassMode) base + 8.dp else base + 6.dp)
    if (!material.pageRealtime) {
        return this
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(skin.panelFillTop.compositeOver(skin.bgMid), skin.panelFillBottom.compositeOver(skin.bgMid)),
                ),
                shape,
            )
            .border(1.dp, skin.panelBorder, shape)
    }
    return this
        .clip(shape)
        .hazeBlur(
            input = HazeInput.Sources(hazeState),
            style = HazeBlurStyle.Material3 { blurRadius(radius) },
        )
        .background(Brush.verticalGradient(listOf(skin.panelFillTop, skin.panelFillBottom)), shape)
        .homeFlowingEdge(shape = shape, skin = skin, width = 1.1.dp)
}

/** 默认皮肤底图：内置「一滴泪」水彩画 + 夜蓝/纸色渐变 + 暖金·靛蓝·玫瑰光晕 + 暗角。 */
@Composable
internal fun HomeDefaultBackdrop(
    skin: HomeSkin,
    artwork: ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(0f to skin.bgTop, 0.48f to skin.bgMid, 1f to skin.bgBottom)),
    ) {
        if (artwork != null) {
            Image(
                bitmap = artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = if (skin.dark) 1f else 0.96f },
            )
            if (skin.dark) {
                HomeSkinWashes(skin = skin)
                HomeStarDust(skin = skin)
            }
        } else {
            HomeSkinWashes(skin = skin)
        }
        // 顶部压一层夜色 / 纸色保证顶栏可读；底部略收一点让页面沉下来
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (skin.dark) {
                        Brush.verticalGradient(
                            0f to Color(0xFF03050B).copy(alpha = 0.22f),
                            0.20f to Color.Transparent,
                            0.64f to Color.Transparent,
                            1f to Color(0xFF03050B).copy(alpha = 0.46f),
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.16f),
                            0.26f to Color.Transparent,
                            0.74f to Color.Transparent,
                            1f to Color(0xFFE2ECFA).copy(alpha = 0.24f),
                        )
                    },
                ),
        )
        HomeSkinVignette(skin = skin)
    }
}

/** 暗色底图上的细碎星尘：几乎不抢戏，只让玻璃后面有一点可透出的层次。 */
@Composable
private fun HomeStarDust(skin: HomeSkin) {
    val stars = remember {
        val random = Random(20261220)
        List(78) {
            HomeStar(
                x = random.nextFloat(),
                y = random.nextFloat(),
                radius = 0.45f + random.nextFloat() * 1.05f,
                alpha = 0.18f + random.nextFloat() * 0.46f,
            )
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        stars.forEach { star ->
            drawCircle(
                color = skin.starDust.copy(alpha = star.alpha),
                radius = star.radius.dp.toPx(),
                center = Offset(w * star.x, h * star.y),
            )
        }
    }
}

private data class HomeStar(
    val x: Float,
    val y: Float,
    val radius: Float,
    val alpha: Float,
)

/** 没有底图（跟随对话但未设图 / 助手用渐变背景）时的同色系纯渐变版。 */
@Composable
internal fun HomeSkinOnlyBackdrop(skin: HomeSkin, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(0f to skin.bgTop, 0.48f to skin.bgMid, 1f to skin.bgBottom)),
    ) {
        HomeSkinWashes(skin = skin)
        HomeSkinVignette(skin = skin)
    }
}

/** 用户自己选的照片 / 跟随对话的图：只压一层可读性遮罩，不叠水彩光晕，避免改掉原图颜色。 */
@Composable
internal fun HomeScrim(skin: HomeSkin, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                if (skin.dark) {
                    Brush.verticalGradient(
                        0f to Color(0xFF04070D).copy(alpha = 0.46f),
                        0.22f to Color(0xFF04070D).copy(alpha = 0.12f),
                        0.60f to Color(0xFF04070D).copy(alpha = 0.14f),
                        1f to Color(0xFF04070D).copy(alpha = 0.60f),
                    )
                } else {
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.56f),
                        0.30f to Color.White.copy(alpha = 0.18f),
                        0.70f to Color.White.copy(alpha = 0.18f),
                        1f to Color.White.copy(alpha = 0.48f),
                    )
                },
            ),
    )
}

@Composable
private fun HomeSkinWashes(skin: HomeSkin) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (skin.dark) {
            // 水滴周围一圈月光，让底图里那滴泪像被夜色照亮
            val moonCenter = Offset(w * 0.495f, h * 0.52f)
            val moonRadius = w * 0.62f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        skin.moonGlow.copy(alpha = 0.20f),
                        skin.moonGlow.copy(alpha = 0.06f),
                        Color.Transparent,
                    ),
                    center = moonCenter,
                    radius = moonRadius,
                ),
                radius = moonRadius,
                center = moonCenter,
            )
            // 右上暖金 atmosphere
            val warmCenter = Offset(w * 0.92f, h * 0.12f)
            val warmRadius = w * 0.80f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(skin.warmGlow.copy(alpha = 0.26f), Color.Transparent),
                    center = warmCenter,
                    radius = warmRadius,
                ),
                radius = warmRadius,
                center = warmCenter,
            )
            // 左侧靛蓝水色
            val coolCenter = Offset(w * 0.02f, h * 0.56f)
            val coolRadius = w * 0.92f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(skin.coolGlow.copy(alpha = 0.26f), Color.Transparent),
                    center = coolCenter,
                    radius = coolRadius,
                ),
                radius = coolRadius,
                center = coolCenter,
            )
            // 右下玫瑰紫余晖
            val roseCenter = Offset(w * 0.96f, h * 0.88f)
            val roseRadius = w * 0.74f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(skin.roseGlow.copy(alpha = 0.14f), Color.Transparent),
                    center = roseCenter,
                    radius = roseRadius,
                ),
                radius = roseRadius,
                center = roseCenter,
            )
            // 底部一抹深蓝，托住留白
            val bottomCenter = Offset(w * 0.46f, h * 1.02f)
            val bottomRadius = w * 0.86f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF3A5AA8).copy(alpha = 0.24f), Color.Transparent),
                    center = bottomCenter,
                    radius = bottomRadius,
                ),
                radius = bottomRadius,
                center = bottomCenter,
            )
        } else {
            // 右上雾蓝水彩
            val coolCenter = Offset(w * 0.86f, h * 0.10f)
            val coolRadius = w * 0.84f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(skin.coolGlow.copy(alpha = 0.34f), Color.Transparent),
                    center = coolCenter,
                    radius = coolRadius,
                ),
                radius = coolRadius,
                center = coolCenter,
            )
            // 左下暖沙色
            val warmCenter = Offset(w * 0.08f, h * 0.84f)
            val warmRadius = w * 0.86f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(skin.warmGlow.copy(alpha = 0.30f), Color.Transparent),
                    center = warmCenter,
                    radius = warmRadius,
                ),
                radius = warmRadius,
                center = warmCenter,
            )
            // 右侧淡紫薄雾
            val roseCenter = Offset(w * 0.98f, h * 0.52f)
            val roseRadius = w * 0.62f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(skin.roseGlow.copy(alpha = 0.22f), Color.Transparent),
                    center = roseCenter,
                    radius = roseRadius,
                ),
                radius = roseRadius,
                center = roseCenter,
            )
            // 左上纸面高光
            val moonCenter = Offset(w * 0.36f, h * 0.20f)
            val moonRadius = w * 0.62f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.55f), Color.Transparent),
                    center = moonCenter,
                    radius = moonRadius,
                ),
                radius = moonRadius,
                center = moonCenter,
            )
            // 底部一抹蓝灰（Aru: collaboratorAtmosphere #B8C7E0），托住小桌
            val bottomCenter = Offset(w * 0.50f, h * 1.02f)
            val bottomRadius = w * 0.90f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFB8C7E0).copy(alpha = 0.28f), Color.Transparent),
                    center = bottomCenter,
                    radius = bottomRadius,
                ),
                radius = bottomRadius,
                center = bottomCenter,
            )
        }
    }
}

@Composable
private fun HomeSkinVignette(skin: HomeSkin) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to Color.Transparent,
                    0.56f to Color.Transparent,
                    1f to skin.vignette,
                ),
                center = Offset(w * 0.5f, h * 0.38f),
                radius = h * 0.72f,
            ),
            topLeft = Offset.Zero,
            size = size,
        )
    }
}
