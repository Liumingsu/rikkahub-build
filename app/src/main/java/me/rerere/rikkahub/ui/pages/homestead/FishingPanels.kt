package me.rerere.rikkahub.ui.pages.homestead

import me.rerere.rikkahub.ui.theme.MoonlightTokens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import me.rerere.rikkahub.data.homestead.AnglerBook
import me.rerere.rikkahub.data.homestead.DriftBottle
import me.rerere.rikkahub.data.homestead.FishCatalog
import me.rerere.rikkahub.data.homestead.FishRarity
import me.rerere.rikkahub.data.homestead.FishRecord
import me.rerere.rikkahub.data.homestead.FishSpecies
import me.rerere.rikkahub.data.homestead.FishingState
import me.rerere.rikkahub.data.homestead.FishingStore
import me.rerere.rikkahub.data.homestead.formatCm
import kotlin.uuid.Uuid

private val PaperColor = MoonlightTokens.BgTop
private val InkColor = MoonlightTokens.Ink
private val MutedColor = MoonlightTokens.MutedInk
private val HintColor = MoonlightTokens.MutedInk
private val SoftCardColor = MoonlightTokens.CardBg

private fun rarityColor(rarity: FishRarity): Color = when (rarity) {
    FishRarity.COMMON -> Color(0xFF7FA268)
    FishRarity.UNCOMMON -> Color(0xFF5F8FA8)
    FishRarity.RARE -> Color(0xFF9B82D6)
    FishRarity.LEGENDARY -> Color(0xFFC99A3E)
}

private fun dayText(ms: Long): String =
    if (ms <= 0L) "—" else SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(ms))

private fun timeText(ms: Long): String =
    if (ms <= 0L) "—" else SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ms))

/**
 * 我的鱼图鉴：24 种鱼全部列出，未钓到过的显示「？？？」。
 * 每条记录显示：钓到次数、最大体长、最高估值、首次钓到日期。
 */
@Composable
internal fun FishCodexPanel(book: AnglerBook, ownerLabel: String = "她") {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "$ownerLabel 的鱼图鉴",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = InkColor,
            )
            Box(Modifier.weight(1f))
            Text(
                text = "已解锁 ${book.records.size} / ${FishCatalog.ALL.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MutedColor,
            )
        }
        Text(
            text = "共钓到 ${book.totalCatches} 条，累计估值 ${book.totalValue} 花蜜。",
            style = MaterialTheme.typography.bodySmall,
            color = MutedColor,
        )
        // 图鉴完成度：参考 rainholm-fish 的收集进度条，按稀有度分四色小计
        CodexProgress(got = book.records.size, total = FishCatalog.ALL.size)
        val rarityGot = FishCatalog.ALL.filter { book.records.containsKey(it.id) }.groupingBy { it.rarity }.eachCount()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(FishRarity.COMMON, FishRarity.UNCOMMON, FishRarity.RARE, FishRarity.LEGENDARY).chunked(2).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    row.forEach { rarity ->
                        val all = FishCatalog.ALL.count { it.rarity == rarity }
                        Text(
                            text = "${rarity.label} ${rarityGot[rarity] ?: 0} / $all",
                            style = MaterialTheme.typography.labelSmall,
                            color = rarityColor(rarity),
                        )
                    }
                }
            }
        }
        if (book.records.isEmpty()) {
            Text(
                text = "还没钓到鱼，先去水边下一竿吧。",
                style = MaterialTheme.typography.bodySmall,
                color = HintColor,
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(FishCatalog.ALL, key = { it.id }) { species ->
                val record = book.records[species.id]
                if (record == null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(SoftCardColor)
                            .padding(12.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(HintColor),
                            )
                            Box(Modifier.size(6.dp))
                            Text(
                                text = "？？？",
                                fontWeight = FontWeight.SemiBold,
                                color = HintColor,
                            )
                            Box(Modifier.weight(1f))
                            Text(
                                text = species.rarity.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = rarityColor(species.rarity),
                            )
                        }
                        Text(
                            text = "还没遇见过。",
                            style = MaterialTheme.typography.bodySmall,
                            color = HintColor,
                        )
                    }
                } else {
                    FishRecordCard(species = species, record = record, showIntro = true)
                }
            }
        }
    }
}

@Composable
private fun FishRecordCard(species: FishSpecies, record: FishRecord, showIntro: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PaperColor)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(rarityColor(species.rarity)),
            )
            Box(Modifier.size(6.dp))
            Text(
                text = species.name,
                fontWeight = FontWeight.SemiBold,
                color = InkColor,
            )
            Box(Modifier.weight(1f))
            Text(
                text = species.rarity.label,
                style = MaterialTheme.typography.labelMedium,
                color = rarityColor(species.rarity),
            )
        }
        Text(
            text = "钓到 ${record.count} 次 · 最大 ${formatCm(record.maxCm)}cm · 最高 ${record.bestValue} 花蜜",
            style = MaterialTheme.typography.bodySmall,
            color = MutedColor,
        )
        if (showIntro) {
            Text(
                text = "首次 ${dayText(record.firstCaughtAt)} · ${species.intro}",
                style = MaterialTheme.typography.bodySmall,
                color = MutedColor,
            )
        }
    }
}

/**
 * 漂流瓶：写一句放出去；捞一个能捞回来。
 * 捞到后如果瓶子里没有先生写的回复，会显示 [me.rerere.rikkahub.data.homestead.BottleReplies] 的本地回音。
 */
