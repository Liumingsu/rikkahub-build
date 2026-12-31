package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage

/**
 * 工具调用里生成的图片，直接放在助手正文气泡下方展示。
 */
@Composable
internal fun ChatMessageGeneratedImages(
    urls: List<String>,
    modifier: Modifier = Modifier,
) {
    if (urls.isEmpty()) return
    val shape = RoundedCornerShape(20.dp)
    val placeholderColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f)

    if (urls.size == 1) {
        GeneratedImageItem(
            url = urls.single(),
            shape = shape,
            placeholderColor = placeholderColor,
            modifier = modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        )
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        urls.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { url ->
                    GeneratedImageItem(
                        url = url,
                        shape = shape,
                        placeholderColor = placeholderColor,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f),
                    )
                }
                if (row.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun GeneratedImageItem(
    url: String,
    shape: RoundedCornerShape,
    placeholderColor: Color,
    modifier: Modifier,
) {
    ZoomableAsyncImage(
        model = url,
        contentDescription = null,
        modifier = modifier
            .clip(shape)
            .background(placeholderColor),
        contentScale = ContentScale.Fit,
    )
}
