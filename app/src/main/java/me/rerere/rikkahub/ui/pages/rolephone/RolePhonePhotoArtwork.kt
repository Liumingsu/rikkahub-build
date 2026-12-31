package me.rerere.rikkahub.ui.pages.rolephone

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import me.rerere.rikkahub.data.rolephone.RolePhotoTone

/**
 * 相册封面：按 [tone] 画一张小景，不联网也不依赖图片文件。
 */
@Composable
internal fun RolePhonePhotoArtwork(
    tone: RolePhotoTone,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val palette = when (tone) {
            RolePhotoTone.Sunset -> listOf(Color(0xFF3F2B5B), Color(0xFFF08A6A), Color(0xFFFFD9A0))
            RolePhotoTone.Flowers -> listOf(Color(0xFF234D3A), Color(0xFF5E9B6B), Color(0xFFD9E8B8))
            RolePhotoTone.Seaside -> listOf(Color(0xFF1E4F7A), Color(0xFF3E8FB0), Color(0xFFBFE3E6))
            RolePhotoTone.Coffee -> listOf(Color(0xFF4A3328), Color(0xFF8A5E45), Color(0xFFE8C9A8))
            RolePhotoTone.Snow -> listOf(Color(0xFF9FB7C9), Color(0xFFD7E5F0), Color(0xFFF7FBFF))
            RolePhotoTone.Night -> listOf(Color(0xFF11162E), Color(0xFF1F2B52), Color(0xFF3D4C7A))
        }
        drawRect(
            brush = Brush.verticalGradient(
                colors = palette,
                startY = 0f,
                endY = h,
            ),
        )
        when (tone) {
            RolePhotoTone.Sunset -> {
                drawCircle(
                    color = Color(0xFFFFE6B0),
                    radius = w * 0.12f,
                    center = Offset(w * 0.68f, h * 0.40f),
                )
                drawRect(
                    color = Color(0xFF2B2340),
                    topLeft = Offset(0f, h * 0.72f),
                    size = Size(w, h * 0.28f),
                )
                drawRect(
                    color = Color(0xFF1E1830).copy(alpha = 0.55f),
                    topLeft = Offset(0f, h * 0.80f),
                    size = Size(w, h * 0.20f),
                )
                drawCircle(
                    color = Color(0xFFFFC9A6).copy(alpha = 0.7f),
                    radius = w * 0.05f,
                    center = Offset(w * 0.30f, h * 0.24f),
                )
                drawCircle(
                    color = Color(0xFFFFC9A6).copy(alpha = 0.5f),
                    radius = w * 0.07f,
                    center = Offset(w * 0.42f, h * 0.22f),
                )
            }
            RolePhotoTone.Flowers -> {
                val stem = Color(0xFF2E5E40)
                val petal = Color(0xFFF7F1E3)
                drawLine(
                    color = stem,
                    start = Offset(w * 0.30f, h),
                    end = Offset(w * 0.30f, h * 0.55f),
                    strokeWidth = w * 0.012f,
                )
                drawLine(
                    color = stem,
                    start = Offset(w * 0.52f, h),
                    end = Offset(w * 0.52f, h * 0.42f),
                    strokeWidth = w * 0.012f,
                )
                drawLine(
                    color = stem,
                    start = Offset(w * 0.72f, h),
                    end = Offset(w * 0.72f, h * 0.60f),
                    strokeWidth = w * 0.012f,
                )
                drawCircle(color = petal, radius = w * 0.075f, center = Offset(w * 0.30f, h * 0.55f))
                drawCircle(
                    color = Color(0xFFF3D6DF),
                    radius = w * 0.09f,
                    center = Offset(w * 0.52f, h * 0.42f),
                )
                drawCircle(
                    color = Color(0xFFF7E7A8),
                    radius = w * 0.07f,
                    center = Offset(w * 0.72f, h * 0.60f),
                )
                drawRect(
                    color = Color(0xFF1D3A2A).copy(alpha = 0.55f),
                    topLeft = Offset(0f, h * 0.88f),
                    size = Size(w, h * 0.12f),
                )
            }
            RolePhotoTone.Seaside -> {
                drawCircle(
                    color = Color(0xFFFFE9B8),
                    radius = w * 0.10f,
                    center = Offset(w * 0.78f, h * 0.26f),
                )
                drawRect(
                    color = Color(0xFF2F7FA5),
                    topLeft = Offset(0f, h * 0.55f),
                    size = Size(w, h * 0.45f),
                )
                drawLine(
                    color = Color(0xFFE8F7F5),
                    start = Offset(0f, h * 0.55f),
                    end = Offset(w, h * 0.55f),
                    strokeWidth = h * 0.008f,
                )
                drawLine(
                    color = Color(0xFFFFFFFF).copy(alpha = 0.55f),
                    start = Offset(w * 0.10f, h * 0.68f),
                    end = Offset(w * 0.45f, h * 0.68f),
                    strokeWidth = h * 0.008f,
                )
                drawLine(
                    color = Color(0xFFFFFFFF).copy(alpha = 0.45f),
                    start = Offset(w * 0.52f, h * 0.78f),
                    end = Offset(w * 0.90f, h * 0.78f),
                    strokeWidth = h * 0.008f,
                )
                drawLine(
                    color = Color(0xFFFFFFFF).copy(alpha = 0.35f),
                    start = Offset(w * 0.05f, h * 0.89f),
                    end = Offset(w * 0.35f, h * 0.89f),
                    strokeWidth = h * 0.008f,
                )
            }
            RolePhotoTone.Coffee -> {
                drawRect(
                    color = Color(0xFF3A251B).copy(alpha = 0.7f),
                    topLeft = Offset(0f, h * 0.72f),
                    size = Size(w, h * 0.28f),
                )
                drawRoundRect(
                    color = Color(0xFFF4EAE0),
                    topLeft = Offset(w * 0.30f, h * 0.40f),
                    size = Size(w * 0.34f, h * 0.30f),
                    cornerRadius = CornerRadius(w * 0.05f, w * 0.05f),
                )
                drawCircle(
                    color = Color(0xFFF4EAE0),
                    radius = w * 0.075f,
                    center = Offset(w * 0.68f, h * 0.54f),
                    style = Stroke(width = w * 0.025f),
                )
                drawRoundRect(
                    color = Color(0xFF5B3828),
                    topLeft = Offset(w * 0.33f, h * 0.43f),
                    size = Size(w * 0.28f, h * 0.06f),
                    cornerRadius = CornerRadius(w * 0.03f, w * 0.03f),
                )
                drawRoundRect(
                    color = Color(0xFFE6D3C2),
                    topLeft = Offset(w * 0.22f, h * 0.75f),
                    size = Size(w * 0.50f, h * 0.05f),
                    cornerRadius = CornerRadius(w * 0.025f, w * 0.025f),
                )
            }
            RolePhotoTone.Snow -> {
                drawRoundRect(
                    color = Color(0xFFF7FBFF),
                    topLeft = Offset(0f, h * 0.68f),
                    size = Size(w, h * 0.32f),
                    cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
                )
                val flakes = listOf(
                    Offset(w * 0.20f, h * 0.22f) to w * 0.025f,
                    Offset(w * 0.42f, h * 0.34f) to w * 0.018f,
                    Offset(w * 0.66f, h * 0.20f) to w * 0.028f,
                    Offset(w * 0.82f, h * 0.42f) to w * 0.020f,
                    Offset(w * 0.32f, h * 0.52f) to w * 0.016f,
                    Offset(w * 0.60f, h * 0.58f) to w * 0.022f,
                )
                flakes.forEach { (center, radius) ->
                    drawCircle(
                        color = Color(0xFFFFFFFF).copy(alpha = 0.9f),
                        radius = radius,
                        center = center,
                    )
                }
                drawRoundRect(
                    color = Color(0xFF3F5568),
                    topLeft = Offset(w * 0.08f, h * 0.78f),
                    size = Size(w * 0.16f, h * 0.12f),
                    cornerRadius = CornerRadius(w * 0.02f, w * 0.02f),
                )
            }
            RolePhotoTone.Night -> {
                val stars = listOf(
                    Offset(w * 0.16f, h * 0.20f) to w * 0.012f,
                    Offset(w * 0.34f, h * 0.14f) to w * 0.010f,
                    Offset(w * 0.52f, h * 0.24f) to w * 0.014f,
                    Offset(w * 0.75f, h * 0.16f) to w * 0.011f,
                    Offset(w * 0.84f, h * 0.38f) to w * 0.013f,
                    Offset(w * 0.24f, h * 0.42f) to w * 0.009f,
                    Offset(w * 0.62f, h * 0.46f) to w * 0.010f,
                )
                stars.forEach { (center, radius) ->
                    drawCircle(
                        color = Color(0xFFF6F1C9),
                        radius = radius,
                        center = center,
                    )
                }
                drawCircle(
                    color = Color(0xFFF4E8B8),
                    radius = w * 0.11f,
                    center = Offset(w * 0.72f, h * 0.30f),
                )
                drawCircle(
                    color = Color(0xFF1F2B52),
                    radius = w * 0.095f,
                    center = Offset(w * 0.76f, h * 0.27f),
                )
                drawRect(
                    color = Color(0xFF0B0F20),
                    topLeft = Offset(0f, h * 0.80f),
                    size = Size(w, h * 0.20f),
                )
            }
        }
    }
}
