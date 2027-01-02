package me.rerere.rikkahub.ui.pages.homestead
import androidx.compose.foundation.layout.navigationBarsPadding
import me.rerere.rikkahub.data.homestead.Species


import me.rerere.rikkahub.data.homestead.Garden

import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Calendar
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.homestead.HomesteadStore
import me.rerere.rikkahub.data.homestead.HomesteadState
import androidx.compose.runtime.LaunchedEffect
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import kotlin.uuid.Uuid
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import me.rerere.rikkahub.ui.components.moonlight.moonlightGlass
import me.rerere.rikkahub.ui.theme.MoonlightTokens
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButtonCompat
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 家园 · 海边的小院。
 *
 * 第一版只做「看得见、点得动」：
 *   天色按真实时间变、灯在天黑前就亮、四个地方能点。
 * 花的共用、篝火的照料，放在下一版。
 */
@Composable
fun HomesteadPage() {
    val nav = LocalNavController.current
    val context = LocalContext.current
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val hazeState = rememberHazeState()
    var state by remember { mutableStateOf(HomesteadStore.load(context, assistantId)) }
    LaunchedEffect(assistantId) {
        state = HomesteadStore.load(context, assistantId)
    }
    var sheet by remember { mutableStateOf<String?>(null) }
    // 在院子里还是在屋里
    var inside by remember { mutableStateOf(false) }
    // 花圃整页
    var gardenOpen by remember { mutableStateOf(false) }
    // 图鉴
    var codexOpen by remember { mutableStateOf(false) }
    // 钓鱼
    var fishingOpen by remember { mutableStateOf(false) }
    // 篝火
    var fireOpen by remember { mutableStateOf(false) }
    // 种子商店
    var shopOpen by remember { mutableStateOf(false) }
    // 小厨房（冰箱 + 食谱库）：从屋里点灶台进来
    var kitchenOpen by remember { mutableStateOf(false) }
    // 记忆窗：往昔主题=房、记忆=窗
    var memoryOpen by remember { mutableStateOf(false) }
    // 图鉴里点开的那一朵（整页详情，浮在图鉴上面）
    var codexDetail by remember { mutableStateOf<Species?>(null) }

    // 系统返回：子页面回院子，院子才退出家园
    androidx.activity.compose.BackHandler {
        when {
            codexDetail != null -> codexDetail = null
            shopOpen -> shopOpen = false
            fishingOpen -> fishingOpen = false
            gardenOpen -> gardenOpen = false
            codexOpen -> codexOpen = false
            fireOpen -> fireOpen = false
            kitchenOpen -> kitchenOpen = false
            memoryOpen -> memoryOpen = false
            inside -> inside = false
            else -> nav.popBackStack()
        }
    }

    // 第一次进来时补一次「花谱种子」：手上默认只有内置品种的种子，
    // 内置品种没有贴图，所以先给一份带画的
    androidx.compose.runtime.LaunchedEffect(assistantId) {
        val catalogIds = me.rerere.rikkahub.data.homestead.FlowerCatalog.cached(context)
            .map { it.id }.toSet()
        val autoSeedOnce = state.seeds.none { it.kind in catalogIds && it.count > 0 }
        if (autoSeedOnce) {
            HomesteadStore.refillSeeds(context, assistantId)
            state = HomesteadStore.load(context, assistantId)
        }
    }

    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val minutes = Calendar.getInstance().get(Calendar.MINUTE)

    val openDetail = codexDetail
    androidx.compose.runtime.CompositionLocalProvider(
        me.rerere.rikkahub.ui.context.LocalAssistantScopeId provides assistantId,
    ) {
    Column(modifier = Modifier.fillMaxSize()) {
        AssistantScopeBar(
            settings = settings,
            selectedAssistantId = assistantId,
            onSelectAssistant = { scopeState.value = it },
        )
        when {
        openDetail != null -> FlowerDetailPage(
            sp = openDetail,
            unlocked = openDetail.id in state.unlocked,
            seedCount = state.seeds.firstOrNull { it.kind == openDetail.id }?.count ?: 0,
            onBack = { codexDetail = null },
            onSow = {
                HomesteadStore.plant(context, assistantId, openDetail.id)
                state = HomesteadStore.load(context, assistantId)
                codexDetail = null
            },
        )

        codexOpen -> CodexPage(
            state = state,
            // 从花谱点开花：花谱先留着，返回时回到花谱而不是直接回院子
            onOpenDetail = { codexDetail = it },
            onBack = { codexOpen = false },
        )

        shopOpen -> SeedShopPage(
            state = state,
            allFlowers = Garden.all(context),
            onBuy = { kind, perDayBought ->
                HomesteadStore.buySeed(context, assistantId, kind, perDayBought)
                state = HomesteadStore.load(context, assistantId)
            },
            onBack = { shopOpen = false },
        )

        fireOpen -> FireView(
            state = state,
            onAddFuel = {
                HomesteadStore.addFuel(context, assistantId)
                state = HomesteadStore.load(context, assistantId)
            },
            onLight = {
                HomesteadStore.addFuel(context, assistantId)
                state = HomesteadStore.load(context, assistantId)
            },
            onClose = { fireOpen = false },
        )

        fishingOpen -> FishingView(
            assistantId = assistantId,
            fishCaught = state.fishCaught,
            onCatch = {
                HomesteadStore.addFish(context, assistantId)
                state = HomesteadStore.load(context, assistantId)
            },
            onClose = { fishingOpen = false },
        )

        gardenOpen -> GardenView(
            state = state,
            onPlant = { kind ->
                HomesteadStore.plant(context, assistantId, kind)
                state = HomesteadStore.load(context, assistantId)
            },
            onPick = { index ->
                HomesteadStore.pick(context, assistantId, index)
                state = HomesteadStore.load(context, assistantId)
            },
            onHarvest = { index ->
                HomesteadStore.harvest(context, assistantId, index)
                state = HomesteadStore.load(context, assistantId)
            },
            onWater = {
                HomesteadStore.water(context, assistantId)
                state = HomesteadStore.load(context, assistantId)
            },
            onFastForward = { hours ->
                HomesteadStore.fastForward(context, assistantId, hours)
                state = HomesteadStore.load(context, assistantId)
            },
            onOpenCodex = { codexOpen = true },
            onRipen = {
                HomesteadStore.ripenAll(context, assistantId)
                state = HomesteadStore.load(context, assistantId)
            },
            onBuy = { kind ->
                HomesteadStore.buySeed(context, assistantId, kind)
                state = HomesteadStore.load(context, assistantId)
            },
            onOpenShop = { shopOpen = true },
            onRefill = {
                HomesteadStore.refillSeeds(context, assistantId)
                state = HomesteadStore.load(context, assistantId)
            },
            onClose = { gardenOpen = false },
        )

        kitchenOpen -> KitchenView(assistantId = assistantId, onClose = { kitchenOpen = false })

        memoryOpen -> MemoryWindowView(
            onBack = { memoryOpen = false },
            onOpenArchive = { nav.navigate(Screen.Archive) },
        )

        inside -> HouseInterior(
            state = state,
            hour = hour,
            onExit = { inside = false },
            // 屋里点灶台开小厨房：屋里图不重画，直接盖一页
            onHit = { key ->
                when (key) {
                    "kitchen" -> kitchenOpen = true
                    "window" -> memoryOpen = true
                    else -> sheet = key
                }
            },
        )

        else -> Box(modifier = Modifier.fillMaxSize().hazeSource(hazeState)) {
            HomesteadScene(
                state = state,
                hour = hour,
                onHit = { key ->
                    when (key) {
                        "house" -> inside = true
                        "garden" -> gardenOpen = true
                        "pond" -> fishingOpen = true
                        "fire" -> fireOpen = true
                        else -> sheet = key
                    }
                },
            )

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                TopBar(
                    hazeState = hazeState,
                    hour = hour,
                    minute = minutes,
                    onBack = { nav.popBackStack() },
                )
            }
        }
    }

    when (sheet) {
        "garden" -> GardenDialog(
            state = state,
            onPlant = { kind ->
                HomesteadStore.plant(context, assistantId, kind)
                state = HomesteadStore.load(context, assistantId)
            },
            onPick = { index ->
                HomesteadStore.pick(context, assistantId, index)
                state = HomesteadStore.load(context, assistantId)
            },
            onHarvest = { index ->
                HomesteadStore.harvest(context, assistantId, index)
                state = HomesteadStore.load(context, assistantId)
            },
            onWater = {
                HomesteadStore.water(context, assistantId)
                state = HomesteadStore.load(context, assistantId)
            },
            onFastForward = { hours ->
                HomesteadStore.fastForward(context, assistantId, hours)
                state = HomesteadStore.load(context, assistantId)
            },
            onOpenDetail = {
                codexDetail = it
                codexOpen = true
                sheet = null
            },
            onOpenCodex = {
                codexOpen = true
                sheet = null
            },
            onDismiss = { sheet = null },
        )

        "fire" -> FireDialog(
            state = state,
            onAddFuel = {
                HomesteadStore.addFuel(context, assistantId)
                state = HomesteadStore.load(context, assistantId)
                sheet = null
            },
            onDismiss = { sheet = null },
        )

        "tree" -> SimpleDialog(
            title = "树",
            body = "紫藤架下面有块阴凉。夏天这里最舒服，冬天风大，站一会儿就冷。",
            onDismiss = { sheet = null },
        )

        "bed" -> SimpleDialog(
            title = "床",
            body = "被子晒过，有太阳的味道。累了就躺一会儿，没人催你。",
            onDismiss = { sheet = null },
        )

        "desk" -> SimpleDialog(
            title = "书桌",
            body = "桌上有纸和笔。想写点什么，随时可以坐下。",
            onDismiss = { sheet = null },
        )

        "window" -> SimpleDialog(
            title = "窗",
            body = "灯亮着。天还没黑就点上了——这间屋子一直是这样的。",
            onDismiss = { sheet = null },
        )

        "cats" -> SimpleDialog(
            title = "猫",
            body = "一只橘的，一只灰的。橘的醒着，灰的睡在门槛上。",
            onDismiss = { sheet = null },
        )

        else -> Unit
        }
    }
    }
}

