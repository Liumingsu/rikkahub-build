package me.rerere.rikkahub.ui.pages.homestead

import me.rerere.rikkahub.ui.theme.MoonlightTokens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.homestead.Garden
import me.rerere.rikkahub.data.homestead.HomesteadState
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 花圃。
 *
 * 九格坐标拿插画实际像素量出来的：
 *   土 x 0.115~0.885，y 0.461~0.631，均分三份。
 * 插画铺满整屏 + [ArtFrame] 换算，任何屏幕都对得上。
 */
private const val ART_W = 576f
private const val ART_H = 1024f

/**
 * 花床（自己画的那块，不是插画里的透视格子）在插画里的位置和大小。
 *
 * 3.3.239 之前这里跟着插画走：土 x 0.115~0.885、y 0.461~0.631，九格按透视排。
 * 问题是透视下越靠下越宽、行距只有格子高的一半，花冠必然互相压。
 * 现在整块地改成平面：木框 + 九格朝上平铺，格子大小自己定，花就不可能压到别人。
 * 位置仍按插画比例给，换屏、裁剪都不会跑位。
 */
private const val BED_LEFT = 0.150f
private const val BED_TOP = 0.395f
private const val BED_W = 0.700f
private const val BED_H = 0.394f

/** 花的大小：不超过格宽的这个比例，也不超过格高的这个倍数 */
private const val ART_WIDTH_FACTOR = 1.12f
private const val ART_HEIGHT_FACTOR = 1.85f

private val CREAM = MoonlightTokens.CardBg
private val LINE = MoonlightTokens.CardBorder
private val INK = MoonlightTokens.Ink

