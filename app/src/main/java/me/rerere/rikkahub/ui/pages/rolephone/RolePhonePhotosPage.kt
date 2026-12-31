package me.rerere.rikkahub.ui.pages.rolephone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import java.io.File
import me.rerere.rikkahub.data.rolephone.RolePhoneContent
import me.rerere.rikkahub.data.rolephone.RolePhonePhoto

/** 存档里带的真实图片（本地文件优先，其次网络地址）；没有就用本地绘制的封面。 */
private fun RolePhonePhoto.imageModel(): Any? = when {
    imagePath.isNotBlank() && File(imagePath).isFile -> File(imagePath)
    imageUrl.isNotBlank() -> imageUrl
    else -> null
}

/** 相册：两列网格 → 大图与说明，由先生通过 role_phone 工具更新；没有真实图片时封面由本地绘制。 */
@Composable
fun RolePhonePhotosPage(
    content: RolePhoneContent,
    onBack: () -> Unit,
) {
    var openPhotoId by rememberSaveable { mutableStateOf<String?>(null) }
    val openPhoto = content.photos.firstOrNull { it.id == openPhotoId }

    BackHandler(enabled = openPhoto != null) {
        openPhotoId = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        if (openPhoto != null) {
            RolePhonePhotoDetail(
                photo = openPhoto,
                ownerName = content.ownerName,
                onBack = { openPhotoId = null },
            )
        } else {
            RolePhonePhotoGrid(
                photos = content.photos,
                onBack = onBack,
                onOpen = { openPhotoId = it.id },
            )
        }
    }
}

@Composable
private fun RolePhonePhotoGrid(
    photos: List<RolePhonePhoto>,
    onBack: () -> Unit,
    onOpen: (RolePhonePhoto) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        RolePhoneTopBar(title = "相册", onBack = onBack)
        if (photos.isEmpty()) {
            RolePhoneEmptyState("还没有照片")
        } else {
            Text(
                text = "共 ${photos.size} 张 · 由先生更新",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(photos) { photo ->
                    RolePhonePhotoCell(
                        photo = photo,
                        onClick = { onOpen(photo) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RolePhonePhotoCell(
    photo: RolePhonePhoto,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            val imageModel = photo.imageModel()
            if (imageModel != null) {
                AsyncImage(
                    model = imageModel,
                    contentDescription = photo.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f),
                )
            } else {
                RolePhonePhotoArtwork(
                    tone = photo.tone,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f),
                )
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = photo.title.ifBlank { "照片" },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = photo.date,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RolePhonePhotoDetail(
    photo: RolePhonePhoto,
    ownerName: String,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        RolePhoneTopBar(title = "相册", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            val imageModel = photo.imageModel()
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (imageModel != null) {
                    AsyncImage(
                        model = imageModel,
                        contentDescription = photo.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(28.dp)),
                    )
                } else {
                    RolePhonePhotoArtwork(
                        tone = photo.tone,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(28.dp)),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = photo.title.ifBlank { "照片" },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = photo.date,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (photo.caption.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = photo.caption,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "从${ownerName}的手机看到的一张照片 · 由先生更新",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}
