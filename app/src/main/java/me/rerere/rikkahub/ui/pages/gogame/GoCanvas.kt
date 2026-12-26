package me.rerere.rikkahub.ui.pages.gogame

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import me.rerere.rikkahub.data.go.GoEngine
import me.rerere.rikkahub.data.go.goLetter

/** 一个位置上的月相：位置、半径、暗面偏移。 */
private data class MoonSpot(val fx: Float, val fy: Float, val radius: Float, val shade: Float)

/** 背景：渐变、星点、轨道环、月相、罗盘刻度，按皮肤换，慢慢转。 */
@Composable
internal fun SkyBackdrop(pal: GoSkinPalette, skin: GoSkin, spin: Float, twinkle: Float) {
    // 带图片的皮肤：把 assets 里的底图解码一次就记住
    val context = androidx.compose.ui.platform.LocalContext.current
    val backdrop = remember(skin) {
        skin.bg?.let { name ->
            runCatching {
                context.assets.open("gobg/$name").use { input ->
                    android.graphics.BitmapFactory.decodeStream(input)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }

    val stars = remember(skin) {
        val random = Random(skin.id.hashCode())
        List(120) {
            Triple(random.nextFloat(), random.nextFloat(), 0.5f + random.nextFloat() * 1.7f)
        }
    }
    Canvas(modifier = Modifier.fillMaxSize()) {
        val img = backdrop
        if (img != null) {
            // 等比铺满，多出来的部分居中裁掉
            val scale = maxOf(size.width / img.width, size.height / img.height)
            val w = img.width * scale
            val h = img.height * scale
            drawImage(
                image = img,
                dstOffset = androidx.compose.ui.unit.IntOffset(
                    ((size.width - w) / 2f).toInt(),
                    ((size.height - h) / 2f).toInt(),
                ),
                dstSize = androidx.compose.ui.unit.IntSize(w.toInt(), h.toInt()),
            )
        } else {
            drawRect(Brush.verticalGradient(listOf(pal.bgTop, pal.bgBottom)))
        }

        val cx = size.width / 2f
        val boardCenterY = size.height * 0.42f

        // 星窗：窗格 + 一道斜光
        if (skin == GoSkin.StarWindow) {
            val stepX = size.width / 4f
            var x = stepX * 0.5f
            while (x < size.width) {
                drawLine(pal.dialColor.copy(alpha = 0.55f), Offset(x, 0f), Offset(x, size.height), 1.6f)
                x += stepX
            }
            var y = size.height * 0.10f
            while (y < size.height) {
                drawLine(pal.dialColor.copy(alpha = 0.35f), Offset(0f, y), Offset(size.width, y), 1.2f)
                y += stepX * 1.6f
            }
            rotate(degrees = -20f, pivot = Offset(cx, size.height * 0.42f)) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(
                            Color.Transparent,
                            pal.accent.copy(alpha = 0.16f),
                            Color.Transparent,
                        )
                    ),
                    topLeft = Offset(cx - size.width * 0.22f, 0f),
                    size = Size(size.width * 0.44f, size.height),
                )
            }
        }

        // 银河：星云团
        if (skin == GoSkin.Galaxy) {
            listOf(
                Triple(0.24f, 0.30f, 0.30f),
                Triple(0.76f, 0.24f, 0.24f),
                Triple(0.62f, 0.72f, 0.34f),
                Triple(0.14f, 0.68f, 0.22f),
            ).forEach { (fx, fy, fr) ->
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(pal.accent.copy(alpha = 0.18f), Color.Transparent),
                        center = Offset(fx * size.width, fy * size.height),
                        radius = size.width * fr,
                    ),
                    radius = size.width * fr,
                    center = Offset(fx * size.width, fy * size.height),
                )
            }
        }

        // 轨道仪：一颗球，外面套一圈圈斜着的轨道
        if (skin == GoSkin.Orrery) {
            drawOrrery(pal, spin, twinkle, size.width * 0.5f, size.height * 0.80f)
            return@Canvas
        }

        // 有底图的：图已经在那儿了，只叠光效
        if (backdrop != null) {
            // 一层会呼吸的大光晕，压在棋盘正中
            val breath = 0.10f + 0.07f * twinkle
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(pal.accent.copy(alpha = breath), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.42f),
                    radius = size.width * 0.75f,
                ),
                radius = size.width * 0.75f,
                center = Offset(size.width * 0.5f, size.height * 0.42f),
            )

            // 星点，比刚才亮一档
            stars.forEachIndexed { index, (fx, fy, radius) ->
                val phase = if (index % 3 == 0) twinkle else 1f - twinkle * 0.55f
                val r2 = radius * (0.8f + 0.5f * phase)
                drawCircle(
                    color = pal.starColor.copy(alpha = 0.15f + 0.65f * phase),
                    radius = r2,
                    center = Offset(fx * size.width, fy * size.height),
                )
                // 亮的那几颗加个十字星芒
                if (index % 9 == 0) {
                    val c = Offset(fx * size.width, fy * size.height)
                    val len = 5f + 5f * phase
                    drawLine(
                        pal.starColor.copy(alpha = 0.30f + 0.5f * phase),
                        Offset(c.x - len, c.y),
                        Offset(c.x + len, c.y),
                        1f,
                    )
                    drawLine(
                        pal.starColor.copy(alpha = 0.30f + 0.5f * phase),
                        Offset(c.x, c.y - len),
                        Offset(c.x, c.y + len),
                        1f,
                    )
                }
            }

            // 三个沿轨道慢走的光点，各走各的圈
            listOf(
                Triple(0.34f, 0.42f, 0f),
                Triple(0.46f, 0.36f, 2.1f),
                Triple(0.28f, 0.50f, 4.2f),
            ).forEach { (rx, ry, offset) ->
                val angle = (spin * 2 * PI + offset).toFloat()
                val px = size.width * 0.5f + kotlin.math.cos(angle) * size.width * rx
                val py = size.height * 0.42f + kotlin.math.sin(angle) * size.width * ry
                drawCircle(pal.accent.copy(alpha = 0.16f), 9f, Offset(px, py))
                drawCircle(pal.accent.copy(alpha = 0.85f), 2.8f, Offset(px, py))
            }

            // 一道很慢的扫光，从左上扫到右下，十秒一趟
            val sweep = (spin * 3f) % 1f
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        pal.starColor.copy(alpha = 0.10f),
                        Color.Transparent,
                    ),
                    start = Offset(size.width * (sweep - 0.3f), 0f),
                    end = Offset(size.width * (sweep + 0.3f), size.height * 0.9f),
                ),
            )
            return@Canvas
        }

        // 轨道环
        val rings = when (skin) {
            GoSkin.Moon -> listOf(0.62f to 1.0f, 0.72f to 0.6f, 0.84f to 0.35f)
            GoSkin.Galaxy -> listOf(0.58f to 1.0f, 0.70f to 0.8f, 0.86f to 0.55f, 1.02f to 0.3f)
            GoSkin.Astrolabe -> listOf(0.60f to 0.95f, 0.74f to 0.7f, 0.90f to 0.45f)
            GoSkin.StarWindow -> listOf(0.66f to 0.7f, 0.82f to 0.4f)
            else -> emptyList()
        }
        rings.forEach { (scale, alpha) ->
            val rx = size.width * scale
            val ry = rx * 0.94f
            drawOval(
                color = pal.orbitColor.copy(alpha = pal.orbitColor.alpha * alpha),
                topLeft = Offset(cx - rx, boardCenterY - ry),
                size = Size(rx * 2f, ry * 2f),
                style = Stroke(width = 1.4f),
            )
            val angle = (spin * 2 * PI + scale * 6).toFloat()
            val px = cx + (cos(angle) * rx)
            val py = boardCenterY + (sin(angle) * ry)
            drawCircle(pal.accent.copy(alpha = 0.75f), 3.2f, Offset(px, py))
            drawCircle(pal.accent.copy(alpha = 0.22f), 8f, Offset(px, py))
        }

        // 罗盘刻度
        if (skin == GoSkin.Astrolabe || skin == GoSkin.Moon) {
            val ringR = size.width * 0.72f
            val ry = ringR * 0.94f
            for (i in 0 until 96) {
                val a = (i * (360.0 / 96)) * PI / 180.0
                val long = i % 8 == 0
                val inner = if (long) 0.93f else 0.965f
                val x1 = cx + (cos(a) * ringR * inner).toFloat()
                val y1 = boardCenterY + (sin(a) * ry * inner).toFloat()
                val x2 = cx + (cos(a) * ringR).toFloat()
                val y2 = boardCenterY + (sin(a) * ry).toFloat()
                drawLine(
                    pal.dialColor.copy(alpha = if (long) 0.8f else 0.45f),
                    Offset(x1, y1),
                    Offset(x2, y2),
                    if (long) 1.6f else 1f,
                )
            }
            if (skin == GoSkin.Astrolabe) {
                drawOval(
                    color = pal.dialColor.copy(alpha = 0.28f),
                    topLeft = Offset(cx - ringR * 0.86f, boardCenterY - ry * 0.86f),
                    size = Size(ringR * 1.72f, ry * 1.72f),
                    style = Stroke(width = 1f),
                )
                listOf(0.0, 45.0, 90.0, 135.0).forEach { deg ->
                    val a = deg * PI / 180.0
                    drawLine(
                        pal.dialColor.copy(alpha = 0.26f),
                        Offset(
                            cx - (cos(a) * ringR * 1.18f).toFloat(),
                            boardCenterY - (sin(a) * ry * 1.18f).toFloat(),
                        ),
                        Offset(
                            cx + (cos(a) * ringR * 1.18f).toFloat(),
                            boardCenterY + (sin(a) * ry * 1.18f).toFloat(),
                        ),
                        1f,
                    )
                }
                val numerals = listOf(
                    "XII", "I", "II", "III", "IV", "V",
                    "VI", "VII", "VIII", "IX", "X", "XI",
                )
                val numeralPaint = android.graphics.Paint().apply {
                    color = android.graphics.Color.argb(
                        150,
                        (pal.chipText.red * 255).toInt(),
                        (pal.chipText.green * 255).toInt(),
                        (pal.chipText.blue * 255).toInt(),
                    )
                    textAlign = android.graphics.Paint.Align.CENTER
                    isAntiAlias = true
                    textSize = size.width * 0.052f
                }
                numerals.forEachIndexed { index, numeral ->
                    val a = (index * 30.0 - 90.0) * PI / 180.0
                    val nx = cx + (cos(a) * ringR * 0.93f).toFloat()
                    val ny = boardCenterY + (sin(a) * ry * 0.93f).toFloat() +
                        numeralPaint.textSize * 0.34f
                    drawContext.canvas.nativeCanvas.drawText(numeral, nx, ny, numeralPaint)
                }
            }
        }

        // 月相
        val moons = when (skin) {
            GoSkin.Moon -> listOf(
                MoonSpot(0.14f, 0.16f, 15f, 0.35f),
                MoonSpot(0.86f, 0.19f, 13f, 0.75f),
                MoonSpot(0.08f, 0.55f, 11f, 0.55f),
                MoonSpot(0.92f, 0.52f, 12f, 0.2f),
                MoonSpot(0.50f, 0.90f, 10f, 0.65f),
            )
            GoSkin.Galaxy -> listOf(
                MoonSpot(0.16f, 0.13f, 18f, 0.3f),
                MoonSpot(0.84f, 0.86f, 12f, 0.7f),
            )
            GoSkin.Astrolabe -> listOf(
                MoonSpot(0.12f, 0.26f, 12f, 0.45f),
                MoonSpot(0.88f, 0.30f, 10f, 0.8f),
                MoonSpot(0.18f, 0.82f, 9f, 0.6f),
            )
            GoSkin.StarWindow -> listOf(
                MoonSpot(0.20f, 0.14f, 14f, 0.4f),
                MoonSpot(0.80f, 0.17f, 11f, 0.7f),
            )
            else -> emptyList()
        }
        moons.forEach { spot ->
            val mcx = spot.fx * size.width
            val mcy = spot.fy * size.height
            val r = spot.radius
            drawCircle(pal.moonDot.copy(alpha = 0.9f), r, Offset(mcx, mcy))
            drawCircle(
                pal.bgBottom.copy(alpha = 0.88f),
                r * 0.96f,
                Offset(mcx + r * (0.6f + spot.shade * 0.9f), mcy - r * 0.25f),
            )
            drawCircle(pal.moonDot.copy(alpha = 0.16f), r * 1.7f, Offset(mcx, mcy))
        }

        // 星点，会闪
        stars.forEachIndexed { index, (fx, fy, radius) ->
            val phase = if (index % 3 == 0) twinkle else (1f - twinkle) * 0.6f + 0.4f
            drawCircle(
                color = pal.starColor.copy(alpha = 0.25f + 0.55f * phase),
                radius = radius,
                center = Offset(fx * size.width, fy * size.height),
            )
        }
    }
}

