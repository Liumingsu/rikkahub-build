package me.rerere.rikkahub.ui.pages.garden

import me.rerere.rikkahub.ui.theme.MoonlightTokens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

// ---------- 配色：月光紫 + 白 ----------
internal val MoonPurple = MoonlightTokens.Accent
internal val MoonPurpleDeep = MoonlightTokens.AccentDeep
internal val MoonPurpleSoft = MoonlightTokens.TagBg
internal val GardenInk = MoonlightTokens.Ink
internal val GardenMuted = MoonlightTokens.MutedInk
internal val GlassFill = MoonlightTokens.GlassFillTop
internal val GlassStroke = MoonlightTokens.GlassBorder
internal val GardenBgTop = MoonlightTokens.BgTop
internal val GardenBgBottom = MoonlightTokens.BgBottom

private val weekLabels = listOf("日", "一", "二", "三", "四", "五", "六")

/**
 * 上方时间轴：可以左右拖动换周，点日期选中，点月份展开月历。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GardenWeekStrip(
    marked: Set<LocalDate>,
    selected: LocalDate,
    onSelect: (LocalDate) -> Unit,
) {
    val today = remember { LocalDate.now() }
    val weeks = remember {
        val first = today.minusWeeks(52).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        List(110) { first.plusWeeks(it.toLong()) }
    }
    val startIndex = remember {
        weeks.indexOfFirst { !it.plusDays(6).isBefore(today) }.coerceAtLeast(0)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex)
    val fling = rememberSnapFlingBehavior(listState)
    var showPicker by remember { mutableStateOf(false) }

    val visibleMonth by remember {
        derivedStateOf {
            val idx = listState.firstVisibleItemIndex.coerceIn(0, weeks.lastIndex)
            YearMonth.from(weeks[idx])
        }
    }

    // 选中日期跳周时，把对应那一周滚进来
    LaunchedEffect(selected) {
        val idx = weeks.indexOfFirst { !selected.isBefore(it) && selected.isBefore(it.plusDays(7)) }
        if (idx >= 0 && (idx < listState.firstVisibleItemIndex || idx > listState.firstVisibleItemIndex + 1)) {
            listState.animateScrollToItem(idx)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${visibleMonth.year} 年 ${visibleMonth.monthValue} 月",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = GardenInk,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showPicker = true }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "今天",
                style = MaterialTheme.typography.labelMedium,
                color = MoonPurpleDeep,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onSelect(today) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }

        LazyRow(
            state = listState,
            flingBehavior = fling,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(weeks) { weekStart ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 0 until 7) {
                        val day = weekStart.plusDays(i.toLong())
                        DayCell(
                            day = day,
                            label = weekLabels[i],
                            selected = day == selected,
                            isToday = day == today,
                            marked = marked.contains(day),
                            onClick = { onSelect(day) },
                        )
                    }
                }
            }
        }
    }

    if (showPicker) {
        MonthPickerDialog(
            initial = selected,
            marked = marked,
            onDismiss = { showPicker = false },
            onPick = {
                showPicker = false
                onSelect(it)
            },
        )
    }
}

@Composable
private fun DayCell(
    day: LocalDate,
    label: String,
    selected: Boolean,
    isToday: Boolean,
    marked: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(40.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = GardenMuted,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(2.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .then(
                    when {
                        selected -> Modifier.background(MoonPurple)
                        isToday -> Modifier.border(1.dp, MoonPurple.copy(alpha = 0.55f), CircleShape)
                        else -> Modifier
                    }
                ),
        ) {
            Text(
                text = day.dayOfMonth.toString(),
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) Color.White else GardenInk,
            )
        }
        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(if (marked) MoonPurple.copy(alpha = 0.75f) else Color.Transparent)
        )
    }
}

@Composable
private fun MonthPickerDialog(
    initial: LocalDate,
    marked: Set<LocalDate>,
    onDismiss: () -> Unit,
    onPick: (LocalDate) -> Unit,
) {
    var month by remember { mutableStateOf(YearMonth.from(initial)) }
    val today = remember { LocalDate.now() }

    MoonlightAlertDialog(
        onDismissRequest = onDismiss,
        title = null,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "‹",
                        fontSize = 22.sp,
                        color = MoonPurpleDeep,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { month = month.minusMonths(1) }
                            .padding(horizontal = 10.dp, vertical = 2.dp),
                    )
                    Text(
                        text = "${month.year} 年 ${month.monthValue} 月",
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.SemiBold,
                        color = GardenInk,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "›",
                        fontSize = 22.sp,
                        color = MoonPurpleDeep,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { month = month.plusMonths(1) }
                            .padding(horizontal = 10.dp, vertical = 2.dp),
                    )
                }

                Row(modifier = Modifier.fillMaxWidth()) {
                    weekLabels.forEach {
                        Text(
                            text = it,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                            fontSize = 11.sp,
                            color = GardenMuted,
                        )
                    }
                }

                val first = month.atDay(1)
                val offset = first.dayOfWeek.value % 7
                val cells = offset + month.lengthOfMonth()
                val rows = (cells + 6) / 7
                for (r in 0 until rows) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        for (c in 0 until 7) {
                            val dayNum = r * 7 + c - offset + 1
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                if (dayNum in 1..month.lengthOfMonth()) {
                                    val d = month.atDay(dayNum)
                                    val isSel = d == initial
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .then(
                                                    when {
                                                        isSel -> Modifier.background(MoonPurple)
                                                        d == today -> Modifier.border(
                                                            1.dp,
                                                            MoonPurple.copy(alpha = 0.55f),
                                                            CircleShape,
                                                        )
                                                        else -> Modifier
                                                    }
                                                )
                                                .clickable { onPick(d) },
                                        ) {
                                            Text(
                                                text = dayNum.toString(),
                                                fontSize = 14.sp,
                                                color = if (isSel) Color.White else GardenInk,
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(3.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (marked.contains(d)) MoonPurple.copy(alpha = 0.7f)
                                                    else Color.Transparent
                                                )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            MoonlightTextButtonCompat(onClick = onDismiss) { Text("关闭", color = MoonPurpleDeep) }
        },
    )
}
