package me.rerere.rikkahub.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import me.rerere.rikkahub.utils.getActivity

/**
 * ELO-003 统一视觉 token：唯一来源是记忆库 `MemoryCloudPage.kt` 的「白 + 月光紫」。
 * 仅用于首页自研应用，不修改全局 [RikkahubTheme] 或 Theme.kt 默认皮肤。
 */
object MoonlightTokens {
    val BgTop = Color(0xFFF7F3FB)
    val BgBottom = Color(0xFFEFE9F8)
    val Accent = Color(0xFF8B6FCE)
    val AccentDeep = Color(0xFF7A5FC0)
    val AccentInk = Color(0xFF6B53A8)
    val Ink = Color(0xFF2F2742)
    val HeadInk = Color(0xFF3A2F52)
    val MutedInk = Color(0xFF5F5378)
    val CardBg = Color(0xEBFFFDFF)
    val CardBorder = Color(0x298B6FCE)
    val SoftBorder = Color(0x248B6FCE)
    val TagBg = Color(0x1A8B6FCE)
    val ChipBg = Color(0x99FFFFFF)
    val ChipBorder = Color(0x388B6FCE)
    val PillBg = Color(0x99FFFFFF)
    val TimelineLine = Color(0x388B6FCE)
    val GlassFillTop = Color(0xD9FFFFFF)
    val GlassFillBottom = Color(0xB8FFFFFF)
    val GlassHighlight = Color(0x66FFFFFF)
    val GlassBorder = Color(0x2E8B6FCE)
    val Danger = Color(0xFFB5495A)
    val DangerContainer = Color(0xFFFBE9EC)
    val DangerInk = Color(0xFF8B2F40)
    val Success = Color(0xFF3E7C5A)
    val SuccessContainer = Color(0xFFE7F4EC)
    val Warning = Color(0xFFA76C2E)
    val WarningContainer = Color(0xFFFBF1E4)

    // 与记忆库卡片（16dp 主卡、14dp 内嵌控件）对齐，避免各页“气泡”过大过圆。
    val CornerCard = 16.dp
    val CornerInner = 14.dp
    val CornerGlass = 20.dp
    val CornerButton = 14.dp
    val CornerPill = 50
    val PagePadding = 16.dp
    val CardPadding = 14.dp
    val SectionGap = 16.dp
    val TouchTargetMin = 48.dp
    val ButtonHeight = 48.dp
    val PressScale = 0.98f
    val PressedAlpha = 0.68f
    val DisabledAlpha = 0.42f
    val GlassBlurRadius = 14.dp
}

/**
 * 与 [MoonlightTokens] 对齐的局部 Material3 配色，作为 `MoonlightTheme` 的唯一 ColorScheme。
 * 对比度校准：Accent #8B6FCE 配白字为 3.99:1，因此实心主按钮使用
 * AccentDeep → AccentInk（4.97:1 ~ 6.13:1）；Accent 仅用于图标、描边、焦点与玻璃边。
 */
val MoonlightColorScheme = lightColorScheme(
    primary = MoonlightTokens.AccentDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE5FA),
    onPrimaryContainer = MoonlightTokens.AccentInk,
    secondary = MoonlightTokens.AccentInk,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8E0F7),
    onSecondaryContainer = Color(0xFF4E3B82),
    tertiary = Color(0xFF7D68B8),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF0E9FB),
    onTertiaryContainer = Color(0xFF584586),
    background = MoonlightTokens.BgTop,
    onBackground = MoonlightTokens.Ink,
    surface = Color(0xFFFCFAFE),
    onSurface = MoonlightTokens.Ink,
    surfaceVariant = Color(0xFFF2ECFA),
    onSurfaceVariant = MoonlightTokens.MutedInk,
    surfaceTint = MoonlightTokens.Accent,
    inverseSurface = MoonlightTokens.HeadInk,
    inverseOnSurface = MoonlightTokens.BgTop,
    inversePrimary = Color(0xFFD9C9FA),
    error = MoonlightTokens.Danger,
    onError = Color.White,
    errorContainer = MoonlightTokens.DangerContainer,
    onErrorContainer = MoonlightTokens.DangerInk,
    outline = Color(0xFF8F7CB4),
    outlineVariant = Color(0xFFD8CDEB),
    scrim = MoonlightTokens.HeadInk.copy(alpha = 0.42f),
    surfaceDim = Color(0xFFE8E1F2),
    surfaceBright = Color(0xFFFCFAFE),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAF7FD),
    surfaceContainer = Color(0xFFF4EFFA),
    surfaceContainerHigh = Color(0xFFEBE3F6),
    surfaceContainerHighest = Color(0xFFE4DBF3),
)

/** 局部圆角体系：按钮 14dp、卡片 16dp、弹层 20dp，与记忆库的克制圆角一致。 */
val MoonlightShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

/** 统一按压反馈：低饱和月光紫 ripple，不引入额外动效库。 */
val MoonlightRipple = RippleConfiguration(color = MoonlightTokens.Accent.copy(alpha = 0.20f))

/**
 * 自研应用页面的局部月光紫主题。
 * 只包裹本单范围内的路由：强制浅色 [LocalDarkMode]、替换局部 ColorScheme、
 * 并在进入/离开时设置与恢复浅色系统栏图标，不污染全局 Theme.kt 或其它页面。
 */
@Composable
fun MoonlightTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    val activity = view.context.getActivity()
    if (!view.isInEditMode && activity != null) {
        DisposableEffect(view, activity) {
            val controller = WindowCompat.getInsetsController(activity.window, view)
            val prevStatus = controller.isAppearanceLightStatusBars
            val prevNav = controller.isAppearanceLightNavigationBars
            controller.isAppearanceLightStatusBars = true
            controller.isAppearanceLightNavigationBars = true
            onDispose {
                controller.isAppearanceLightStatusBars = prevStatus
                controller.isAppearanceLightNavigationBars = prevNav
            }
        }
    }
    CompositionLocalProvider(
        LocalDarkMode provides false,
        LocalExtendColors provides lightExtendColors(),
        LocalRippleConfiguration provides MoonlightRipple,
    ) {
        MaterialExpressiveTheme(
            colorScheme = MoonlightColorScheme,
            typography = Typography,
            motionScheme = MotionScheme.expressive(),
        ) {
            MaterialTheme(shapes = MoonlightShapes, content = content)
        }
    }
}