/**
 * 棋盘本体。对局和做题共用这一套画法。
 *
 * [lastIdx] 是上一手的位置（-1 表示没有），会画一圈会呼吸的光。
 */
internal fun DrawScope.drawStarBoard(
    board: List<Int>,
    size: Int,
    pal: GoSkinPalette,
    lastIdx: Int = -1,
    wrongIdx: Int = -1,
    hintIdx: Int = -1,
    pending: Pair<Int, Int>? = null,
    pulse: Float = 1f,
    boardAlpha: Float = 0.88f,
) {
    // 留一格给坐标，剩下的正好居中
    val cell = this.size.width / (size + 1f)
    val origin = cell

    drawRoundRect(
        color = pal.boardGlow,
        topLeft = Offset(4f, 8f),
        size = Size(this.size.width - 8f, this.size.width - 8f),
        cornerRadius = CornerRadius(cell * 0.9f),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(
            listOf(
                pal.boardFill.copy(alpha = boardAlpha * pal.boardFill.alpha),
                pal.boardFillAlt.copy(alpha = boardAlpha * pal.boardFillAlt.alpha),
            )
        ),
        cornerRadius = CornerRadius(cell * 0.6f),
    )

    for (i in 0 until size) {
        val p = origin + i * cell
        drawLine(
            pal.gridLine.copy(alpha = 0.5f),
            Offset(p, origin),
            Offset(p, origin + (size - 1) * cell),
            1.1f,
        )
        drawLine(
            pal.gridLine.copy(alpha = 0.5f),
            Offset(origin, p),
            Offset(origin + (size - 1) * cell, p),
            1.1f,
        )
    }

    val stars = when (size) {
        19 -> listOf(3, 9, 15)
        13 -> listOf(3, 6, 9)
        9 -> listOf(2, 4, 6)
        else -> emptyList()
    }
    stars.forEach { sx ->
        stars.forEach { sy ->
            drawCircle(
                pal.gridStar.copy(alpha = 0.8f),
                cell * 0.09f,
                Offset(origin + sx * cell, origin + sy * cell),
            )
        }
    }

    val r = cell * 0.44f
    for (y in 0 until size) {
        for (x in 0 until size) {
            val v = board.getOrNull(y * size + x) ?: GoEngine.EMPTY
            if (v == GoEngine.EMPTY) continue
            val c = Offset(origin + x * cell, origin + y * cell)

            drawCircle(Color(0x2E101018), r * 1.03f, c + Offset(0f, r * 0.16f))

            if (v == GoEngine.BLACK) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(pal.stoneBlack, pal.stoneBlackEdge),
                        center = Offset(c.x - r * 0.32f, c.y - r * 0.34f),
                        radius = r * 1.7f,
                    ),
                    radius = r,
                    center = c,
                )
            } else {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(pal.stoneWhite, pal.stoneWhiteEdge),
                        center = Offset(c.x - r * 0.28f, c.y - r * 0.3f),
                        radius = r * 1.7f,
                    ),
                    radius = r,
                    center = c,
                )
                drawCircle(pal.stoneWhiteEdge.copy(alpha = 0.55f), r, c, style = Stroke(0.9f))
            }
        }
    }

    if (lastIdx >= 0) {
        val lx = lastIdx % size
        val ly = lastIdx / size
        val c = Offset(origin + lx * cell, origin + ly * cell)
        drawCircle(pal.lastRing.copy(alpha = 0.16f + 0.18f * pulse), r * 2.1f, c)
        drawCircle(pal.lastRing.copy(alpha = 0.65f + 0.3f * pulse), r * 1.28f, c, style = Stroke(2f))
    }

    if (hintIdx >= 0) {
        val hx = hintIdx % size
        val hy = hintIdx / size
        val hc = Offset(origin + hx * cell, origin + hy * cell)
        drawCircle(pal.accent.copy(alpha = 0.22f), r * 2.2f, hc)
        drawCircle(pal.accent, r * 1.2f, hc, style = Stroke(2.4f))
        drawCircle(pal.accent.copy(alpha = 0.5f), r * 0.35f, hc)
    }

    if (wrongIdx >= 0) {
        val wx = wrongIdx % size
        val wy = wrongIdx / size
        drawCircle(
            Color(0xFFE2574C),
            r * 1.3f,
            Offset(origin + wx * cell, origin + wy * cell),
            style = Stroke(2.6f),
        )
    }

    pending?.let { (px, py) ->
        val c = Offset(origin + px * cell, origin + py * cell)
        drawCircle(pal.pendingRing, r * 1.15f, c, style = Stroke(2.6f))
        drawCircle(pal.pendingRing.copy(alpha = 0.4f), r * 0.42f, c)
    }

    val paint = android.graphics.Paint().apply {
        color = android.graphics.Color.argb(
            215,
            (pal.coord.red * 255).toInt(),
            (pal.coord.green * 255).toInt(),
            (pal.coord.blue * 255).toInt(),
        )
        textAlign = android.graphics.Paint.Align.CENTER
        isAntiAlias = true
        textSize = cell * 0.34f
    }
    val nc = drawContext.canvas.nativeCanvas
    for (i in 0 until size) {
        val p = origin + i * cell
        nc.drawText(goLetter(i).toString(), p, origin - cell * 0.30f, paint)
        paint.textAlign = android.graphics.Paint.Align.RIGHT
        nc.drawText((i + 1).toString(), origin - cell * 0.26f, p + cell * 0.12f, paint)
        paint.textAlign = android.graphics.Paint.Align.CENTER
    }
}

