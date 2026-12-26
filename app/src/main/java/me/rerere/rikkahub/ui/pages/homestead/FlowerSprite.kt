package me.rerere.rikkahub.ui.pages.homestead
import me.rerere.rikkahub.data.homestead.FlowerImages
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import me.rerere.rikkahub.data.homestead.FlowerCatalog

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.homestead.Garden
import me.rerere.rikkahub.data.homestead.Species
import kotlin.math.cos
import kotlin.math.sin

/**
 * 花的样子。
 *
 * 先按品种在代码里画：花瓣数、颜色、花心都不一样。
 * 以后你要是画了真的贴图，把这里换成 Image 就行，调用方不用动。
 */
private data class Look(
    val petal: Color,
    val center: Color,
    val petals: Int = 6,
    val stem: Color = Color(0xFF5E7D4F),
)

fun flowerColor(id: String): Color = lookOf(id).petal

private fun lookOf(id: String): Look = when (id) {
    "wisteria" -> Look(Color(0xFFA98BD6), Color(0xFFE9DDFB), 5)
    "hydrangea" -> Look(Color(0xFFB9C9F2), Color(0xFFEFF3FF), 4)
    "zinnia" -> Look(Color(0xFFE4695C), Color(0xFFFFD37A), 8)
    "iris" -> Look(Color(0xFF7B6BC4), Color(0xFFFFE9A8), 3)
    "rose" -> Look(Color(0xFFD94A5E), Color(0xFF8E1F30), 5)
    "sunflower" -> Look(Color(0xFFF2C14E), Color(0xFF6B4A22), 12)
    "forget_me_not" -> Look(Color(0xFF7FB6E8), Color(0xFFFFF3B0), 5)
    "evening_primrose" -> Look(Color(0xFFF6E7A8), Color(0xFFE7C86A), 4)
    "gomphrena" -> Look(Color(0xFFC2465C), Color(0xFF7E2338), 6)
    "lily_valley" -> Look(Color(0xFFF6F7F2), Color(0xFFDDE6C8), 6)
    "daisy" -> Look(Color(0xFFFDFDF7), Color(0xFFF2C14E), 10)
    "hyacinth" -> Look(Color(0xFFE8A8C8), Color(0xFFF7DDE9), 5)
    "epiphyllum" -> Look(Color(0xFFF3F6F0), Color(0xFFE7EFD9), 7)
    "waterlily" -> Look(Color(0xFFF2B8CE), Color(0xFFF9E7A8), 8)
    "river_orchid" -> Look(Color(0xFFB7D8C4), Color(0xFFF6F2C9), 5)
    "bay_grass" -> Look(Color(0xFF9FC7B4), Color(0xFFE9F2D9), 3)
    "ridge_shell" -> Look(Color(0xFFC9B18A), Color(0xFFF0E2C4), 5)
    "river_bulb" -> Look(Color(0xFFE8E2C4), Color(0xFFF7F2DE), 4)
    "dune_shrub" -> Look(Color(0xFFC7A66A), Color(0xFFEAD9A8), 5)
    "meadow_star" -> Look(Color(0xFFE7E1A0), Color(0xFFFFF7C4), 6)
    "snow_glass" -> Look(Color(0xFFDCEBEF), Color(0xFFF7FDFF), 5)
    "bay_rainbow" -> Look(Color(0xFFBFE0E8), Color(0xFFFFE6F0), 6)
    "dune_glow" -> Look(Color(0xFFE3CE93), Color(0xFFFFF2C0), 5)
    "forest_moss" -> Look(Color(0xFFB3C79A), Color(0xFFE8F0D4), 4)
    "snow_fuzz" -> Look(Color(0xFFEDEFF2), Color(0xFFFFFFFF), 6)
    else -> Look(Color(0xFFB7A8D8), Color(0xFFF2ECFF), 5)
}

