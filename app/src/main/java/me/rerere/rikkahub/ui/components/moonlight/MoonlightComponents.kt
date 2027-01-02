package me.rerere.rikkahub.ui.components.moonlight

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.material3.Material3
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy
import me.rerere.rikkahub.ui.theme.MoonlightTokens

/** 每屏共享一个 HazeState，通过它给顶栏、浮层或主 Hero 加玻璃，避免每个列表项各建一个。 */
val LocalMoonlightHaze = compositionLocalOf<HazeState?> { null }

/** 透明顶栏色，配合 [MoonlightPageScaffold] 顶栏的液态玻璃层使用。 */
val MoonlightTopBarColors: TopAppBarColors
    @Composable get() = TopAppBarDefaults.topAppBarColors(
        containerColor = Color.Transparent,
        scrolledContainerColor = Color.Transparent,
    )

/**
 * 与 Material3 [Scaffold] 参数一致的月白页面外壳：
 * - 外层为记忆库浅色纵向渐变 + 柔光，并注册为 Haze 模糊来源；
 * - 顶栏包一层真实液态玻璃（Haze，纯色档自动回退为半透明白 + 高光边）；
 * - 内容区透明 + 统一墨色，保留原有 insets / nestedScroll / FAB / snackbar 行为。
 */
@Composable
fun MoonlightPageScaffold(
    modifier: Modifier = Modifier,
    topBar: (@Composable () -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    floatingActionButtonPosition: FabPosition = FabPosition.End,
    containerColor: Color = Color.Transparent,
    contentColor: Color = MoonlightTokens.Ink,
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    glassTopBar: Boolean = true,
    content: @Composable (PaddingValues) -> Unit,
) {
    val hazeState = rememberHazeState()
    CompositionLocalProvider(LocalMoonlightHaze provides hazeState) {
        MoonlightPageBackground(modifier = modifier, hazeState = hazeState) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                topBar = {
                    val bar = topBar
                    if (bar == null) {
                        // 无顶栏页面也保留状态栏安全区，避免标题/返回按钮钻进通知栏
                        Spacer(Modifier.fillMaxWidth().statusBarsPadding())
                    } else if (glassTopBar) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .moonlightGlass(
                                    hazeState = hazeState,
                                    shape = RoundedCornerShape(0.dp, 0.dp, MoonlightTokens.CornerGlass, MoonlightTokens.CornerGlass),
                                ),
                        ) {
                            bar()
                        }
                    } else {
                        Box(Modifier.fillMaxWidth().statusBarsPadding()) {
                            bar()
                        }
                    }
                },
                bottomBar = bottomBar,
                snackbarHost = snackbarHost,
                floatingActionButton = floatingActionButton,
                floatingActionButtonPosition = floatingActionButtonPosition,
                containerColor = containerColor,
                contentColor = contentColor,
                contentWindowInsets = contentWindowInsets,
                content = content,
            )
        }
    }
}

/**
 * 月白页面底色：与记忆库一致的 `BgTop → BgBottom` 纵向渐变 + 极轻月光柔光。
 * 传入 [hazeState] 时同时作为 Haze 模糊来源，供顶栏/浮层做真实液态玻璃。
 */
@Composable
fun MoonlightPageBackground(
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(MoonlightTokens.BgTop, MoonlightTokens.BgBottom)))
            .then(if (hazeState != null) Modifier.hazeSource(hazeState) else Modifier),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to Color(0x26FFFFFF),
                            0.65f to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                    ),
                ),
        )
        content()
    }
}

/** 给已有页面根容器加月白渐变底并注册为 Haze 模糊来源（一屏一个 HazeState）。 */
@Composable
fun Modifier.moonlightHazeBackground(hazeState: HazeState): Modifier = this
    .background(Brush.verticalGradient(listOf(MoonlightTokens.BgTop, MoonlightTokens.BgBottom)))
    .hazeSource(hazeState)

/**
 * 液态玻璃修饰符（仅用项目已有 Haze）。
 * - 实时渲染可用：Haze 模糊 + 65~85% 半透明白 + 顶部高光 + 1dp 半透明高光边。
 * - 纯色档 / 关闭实时渲染 / 低端机降档：回退为半透明白底 + 高光边，不出现黑块或透明到看不见。
 */
