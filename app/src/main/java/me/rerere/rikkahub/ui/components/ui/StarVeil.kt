package me.rerere.rikkahub.ui.components.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 白紫底的星轨背景，直接贴在 Modifier 上。
 *
 * 很淡，只当底色用：不能抢内容的注意力。
 * 颜色照她给的那张浅紫壁纸：顶上近白，往下慢慢泛紫。
 */
@Composable
fun Modifier.starVeil(
    top: Color = Color(0xFFFFFFFF),
    middle: Color = Color(0xFFFDFAFF),
    bottom: Color = Color(0xFFF3ECFC),
    ink: Color = Color(0xFF8A72B8),
): Modifier {
    val motion = rememberInfiniteTransition(label = "veil")
    val twinkle by motion.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3_200), RepeatMode.Reverse),
        label = "twinkle",
    )
    val spin by motion.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(120_000), RepeatMode.Restart),
        label = "spin",
    )
    val stars = remember {
        val r = Random(41)
        List(70) { Triple(r.nextFloat(), r.nextFloat(), 0.5f + r.nextFloat() * 1.3f) }
    }
    return this.drawBehind {
        drawRect(Brush.verticalGradient(listOf(top, middle, bottom), 0f, size.height))

        val cx = size.width * 0.30f
        val cy = size.height * 0.80f

        listOf(0.55f to 0.14f, 0.78f to 0.09f, 1.02f to 0.05f).forEach { (scale, alpha) ->
            val rx = size.width * scale
            val ry = rx * 1.15f
            rotate(degrees = -18f, pivot = Offset(cx, cy)) {
                drawOval(
                    color = ink.copy(alpha = alpha),
                    topLeft = Offset(cx - rx, cy - ry),
                    size = Size(rx * 2f, ry * 2f),
                    style = Stroke(width = 1.1f),
                )
            }
        }

        listOf(
            Triple(0.74f, 0.72f, 12f),
            Triple(0.92f, 0.86f, 9f),
            Triple(0.46f, 0.94f, 7f),
        ).forEach { (fx, fy, r) ->
            val px = fx * size.width
            val py = fy * size.height
            drawCircle(Color.White.copy(alpha = 0.85f), r, Offset(px, py))
            drawCircle(ink.copy(alpha = 0.30f), r * 0.96f, Offset(px + r * 0.75f, py - r * 0.2f))
            drawCircle(ink.copy(alpha = 0.10f), r * 1.8f, Offset(px, py))
        }

        stars.forEachIndexed { index, (fx, fy, radius) ->
            // 只在下半部分撒，上半部分留白才清透
            if (fy < 0.48f) return@forEachIndexed
            val phase = if (index % 2 == 0) twinkle else 1f - twinkle * 0.5f
            drawCircle(
                color = ink.copy(alpha = 0.05f + 0.14f * phase),
                radius = radius,
                center = Offset(fx * size.width, fy * size.height),
            )
        }

        val angle = (spin * 2 * PI).toFloat()
        val rx = size.width * 0.78f
        drawCircle(
            ink.copy(alpha = 0.40f),
            2.2f,
            Offset(cx + cos(angle) * rx, cy + sin(angle) * rx * 1.15f),
        )
    }
}
