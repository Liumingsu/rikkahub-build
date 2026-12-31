package me.rerere.rikkahub.ui.pages.homestead

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.homestead.HomesteadState

/**
 * 院子。
 *
 * 插画铺满整屏（裁边、上下不留空），热区用 [ArtFrame] 换算，
 * 所以换任何屏幕都不会错位。
 */
private const val ART_W = 576f
private const val ART_H = 1024f

// 池塘：热区和贴图共用这一组数字。
// 贴图会正好盖在池塘这个位置上，所以永远不会出现「图在这边、手指点那边」；
// 数值和改动前完全一致，热区一个都没挪。
private const val POND_X = 0.70f
private const val POND_Y = 0.51f
private const val POND_W = 0.29f
private const val POND_H = 0.16f

@Composable
fun HomesteadScene(
    state: HomesteadState,
    hour: Int,
    modifier: Modifier = Modifier,
    onHit: (String) -> Unit,
) {
    ArtFrame(artWidth = ART_W, artHeight = ART_H, modifier = modifier) {
        Image(
            painter = painterResource(R.drawable.homestead_yard),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        // 池塘贴图插口：assets/homestead/pond.png 存在就盖上去，没有就什么都不画（跟现在一样）。
        // 放在夜色蒙层之前，晚上池塘会跟着一起变暗，不会亮得像块灯。
        val context = androidx.compose.ui.platform.LocalContext.current
        val pondArt = androidx.compose.runtime.remember {
            sceneArt(context, "pond")
        }
        if (pondArt != null) {
            Image(
                bitmap = pondArt,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .offset(x = x(POND_X), y = y(POND_Y))
                    .size(w(POND_W), h(POND_H)),
            )
        }

        val veil = when (hour) {
            in 7..16 -> 0f
            in 17..18 -> 0.10f
            in 19..21 -> 0.20f
            else -> 0.28f
        }
        if (veil > 0f) {
            Box(Modifier.fillMaxSize().background(Color(0xFF2A2740).copy(alpha = veil)))
        }

        Spot(x(0.14f), y(0.05f), w(0.70f), h(0.27f)) { onHit("house") }
        Spot(x(0.03f), y(0.29f), w(0.52f), h(0.27f)) { onHit("garden") }
        Spot(x(POND_X), y(POND_Y), w(POND_W), h(POND_H)) { onHit("pond") }
        Spot(x(0.56f), y(0.62f), w(0.26f), h(0.15f)) { onHit("fire") }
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