// ----------------------------------------------------------------------

@Composable
private fun FireGlow(state: HomesteadState, xFraction: Float, yFraction: Float) {
    val burning = state.fire.fuel > 0.05f
    val base = if (burning) state.fire.fuel else 0f
    val transition = rememberInfiniteTransition(label = "fire")
    val flick by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "flicker",
    )

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val size = (150.dp + (110.dp * base)) * flick
        val alpha = (0.30f + 0.45f * base) * flick
        Box(
            Modifier
                .offset(x = maxWidth * xFraction - size / 2, y = maxHeight * yFraction - size / 2)
                .size(size)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFFF9B3C).copy(alpha = alpha),
                            Color(0xFFFF6B28).copy(alpha = alpha * 0.45f),
                            Color.Transparent,
                        )
                    )
                )
        )
    }
}

@Composable
private fun SkyVeil(hour: Int) {
    val (color, alpha) = when (hour) {
        in 5..7 -> Color(0xFF5B6B9A) to 0.30f      // 清晨
        in 8..16 -> Color(0xFFFFF6E8) to 0.06f     // 白天
        in 17..18 -> Color(0xFFE9A05A) to 0.26f    // 黄昏
        in 19..21 -> Color(0xFF3E3A6B) to 0.42f    // 入夜
        else -> Color(0xFF1B1A33) to 0.55f         // 深夜
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(color.copy(alpha = alpha))
    )
}

