package me.rerere.rikkahub.ui.pages.homestead

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.homestead.HomesteadState

/** 小屋内部：同一套铺满 + 换算，热区跟着画走。 */
private const val ART_W = 576f
private const val ART_H = 1024f

@Composable
fun HouseInterior(
    state: HomesteadState,
    hour: Int,
    modifier: Modifier = Modifier,
    onExit: () -> Unit,
    onHit: (String) -> Unit = {},
) {
    ArtFrame(artWidth = ART_W, artHeight = ART_H, modifier = modifier) {
        Image(
            painter = painterResource(R.drawable.homestead_room),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        val veil = when (hour) {
            in 7..16 -> 0f
            in 17..18 -> 0.06f
            in 19..21 -> 0.12f
            else -> 0.18f
        }
        if (veil > 0f) {
            Box(Modifier.fillMaxSize().background(Color(0xFF2A2740).copy(alpha = veil)))
        }

        Spot(x(0.02f), y(0.56f), w(0.44f), h(0.24f)) { onHit("bed") }
        Spot(x(0.60f), y(0.44f), w(0.38f), h(0.24f)) { onHit("desk") }
        // 灶台：点开小厨房（冰箱 + 食谱库）
        // 坐标是照着小屋那张图估的，觉得不合适直接改这四个数
        Spot(x(0.02f), y(0.80f), w(0.26f), h(0.20f)) { onHit("kitchen") }
        // 灶台没有画在底图上，所以给它挂一个看得见的小牌子，不然找不到入口
        Surface(
            onClick = { onHit("kitchen") },
            shape = RoundedCornerShape(50),
            color = Color(0xE6FFF6E5),
            contentColor = Color(0xFF4A3B2F),
            modifier = Modifier.offset(x = x(0.14f).coerceAtLeast(16.dp), y = y(0.82f)),
        ) {
            Text(
                text = "小厨房",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        // 窗：点开记忆窗（往昔主题=房、记忆=窗）
        Spot(x(0.62f), y(0.18f), w(0.30f), h(0.22f)) { onHit("window") }
        Spot(x(0.28f), y(0.84f), w(0.44f), h(0.16f)) { onExit() }
    }
}

@Composable
private fun Spot(
    x: androidx.compose.ui.unit.Dp,
    y: androidx.compose.ui.unit.Dp,
    w: androidx.compose.ui.unit.Dp,
    h: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .offset(x = x, y = y)
            .size(w, h)
            .clickable(onClick = onClick),
    )
}
