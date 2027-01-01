package me.rerere.rikkahub.ui.pages.homestead

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.random.Random
import me.rerere.rikkahub.data.homestead.Angler
import me.rerere.rikkahub.data.homestead.FishBait
import me.rerere.rikkahub.data.homestead.FishRarity
import me.rerere.rikkahub.data.homestead.FishingSeason
import me.rerere.rikkahub.data.homestead.FishingSpot
import me.rerere.rikkahub.data.homestead.FishingSpots
import me.rerere.rikkahub.data.homestead.FishingStore
import me.rerere.rikkahub.data.homestead.activeBait
import me.rerere.rikkahub.data.homestead.formatCm
import kotlin.uuid.Uuid

/**
 * 池塘 · 钓鱼小游戏。
 *
 * 下竿 → 等一会儿 → 浮漂往下沉的那一小段时间里点「收竿」。
 * 收早了鱼没咬钩，收晚了它跑了。
 *
 * 钓上来的鱼会写进钓鱼图鉴（FishingStore，filesDir/homestead/fishing.json）：
 * 她一份、先生一份，互不混。原有 fishCaught 计数仍通过 onCatch 保留。
 */
@Composable
fun FishingView(
    assistantId: Uuid,
    fishCaught: Int,
    onCatch: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    // 水彩贴图：白天/夜里各一套背景和抛竿按钮，按本地时间选，和院子里的夜色一致
    val daytime = remember {
        java.time.LocalTime.now().hour in 7..18
    }
    val bgArt = remember { sceneArt(context, if (daytime) "bg_pond_day" else "bg_pond_night") }
    val castArt = remember { sceneArt(context, if (daytime) "btn_cast_day" else "btn_cast_night") }
    val diveArt = remember { sceneArt(context, "btn_dive") }
    val rippleFrames = remember { (0 until 4).map { sceneArt(context, "ripple_$it") } }
    val biteArt = remember { sceneArt(context, "bite_alert") }
    var fishing by remember { mutableStateOf(FishingStore.load(context, assistantId)) }
    var panel by remember { mutableStateOf("fishing") }
    var assistantMessage by remember { mutableStateOf("") }
    val season = remember { FishingSeason.of() }
    val currentSpot = FishingSpots.activeSpot(fishing)
    val currentBait = activeBait(fishing)

    // wait 等鱼 / bite 咬钩了 / got 钓到 / miss 跑了
    var phase by remember { mutableStateOf("wait") }
    var message by remember { mutableStateOf("水面很静。下竿等等。") }
    var round by remember { mutableStateOf(0) }
    val marker = remember { Animatable(0f) }
    // 这一竿钓到的东西：显示成一张「收获票签」，下次下竿或换钓点就收起
    var ticket by remember { mutableStateOf<CatchTicket?>(null) }

    // 进入页面时把已经满足条件的钓点补记解锁（老存档也能自然解锁）
    LaunchedEffect(Unit) {
        fishing = FishingStore.refresh(context, assistantId)
    }

    // 每次下竿：随机等一会儿，然后开始咬钩窗口
    LaunchedEffect(round) {
        if (round == 0) return@LaunchedEffect
        phase = "wait"
        message = "水面很静。下竿等等。"
        ticket = null
        marker.snapTo(0f)
        delay(Random.nextLong(900, 2200))
        phase = "bite"
        message = "咬钩了——现在收竿！"
        marker.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 1700, easing = LinearEasing),
        )
        if (phase == "bite") {
            phase = "miss"
            message = "线松了，它跑了。再试一次。"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFEAF3E4)),
    ) {
        if (bgArt != null) {
            Image(
                bitmap = bgArt,
                contentDescription = "池塘背景",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFF6EFE0).copy(alpha = 0.30f)),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "池塘",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF4A3B66),
            )
            Text(
                text = "   她 ${fishing.user.totalCatches} 条 · 先生 ${fishing.assistant.totalCatches} 条",
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFF7A6E90),
            )
            Box(Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("回去") }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            FishingTab("钓鱼", "fishing", panel) { panel = it }
            FishingTab("图鉴", "codex", panel) { panel = it }
            FishingTab("漂流瓶", "bottles", panel) { panel = it }
            FishingTab("先生鱼篓", "assistant", panel) { panel = it }
        }

        when (panel) {
            "fishing" -> {
                // 只有停在钓鱼面板才跑涟漪动画，切去图鉴/漂流瓶时不白耗帧
                val rippleT by rememberInfiniteTransition(label = "pond").animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 2400, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                    label = "ripple",
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FishingSpot.ALL.forEach { item ->
                            val unlocked = FishingSpots.isUnlocked(fishing, item)
                            FishingChip(
                                label = if (unlocked) item.label else "${item.label}·未解锁",
                                selected = unlocked && item.id == currentSpot.id,
                                enabled = true,
                                onClick = {
                                    if (unlocked) {
                                        fishing = FishingStore.configure(context, assistantId, spotId = item.id)
                                        message = "换到「${item.label}」：${item.intro}"
                                    } else {
                                        message = "「${item.label}」还没解锁：${FishingSpots.conditionLabel(fishing, item)}"
                                    }
                                    phase = "wait"
                                    ticket = null
                                },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FishBait.ALL.forEach { item ->
                            val stock = if (item.unlimited) Int.MAX_VALUE else (fishing.baits[item.id] ?: 0)
                            FishingChip(
                                label = if (item.unlimited) item.label else "${item.label} ×$stock",
                                selected = item.id == currentBait.id,
                                enabled = stock > 0,
                                onClick = {
                                    if (stock > 0) {
                                        fishing = FishingStore.configure(context, assistantId, baitId = item.id)
                                        message = "换成${item.label}：${item.description}"
                                    } else {
                                        message = "${item.label}用完了，潜水有机会捞到。"
                                    }
                                    phase = "wait"
                                    ticket = null
                                },
                            )
                        }
                    }
                    Text(
                        text = "${season.label}季 · ${currentSpot.label} · ${currentBait.label}：${currentSpot.intro}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF7A6E90),
                    )
                }

                // 水面
                val scene = spotScene(currentSpot.id)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(scene.water),
                ) {
                    val rippleIndex = (rippleT * 4f).toInt().coerceIn(0, 3)
                    val waterArt = when {
                        phase == "bite" -> biteArt
                        else -> rippleFrames[rippleIndex] ?: rippleFrames.firstOrNull { it != null }
                    }
                    if (waterArt != null) {
                        Image(
                            bitmap = waterArt,
                            contentDescription = if (phase == "bite") "咬钩了" else "水面波纹",
                            contentScale = if (phase == "bite") ContentScale.Fit else ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Canvas(Modifier.fillMaxSize()) {
                            drawRect(color = scene.water)
                            // 涟漪
                            drawOval(
                                color = scene.ripple,
                                topLeft = Offset(size.width * 0.18f, size.height * 0.30f),
                                size = Size(size.width * 0.64f, size.height * 0.30f),
                            )
                            drawOval(
                                color = scene.highlight,
                                topLeft = Offset(size.width * 0.30f, size.height * 0.40f),
                                size = Size(size.width * 0.40f, size.height * 0.16f),
                            )
                            // 等鱼时两圈慢慢荡开的涟漪（借参考站池塘涟漪的动效）
                            if (phase == "wait") {
                                listOf(rippleT, (rippleT + 0.5f) % 1f).forEach { t ->
                                    val rw = size.width * (0.12f + 0.30f * t)
                                    val rh = size.height * (0.05f + 0.13f * t)
                                    drawOval(
                                        color = scene.highlight.copy(alpha = 0.55f * (1f - t)),
                                        topLeft = Offset(
                                            size.width * 0.50f - rw / 2f,
                                            size.height * 0.30f - rh / 2f,
                                        ),
                                        size = Size(rw, rh),
                                    )
                                }
                            }
                            // 荷叶
                            drawOval(
                                color = scene.lotus,
                                topLeft = Offset(size.width * 0.12f, size.height * 0.62f),
                                size = Size(size.width * 0.20f, size.height * 0.10f),
                            )
                            drawOval(
                                color = scene.lotus,
                                topLeft = Offset(size.width * 0.70f, size.height * 0.58f),
                                size = Size(size.width * 0.18f, size.height * 0.09f),
                            )
                            // 浮漂：咬钩时下沉
                            val sink = if (phase == "bite") size.height * 0.06f else 0f
                            val floatCenter = Offset(size.width * 0.50f, size.height * 0.30f + sink)
                            drawCircle(
                                color = scene.accent.copy(alpha = 0.55f),
                                radius = 13f,
                                center = floatCenter,
                            )
                            drawCircle(
                                color = Color(0xFFE0563F),
                                radius = 9f,
                                center = floatCenter,
                            )
                            drawCircle(
                                color = Color(0xFFFFF3E0),
                                radius = 4.5f,
                                center = Offset(floatCenter.x, floatCenter.y - 0.015f * size.height),
                            )
                        }
                    }
                }

                // 力度条：只在咬钩时出现
                if (phase == "bite") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .clip(RoundedCornerShape(17.dp))
                            .background(Color(0xFFDCEBC4)),
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            // 绿色命中区
                            drawRect(
                                color = Color(0xFF8BC34A).copy(alpha = 0.55f),
                                topLeft = Offset(size.width * 0.40f, 0f),
                                size = Size(size.width * 0.20f, size.height),
                            )
                            // 游标
                            drawCircle(
                                color = Color(0xFFE0563F),
                                radius = size.height * 0.42f,
                                center = Offset(size.width * marker.value, size.height / 2),
                            )
                        }
                    }
                }

                val gotTicket = ticket
                if (gotTicket != null) {
                    CatchTicketCard(gotTicket)
                } else {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF4A3B66),
                    )
                }

                val onCast: () -> Unit = {
                    when (phase) {
                        "bite" -> {
                            val x = marker.value
                            if (x in 0.40f..0.60f) {
                                val result = FishingStore.cast(context, assistantId, Angler.USER)
                                fishing = FishingStore.load(context, assistantId)
                                phase = "got"
                                ticket = CatchTicket(
                                    name = result.species.name,
                                    rarity = result.species.rarity,
                                    lengthCm = result.catch.lengthCm,
                                    value = result.catch.value,
                                    isNewSpecies = result.isNewSpecies,
                                    points = result.pointsEarned,
                                    unlocked = result.unlockedSpots.map { it.label },
                                )
                                message = "鱼儿进篓了，写进图鉴了。"
                                // 老存档的计数照旧 +1，旧数据不丢
                                onCatch()
                            } else {
                                phase = "miss"
                                ticket = null
                                message = "收早了，鱼还没咬实。再来。"
                            }
                        }
                        else -> {
                            ticket = null
                            round += 1
                        }
                    }
                }
                val castLabel = if (phase == "bite") "收竿！" else "下竿"

                if (castArt != null) {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Image(
                            bitmap = castArt,
                            contentDescription = castLabel,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .size(88.dp)
                                .clickable(role = Role.Button, onClick = onCast),
                        )
                    }
                } else {
                    Button(
                        onClick = onCast,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF7FA268),
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(castLabel)
                    }
                }

                val onDive: () -> Unit = {
                    val diveResult = FishingStore.dive(context, assistantId)
                    fishing = FishingStore.load(context, assistantId)
                    message = diveResult.message
                    phase = "wait"
                    ticket = null
                    if (diveResult.success) onCatch()
                }
                if (diveArt != null) {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Image(
                            bitmap = diveArt,
                            contentDescription = "潜水摸鱼（鱼饵+1，3 分钟一次）",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .size(64.dp)
                                .clickable(role = Role.Button, onClick = onDive),
                        )
                    }
                } else {
                    TextButton(
                        onClick = onDive,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("潜水摸鱼（鱼饵+1，3 分钟一次）", color = Color(0xFF4A3B66))
                    }
                }
            }

            "codex" -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    FishCodexPanel(book = fishing.user, ownerLabel = "她")
                }
            }

            "bottles" -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    DriftBottlePanel(
                        state = fishing,
                        assistantId = assistantId,
                        onChanged = { fishing = FishingStore.load(context, assistantId) },
                    )
                }
            }

            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    AssistantBasketPanel(
                        book = fishing.assistant,
                        message = assistantMessage,
                        onCast = {
                            val result = FishingStore.cast(context, assistantId, Angler.ASSISTANT)
                            fishing = FishingStore.load(context, assistantId)
                            assistantMessage = buildString {
                                append("先生钓到了「${result.species.name}」")
                                append(" ${formatCm(result.catch.lengthCm)}cm")
                                append("，值 ${result.catch.value} 花蜜")
                                if (result.isNewSpecies) append(" · 新图鉴")
                            }
                        },
                    )
                }
            }
        }
    }
    }
}