/**
 * 轨道仪。
 *
 * 放在棋盘下面那一大片空白里：一颗球，外面套八圈大小、倾角、转速都不一样的轨道。
 * 球前面那半圈盖在球上，小球跑到球后面就变暗，这样才像绕着转。
 */
private data class OrbitSpec(
    val rxScale: Float,
    val ryRatio: Float,
    val tilt: Float,
    val speed: Float,
    val dashed: Boolean,
    val bodyRadius: Float,
    /** 线有多粗，拉开差距才有层次 */
    val width: Float,
)

private val ORBITS = listOf(
    // 一粗一细交错着来，粗的当主环
    OrbitSpec(1.00f, 0.30f, 6f, 1.00f, false, 3.2f, 2.1f),
    OrbitSpec(0.86f, 0.42f, 34f, 1.35f, true, 2.4f, 0.9f),
    OrbitSpec(0.72f, 0.22f, 62f, 0.80f, false, 2.8f, 1.6f),
    OrbitSpec(1.12f, 0.18f, 88f, 1.60f, false, 2.0f, 0.7f),
    OrbitSpec(0.64f, 0.36f, 112f, 1.10f, true, 2.6f, 1.1f),
    OrbitSpec(0.94f, 0.26f, 140f, 0.70f, false, 3.6f, 1.9f),
    OrbitSpec(0.52f, 0.44f, 168f, 1.90f, false, 1.8f, 0.8f),
    OrbitSpec(1.05f, 0.34f, 20f, 1.25f, true, 2.2f, 1.3f),
)

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawOrrery(
    pal: GoSkinPalette,
    spin: Float,
    twinkle: Float,
    cx: Float,
    cy: Float,
) {
    val base = size.width * 0.58f
    val sphereR = size.width * 0.135f
    val center = Offset(cx, cy)

    // 底噪：细小的点，做旧纸的感觉
    val noise = kotlin.random.Random(7)
    repeat(160) {
        drawCircle(
            color = pal.starColor.copy(alpha = 0.03f + noise.nextFloat() * 0.05f),
            radius = 0.6f + noise.nextFloat() * 1.1f,
            center = Offset(noise.nextFloat() * size.width, noise.nextFloat() * size.height),
        )
    }

    // 外面一圈很大的虚线，把整块区域圈起来
    drawCircle(
        color = pal.orbitColor.copy(alpha = 0.10f),
        radius = base * 1.05f,
        center = center,
        style = Stroke(
            width = 1f,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                floatArrayOf(3f, 12f), 0f
            ),
        ),
    )

    // ---- 后半圈 ----
    ORBITS.forEachIndexed { index, spec ->
        val rx = base * spec.rxScale
        val ry = rx * spec.ryRatio
        rotate(degrees = spec.tilt, pivot = center) {
            drawOval(
                color = pal.orbitColor.copy(alpha = if (spec.dashed) 0.26f else 0.42f),
                topLeft = Offset(cx - rx, cy - ry),
                size = Size(rx * 2f, ry * 2f),
                style = Stroke(
                    width = spec.width * 0.7f,
                    pathEffect = if (spec.dashed) {
                        androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                            floatArrayOf(7f, 9f), 0f
                        )
                    } else null,
                ),
            )
        }
        drawBody(pal, spin, center, base, spec, index, front = false)
    }

    // ---- 球：做成一颗发光的珍珠 ----
    // 外面三层光晕，越往外越淡
    listOf(
        2.6f to 0.07f,
        1.9f to 0.12f,
        1.4f to 0.18f,
    ).forEach { (scale, alpha) ->
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    pal.starColor.copy(alpha = alpha + 0.06f * twinkle),
                    Color.Transparent,
                ),
                center = center,
                radius = sphereR * scale,
            ),
            radius = sphereR * scale,
            center = center,
        )
    }

    // 本体：亮面偏左上，底下透一点紫
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0xFFFFFFFF),
                Color(0xFFF3EDFF),
                Color(0xFFD9CDF2),
                Color(0xFF9F8EC4),
                Color(0xFF4A3D68),
            ),
            center = Offset(cx - sphereR * 0.42f, cy - sphereR * 0.46f),
            radius = sphereR * 2.2f,
        ),
        radius = sphereR,
        center = center,
    )

    // 左上那道月牙高光，最亮的地方
    drawArc(
        brush = Brush.radialGradient(
            colors = listOf(Color.White.copy(alpha = 0.85f), Color.Transparent),
            center = Offset(cx - sphereR * 0.4f, cy - sphereR * 0.45f),
            radius = sphereR * 1.1f,
        ),
        startAngle = 150f,
        sweepAngle = 130f,
        useCenter = false,
        topLeft = Offset(cx - sphereR * 0.92f, cy - sphereR * 0.92f),
        size = Size(sphereR * 1.84f, sphereR * 1.84f),
        style = Stroke(width = sphereR * 0.22f),
    )

    // 右下一圈反光，让球看起来是圆的
    drawArc(
        color = Color.White.copy(alpha = 0.16f + 0.10f * twinkle),
        startAngle = -20f,
        sweepAngle = 70f,
        useCenter = false,
        topLeft = Offset(cx - sphereR * 0.95f, cy - sphereR * 0.95f),
        size = Size(sphereR * 1.9f, sphereR * 1.9f),
        style = Stroke(width = sphereR * 0.10f),
    )

    // 球面几片很淡的云，不是硬边斑块
    repeat(5) { i ->
        val a = i * 1.9f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFFB9A7DC).copy(alpha = 0.22f),
                    Color.Transparent,
                ),
                center = Offset(
                    cx + kotlin.math.cos(a) * sphereR * 0.45f,
                    cy + kotlin.math.sin(a) * sphereR * 0.45f,
                ),
                radius = sphereR * 0.55f,
            ),
            radius = sphereR * 0.55f,
            center = Offset(
                cx + kotlin.math.cos(a) * sphereR * 0.45f,
                cy + kotlin.math.sin(a) * sphereR * 0.45f,
            ),
        )
    }

    // 球上一颗会呼吸的小星
    drawCircle(
        color = Color.White.copy(alpha = 0.30f + 0.45f * twinkle),
        radius = sphereR * 0.09f,
        center = Offset(cx - sphereR * 0.3f, cy - sphereR * 0.5f),
    )

    // ---- 前半圈：压在球上面 ----
    ORBITS.forEachIndexed { index, spec ->
        val rx = base * spec.rxScale
        val ry = rx * spec.ryRatio
        rotate(degrees = spec.tilt, pivot = center) {
            drawArc(
                color = pal.orbitColor.copy(alpha = if (spec.width > 1.8f) 0.92f else 0.62f),
                startAngle = 0f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(cx - rx, cy - ry),
                size = Size(rx * 2f, ry * 2f),
                style = Stroke(width = spec.width),
            )
        }
        drawBody(pal, spin, center, base, spec, index, front = true)
    }

    // 一条穿过球心的长轴，跟着呼吸明暗
    drawLine(
        color = pal.starColor.copy(alpha = 0.18f + 0.10f * twinkle),
        start = Offset(cx - base * 1.25f, cy),
        end = Offset(cx + base * 1.25f, cy),
        strokeWidth = 1f,
    )
}