@Composable
fun Modifier.moonlightGlass(
    hazeState: HazeState? = null,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerGlass),
    radius: Dp = MoonlightTokens.GlassBlurRadius,
): Modifier {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    val state = hazeState
    if (state == null || !material.pageRealtime) {
        return this
            .clip(shape)
            .background(MoonlightTokens.GlassFillTop, shape)
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0f to MoonlightTokens.GlassHighlight,
                        0.42f to Color.Transparent,
                        1f to Color.Transparent,
                    ),
                ),
                shape,
            )
            .border(1.dp, MoonlightTokens.GlassBorder, shape)
    }
    return this
        .clip(shape)
        .hazeBlur(
            input = HazeInput.Sources(state),
            style = HazeBlurStyle.Material3 { blurRadius(radius) },
        )
        .background(
            Brush.verticalGradient(listOf(MoonlightTokens.GlassFillTop, MoonlightTokens.GlassFillBottom)),
            shape,
        )
        .background(
            Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to MoonlightTokens.GlassHighlight,
                    0.42f to Color.Transparent,
                    1f to Color.Transparent,
                ),
            ),
            shape,
        )
        .border(1.dp, MoonlightTokens.GlassBorder, shape)
}

/** 玻璃容器：用于顶栏、悬浮控件、主 Hero、浮层；不要套在长正文/棋盘/画布上。 */
@Composable
fun MoonlightGlassPanel(
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerGlass),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.moonlightGlass(hazeState = hazeState, shape = shape),
        content = content,
    )
}

/** 半透明白卡片 + 1dp 低透明紫描边 + 22dp 圆角；[onClick] 不为空时整卡可点。 */
@Composable
fun MoonlightCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerCard),
    content: @Composable ColumnScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) MoonlightTokens.PressScale else 1f,
        animationSpec = tween(120),
        label = "moonlightCardPress",
    )
    Column(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(MoonlightTokens.CardBg, shape)
            .border(1.dp, MoonlightTokens.CardBorder, shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = onClick,
                    )
                } else Modifier,
            ),
        content = content,
    )
}

/** 主按钮：AccentDeep → AccentInk 轻微纵向渐变（白字 ≥ 4.97:1），48dp 高、16dp 圆角。 */
@Composable
fun MoonlightPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) MoonlightTokens.PressScale else 1f,
        animationSpec = tween(120),
        label = "moonlightPrimaryPress",
    )
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        interactionSource = interaction,
        shape = RoundedCornerShape(MoonlightTokens.CornerButton),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            disabledContainerColor = MoonlightTokens.AccentDeep.copy(alpha = MoonlightTokens.DisabledAlpha),
            contentColor = Color.White,
            disabledContentColor = Color.White.copy(alpha = 0.75f),
        ),
        modifier = modifier
            .height(MoonlightTokens.ButtonHeight)
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(MoonlightTokens.CornerButton))
            .background(
                Brush.verticalGradient(listOf(MoonlightTokens.AccentDeep, MoonlightTokens.AccentInk)),
                RoundedCornerShape(MoonlightTokens.CornerButton),
            ),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = Color.White,
                )
            } else if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Text(text, fontWeight = FontWeight.Medium, fontSize = 15.sp)
        }
    }
}

/** 次按钮：半透明白 + 1dp ChipBorder，AccentInk 文字。 */
@Composable
fun MoonlightSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    danger: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) MoonlightTokens.PressScale else 1f,
        animationSpec = tween(120),
        label = "moonlightSecondaryPress",
    )
    val ink = if (danger) MoonlightTokens.DangerInk else MoonlightTokens.AccentInk
    val border = if (danger) MoonlightTokens.Danger.copy(alpha = 0.45f) else MoonlightTokens.ChipBorder
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = RoundedCornerShape(MoonlightTokens.CornerButton),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            disabledContainerColor = Color.White.copy(alpha = 0.35f),
            contentColor = ink,
            disabledContentColor = ink.copy(alpha = MoonlightTokens.DisabledAlpha),
        ),
        modifier = modifier
            .height(MoonlightTokens.ButtonHeight)
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(MoonlightTokens.CornerButton))
            .background(if (danger) MoonlightTokens.DangerContainer else Color(0xCCFFFFFF))
            .border(1.dp, border, RoundedCornerShape(MoonlightTokens.CornerButton)),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        }
    }
}