/** 钓点水色：只影响界面配色，不改各钓点任何规则。未知 id 退回池塘色。 */
private data class SpotScene(
    val water: Color,
    val ripple: Color,
    val highlight: Color,
    val lotus: Color,
    val accent: Color,
)

private fun spotScene(id: String): SpotScene = when (id) {
    "pond" -> SpotScene(
        water = Color(0xFFBBDCE6),
        ripple = Color(0xFF9CCBD9),
        highlight = Color(0xFFD7EEF3),
        lotus = Color(0xFF8CBF7A),
        accent = Color(0xFF9CCBD9),
    )
    "lily" -> SpotScene(
        water = Color(0xFFCDE6D5),
        ripple = Color(0xFFA9D2B5),
        highlight = Color(0xFFE6F5E7),
        lotus = Color(0xFF7FB56B),
        accent = Color(0xFF9FD0A8),
    )
    "deep" -> SpotScene(
        water = Color(0xFF86AEC9),
        ripple = Color(0xFF6E96B6),
        highlight = Color(0xFFB4D2E4),
        lotus = Color(0xFF5E8F7E),
        accent = Color(0xFF7FB0CF),
    )
    "coral" -> SpotScene(
        water = Color(0xFFA6DCDC),
        ripple = Color(0xFF83C4C7),
        highlight = Color(0xFFDDF5F0),
        lotus = Color(0xFF7FC8A8),
        accent = Color(0xFFF0A9A0),
    )
    "abyss" -> SpotScene(
        water = Color(0xFF5F7199),
        ripple = Color(0xFF4B5C82),
        highlight = Color(0xFF8AA0C4),
        lotus = Color(0xFF4E7F86),
        accent = Color(0xFF6F86B3),
    )
    else -> SpotScene(
        water = Color(0xFFBBDCE6),
        ripple = Color(0xFF9CCBD9),
        highlight = Color(0xFFD7EEF3),
        lotus = Color(0xFF8CBF7A),
        accent = Color(0xFF9CCBD9),
    )
}

