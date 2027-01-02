package me.rerere.rikkahub.ui.pages.homestead

import me.rerere.rikkahub.ui.theme.MoonlightTokens

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.homestead.MemoryHouse
import me.rerere.rikkahub.data.homestead.MemorySample
import me.rerere.rikkahub.data.homestead.MemoryTown
import me.rerere.rikkahub.data.homestead.MemoryWindow
import me.rerere.rikkahub.data.homestead.MemoryWindowStore
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId
import me.rerere.rikkahub.ui.components.moonlight.MoonlightCircularProgressIndicator

private val Ink = MoonlightTokens.Ink
private val Paper = MoonlightTokens.BgTop
private val Dusk = MoonlightTokens.HeadInk
private val Lavender = MoonlightTokens.AccentInk
private val LampWarm = Color(0xFFFFCE7A)

/**
 * 家园记忆窗：主题是房，记忆是窗。
 *
 * 往昔可能有上万条，所以整页只拿统计和每扇窗最多 5 条抽样，全量条目只留在
 * 内存里算「哪扇窗刚被想起」，不交给 Compose 渲染。
 *
 * @param onBack 左上角的返回
 * @param onOpenArchive 空态里「去往昔看看」的出口
 */
@Composable
fun MemoryWindowView(
    onBack: () -> Unit,
    onOpenArchive: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val marks by MemoryWindowStore.marks.collectAsState()

    var town by remember { mutableStateOf<MemoryTown?>(null) }
    var entries by remember { mutableStateOf<List<ArchiveEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var reloadKey by remember { mutableIntStateOf(0) }

    val assistantId = LocalAssistantScopeId.current
    LaunchedEffect(reloadKey, assistantId) {
        val (all, built) = withContext(Dispatchers.Default) {
            val loaded = ArchiveStore.load(context, assistantId).entries
            loaded to MemoryWindowStore.buildTown(loaded)
        }
        entries = all
        town = built
        loading = false
    }

    // 被想起的窗亮一会儿就回落：每 400ms 重算一次亮度，窗都不亮了就停。
    var litAges by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(marks, town) {
        val current = town ?: return@LaunchedEffect
        if (marks.isEmpty()) {
            litAges = emptyMap()
            return@LaunchedEffect
        }
        while (true) {
            val now = System.currentTimeMillis()
            val resolved = withContext(Dispatchers.Default) {
                MemoryWindowStore.resolveLitWindows(current, entries, now)
            }
            litAges = resolved
            if (resolved.isEmpty()) break
            delay(400)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Dusk, Color(0xFF4A425F), Paper),
                )
            )
    ) {
        Column(Modifier.fillMaxSize()) {
            MemoryWindowHeader(
                onBack = onBack,
                total = town?.total ?: 0,
                houses = town?.houses?.size ?: 0,
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            ) {
                when {
                    loading -> LoadingWindows()
                    town == null || town?.total == 0 -> EmptyWindows(
                        onOpenArchive = onOpenArchive,
                        onReload = { reloadKey += 1 },
                    )
                    else -> WindowList(
                        town = town ?: MemoryTown.empty(),
                        litAges = litAges,
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryWindowHeader(onBack: () -> Unit, total: Int, houses: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 16.dp, top = 48.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Text("‹", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Light)
        }
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = "记忆窗",
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = if (total == 0) {
                    "每扇窗里放着一段原先忘掉的日子"
                } else {
                    "$houses 栋房 · 装着 $total 条旧日"
                },
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun LoadingWindows() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            MoonlightCircularProgressIndicator()
            Spacer(Modifier.height(12.dp))
            Text("正在把往昔摆进窗里", color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
        }
    }
}

@Composable
private fun EmptyWindows(onOpenArchive: () -> Unit, onReload: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            EmptyWindowArt()
            Spacer(Modifier.height(20.dp))
            Text(
                text = "往昔还是空的",
                color = Ink,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "等搬家时把旧对话带过来，\n它们自己会找到该亮的窗。",
                color = Ink.copy(alpha = 0.62f),
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SmallButton(text = "去往昔看看", filled = true, onClick = onOpenArchive)
                SmallButton(text = "再看一眼", filled = false, onClick = onReload)
            }
        }
    }
}

/** 一扇空窗：木框、玻璃、没有灯。 */
@Composable
private fun EmptyWindowArt() {
    Box(
        modifier = Modifier
            .size(width = 120.dp, height = 96.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF7B6A52))
            .padding(6.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF3E3A55), Color(0xFF6B6483)),
                )
            )
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(width = 2.dp, height = 84.dp)
                .background(Color(0xFF7B6A52))
        )
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(width = 108.dp, height = 2.dp)
                .background(Color(0xFF7B6A52))
        )
    }
}

@Composable
private fun SmallButton(text: String, filled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (filled) Lavender else Color.White.copy(alpha = 0.7f))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    ) {
        Text(
            text = text,
            color = if (filled) Color.White else Ink,
            fontSize = 13.sp,
        )
    }
}

