package me.rerere.rikkahub.ui.components.message

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.material3.Material3
import me.rerere.rikkahub.ui.theme.ResolvedMaterial

/**
 * 当前聊天页是否有底图（背景图或渐变网格）。
 * 有底图时气泡把底色压成半透明遮罩，露出一点壁纸；没有底图时按用户设定不透明度绘制。
 */
val LocalChatBackdrop = compositionLocalOf { false }

/** 气泡边框流光进度（0..360°），整页共用一条无限动画，避免每个气泡各开一份动画。 */
val LocalChatBubbleEdgeFlow = compositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

/**
 * 聊天气泡实时模糊的来源层状态。只在「总开关开启 + 气泡实时模糊开启 + 未触发降档 + 有底图」
 * 时由 ChatPage 提供真实的 HazeState；否则为 null，气泡回到纯静态的 liquidGlassBubble 回退。
 */
val LocalChatBubbleHaze = compositionLocalOf<HazeState?> { null }

/**
 * 气泡实际绘制的半透明遮罩色：有底图时把不透明度收进可读且透气的范围。
 *
 * - [solid]：纯色档，保留用户设定的底色不透明度，不再为透出底图而压缩。
 * - [realtimeBlur]：实时模糊档略提高通透度（0.34..0.68），让模糊本身能在气泡后观察到。
 * - 其余情况与旧版完全一致（0.30..0.75），保证总开关关闭 / 未开实时模糊时观感不变。
 */
internal fun bubbleFillColor(
    tint: Color,
    hasBackdrop: Boolean,
    solid: Boolean = false,
    realtimeBlur: Boolean = false,
): Color = when {
    solid -> tint
    hasBackdrop -> {
        val minAlpha = if (realtimeBlur) 0.34f else 0.30f
        val maxAlpha = if (realtimeBlur) 0.68f else 0.75f
        tint.copy(alpha = tint.alpha.coerceIn(minAlpha, maxAlpha))
    }
    else -> tint
}

/**
 * 气泡：一层半透明遮罩 + 一圈细边框 + 一道沿边框缓慢流动的高光。
 * 不再使用 Haze 折射（底图对比强时会在气泡四周叠出一圈圈亮暗环）；
 * 单框流光与首页玻璃片的流动边保持同一套视觉语言。
 *
 * 开启「聊天气泡实时模糊」后，在遮罩与文字下方叠加 [hazeBlur] 实时模糊背景；
 * 是否真正启用由 [material] 与 [blurActive] 决定（流式生成中的气泡由调用方传 false）。
 * 关闭时只走原有静态绘制，不创建任何 Haze 层。
 */
@Composable
internal fun Modifier.liquidGlassBubble(
    bubbleShape: RoundedCornerShape,
    tint: Color,
    dark: Boolean,
    material: ResolvedMaterial,
    blurActive: Boolean = false,
): Modifier {
    val hasBackdrop = LocalChatBackdrop.current
    val bubbleHaze = LocalChatBubbleHaze.current
    val edgeFlow = LocalChatBubbleEdgeFlow.current
    val solid = material.solidInterfaces
    val realtimeBlur = material.bubbleRealtime && blurActive && bubbleHaze != null
    // 纯色档与自动降档（低端机 / 省电 / 减弱动效）停用流光；总开关关闭时保留旧气泡的流光回退。
    val animateEdge = !solid && !material.autoDowngraded
    val blurModifier = if (blurActive && bubbleHaze != null) {
        Modifier
            .clip(bubbleShape)
            .hazeBlur(
                input = HazeInput.Sources(bubbleHaze),
                style = HazeBlurStyle.Material3 {
                    blurRadius(material.capBlurRadius(material.bubbleBlurRadius))
                },
            )
    } else {
        Modifier
    }
    return blurModifier.then(drawWithCache {
        val path = Path().apply { addOutline(bubbleShape.createOutline(size, layoutDirection, this@drawWithCache)) }
        val fill = bubbleFillColor(tint, hasBackdrop, solid = solid, realtimeBlur = realtimeBlur)
        val strokeWidth = 1.15.dp.toPx()
        val center = Offset(size.width / 2f, size.height / 2f)
        val baseEdge = Color.White.copy(alpha = if (dark) 0.18f else 0.58f)
        val glintColor = if (dark) Color(0xFFFFF4DC) else Color.White
        val glint = Brush.sweepGradient(
            colorStops = arrayOf(
                0.00f to Color.Transparent,
                0.13f to Color.Transparent,
                0.20f to glintColor.copy(alpha = if (dark) 0.82f else 0.88f),
                0.235f to Color.White.copy(alpha = if (dark) 0.96f else 1f),
                0.275f to glintColor.copy(alpha = if (dark) 0.55f else 0.62f),
                0.35f to Color.Transparent,
                0.78f to Color.Transparent,
                0.86f to glintColor.copy(alpha = 0.20f),
                1.00f to Color.Transparent,
            ),
            center = center,
        ) as ShaderBrush

        onDrawWithContent {
            // 先铺底色（实时模糊时它覆盖在 Haze 模糊层上），再画正文、边框与流光。
            drawPath(path, color = fill)
            clipPath(path) { this@onDrawWithContent.drawContent() }
            drawPath(path, color = baseEdge, style = Stroke(width = strokeWidth))
            if (animateEdge) {
                // 只转 sweep 渐变本身，不能转画布，否则圆角轮廓会一起转歪。
                glint.transform = Matrix().apply {
                    translate(center.x, center.y)
                    rotateZ(edgeFlow.value)
                    translate(-center.x, -center.y)
                }
                drawPath(path, brush = glint, style = Stroke(width = strokeWidth))
            }
        }
    })
}
