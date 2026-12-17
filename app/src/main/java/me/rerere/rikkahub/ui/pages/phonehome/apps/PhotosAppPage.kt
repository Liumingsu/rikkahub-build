package me.rerere.rikkahub.ui.pages.phonehome.apps

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.phonehome.PHONE_PHOTOS
import me.rerere.rikkahub.data.phonehome.PhonePhoto
import me.rerere.rikkahub.data.phonehome.PhonePhotoScene

/**
 * 「相册」假 App：网格 + 点开看大图。
 *
 * 照片画面用 Canvas 现画，不联网、也不依赖任何图片资源。
 */
@Composable
fun PhotosAppPage(onBack: () -> Unit) {
    val photos = remember { PHONE_PHOTOS }
    var openPhotoId by rememberSaveable { mutableStateOf<String?>(null) }
    val openPhoto = photos.firstOrNull { it.id == openPhotoId }

    BackHandler(enabled = openPhoto != null) { openPhotoId = null }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        if (openPhoto != null) {
            PhotoDetail(photo = openPhoto, onBack = { openPhotoId = null })
        } else {
            PhotoGrid(
                photos = photos,
                onBack = onBack,
                onOpen = { openPhotoId = it.id },
            )
        }
    }
}

@Composable
private fun PhotoGrid(
    photos: List<PhonePhoto>,
    onBack: () -> Unit,
    onOpen: (PhonePhoto) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        PhoneAppTopBar(title = "相册", onBack = onBack)
        if (photos.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "还没有照片",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(photos, key = { it.id }) { photo ->
                    PhotoGridItem(photo = photo, onClick = { onOpen(photo) })
                }
            }
        }
    }
}

