package me.rerere.rikkahub.ui.pages.homestead

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.homestead.HomesteadState
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 篝火。
 *
 * 状态照旧：不添柴会自己灭，谁都能添，不记是谁添的。
 * 这一页把它画成水彩版：火苗 6 帧循环（assets/homestead/fire_frame_*.webp），
 * 灭了显示灰烬（fire_ash.webp），按钮是 btn_add_wood / btn_light_match。
 * 没放图或解码失败时自动退回原来的代码绘制，保证不会白屏。
 */
@Composable
fun FireView(
    state: HomesteadState,
    onAddFuel: () -> Unit,
    onLight: () -> Unit,
    onClose: () -> Unit,
) {
    val fuel = state.fire.fuel
    val lit = fuel > 0.02f
    val stage = when {
        !lit -> "灭了。灰烬还有余温。"
        fuel < 0.15f -> "只剩几块红炭，得拨一拨。"
        fuel < 0.35f -> "小下去了，火苗矮了一半。"
        else -> "烧起来了，火舌一高一低。"
    }

    val context = LocalContext.current
    val frames = remember { (0 until 6).map { sceneArt(context, "fire_frame_$it") } }
    val hasFrames = frames.any { it != null }
    val fireArt = remember { sceneArt(context, "fire") }
    val ashArt = remember { sceneArt(context, "fire_ash") }
    val addWoodArt = remember { sceneArt(context, "btn_add_wood") }
    val matchArt = remember { sceneArt(context, "btn_light_match") }
    val bgArt = remember { sceneArt(context, "bg_fire") }

    // 火越旺烧得越快一点；灭着就不用转
    val transition = rememberInfiniteTransition(label = "fire")
    val frameFloat by transition.animateFloat(
        initialValue = 0f,
        targetValue = 6f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when {
                    !lit -> 1900
                    fuel < 0.15f -> 3600
                    else -> 1900
                },
                easing = LinearEasing,
            ),
        ),
        label = "fire_frame",
    )
    val frameIndex = frameFloat.toInt().coerceIn(0, 5)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF6EFE0)),
    ) {
        if (bgArt != null) {
            Image(
                bitmap = bgArt,
                contentDescription = "篝火背景",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFF6EFE0).copy(alpha = 0.28f)),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "篝火",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF5B4A34),
            )
            Box(Modifier.weight(1f))
            MoonlightTextButtonCompat(onClick = onClose) { Text("回去") }
        }

        // 火塘
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            when {
                !lit && ashArt != null -> Image(
                    bitmap = ashArt,
                    contentDescription = "烧尽的灰烬",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth(0.72f),
                )

                lit && hasFrames -> {
                    val bitmap = frames[frameIndex] ?: frames.firstOrNull { it != null }
                    if (bitmap != null) Image(
                        bitmap = bitmap,
                        contentDescription = "篝火",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth(0.92f),
                    ) else FallbackFire(lit, fuel)
                }

                lit && fireArt != null -> Image(
                    bitmap = fireArt,
                    contentDescription = "篝火",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth(0.92f),
                )

                else -> FallbackFire(lit, fuel)
            }
        }

        Text(
            text = stage,
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFF5B4A34),
        )
        Text(
            text = "柴 ${(fuel * 100).toInt()}%　·　不添就自己会小。谁都能添，添了也不记是谁添的。",
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF8A7A62),
        )

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                lit && addWoodArt != null -> ArtButton(addWoodArt, "添一把柴", onAddFuel)
                !lit && matchArt != null -> ArtButton(matchArt, "划一根火柴", onLight)
                else -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!lit) MoonlightTextButtonCompat(onClick = onLight) { Text("划一根火柴") }
                    else MoonlightTextButtonCompat(onClick = onAddFuel) { Text("添一把柴") }
                }
            }
        }
        }
    }
}

@Composable
private fun ArtButton(bitmap: ImageBitmap, label: String, onClick: () -> Unit) {
    Image(
        bitmap = bitmap,
        contentDescription = label,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .size(132.dp)
            .clickable(role = Role.Button, onClick = onClick),
    )
}

/** 没放图时的老画法，保证兜底和以前一模一样。 */
@Composable
private fun FallbackFire(lit: Boolean, fuel: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val cx = size.width / 2f
        val cy = size.height * 0.72f
        // 石圈
        repeat(10) { i ->
            val a = Math.PI * 2 * i / 10
            drawCircle(
                color = Color(0xFFA9A091),
                radius = 13f,
                center = androidx.compose.ui.geometry.Offset(
                    cx + (kotlin.math.cos(a) * size.width * 0.20f).toFloat(),
                    cy + (kotlin.math.sin(a) * size.width * 0.09f).toFloat(),
                ),
            )
        }
        if (lit) {
            val h = size.height * (0.10f + 0.22f * fuel)
            drawOval(
                color = Color(0xFFF2913D),
                topLeft = androidx.compose.ui.geometry.Offset(cx - size.width * 0.06f, cy - h),
                size = androidx.compose.ui.geometry.Size(size.width * 0.12f, h),
            )
            drawOval(
                color = Color(0xFFFFD166),
                topLeft = androidx.compose.ui.geometry.Offset(cx - size.width * 0.03f, cy - h * 0.66f),
                size = androidx.compose.ui.geometry.Size(size.width * 0.06f, h * 0.66f),
            )
        } else {
            drawOval(
                color = Color(0xFF9E9689).copy(alpha = 0.55f),
                topLeft = androidx.compose.ui.geometry.Offset(cx - size.width * 0.09f, cy - 8f),
                size = androidx.compose.ui.geometry.Size(size.width * 0.18f, 16f),
            )
        }
    }
}
