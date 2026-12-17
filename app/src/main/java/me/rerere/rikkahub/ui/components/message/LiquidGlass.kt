package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeSourceSelection
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.OpticalSizeValue
import dev.chrisbanes.haze.glass.RefractionProfile
import dev.chrisbanes.haze.glass.hazeGlass

/**
 * 当前聊天页是否具备可折射的底图（背景图或渐变网格）。
 * 有底图时气泡用 Haze 的折射玻璃（真实弯曲/高光/色散）；没有底图时回退到纯绘制版本。
 * 允许在预览等没有 HazeState 的场合为 null。
 */
val LocalChatGlassHaze = compositionLocalOf<HazeState?> { null }

/**
 * 液态玻璃气泡：优先用 Haze Glass 对底图做真实边缘折射 + 菲涅尔高光 + 色散；
 * 没有底图（或不在聊天页）时退回原来的半透明渐变绘制，保证气泡始终有底色可读。
 */
@Composable
internal fun Modifier.liquidGlassBubble(
    bubbleShape: RoundedCornerShape,
    tint: Color,
    dark: Boolean,
): Modifier {
    val hazeState = LocalChatGlassHaze.current
    if (hazeState != null) {
        val style = remember(bubbleShape, tint, dark) {
            GlassStyle.clear.then {
                shape(bubbleShape)
                backgroundColor(Color.Transparent)
                // 保留用户气泡底色，但压到玻璃敢用的透明度，避免把底图糊死
                tint(tint.copy(alpha = tint.alpha.coerceIn(0.16f, 0.42f)))
                optics(
                    GlassOptics.clear.copy(
                        refractionStrength = 0.9f,
                        refractionHeightFraction = 0.35f,
                        refractionDisplacement = 22.dp,
                        refractionProfile = RefractionProfile.Edge(14.dp),
                        depth = OpticalSizeValue.Fixed(0.85f),
                        blurRadius = OpticalSizeValue.Fixed(1.6.dp),
                        refractionDetailIntensity = 0.85f,
                    )
                )
                edgeShadow(Color.Black.copy(alpha = if (dark) 0.42f else 0.22f))
                edgeSoftness(0.8.dp)
                ambientResponse(if (dark) 0.16f else 0.3f)
                specularIntensity(if (dark) 0.42f else 0.72f)
                specularExponent(20f)
                fresnelExponent(2.4f)
                lightPosition(Alignment.TopStart)
                if (dark) {
                    contrast(0.06f)
                    whitePoint(-0.18f)
                }
            }
        }
        return hazeGlass(
            input = HazeInput.Sources(state = hazeState, selection = HazeSourceSelection.All),
            style = style,
        )
    }
    return drawWithCache {
        val path = Path().apply { addOutline(bubbleShape.createOutline(size, layoutDirection, this@drawWithCache)) }
        val width = size.width
        val height = size.height
        val specular = if (dark) 0.16f else 0.62f
        val edge = if (dark) 0.34f else 0.92f

        // 斜向镜面光泽：顶部亮、中段透、底部收一点暗，像弯曲的玻璃面
        val gloss = Brush.linearGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = specular),
                0.32f to Color.White.copy(alpha = specular * 0.28f),
                0.62f to Color.White.copy(alpha = 0f),
                1f to Color.Black.copy(alpha = if (dark) 0.14f else 0.04f),
            ),
            start = Offset(0f, 0f),
            end = Offset(width * 0.35f, height),
        )
        // 左上角一枚柔和的水滴高光
        val droplet = Brush.radialGradient(
            colors = listOf(
                Color.White.copy(alpha = if (dark) 0.14f else 0.34f),
                Color.Transparent,
            ),
            center = Offset(width * 0.18f, height * 0.04f),
            radius = width.coerceAtLeast(height) * 1.1f,
        )
        // 底部内反射：贴近下沿的一层淡白弧光
        val bottomReflect = Brush.verticalGradient(
            0f to Color.Transparent,
            0.82f to Color.Transparent,
            1f to Color.White.copy(alpha = if (dark) 0.05f else 0.16f),
        )
        // 玻璃边：上左亮、下右淡，再在下右收一点亮，形成厚度感
        val rim = Brush.linearGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = edge),
                0.45f to Color.White.copy(alpha = edge * 0.30f),
                0.55f to Color.White.copy(alpha = edge * 0.14f),
                1f to Color.White.copy(alpha = edge * 0.62f),
            ),
            start = Offset(0f, 0f),
            end = Offset(width, height),
        )
        val rimWidth = 1.2.dp.toPx()

        onDrawWithContent {
            drawPath(path, color = tint)
            clipPath(path) {
                drawRect(gloss)
                drawRect(droplet)
                drawRect(bottomReflect)
                this@onDrawWithContent.drawContent()
            }
            // 描边压在内容之上，压住内容边缘，形成玻璃壳
            drawPath(path, brush = rim, style = Stroke(width = rimWidth))
        }
    }
}
