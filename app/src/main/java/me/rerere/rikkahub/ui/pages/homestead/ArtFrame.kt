package me.rerere.rikkahub.ui.pages.homestead

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.max

/**
 * 插画铺满容器（裁边、不留空），并把「图内比例」换算成容器里的位置。
 *
 * 为什么要有这个：
 *   · FillBounds 会把 576×1024 的图拉伸变形；
 *   · Crop 铺满但会裁掉两侧，若还按整图比例放热区，就全错位（这个坑踩过两次）。
 * 所以这里先把裁剪量算出来，热区坐标跟着换算，画和按钮就永远对得上。
 */
@Composable
fun ArtFrame(
    artWidth: Float,
    artHeight: Float,
    modifier: Modifier = Modifier,
    content: @Composable ArtFrameScope.() -> Unit,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val cw: Dp = maxWidth
        val ch: Dp = maxHeight
        val ratio = artWidth / artHeight

        // 按「铺满」求缩放：宽高都取大的一边
        val displayedWidth = max(cw, ch * ratio)
        val displayedHeight = displayedWidth / ratio
        val offsetX = (cw - displayedWidth) / 2
        val offsetY = (ch - displayedHeight) / 2

        Box(Modifier.fillMaxSize()) {
            content(
                ArtFrameScope(
                    artWidth = artWidth,
                    artHeight = artHeight,
                    displayedWidth = displayedWidth,
                    displayedHeight = displayedHeight,
                    offsetX = offsetX,
                    offsetY = offsetY,
                )
            )
        }
    }
}

/** 图内比例 → 容器内绝对坐标 */
class ArtFrameScope(
    val artWidth: Float,
    val artHeight: Float,
    val displayedWidth: Dp,
    val displayedHeight: Dp,
    val offsetX: Dp,
    val offsetY: Dp,
) {
    fun x(fraction: Float): Dp = offsetX + displayedWidth * fraction
    fun y(fraction: Float): Dp = offsetY + displayedHeight * fraction
    fun w(fraction: Float): Dp = displayedWidth * fraction
    fun h(fraction: Float): Dp = displayedHeight * fraction
}