/** 收获票签的临时内容：只用于界面展示，不写入钓鱼存档。 */
private data class CatchTicket(
    val name: String,
    val rarity: FishRarity,
    val lengthCm: Double,
    val value: Int,
    val isNewSpecies: Boolean,
    val points: Int,
    val unlocked: List<String>,
)

@Composable
private fun CatchTicketCard(ticket: CatchTicket) {
    val accent = when (ticket.rarity) {
        FishRarity.COMMON -> Color(0xFF7FA268)
        FishRarity.UNCOMMON -> Color(0xFF5F8FA8)
        FishRarity.RARE -> Color(0xFF9B82D6)
        FishRarity.LEGENDARY -> Color(0xFFC99A3E)
    }
    val extras = mutableListOf<String>()
    if (ticket.isNewSpecies) extras += "新图鉴"
    if (ticket.points > 0) extras += "+${ticket.points} 积分"
    if (ticket.unlocked.isNotEmpty()) extras += "解锁钓点：" + ticket.unlocked.joinToString("、")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFFFDFAF2))
            .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "收获票签",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF9B93A8),
            )
            Box(Modifier.weight(1f))
            Text(
                text = ticket.rarity.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "「${ticket.name}」",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF3B3348),
            )
            Box(Modifier.weight(1f))
            Text(
                text = "${formatCm(ticket.lengthCm)} cm · ${ticket.value} 花蜜",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF7A6E90),
            )
        }
        if (extras.isNotEmpty()) {
            Text(
                text = extras.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF7A6E90),
            )
        }
    }
}

@Composable
private fun FishingChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = when {
                !enabled -> Color(0xFFB9B3C3)
                selected -> Color(0xFF4A3B66)
                else -> Color(0xFF7A6E90)
            },
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun FishingTab(
    label: String,
    key: String,
    selected: String,
    onSelect: (String) -> Unit,
) {
    TextButton(
        onClick = { onSelect(key) },
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected == key) Color(0xFF4A3B66) else Color(0xFF9B93A8),
            fontWeight = if (selected == key) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