@Composable
fun FlowerSprite(
    species: Species,
    stage: Garden.Stage,
    size: Dp = 52.dp,
    modifier: Modifier = Modifier,
) {
    val base = lookOf(species.id)
    // 花谱里给了颜色就按数据画，没给就退回预设配色
    val look = if (species.petalColor.isNotBlank()) {
        base.copy(
            petal = FlowerCatalog.colorOf(species.petalColor, base.petal),
            center = FlowerCatalog.colorOf(species.centerColor, base.center),
            petals = species.petals.coerceIn(3, 12),
        )
    } else {
        base
    }
    Canvas(modifier = modifier.size(size)) {
        drawScene(look, stage)
    }
}

private fun DrawScope.drawScene(look: Look, stage: Garden.Stage) {
    val w = size.width
    val h = size.height
    val groundY = h * 0.92f
    val cx = w / 2f
    val stemW = w * 0.035f

    when (stage) {
        is Garden.Stage.Seed -> {
            // 有贴图时走 Image，这里只是兜底：一颗种子
            drawOval(
                color = Color(0xFF8A6A4B),
                topLeft = Offset(cx - w * 0.05f, groundY - h * 0.06f),
                size = Size(w * 0.10f, h * 0.06f),
            )
        }

        is Garden.Stage.Sprout -> {
            // 土堆 + 两片小芽
            drawOval(
                color = Color(0xFF8A6A4B).copy(alpha = 0.55f),
                topLeft = Offset(cx - w * 0.16f, groundY - h * 0.05f),
                size = Size(w * 0.32f, h * 0.10f),
            )
            drawStem(cx, groundY, h * 0.18f, stemW)
            drawLeaf(cx, groundY - h * 0.14f, w * 0.12f, look.stem, left = true)
            drawLeaf(cx, groundY - h * 0.16f, w * 0.10f, look.stem, left = false)
        }

        is Garden.Stage.Growing -> {
            drawOval(
                color = Color(0xFF8A6A4B).copy(alpha = 0.5f),
                topLeft = Offset(cx - w * 0.18f, groundY - h * 0.05f),
                size = Size(w * 0.36f, h * 0.10f),
            )
            drawStem(cx, groundY, h * 0.46f, stemW)
            repeat(3) { i ->
                val y = groundY - h * (0.14f + i * 0.11f)
                drawLeaf(cx, y, w * 0.16f - i * w * 0.02f, look.stem, left = i % 2 == 0)
            }
        }

        is Garden.Stage.Blooming, is Garden.Stage.Seeded -> {
            val faded = stage is Garden.Stage.Seeded
            drawOval(
                color = Color(0xFF8A6A4B).copy(alpha = 0.5f),
                topLeft = Offset(cx - w * 0.18f, groundY - h * 0.05f),
                size = Size(w * 0.36f, h * 0.10f),
            )
            drawStem(cx, groundY, h * 0.55f, stemW)
            drawLeaf(cx, groundY - h * 0.26f, w * 0.18f, look.stem, left = true)
            drawLeaf(cx, groundY - h * 0.34f, w * 0.16f, look.stem, left = false)

            val headY = groundY - h * 0.62f
            val r = w * 0.20f
            val alpha = if (faded) 0.55f else 1f

            when (look.petals) {
                12 -> { // 向日葵：两圈
                    petals(cx, headY, r * 1.15f, 12, look.petal.copy(alpha = alpha))
                    petals(cx, headY, r * 0.75f, 12, look.petal.copy(alpha = alpha))
                }
                10 -> petals(cx, headY, r, 10, look.petal.copy(alpha = alpha))
                8 -> petals(cx, headY, r, 8, look.petal.copy(alpha = alpha))
                7 -> petals(cx, headY, r, 7, look.petal.copy(alpha = alpha))
                6 -> petals(cx, headY, r, 6, look.petal.copy(alpha = alpha))
                5 -> petals(cx, headY, r, 5, look.petal.copy(alpha = alpha))
                4 -> petals(cx, headY, r, 4, look.petal.copy(alpha = alpha))
                else -> petals(cx, headY, r, 3, look.petal.copy(alpha = alpha))
            }

            drawCircle(
                color = look.center.copy(alpha = alpha),
                radius = r * 0.34f,
                center = Offset(cx, headY),
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.35f * alpha),
                radius = r * 0.5f,
                center = Offset(cx - r * 0.15f, headY - r * 0.15f),
                style = Stroke(width = w * 0.012f),
            )
        }

        Garden.Stage.Empty -> Unit
    }
}

