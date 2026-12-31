package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import me.rerere.rikkahub.data.model.Avatar
import androidx.compose.foundation.shape.CircleShape

/**
 * 首页身份主卡里的大圆头像。跟随助手的头像设置：
 * - 图片头像：Coil AsyncImage 裁成圆形；
 * - emoji 头像：大号居中显示；
 * - 默认（Dummy）：用皮肤色系的渐变圆底 + 名字首字，避免首页出现和夜蓝/纸色不搭的彩色渐变。
 */
@Composable
internal fun HomeAvatar(
    avatar: Avatar,
    name: String,
    skin: HomeSkin,
    modifier: Modifier = Modifier,
) {
    when {
        avatar is Avatar.Image && avatar.url.isNotBlank() -> {
            AsyncImage(
                model = avatar.url,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = modifier.fillMaxSize(),
            )
        }

        avatar is Avatar.Emoji && avatar.content.isNotBlank() -> {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = avatar.content,
                    fontSize = 44.sp,
                    lineHeight = 48.sp,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
        }

        else -> {
            val initial = name.trim().take(1).ifBlank { "先" }
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(skin.avatarPlateTop, skin.avatarPlateBottom))),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = initial,
                    color = skin.avatarInitial,
                    fontSize = 36.sp,
                    lineHeight = 40.sp,
                    fontWeight = FontWeight.Normal,
                    fontFamily = FontFamily.Serif,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
