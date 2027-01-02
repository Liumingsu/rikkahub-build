package me.rerere.rikkahub.ui.pages.homestead

import me.rerere.rikkahub.ui.theme.MoonlightTokens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.data.homestead.CollectionStage
import me.rerere.rikkahub.data.homestead.CollectionStore
import me.rerere.rikkahub.data.homestead.Garden
import me.rerere.rikkahub.data.homestead.HomesteadState
import me.rerere.rikkahub.data.homestead.Species
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButtonCompat

private val Paper = MoonlightTokens.BgTop
private val Ink = MoonlightTokens.Ink
private val CardLit = MoonlightTokens.CardBg
private val CardDim = MoonlightTokens.SoftBorder
private val Violet = MoonlightTokens.AccentInk
private val Hint = MoonlightTokens.MutedInk

/**
 * 图鉴 · 整页。
 *
 * 以前是弹窗，弹窗里再点开一朵花就叠成两层；现在整页铺满，
 * 点哪朵就交给调用方换成详情整页，花谱本身不负责跳转。
 */
@Composable
fun CodexPage(
    state: HomesteadState,
    onOpenDetail: (Species) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scopeId = LocalAssistantScopeId.current
    val flowers = remember { Garden.all(context) }
    val unlocked = state.unlocked.toSet()
    val got = flowers.count { it.id in unlocked }
    // 五态：家园解锁的当作「初见」基线，再与藏品存档取较高的一阶
    val stages = remember(state.unlocked, flowers) {
        CollectionStore.effectiveStages(context, scopeId, state.unlocked)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Paper),
    ) {
        // 顶栏：返回 + 花谱 + 收录数
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 8.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MoonlightIconButtonCompat(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = HugeIcons.ArrowLeft01,
                    contentDescription = "返回",
                    tint = Ink,
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "花谱",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "$got / ${flowers.size}",
                style = MaterialTheme.typography.labelMedium,
                color = Violet,
            )
        }

        Text(
            text = "开过的会留下来。再种一次、浇浇水、摘一朵，它会慢慢从初见走到珍视。",
            style = MaterialTheme.typography.labelSmall,
            color = Hint,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 2.dp),
        )

        StageSummary(stages = stages, flowers = flowers)

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(flowers) { _, sp ->
                val stage = stages[sp.id] ?: CollectionStage.UNMET
                val isGot = stage != CollectionStage.UNMET
                val accent = stage.accent()
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isGot) CardLit else CardDim)
                        .clickable { onOpenDetail(sp) }
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                ) {
                    // 未解锁只画灰剪影：别把贴图提前透出去
                    if (isGot) {
                        FlowerVisual(
                            species = sp,
                            stage = Garden.Stage.Blooming(0f, sp),
                            size = 56.dp,
                        )
                    } else {
                        FlowerIcon(species = sp, unlocked = false, size = 56.dp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (isGot) sp.name else "？？？",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isGot) Ink else Hint,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(5.dp))
                    // 五态小签：颜色跟着阶位走
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(accent.copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(accent),
                        )
                        Text(
                            text = stage.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (isGot) sp.word else "还没见过",
                        style = MaterialTheme.typography.labelSmall,
                        color = Hint,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** 五态各有多少朵：一目了然，又不用点进去猜。 */
@Composable
private fun StageSummary(
    stages: Map<String, CollectionStage>,
    flowers: List<Species>,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CollectionStage.ALL.forEach { stage ->
            val count = flowers.count { (stages[it.id] ?: CollectionStage.UNMET) == stage }
            val accent = stage.accent()
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent.copy(alpha = 0.13f))
                    .padding(vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
                Text(
                    text = stage.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 藏品五态的代表色：花谱与花详情共用。 */
internal fun CollectionStage.accent(): Color = when (this) {
    CollectionStage.UNMET -> Color(0xFFB4ACC0)
    CollectionStage.FIRST_SIGHT -> Color(0xFF7E9E7A)
    CollectionStage.FAMILIAR -> Color(0xFF6C93B8)
    CollectionStage.CHERISHED -> Color(0xFFC58B5C)
    CollectionStage.LEGEND -> Color(0xFFC29B2E)
}
