package me.rerere.rikkahub.ui.pages.homestead

import me.rerere.rikkahub.ui.theme.MoonlightTokens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import me.rerere.rikkahub.data.homestead.Garden
import me.rerere.rikkahub.data.homestead.HomesteadState
import me.rerere.rikkahub.data.homestead.HomesteadStore
import me.rerere.rikkahub.data.homestead.Species

/**
 * 种子商店整页。
 *
 * 只吃参数、只发回调：花蜜怎么扣、种子怎么加，全在 [HomesteadStore] 里；
 * 这里只负责货架长什么样、按钮能不能按。
 *
 * 货架和「今天已买几包」都不落盘：
 *   - 货架按「年内第几天」算，同一天打开都一样（[HomesteadStore.dailyStock]）；
 *   - 已买次数用 rememberSaveable 记着，页面刷新归零，反正花蜜那边是 store 说了算。
 */
private val SHOP_BG = MoonlightTokens.BgTop
private val SHOP_INK = MoonlightTokens.Ink
private val SHOP_MUTED = MoonlightTokens.MutedInk
private val SHOP_PAPER = MoonlightTokens.CardBg
private val SHOP_LINE = MoonlightTokens.CardBorder
private val SHOP_HONEY = Color(0xFFD9A441)
private val SHOP_HONEY_INK = Color(0xFFB07D22)

@Composable
fun SeedShopPage(
    state: HomesteadState,
    allFlowers: List<Species>,
    onBuy: (kind: String, perDayBought: Int) -> Unit,
    onBack: () -> Unit,
) {
    val dayOfYear = remember { LocalDate.now().dayOfYear }
    val shelf = remember(allFlowers, dayOfYear) {
        HomesteadStore.dailyStock(allFlowers, dayOfYear)
    }
    val unlocked = state.unlocked.toSet()
    // 今天每种买了几包：只活在页面里，刷新归零可以接受（花蜜扣除在 store）
    var bought by rememberSaveable { mutableStateOf<Map<String, Int>>(emptyMap()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SHOP_BG)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShopPill("‹  回去", onBack)
            Spacer(Modifier.width(12.dp))
            Text(
                text = "种子商店",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = SHOP_INK,
            )
        }

        Row(modifier = Modifier.padding(horizontal = 20.dp)) {
            HoneyBadge(state.honey)
        }

        Spacer(Modifier.size(10.dp))

        if (shelf.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("货架还空着，明天再来。", style = MaterialTheme.typography.bodyMedium, color = SHOP_MUTED)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(shelf.size) { index ->
                    val sp = shelf[index]
                    val boughtToday = bought[sp.id] ?: 0
                    ShopCard(
                        sp = sp,
                        unlocked = sp.id in unlocked,
                        honey = state.honey,
                        boughtToday = boughtToday,
                        onClick = {
                            // 先告诉外面买什么、今天已买几包；记账在 store 里做
                            onBuy(sp.id, boughtToday)
                            bought = bought + (sp.id to boughtToday + 1)
                        },
                    )
                }
            }
        }

        Text(
            text = "花蜜靠摘花和收籽攒，不记账谁摘的。",
            style = MaterialTheme.typography.labelSmall,
            color = SHOP_MUTED,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun HoneyBadge(honey: Int) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(SHOP_HONEY.copy(alpha = 0.16f))
            .border(1.dp, SHOP_HONEY.copy(alpha = 0.5f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Text(
            text = "🍯  花蜜 $honey",
            style = MaterialTheme.typography.labelLarge,
            color = SHOP_HONEY_INK,
        )
    }
}

@Composable
private fun ShopPill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xE6FFFFFF))
            .border(1.dp, SHOP_LINE, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 8.dp),
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge, color = SHOP_INK)
    }
}

@Composable
private fun ShopCard(
    sp: Species,
    unlocked: Boolean,
    honey: Int,
    boughtToday: Int,
    onClick: () -> Unit,
) {
    val price = HomesteadStore.seedPrice(sp)
    val limit = HomesteadStore.DAILY_LIMIT_PER_KIND
    val soldOut = boughtToday >= limit
    val poor = honey < price
    val enabled = !soldOut && !poor
    val buttonText = when {
        soldOut -> "明天再来"
        poor -> "花蜜不够"
        else -> "买下"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(SHOP_PAPER)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                if (unlocked) {
                    // 见过的花直接给画；没见过的只给灰剪影，别把图透出去
                    FlowerVisual(
                        species = sp,
                        stage = Garden.Stage.Blooming(0f, sp),
                        size = 72.dp,
                    )
                } else {
                    FlowerIcon(species = sp, unlocked = false, size = 64.dp)
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xB3EDEAF2)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (sp.bred) "还没配出过" else "还没种过",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF8B8496),
                        )
                    }
                }
            }

            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = sp.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = SHOP_INK,
                    maxLines = 1,
                )
                Text(
                    text = "「${sp.word}」",
                    style = MaterialTheme.typography.labelSmall,
                    color = SHOP_MUTED,
                    maxLines = 1,
                )
                Text(
                    text = "$price 花蜜 / ${HomesteadStore.SEED_PACK} 颗",
                    style = MaterialTheme.typography.labelMedium,
                    color = SHOP_HONEY_INK,
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (boughtToday > 0) "今天已买 $boughtToday/$limit" else "今天还能买 $limit 包",
                style = MaterialTheme.typography.labelSmall,
                color = SHOP_MUTED,
            )
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (enabled) SHOP_HONEY else Color(0xFFE4DFD2))
                    .clickable(enabled = enabled, onClick = onClick)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = buttonText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (enabled) Color.White else Color(0xFF9C9484),
                )
            }
        }
    }
}