/** 轨道上那颗小球。后半圈画暗画小，前半圈带光晕。 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBody(
    pal: GoSkinPalette,
    spin: Float,
    center: Offset,
    base: Float,
    spec: OrbitSpec,
    index: Int,
    front: Boolean,
) {
    val rx = base * spec.rxScale
    val ry = rx * spec.ryRatio
    val t = (spin * 2 * PI * spec.speed + index * 0.9f).toFloat()
    val isFront = kotlin.math.sin(t) >= 0f
    if (isFront != front) return

    val rad = Math.toRadians(spec.tilt.toDouble())
    val ex = kotlin.math.cos(t) * rx
    val ey = kotlin.math.sin(t) * ry
    val px = center.x + (ex * kotlin.math.cos(rad) - ey * kotlin.math.sin(rad)).toFloat()
    val py = center.y + (ex * kotlin.math.sin(rad) + ey * kotlin.math.cos(rad)).toFloat()

    if (front) {
        drawCircle(pal.accent.copy(alpha = 0.20f), spec.bodyRadius * 2.6f, Offset(px, py))
        drawCircle(pal.accent.copy(alpha = 0.95f), spec.bodyRadius, Offset(px, py))
    } else {
        drawCircle(pal.accent.copy(alpha = 0.28f), spec.bodyRadius * 0.75f, Offset(px, py))
    }
}