private fun DrawScope.drawStem(cx: Float, groundY: Float, len: Float, width: Float) {
    drawLine(
        color = Color(0xFF5E7D4F),
        start = Offset(cx, groundY),
        end = Offset(cx, groundY - len),
        strokeWidth = width,
    )
}

private fun DrawScope.drawLeaf(cx: Float, y: Float, len: Float, color: Color, left: Boolean) {
    val path = Path().apply {
        moveTo(cx, y)
        quadraticBezierTo(
            cx + (if (left) -len else len) * 0.7f, y - len * 0.5f,
            cx + (if (left) -len else len), y - len * 0.05f,
        )
        quadraticBezierTo(
            cx + (if (left) -len else len) * 0.6f, y + len * 0.22f,
            cx, y,
        )
        close()
    }
    drawPath(path, color = color.copy(alpha = 0.9f))
}

private fun DrawScope.petals(cx: Float, cy: Float, r: Float, count: Int, color: Color) {
    repeat(count) { i ->
        val angle = (Math.PI * 2 * i / count) - Math.PI / 2
        val px = cx + (cos(angle) * r * 0.62f).toFloat()
        val py = cy + (sin(angle) * r * 0.62f).toFloat()
        drawOval(
            color = color,
            topLeft = Offset(px - r * 0.42f, py - r * 0.34f),
            size = Size(r * 0.84f, r * 0.68f),
        )
    }
}

/** 图鉴里用的小图标：花苞状态，未解锁时画成灰的。 */
@Composable
fun FlowerIcon(species: Species, unlocked: Boolean, size: Dp = 40.dp) {
    val look = if (unlocked) lookOf(species.id) else Look(Color(0xFFB9B3C6), Color(0xFFD8D3E2))
    Canvas(Modifier.size(size)) {
        val cx = this.size.width / 2
        val cy = this.size.height / 2
        val r = this.size.width * 0.22f
        petals(cx, cy, r, look.petals, look.petal)
        drawCircle(color = look.center, radius = r * 0.32f, center = Offset(cx, cy))
    }
}

/** 阶段 → 图集里的 key */
private fun stageKey(stage: Garden.Stage): String? = when (stage) {
    is Garden.Stage.Seed -> "seed"
    is Garden.Stage.Sprout -> "sprout"
    is Garden.Stage.Growing -> "grow"
    is Garden.Stage.Blooming -> "bloom"
    is Garden.Stage.Seeded -> "bloom"
    else -> null
}

/**
 * 一朵花的「视觉」：花谱里有画好的贴图就用贴图，没有就退回代码绘制。
 *
 * 图在 assets/flowers/atlas.zip 里，按需解码；缺图不会崩，也不会空着。
 */
@Composable
fun FlowerVisual(
    species: Species,
    stage: Garden.Stage,
    size: Dp = 52.dp,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val key = stageKey(stage)
    val bitmap = key?.let {
        androidx.compose.runtime.remember(species.id, it) {
            FlowerImages.bitmap(context, species.id, it)
        }
    }

    if (bitmap != null) {
        // 先定尺寸再叠外部约束：直接 size(...) 会和 fillMaxSize() 打架，图会被撑大
        androidx.compose.foundation.Image(
            bitmap = bitmap,
            contentDescription = species.name,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(size).then(modifier),
        )
    } else {
        FlowerSprite(species = species, stage = stage, size = size, modifier = modifier)
    }
}