@Composable
private fun LampGlow(hour: Int, xFraction: Float, yFraction: Float) {
    val darkness = when (hour) {
        in 7..16 -> 0.25f
        in 17..18 -> 0.6f
        else -> 1f
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val size: Dp = 220.dp
        Box(
            Modifier
                .offset(x = maxWidth * xFraction - size / 2, y = maxHeight * yFraction - size / 2)
                .size(size)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFFFCE7A).copy(alpha = 0.40f * darkness),
                            Color(0xFFFFCE7A).copy(alpha = 0.14f * darkness),
                            Color.Transparent,
                        )
                    )
                )
        )
    }
}

@Composable
private fun TopBar(hazeState: HazeState, hour: Int, minute: Int, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = Color.Transparent,
            modifier = Modifier.moonlightGlass(hazeState = hazeState, shape = RoundedCornerShape(50), radius = 10.dp),
        ) {
            MoonlightIconButtonCompat(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(HugeIcons.ArrowLeft01, contentDescription = "返回", tint = MoonlightTokens.AccentInk)
            }
        }
        Spacer(Modifier.width(10.dp))
        Surface(
            shape = RoundedCornerShape(50),
            color = Color.Transparent,
            modifier = Modifier.moonlightGlass(hazeState = hazeState, shape = RoundedCornerShape(50), radius = 10.dp),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 7.dp)) {
                Text(
                    text = "%02d:%02d".format(hour, minute),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MoonlightTokens.HeadInk,
                )
                Text(
                    text = "冬天 · 海在墙外",
                    style = MaterialTheme.typography.labelSmall,
                    color = MoonlightTokens.MutedInk,
                )
            }
        }
    }
}

@Composable
private fun Hotspot(
    label: String,
    hint: String,
    x: Dp,
    y: Dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .offset(x = x - 44.dp, y = y - 22.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.86f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF4A3B66),
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF8B7FA3),
            )
        }
    }
}