@Composable
internal fun DriftBottlePanel(state: FishingState, assistantId: Uuid, onChanged: () -> Unit) {
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    var tip by remember { mutableStateOf("写下想放进海里的那句话。") }
    val bottles = state.bottles.sortedByDescending { it.createdAt }
    val floating = state.bottles.count { it.caughtAt <= 0L }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "漂流瓶",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = InkColor,
            )
            Box(Modifier.weight(1f))
            Text(
                text = "漂着 $floating 个",
                style = MaterialTheme.typography.labelMedium,
                color = MutedColor,
            )
        }
        OutlinedTextField(
            value = input,
            onValueChange = { value ->
                if (value.length <= FishingStore.MAX_BOTTLE_CHARS) input = value
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("写一句，让海带走……") },
            maxLines = 3,
        )
        Text(
            text = "${input.length} / ${FishingStore.MAX_BOTTLE_CHARS}",
            style = MaterialTheme.typography.labelSmall,
            color = HintColor,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    val bottle = FishingStore.releaseBottle(
                        context = context,
                        assistantId = assistantId,
                        text = input,
                        author = "她",
                        fromAssistant = false,
                    )
                    if (bottle == null) {
                        tip = "先写一句话再放出去。"
                    } else {
                        input = ""
                        tip = "瓶子放出去了，正慢慢漂远。"
                        onChanged()
                    }
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF7FA268),
                    contentColor = Color.White,
                ),
            ) {
                Text("放出去")
            }
            Button(
                onClick = {
                    val bottle = FishingStore.catchBottle(
                        context = context,
                        assistantId = assistantId,
                        byAssistant = false,
                    )
                    if (bottle == null) {
                        tip = "海面上还没有漂着的瓶子。"
                    } else {
                        tip = if (bottle.fromAssistant) {
                            "捞到了先生放的瓶子。"
                        } else {
                            "捞到了自己放出去的瓶子，海风带回了一句回音。"
                        }
                        onChanged()
                    }
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF6E93A8),
                    contentColor = Color.White,
                ),
            ) {
                Text("捞一个")
            }
        }
        Text(
            text = tip,
            style = MaterialTheme.typography.bodySmall,
            color = InkColor,
        )
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (bottles.isEmpty()) {
                item {
                    Text(
                        text = "还没人放过漂流瓶。",
                        style = MaterialTheme.typography.bodySmall,
                        color = HintColor,
                    )
                }
            }
            items(bottles, key = { it.id }) { bottle ->
                BottleCard(bottle)
            }
        }
    }
}

@Composable
private fun BottleCard(bottle: DriftBottle) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PaperColor)
            .padding(12.dp),
    ) {
        Text(
            text = "「${bottle.text}」",
            style = MaterialTheme.typography.bodyMedium,
            color = InkColor,
        )
        Text(
            text = "—— ${bottle.author.ifBlank { "她" }}",
            style = MaterialTheme.typography.labelSmall,
            color = HintColor,
        )
        Text(
            text = if (bottle.caughtAt <= 0L) {
                "还漂着……"
            } else {
                "捞起于 ${timeText(bottle.caughtAt)}"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MutedColor,
        )
        if (bottle.reply.isNotBlank()) {
            Text(
                text = "回音：${bottle.reply}",
                style = MaterialTheme.typography.bodySmall,
                color = InkColor,
            )
            if (bottle.replyAuthor.isNotBlank()) {
                Text(
                    text = "—— ${bottle.replyAuthor}",
                    style = MaterialTheme.typography.labelSmall,
                    color = HintColor,
                )
            }
        }
    }
}

/**
 * 先生的独立鱼篓：只读先生的那一份。
 * 「先生也下一竿」走本地随机结算，不依赖在线模型；在线时先生也可以自己调 fish_cast。
 */
@Composable
internal fun AssistantBasketPanel(book: AnglerBook, message: String, onCast: () -> Unit) {
    val caughtSpecies = FishCatalog.ALL.filter { book.records.containsKey(it.id) }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "先生的鱼篓",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = InkColor,
            )
            Box(Modifier.weight(1f))
            Text(
                text = "${book.records.size} / ${FishCatalog.ALL.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MutedColor,
            )
        }
        Text(
            text = "先生钓到 ${book.totalCatches} 条，累计估值 ${book.totalValue} 花蜜。",
            style = MaterialTheme.typography.bodySmall,
            color = MutedColor,
        )
        CodexProgress(got = book.records.size, total = FishCatalog.ALL.size)
        Button(
            onClick = onCast,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF9B82D6),
                contentColor = Color.White,
            ),
        ) {
            Text("先生也下一竿")
        }
        if (message.isNotBlank()) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = InkColor,
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (caughtSpecies.isEmpty()) {
                item {
                    Text(
                        text = "先生还没下过竿。让他也试试？",
                        style = MaterialTheme.typography.bodySmall,
                        color = HintColor,
                    )
                }
            }
            items(caughtSpecies, key = { it.id }) { species ->
                book.records[species.id]?.let { record ->
                    FishRecordCard(species = species, record = record, showIntro = false)
                }
            }
        }
    }
}

/** 图鉴完成度条：空图鉴时只画底槽，不出现除零。 */
@Composable
private fun CodexProgress(got: Int, total: Int) {
    val safeTotal = total.coerceAtLeast(1)
    val fraction = (got.toFloat() / safeTotal).coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(SoftCardColor),
    ) {
        if (got > 0) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFF7FA268)),
            )
        }
    }
}