/** 文字/幽灵按钮：无实心矩形，48dp 触控区，按下轻微缩放。 */
@Composable
fun MoonlightTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val ink = if (danger) MoonlightTokens.DangerInk else MoonlightTokens.AccentInk
    TextButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        colors = ButtonDefaults.textButtonColors(contentColor = ink),
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.TouchTargetMin)
            .graphicsLayer {
                alpha = if (!enabled) MoonlightTokens.DisabledAlpha else if (pressed) MoonlightTokens.PressedAlpha else 1f
                val scale = if (pressed && enabled) MoonlightTokens.PressScale else 1f
                scaleX = scale
                scaleY = scale
            },
    ) {
        Text(text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
    }
}

/** 图标按钮：圆形半透明白底 + 软紫边，视觉 40dp / 触控 ≥ 48dp，必须提供无障碍描述。 */
@Composable
fun MoonlightIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    glass: Boolean = false,
    hazeState: HazeState? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = CircleShape
    androidx.compose.material3.IconButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.TouchTargetMin)
            .graphicsLayer {
                val scale = if (pressed && enabled) MoonlightTokens.PressScale else 1f
                scaleX = scale
                scaleY = scale
            }
            .then(
                if (glass) {
                    Modifier.moonlightGlass(hazeState = hazeState, shape = shape, radius = 10.dp)
                } else {
                    Modifier
                        .clip(shape)
                        .background(Color(0xCCFFFFFF), shape)
                        .border(1.dp, MoonlightTokens.SoftBorder, shape)
                },
            ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = MoonlightTokens.AccentInk,
            modifier = Modifier.size(22.dp),
        )
    }
}

/** 统一 Chip：选中态淡紫底 + AccentInk 文字/描边，未选态半透明白 + Ink。 */
@Composable
fun MoonlightChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val borderColor by animateColorAsState(
        targetValue = if (selected) MoonlightTokens.Accent else MoonlightTokens.SoftBorder,
        animationSpec = tween(120),
        label = "moonlightChipBorder",
    )
    val bg by animateColorAsState(
        targetValue = if (selected) Color(0xFFEAE1FA) else MoonlightTokens.ChipBg,
        animationSpec = tween(120),
        label = "moonlightChipBg",
    )
    val ink = if (selected) MoonlightTokens.AccentInk else MoonlightTokens.Ink
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .sizeIn(minHeight = MoonlightTokens.TouchTargetMin)
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
        Text(text, color = ink, fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
}

/** 统一输入框：半透明白、16dp 圆角、软紫描边、聚焦 Accent 光标。 */
@Composable
fun MoonlightTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    val shape = RoundedCornerShape(MoonlightTokens.CornerInner)
    Row(
        modifier = modifier
            .sizeIn(minHeight = MoonlightTokens.TouchTargetMin)
            .clip(shape)
            .background(Color(0xCCFFFFFF), shape)
            .border(1.dp, MoonlightTokens.SoftBorder, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = MoonlightTokens.AccentInk, modifier = Modifier.size(20.dp))
        }
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(placeholder, color = MoonlightTokens.MutedInk, fontSize = 14.sp, maxLines = if (singleLine) 1 else Int.MAX_VALUE)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                textStyle = TextStyle(color = MoonlightTokens.Ink, fontSize = 14.sp, lineHeight = 21.sp),
                cursorBrush = SolidColor(MoonlightTokens.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 统一确认弹窗：白 + 月光紫面板与按钮。 */
@Composable
fun MoonlightDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmText: String = "确定",
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    dismissText: String? = "取消",
    danger: Boolean = false,
    text: @Composable (() -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        containerColor = Color(0xFFFCFAFE),
        titleContentColor = MoonlightTokens.HeadInk,
        textContentColor = MoonlightTokens.Ink,
        shape = RoundedCornerShape(MoonlightTokens.CornerCard),
        title = { Text(title, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
        text = text,
        confirmButton = {
            if (danger) {
                MoonlightSecondaryButton(confirmText, onClick = onConfirm, danger = true)
            } else {
                MoonlightPrimaryButton(confirmText, onClick = onConfirm)
            }
        },
        dismissButton = {
            if (dismissText != null) MoonlightTextButton(dismissText, onClick = onDismissRequest)
        },
        modifier = modifier,
    )
}