@Composable
private fun PhotoGridItem(photo: PhonePhoto, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        PhonePhotoArtwork(
            scene = photo.scene,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        )
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = photo.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = photo.date,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PhotoDetail(photo: PhonePhoto, onBack: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        PhoneAppTopBar(title = "照片", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            PhonePhotoArtwork(
                scene = photo.scene,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .clip(RoundedCornerShape(24.dp)),
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = photo.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = photo.date,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = photo.caption,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun PhonePhotoArtwork(scene: PhonePhotoScene, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        drawScene(scene)
    }
}

private fun DrawScope.drawScene(scene: PhonePhotoScene) {
    val w = size.width
    val h = size.height
    when (scene) {
        PhonePhotoScene.Seaside -> {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF8FC7E8), Color(0xFFD8ECF7)),
                    startY = 0f,
                    endY = h * 0.62f,
                ),
                size = Size(w, h * 0.62f),
            )
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF3E7FA8), Color(0xFF1E4F6E)),
                ),
                topLeft = Offset(0f, h * 0.62f),
                size = Size(w, h * 0.38f),
            )
            drawRect(
                color = Color(0xFFF2E3C2),
                topLeft = Offset(0f, h * 0.68f),
                size = Size(w, h * 0.32f),
            )
            drawCircle(
                color = Color(0xFFFFD27D),
                radius = h * 0.08f,
                center = Offset(w * 0.76f, h * 0.24f),
            )
            drawRect(
                color = Color(0x33FFFFFF),
                topLeft = Offset(w * 0.72f, h * 0.62f),
                size = Size(w * 0.10f, h * 0.06f),
            )
        }

        PhonePhotoScene.Sunset -> {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFFF9A6B), Color(0xFFFFD9A8)),
                ),
                size = Size(w, h),
            )
            drawCircle(
                color = Color(0xFFFFF1B8),
                radius = h * 0.13f,
                center = Offset(w * 0.5f, h * 0.68f),
            )
            drawOval(
                color = Color(0x55FFFFFF),
                topLeft = Offset(w * 0.10f, h * 0.22f),
                size = Size(w * 0.36f, h * 0.09f),
            )
            drawOval(
                color = Color(0x44FFFFFF),
                topLeft = Offset(w * 0.56f, h * 0.34f),
                size = Size(w * 0.30f, h * 0.07f),
            )
            drawRect(
                color = Color(0xFF6A4B6E),
                topLeft = Offset(0f, h * 0.80f),
                size = Size(w, h * 0.20f),
            )
        }

        PhonePhotoScene.Garden -> {
            drawRect(color = Color(0xFFEAF2E1), size = Size(w, h))
            val baseY = h * 0.94f
            drawFlower(
                center = Offset(w * 0.28f, h * 0.42f),
                radius = w * 0.07f,
                petal = Color(0xFFF7C8D8),
                centerColor = Color(0xFFFFF4C2),
                stemEnd = Offset(w * 0.28f, baseY),
            )
            drawFlower(
                center = Offset(w * 0.52f, h * 0.30f),
                radius = w * 0.085f,
                petal = Color(0xFFFFFFFF),
                centerColor = Color(0xFFFFE08A),
                stemEnd = Offset(w * 0.52f, baseY),
            )
            drawFlower(
                center = Offset(w * 0.76f, h * 0.46f),
                radius = w * 0.065f,
                petal = Color(0xFFC9B6F0),
                centerColor = Color(0xFFFFF4C2),
                stemEnd = Offset(w * 0.76f, baseY),
            )
        }

        PhonePhotoScene.Coffee -> {
            drawRect(color = Color(0xFFE8D5C0), size = Size(w, h))
            drawRect(
                color = Color(0xFFD9BFA4),
                topLeft = Offset(0f, h * 0.70f),
                size = Size(w, h * 0.30f),
            )
            val cupLeft = w * 0.30f
            val cupTop = h * 0.44f
            val cupWidth = w * 0.40f
            val cupHeight = h * 0.26f
            drawOval(
                color = Color(0xFFFFFFFF),
                topLeft = Offset(cupLeft + cupWidth - w * 0.02f, cupTop + cupHeight * 0.20f),
                size = Size(w * 0.15f, h * 0.13f),
            )
            drawOval(
                color = Color(0xFFE8D5C0),
                topLeft = Offset(cupLeft + cupWidth + w * 0.01f, cupTop + cupHeight * 0.28f),
                size = Size(w * 0.09f, h * 0.07f),
            )
            drawRoundRect(
                color = Color(0xFFFFFFFF),
                topLeft = Offset(cupLeft, cupTop),
                size = Size(cupWidth, cupHeight),
                cornerRadius = CornerRadius(w * 0.04f, w * 0.04f),
            )
            drawOval(
                color = Color(0xFF6F4E37),
                topLeft = Offset(cupLeft + cupWidth * 0.09f, cupTop + cupHeight * 0.07f),
                size = Size(cupWidth * 0.82f, cupHeight * 0.16f),
            )
            val steamColor = Color(0x88FFFFFF)
            drawLine(
                color = steamColor,
                start = Offset(w * 0.42f, h * 0.36f),
                end = Offset(w * 0.40f, h * 0.28f),
                strokeWidth = w * 0.012f,
            )
            drawLine(
                color = steamColor,
                start = Offset(w * 0.50f, h * 0.34f),
                end = Offset(w * 0.52f, h * 0.25f),
                strokeWidth = w * 0.012f,
            )
            drawLine(
                color = steamColor,
                start = Offset(w * 0.58f, h * 0.36f),
                end = Offset(w * 0.56f, h * 0.28f),
                strokeWidth = w * 0.012f,
            )
        }

        PhonePhotoScene.Snow -> {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFDDE7F2), Color(0xFFF6FAFF)),
                ),
                size = Size(w, h),
            )
            drawOval(
                color = Color(0xFFFFFFFF),
                topLeft = Offset(-w * 0.2f, h * 0.72f),
                size = Size(w * 1.4f, h * 0.5f),
            )
            val houseLeft = w * 0.40f
            val houseTop = h * 0.52f
            val houseWidth = w * 0.22f
            val houseHeight = h * 0.18f
            drawRect(
                color = Color(0xFF8B6B5A),
                topLeft = Offset(houseLeft, houseTop),
                size = Size(houseWidth, houseHeight),
            )
            val roof = Path().apply {
                moveTo(houseLeft - w * 0.03f, houseTop)
                lineTo(houseLeft + houseWidth / 2f, houseTop - h * 0.10f)
                lineTo(houseLeft + houseWidth + w * 0.03f, houseTop)
                close()
            }
            drawPath(path = roof, color = Color(0xFF5E4B43))
            drawRect(
                color = Color(0xFFFFD27D),
                topLeft = Offset(houseLeft + houseWidth * 0.38f, houseTop + houseHeight * 0.32f),
                size = Size(houseWidth * 0.24f, houseHeight * 0.36f),
            )
            repeat(24) { index ->
                val fx = ((index * 37 + 11) % 100) / 100f * w
                val fy = ((index * 53 + 7) % 100) / 100f * h
                drawCircle(color = Color(0xCCFFFFFF), radius = w * 0.008f, center = Offset(fx, fy))
            }
        }

        PhonePhotoScene.Starry -> {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF0E1230), Color(0xFF2A2A5A)),
                ),
                size = Size(w, h),
            )
            drawCircle(
                color = Color(0xFFFFF3C4),
                radius = h * 0.09f,
                center = Offset(w * 0.70f, h * 0.28f),
            )
            drawCircle(
                color = Color(0xFF0E1230),
                radius = h * 0.08f,
                center = Offset(w * 0.75f, h * 0.24f),
            )
            repeat(36) { index ->
                val sx = ((index * 29 + 5) % 100) / 100f * w
                val sy = ((index * 47 + 13) % 100) / 100f * h
                drawCircle(color = Color(0xCCFFFFFF), radius = w * 0.006f, center = Offset(sx, sy))
            }
        }
    }
}

private fun DrawScope.drawFlower(
    center: Offset,
    radius: Float,
    petal: Color,
    centerColor: Color,
    stemEnd: Offset,
) {
    drawLine(
        color = Color(0xFF4E8A4A),
        start = center,
        end = stemEnd,
        strokeWidth = radius * 0.22f,
    )
    drawCircle(color = petal, radius = radius, center = center)
    drawCircle(color = centerColor, radius = radius * 0.32f, center = center)
}