@Composable
fun GardenView(
    state: HomesteadState,
    onPlant: (String) -> Unit,
    onPick: (Int) -> Unit,
    onHarvest: (Int) -> Unit,
    onWater: () -> Unit,
    onFastForward: (Float) -> Unit,
    onOpenCodex: () -> Unit,
    onRefill: () -> Unit,
    onBuy: (String) -> Unit,
    onOpenShop: () -> Unit,
    onRipen: () -> Unit,
    onClose: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // 花谱里的品种在 Garden.SPECIES 里查不到，必须用 all() 合并后的表，否则名字会显示成英文 id
    val allFlowers = remember { Garden.all(context) }
    fun nameOf(id: String): String =
        allFlowers.firstOrNull { it.id == id }?.name ?: Garden.species(id)?.name ?: id

    val now = System.currentTimeMillis()
    var selected by remember { mutableStateOf<Int?>(null) }
    var showSeeds by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    // 摘花 / 收籽后短暂显示一张「收获票签」，不参与任何存档或业务计算
    var ticket by remember { mutableStateOf<GardenTicket?>(null) }
    LaunchedEffect(ticket) {
        if (ticket != null) {
            kotlinx.coroutines.delay(3200)
            ticket = null
        }
    }
    val slot = selected?.let { state.slots.getOrNull(it) }
    val stage = slot?.let { Garden.stageOf(it, now) }

    Box(Modifier.fillMaxSize().background(Color(0xFFE9F0DA))) {
        ArtFrame(artWidth = ART_W, artHeight = ART_H) {
            Image(
                painter = painterResource(R.drawable.homestead_bed),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            // 花床：不跟插画里的透视走，直接画一块平的木框地，九格朝上平铺。
            val bedX = x(BED_LEFT)
            val bedY = y(BED_TOP)
            val bedW = w(BED_W)
            val bedH = h(BED_H)
            val frame = bedW * 0.030f
            val gap = bedW * 0.012f
            val cellW = (bedW - frame * 2 - gap * 2) / 3f
            val cellH = (bedH - frame * 2 - gap * 2) / 3f

            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val x0 = bedX.toPx()
                val y0 = bedY.toPx()
                val bw = bedW.toPx()
                val bh = bedH.toPx()
                val fr = frame.toPx()

                // 影子：让木框不像贴上去的
                drawRoundRect(
                    color = Color(0x2E3A3320),
                    topLeft = Offset(x0 + fr * 0.15f, y0 + fr * 1.2f),
                    size = Size(bw, bh),
                    cornerRadius = CornerRadius(fr * 1.4f),
                )
                // 木框
                drawRoundRect(
                    color = Color(0xFFC39A6E),
                    topLeft = Offset(x0, y0),
                    size = Size(bw, bh),
                    cornerRadius = CornerRadius(fr * 1.2f),
                )
                // 框内底色，格与格之间的缝就是这个色
                drawRoundRect(
                    color = Color(0xFF9C7350),
                    topLeft = Offset(x0 + fr, y0 + fr),
                    size = Size(bw - fr * 2, bh - fr * 2),
                    cornerRadius = CornerRadius(fr * 0.5f),
                )
                // 九格土：深浅交替，看起来不是一个色块铺到底
                for (r in 0..2) {
                    for (c in 0..2) {
                        val cx = x0 + fr + (cellW + gap).toPx() * c
                        val cy = y0 + fr + (cellH + gap).toPx() * r
                        drawRoundRect(
                            color = if ((r + c) % 2 == 0) Color(0xFFA87C55) else Color(0xFFB0865E),
                            topLeft = Offset(cx, cy),
                            size = Size(cellW.toPx(), cellH.toPx()),
                            cornerRadius = CornerRadius(fr * 0.45f),
                        )
                    }
                }
            }

            // 每格的点击区 + 花。花站在格子中间、底边落到土面，大小由格子定，
            // 不再像透视版那样靠放大去填满，所以不会压到隔壁和下一行。
            state.slots.take(9).forEachIndexed { i, s ->
                val col = i % 3
                val row = i / 3
                val cellX = bedX + frame + (cellW + gap) * col
                val cellY = bedY + frame + (cellH + gap) * row

                Box(
                    modifier = Modifier
                        .offset(x = cellX, y = cellY)
                        .size(cellW, cellH)
                        .clickable { selected = i },
                ) {
                    val sp = Garden.species(s.kind)
                    if (sp != null) {
                        val artSide = minOf(cellW * ART_WIDTH_FACTOR, cellH * ART_HEIGHT_FACTOR)
                        // 借参考站的「奇幻作物金光」：配出来的花背后垫一圈很淡的柔光。
                        // 目标花是金色，隔一代的中间花偏冷白，空地/普通花不画。
                        if (sp.bred) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .offset(y = -cellH * 0.02f)
                                    .size(artSide * 0.86f)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.radialGradient(
                                            colors = if (sp.bridge) {
                                                listOf(
                                                    Color(0x44CDE4FF),
                                                    Color(0x18E3F2FD),
                                                    Color.Transparent,
                                                )
                                            } else {
                                                listOf(
                                                    Color(0x66FFD86B),
                                                    Color(0x22FFE9A8),
                                                    Color.Transparent,
                                                )
                                            },
                                        ),
                                    ),
                            )
                        }
                        FlowerVisual(
                            species = sp,
                            stage = Garden.stageOf(s, System.currentTimeMillis()),
                            size = artSide,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .offset(y = -cellH * 0.01f),
                        )
                    }
                    if (selected == i) {
                        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                            drawRoundRect(
                                color = Color(0xFFFFE082),
                                cornerRadius = CornerRadius(10f),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(6f),
                            )
                        }
                    }
                }
            }
        }

        // 顶部：只留返回和图鉴，做得淡一点，贴在画上
        Row(
            modifier = Modifier
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            GhostPill("‹  回去", onClose)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostPill("🏪  商店", onOpenShop)
                GhostPill("📖  图鉴 ${state.unlocked.size}/${allFlowers.size}", onOpenCodex)
            }
        }

        // 底部三个：种植 / 浇水 / 加速
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 18.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val statusText = when {
                slot == null -> "点一块地看看"
                slot.kind.isBlank() -> "这块地空着"
                stage is Garden.Stage.Blooming -> nameOf(slot.kind) + " · 开着"
                stage is Garden.Stage.Seeded -> nameOf(slot.kind) + " · 可以收籽"
                stage is Garden.Stage.Seed -> nameOf(slot.kind) + " · 刚种下"
                stage is Garden.Stage.Growing -> nameOf(slot.kind) + " · 长叶子"
                else -> nameOf(slot.kind) + " · 刚冒头"
            }
            // 选中地块的「约多久」提示与生长进度，只读时间和阶段，不改任何规则
            val planted = slot?.takeIf { it.kind.isNotBlank() && it.plantedAt > 0L }
            val plantedSp = planted?.let { Garden.species(it.kind) }
            val elapsedHours = planted?.let { ((now - it.plantedAt) / 3_600_000f).coerceAtLeast(0f) }
            val countdownText: String? = when {
                plantedSp == null || elapsedHours == null -> null
                elapsedHours < plantedSp.bloomHours ->
                    "约 " + formatHours(plantedSp.bloomHours - elapsedHours) + "后开花"
                elapsedHours < plantedSp.bloomHours + plantedSp.seedHours ->
                    "约 " + formatHours(plantedSp.bloomHours + plantedSp.seedHours - elapsedHours) + "后可以收籽"
                else -> "已经熟透，收籽会留一份种子"
            }
            val growth: Float? = if (plantedSp == null || elapsedHours == null) {
                null
            } else {
                val full = plantedSp.bloomHours + plantedSp.seedHours
                if (full <= 0f) null else (elapsedHours / full).coerceIn(0f, 1f)
            }

            ticket?.let { HarvestTicket(it) }

            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(CREAM)
                    .border(1.dp, LINE, RoundedCornerShape(18.dp))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = INK,
                )
                if (countdownText != null) {
                    Text(
                        text = countdownText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF8A7A5E),
                    )
                }
                if (growth != null) {
                    Box(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .width(180.dp)
                            .height(5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x33A8895E)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(growth)
                                .height(5.dp)
                                .background(Color(0xFF7FA268)),
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GhostPill("🌿  种植") { showSeeds = true }
                GhostPill("💧  浇水", onWater)
                GhostPill("⏩  加速") { showSpeed = true }
            }

            if (stage is Garden.Stage.Blooming || stage is Garden.Stage.Seeded) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (stage is Garden.Stage.Blooming) {
                        GhostPill("🌸  摘下来") {
                            selected?.let { idx ->
                                val s = state.slots.getOrNull(idx)
                                val sp = s?.let { Garden.species(it.kind) }
                                onPick(idx)
                                if (s != null && s.kind.isNotBlank()) {
                                    ticket = GardenTicket(
                                        title = "摘下来了",
                                        speciesName = sp?.name ?: nameOf(s.kind),
                                        word = sp?.word ?: "",
                                        glyph = sp?.glyph ?: "🌸",
                                    )
                                }
                            }
                        }
                    } else {
                        GhostPill("🌱  收籽") {
                            selected?.let { idx ->
                                val s = state.slots.getOrNull(idx)
                                val sp = s?.let { Garden.species(it.kind) }
                                onHarvest(idx)
                                if (s != null && s.kind.isNotBlank()) {
                                    ticket = GardenTicket(
                                        title = "收下种子",
                                        speciesName = sp?.name ?: nameOf(s.kind),
                                        word = sp?.word ?: "",
                                        glyph = sp?.glyph ?: "🌱",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSeeds) {
        MoonlightAlertDialog(
            onDismissRequest = { showSeeds = false },
            title = { Text("选一种种子") },
            text = {
                if (state.seeds.isEmpty()) {
                    Text("种子袋空了。收籽或去商店看看。")
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(state.seeds.size) { i ->
                            val bag = state.seeds[i]
                            val sp = Garden.species(bag.kind)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onPlant(bag.kind)
                                        showSeeds = false
                                    }
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(sp?.name ?: nameOf(bag.kind), color = INK)
                                    if (sp != null) {
                                        Text(
                                            text = "约 ${formatHours(sp.bloomHours)}后开花",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF8A7A5E),
                                        )
                                    }
                                }
                                Text("×${bag.count}", color = Color(0xFF9B8E76))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MoonlightTextButtonCompat(onClick = {
                        onRefill()
                        showSeeds = false
                    }) { Text("补种子") }
                    MoonlightTextButtonCompat(onClick = {
                        showSeeds = false
                        onOpenShop()
                    }) { Text("去商店") }
                    MoonlightTextButtonCompat(onClick = { showSeeds = false }) { Text("取消") }
                }
            },
        )
    }

    if (showSpeed) {
        MoonlightAlertDialog(
            onDismissRequest = { showSpeed = false },
            title = { Text("推快多久") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(1f, 6f, 24f, 72f).forEach { hours ->
                        Text(
                            text = if (hours < 24f) "+${hours.toInt()} 小时" else "+${(hours / 24).toInt()} 天",
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onFastForward(hours)
                                    showSpeed = false
                                }
                                .padding(horizontal = 10.dp, vertical = 12.dp),
                            color = INK,
                        )
                    }
                    Text(
                        text = "直接催熟（调试）",
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                onRipen()
                                showSpeed = false
                            }
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                        color = Color(0xFFB06A4A),
                    )
                }
            },
            confirmButton = { MoonlightTextButtonCompat(onClick = { showSpeed = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun GhostPill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(CREAM)
            .border(1.dp, LINE, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 8.dp),
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge, color = INK)
    }
}

/** 收获票签的临时内容：只用于界面展示，不写入存档。 */
private data class GardenTicket(
    val title: String,
    val speciesName: String,
    val word: String,
    val glyph: String,
)

/** 把剩余小时写成「3 天 4 小时」这样的大白话；不足 1 小时说「马上」。 */
private fun formatHours(hours: Float): String {
    val total = kotlin.math.ceil(hours).toInt().coerceAtLeast(0)
    return when {
        total <= 0 -> "马上"
        total >= 24 -> "${total / 24} 天" + if (total % 24 > 0) " ${total % 24} 小时" else ""
        else -> "$total 小时"
    }
}

@Composable
private fun HarvestTicket(ticket: GardenTicket) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFFDFAF2))
            .border(1.dp, Color(0x80C9A45C), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(ticket.glyph, style = MaterialTheme.typography.titleLarge)
        Column {
            Text(
                text = "收获票签 · ${ticket.title}",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF8A7A5E),
            )
            Text(
                text = ticket.speciesName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = INK,
            )
            if (ticket.word.isNotBlank()) {
                Text(
                    text = "花语：${ticket.word}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF8A7A5E),
                )
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPlant(
    stage: Garden.Stage,
    kind: String,
) {
    if (kind.isBlank()) return
    val cx = size.width / 2f
    val baseY = size.height * 0.86f
    val color = flowerColor(kind)

    when (stage) {
        is Garden.Stage.Seed -> {
            drawOval(
                Color(0xFF8A6A4B),
                androidx.compose.ui.geometry.Offset(cx - 5f, baseY - size.height * 0.10f),
                androidx.compose.ui.geometry.Size(10f, 6f),
            )
        }
        is Garden.Stage.Sprout -> {
            drawLine(Color(0xFF5F8A4E), androidx.compose.ui.geometry.Offset(cx, baseY),
                androidx.compose.ui.geometry.Offset(cx, baseY - size.height * 0.22f), strokeWidth = 3f)
            drawOval(Color(0xFF7FA268),
                androidx.compose.ui.geometry.Offset(cx - 6f, baseY - size.height * 0.30f),
                androidx.compose.ui.geometry.Size(12f, 7f))
        }
        is Garden.Stage.Growing -> {
            drawLine(Color(0xFF5F8A4E), androidx.compose.ui.geometry.Offset(cx, baseY),
                androidx.compose.ui.geometry.Offset(cx, baseY - size.height * 0.46f), strokeWidth = 4f)
            drawOval(Color(0xFF7FA268),
                androidx.compose.ui.geometry.Offset(cx - size.width * 0.14f, baseY - size.height * 0.38f),
                androidx.compose.ui.geometry.Size(size.width * 0.14f, size.height * 0.16f))
            drawOval(Color(0xFF8DB077),
                androidx.compose.ui.geometry.Offset(cx + size.width * 0.01f, baseY - size.height * 0.30f),
                androidx.compose.ui.geometry.Size(size.width * 0.14f, size.height * 0.16f))
        }
        is Garden.Stage.Blooming, is Garden.Stage.Seeded -> {
            val faded = stage is Garden.Stage.Seeded
            val c = if (faded) color.copy(alpha = 0.6f) else color
            drawLine(Color(0xFF5F8A4E), androidx.compose.ui.geometry.Offset(cx, baseY),
                androidx.compose.ui.geometry.Offset(cx, baseY - size.height * 0.52f), strokeWidth = 4f)
            val r = size.width * 0.10f
            repeat(6) { k ->
                val a = Math.PI * 2 * k / 6
                drawCircle(
                    color = c,
                    radius = r,
                    center = androidx.compose.ui.geometry.Offset(
                        cx + (kotlin.math.cos(a) * r * 1.2f).toFloat(),
                        baseY - size.height * 0.58f + (kotlin.math.sin(a) * r * 1.2f).toFloat(),
                    ),
                )
            }
            drawCircle(Color(0xFFFFE9A8), r * 0.6f,
                androidx.compose.ui.geometry.Offset(cx, baseY - size.height * 0.58f))
        }
        else -> Unit
    }
}
