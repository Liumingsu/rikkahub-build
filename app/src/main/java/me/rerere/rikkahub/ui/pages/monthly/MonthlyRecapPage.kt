package me.rerere.rikkahub.ui.pages.monthly

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.YearMonth
import me.rerere.rikkahub.data.monthly.MonthlyRecap
import me.rerere.rikkahub.data.monthly.RecapEvent
import me.rerere.rikkahub.data.monthly.buildMonthlyRecap
import me.rerere.rikkahub.data.monthly.loadMonthlyRecapSource
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.pages.garden.GardenBgBottom
import me.rerere.rikkahub.ui.pages.garden.GardenBgTop
import me.rerere.rikkahub.ui.pages.garden.GardenInk
import me.rerere.rikkahub.ui.pages.garden.GardenMuted
import me.rerere.rikkahub.ui.pages.garden.GlassFill
import me.rerere.rikkahub.ui.pages.garden.GlassStroke
import me.rerere.rikkahub.ui.pages.garden.MoonPurple
import me.rerere.rikkahub.ui.pages.garden.MoonPurpleDeep
import me.rerere.rikkahub.ui.pages.garden.MoonPurpleSoft
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.rememberHazeState
import me.rerere.rikkahub.ui.components.moonlight.moonlightGlass
import me.rerere.rikkahub.ui.components.moonlight.moonlightHazeBackground

/**
 * 月度回忆：只读汇总这个月的往昔、后花园、花圃、时间锁信件和藏书阁批注。
 *
 * 往昔 state.json 很大：进入页面时只读一次，切月份只用内存里的数据重算。
 */
@Composable
fun MonthlyRecapPage() {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val hazeState = rememberHazeState()
    val source = remember(assistantId) { loadMonthlyRecapSource(context, assistantId) }
    val thisMonth = remember { YearMonth.now() }
    var month by remember { mutableStateOf(thisMonth) }
    val recap = remember(source, month) { buildMonthlyRecap(source, month) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .moonlightHazeBackground(hazeState)
            .statusBarsPadding(),
    ) {
        AssistantScopeBar(
            settings = settings,
            selectedAssistantId = assistantId,
            onSelectAssistant = { scopeState.value = it },
            label = "正在查看月度回忆",
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BackButton()
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "月度回忆",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = GardenInk,
                    )
                }
            }

            item {
                RecapCard(hazeState = hazeState) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MonthArrow("上个月", enabled = true) { month = month.minusMonths(1) }
                        Text(
                            text = "${month.year} 年 ${month.monthValue} 月",
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = GardenInk,
                        )
                        MonthArrow("下个月", enabled = month < thisMonth) {
                            if (month < thisMonth) month = month.plusMonths(1)
                        }
                    }
                }
            }

            if (!recap.hasAnyRecord) {
                item {
                    RecapCard {
                        Text(
                            text = "这个月还没有留下记录",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = GardenInk,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "往昔、后花园、花圃、时间锁信件和藏书阁批注，这个月都是空的。换个月份看看，或者回到主页写下第一句。",
                            fontSize = 12.sp,
                            color = GardenMuted,
                            lineHeight = 18.sp,
                        )
                    }
                }
            } else {
                item { CountCards(recap) }
                item {
                    Text(
                        text = "本月大事记",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = GardenInk,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    )
                }
                if (recap.events.isEmpty()) {
                    item {
                        RecapCard {
                            Text(
                                text = "这个月没有花园日记、时间锁信件或藏书阁批注可以列出来。",
                                fontSize = 12.sp,
                                color = GardenMuted,
                            )
                        }
                    }
                } else {
                    items(recap.events) { event ->
                        EventCard(event)
                    }
                }
            }
        }
    }
}

@Composable
private fun CountCards(recap: MonthlyRecap) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(
                label = "往昔",
                value = recap.archiveCount,
                unit = "条",
                hint = "这个月留下的旧对话",
                modifier = Modifier.weight(1f),
            )
            StatCard(
                label = "后花园",
                value = recap.gardenDiaryCount,
                unit = "篇",
                hint = "这个月写下的日记",
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(
                label = "花圃",
                value = recap.flowersBloomed,
                unit = "株",
                hint = "本月开花 · 本月种下 ${recap.flowersPlanted} 株",
                modifier = Modifier.weight(1f),
            )
            StatCard(
                label = "时间锁信件",
                value = recap.lettersWritten,
                unit = "封",
                hint = "这个月封好的信",
                modifier = Modifier.weight(1f),
            )
        }
        StatCard(
            label = "藏书阁批注",
            value = recap.annotationCount,
            unit = "条",
            hint = "这个月在书里留下的批注",
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun StatCard(
    label: String,
    value: Int,
    unit: String,
    hint: String,
    modifier: Modifier = Modifier,
) {
    RecapCard(modifier = modifier) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = GardenMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "$value",
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold,
                color = GardenInk,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = unit,
                fontSize = 12.sp,
                color = GardenMuted,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        if (hint.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = hint,
                fontSize = 11.sp,
                color = GardenMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EventCard(event: RecapEvent) {
    RecapCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${event.day.monthValue} 月 ${event.day.dayOfMonth} 日",
                fontSize = 11.sp,
                color = GardenMuted,
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MoonPurpleSoft)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = event.source.label,
                    fontSize = 10.sp,
                    color = MoonPurpleDeep,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = event.title.ifBlank { event.source.label },
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = GardenInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (event.detail.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = event.detail,
                fontSize = 12.sp,
                color = GardenMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MonthArrow(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        fontSize = 13.sp,
        fontWeight = if (enabled) FontWeight.Medium else FontWeight.Normal,
        color = if (enabled) MoonPurpleDeep else GardenMuted.copy(alpha = 0.45f),
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (enabled) {
                    Modifier
                        .background(MoonPurpleSoft)
                        .clickable(onClick = onClick)
                } else {
                    Modifier.background(Color.White.copy(alpha = 0.5f))
                },
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

@Composable
private fun RecapCard(
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (hazeState != null) {
                    Modifier.moonlightGlass(hazeState = hazeState, shape = RoundedCornerShape(20.dp))
                } else {
                    Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(GlassFill)
                        .border(1.dp, GlassStroke, RoundedCornerShape(20.dp))
                },
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content,
    )
}