@Composable
private fun WindowList(town: MemoryTown, litAges: Map<String, Long>) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(town.houses, key = { it.id }) { house ->
            HouseCard(house = house, litAges = litAges)
        }
        item(key = "foot") {
            Text(
                text = townFooter(town),
                color = Ink.copy(alpha = 0.45f),
                fontSize = 11.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 8.dp),
            )
        }
    }
}

private fun townFooter(town: MemoryTown): String {
    val hidden = town.windowCount - town.shownWindows
    return if (hidden > 0) {
        "一共 ${town.windowCount} 扇窗，这里只摆出最近的 ${town.shownWindows} 扇，另 $hidden 扇在心里收着。"
    } else {
        "一共 ${town.windowCount} 扇窗，都在这里了。"
    }
}

@Composable
private fun HouseCard(house: MemoryHouse, litAges: Map<String, Long>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Color.White.copy(alpha = 0.86f))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = house.name,
                color = Ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${house.count} 条",
                color = Ink.copy(alpha = 0.5f),
                fontSize = 11.sp,
            )
        }
        Spacer(Modifier.height(10.dp))
        for (window in house.windows) {
            WindowRow(
                window = window,
                glow = glowOf(litAges[window.id]),
            )
        }
        if (house.hiddenWindows > 0) {
            Text(
                text = "还有 ${house.hiddenWindows} 扇更早的窗收在墙里",
                color = Ink.copy(alpha = 0.42f),
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp, start = 2.dp),
            )
        }
    }
}

@Composable
private fun WindowRow(window: MemoryWindow, glow: Float) {
    var open by rememberSaveable(window.id) { mutableStateOf(false) }
    val animatedGlow by animateFloatAsState(targetValue = glow, label = "windowGlow")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(lampWash(animatedGlow))
                .clickable { open = !open }
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WindowFrame(glow = animatedGlow)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = window.name,
                        color = Ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${window.count} 条",
                        color = Ink.copy(alpha = 0.5f),
                        fontSize = 11.sp,
                    )
                    if (animatedGlow > 0.02f) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "刚被想起",
                            color = Color(0xFF9A6B1E).copy(alpha = 0.75f + 0.25f * animatedGlow),
                            fontSize = 10.sp,
                        )
                    }
                }
                Text(
                    text = windowRange(window),
                    color = Ink.copy(alpha = 0.42f),
                    fontSize = 10.sp,
                )
            }
            Text(
                text = if (open) "收起" else "看看",
                color = Lavender,
                fontSize = 11.sp,
            )
        }
        if (open) {
            Column(Modifier.padding(start = 58.dp, top = 2.dp, bottom = 4.dp)) {
                for (sample in window.samples) {
                    SampleLine(sample = sample, glow = animatedGlow)
                }
            }
        }
    }
}

private fun glowOf(age: Long?): Float {
    if (age == null) return 0f
    if (age < 0L) return 1f
    val left = 1f - age.toFloat() / MemoryWindowStore.LIGHT_MS.toFloat()
    return left.coerceIn(0f, 1f)
}

private fun lampWash(glow: Float): Brush {
    if (glow <= 0.01f) return Brush.linearGradient(listOf(Color.Transparent, Color.Transparent))
    val warm = LampWarm.copy(alpha = 0.05f + 0.22f * glow)
    return Brush.horizontalGradient(
        listOf(warm, LampWarm.copy(alpha = 0.04f + 0.12f * glow), Color.Transparent),
    )
}

/** 一扇窗的框：木头、玻璃、里面的灯。 */
@Composable
private fun WindowFrame(glow: Float) {
    Box(
        modifier = Modifier
            .size(width = 40.dp, height = 34.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(Color(0xFF6E5B45))
            .padding(3.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFF4A4560).copy(alpha = 1f - 0.35f * glow),
                        LampWarm.copy(alpha = 0.15f + 0.85f * glow),
                    ),
                )
            )
            .border(
                width = if (glow > 0.05f) 1.dp else 0.dp,
                color = LampWarm.copy(alpha = 0.35f * glow),
                shape = RoundedCornerShape(3.dp),
            )
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(width = 1.dp, height = 28.dp)
                .background(Color(0xFF6E5B45).copy(alpha = 0.9f))
        )
    }
}

@Composable
private fun SampleLine(sample: MemorySample, glow: Float) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(4.dp)
                .clip(RoundedCornerShape(50))
                .background(LampWarm.copy(alpha = 0.55f + 0.45f * glow))
        )
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = sample.text,
                color = Ink.copy(alpha = 0.78f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            Text(
                text = "${sample.who} · ${formatWhen(sample.at)}",
                color = Ink.copy(alpha = 0.36f),
                fontSize = 9.sp,
            )
        }
    }
}

private fun windowRange(window: MemoryWindow): String {
    if (window.fromAt <= 0L && window.toAt <= 0L) return "时间不明"
    val from = formatWhen(window.fromAt)
    val to = formatWhen(window.toAt)
    return if (from == to) from else "$from — $to"
}

private fun formatWhen(at: Long): String {
    if (at <= 0L) return "不知道哪一天"
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(at))
}