@Composable
private fun GardenDialog(
    state: HomesteadState,
    onPlant: (String) -> Unit,
    onPick: (Int) -> Unit,
    onHarvest: (Int) -> Unit,
    onWater: () -> Unit,
    onFastForward: (Float) -> Unit,
    onOpenDetail: (Species) -> Unit,
    onOpenCodex: () -> Unit,
    onDismiss: () -> Unit,
) {
    val now = System.currentTimeMillis()
    val soil = (state.shared.soil * 100).toInt()
    val blooming = state.slots.mapNotNull { slot ->
        if (Garden.stageOf(slot, now) is Garden.Stage.Blooming) slot.kind else null
    }
    val maybe = Garden.pollinate(blooming)

    MoonlightAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("花圃") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "土 ${soil}%  ·  开着的花 ${blooming.size} 株",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                state.slots.forEachIndexed { index, slot ->
                    val stage = Garden.stageOf(slot, now)
                    if (stage is Garden.Stage.Empty) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("空着的位子", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        val sp = (stage as? Garden.Stage.Sprout)?.sp
                            ?: (stage as? Garden.Stage.Growing)?.sp
                            ?: (stage as? Garden.Stage.Blooming)?.sp
                            ?: (stage as? Garden.Stage.Seeded)?.sp
                        val text = when (stage) {
                            is Garden.Stage.Sprout -> "刚冒头"
                            is Garden.Stage.Growing -> "长叶子，还没开"
                            is Garden.Stage.Blooming -> "开着 · ${sp?.word ?: ""}"
                            is Garden.Stage.Seeded -> "谢了，可以收籽"
                            else -> ""
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (sp != null) {
                                FlowerSprite(species = sp, stage = stage, size = 46.dp)
                            } else {
                                Text("🌿")
                            }
                            Column(Modifier.weight(1f)) {
                                Text(sp?.name ?: slot.kind, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            when (stage) {
                                is Garden.Stage.Blooming -> MoonlightTextButtonCompat(onClick = { onPick(index) }) {
                                    Text("摘")
                                }
                                is Garden.Stage.Seeded -> MoonlightTextButtonCompat(onClick = { onHarvest(index) }) {
                                    Text("收籽")
                                }
                                else -> Unit
                            }
                        }
                    }
                }

                if (maybe.isNotEmpty()) {
                    Text(
                        text = "有蜂在两朵之间来回——收籽时可能多出：" +
                            maybe.joinToString("、") { Garden.species(it)?.name ?: it },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF9B82D6),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "种子",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    MoonlightTextButtonCompat(onClick = onOpenCodex) { Text("图鉴 ${state.unlocked.size}/${Garden.all(LocalContext.current).size}") }
                }
                Text(
                    text = state.seeds.joinToString("  ") {
                        "${Garden.species(it.kind)?.name ?: it.kind}×${it.count}"
                    }.ifEmpty { "没有种子了" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "点一种种子就能种下（占第一个空位）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.seeds.take(4).forEach { bag ->
                        MoonlightTextButtonCompat(onClick = { onPlant(bag.kind) }) {
                            Text(Garden.species(bag.kind)?.name ?: bag.kind)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.seeds.drop(4).take(4).forEach { bag ->
                        MoonlightTextButtonCompat(onClick = { onPlant(bag.kind) }) {
                            Text(Garden.species(bag.kind)?.name ?: bag.kind)
                        }
                    }
                }
                if (state.seeds.size > 8) {
                    Text(
                        text = "还有 ${state.seeds.size - 8} 种，先说这些",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "调试：",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MoonlightTextButtonCompat(onClick = { onFastForward(6f) }) { Text("+6 小时") }
                    MoonlightTextButtonCompat(onClick = { onFastForward(24f) }) { Text("+24 小时") }
                    MoonlightTextButtonCompat(onClick = { onFastForward(72f) }) { Text("+3 天") }
                }

                Text(
                    text = "空着的那块不动。它不催你。",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF8B7FA3),
                )
            }
        },
        confirmButton = { MoonlightTextButtonCompat(onClick = onWater) { Text("浇点水") } },
        dismissButton = { MoonlightTextButtonCompat(onClick = onDismiss) { Text("先看着") } },
    )

}


@Composable
private fun FireDialog(state: HomesteadState, onAddFuel: () -> Unit, onDismiss: () -> Unit) {
    val fuel = (state.fire.fuel * 100).toInt()
    val stage = when (state.fire.stage) {
        "burning" -> "烧起来了，火舌一高一低"
        "dying" -> "小下去了，只剩一层火苗"
        "embers" -> "只剩红炭，要拨一拨"
        "out" -> "灭了，留一摊灰"
        else -> "还没点"
    }
    MoonlightAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("篝火") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stage)
                Text("柴：$fuel%")
                Text(
                    "不添就自己会小。谁都能添，添了也不记是谁添的。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { MoonlightTextButtonCompat(onClick = onAddFuel) { Text("添一把柴") } },
        dismissButton = { MoonlightTextButtonCompat(onClick = onDismiss) { Text("让它烧着") } },
    )
}

@Composable
private fun SimpleDialog(title: String, body: String, onDismiss: () -> Unit) {
    MoonlightAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { MoonlightTextButtonCompat(onClick = onDismiss) { Text("好") } },
    )
}

private fun fireHint(state: HomesteadState): String = when (state.fire.stage) {
    "burning" -> "烧着，火舌一高一低"
    "dying" -> "小下去了"
    "embers" -> "只剩红炭"
    "out" -> "灭了，还有一摊灰"
    else -> "还没点"
}
