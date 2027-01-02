package me.rerere.rikkahub.ui.pages.garden

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import me.rerere.rikkahub.data.game.TogetherDays
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 「在一起的第 N 天」小卡片，首页和后花园都能直接放。
 *
 * - 没设置时显示「记下我们开始的那天」入口，点一下选日期；程序不替她猜开始日。
 * - 设置后显示「在一起的第 N 天」；整百天或周年换成一句轻轻的话。
 * - 点卡片随时可改起始日；不弹窗提醒、不推送、不打卡、不记分。
 * - 颜色走 MaterialTheme，浅色/深色主题都能看。
 * - 自己读 [TogetherDays] 里存的起始日，不需要调用方传状态。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TogetherDaysCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var start by remember { mutableStateOf(TogetherDays.startDate(context)) }
    var showPicker by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val day = start?.let { TogetherDays.dayNumber(it, today) }
    val milestone = start?.let { TogetherDays.milestone(it, today) }
    val chosen = start

    Row(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = 2.dp,
                shape = RoundedCornerShape(20.dp),
                spotColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
            )
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
            .clickable { showPicker = true }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            when {
                chosen == null -> {
                    CardLine(
                        title = "记下我们开始的那天",
                        subtitle = "点这里选一天，由你来定，它不猜",
                    )
                }
                day == null -> {
                    CardLine(
                        title = "约定的那天还没到",
                        subtitle = formatDate(chosen),
                    )
                }
                milestone != null -> {
                    Text(
                        text = TogetherDays.milestoneText(milestone),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = TogetherDays.dayText(day),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                else -> {
                    CardLine(
                        title = TogetherDays.dayText(day),
                        subtitle = "从 ${formatDate(chosen)} 开始",
                        titleSize = 18,
                    )
                }
            }
        }
        if (start != null) {
            Text(
                text = "改",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }

    if (showPicker) {
        val initialDate = start ?: today
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = initialDate
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    // DatePicker 选中的是「所选日期在 UTC 的零点」的毫秒；
                    // 先按 UTC 取年月日再存成本地日历日，避免东八区错一天。
                    pickerState.selectedDateMillis?.let { utcMillis ->
                        val picked = Instant.ofEpochMilli(utcMillis)
                            .atZone(ZoneOffset.UTC)
                            .toLocalDate()
                        TogetherDays.saveStartDate(context, picked)
                        start = picked
                    }
                    showPicker = false
                }) { Text("就是这天") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { showPicker = false }) { Text("先不改") }
            },
        ) {
            DatePicker(
                state = pickerState,
                title = {
                    Text(
                        text = "我们开始的那天",
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp),
                    )
                },
            )
        }
    }
}

@Composable
private fun CardLine(title: String, subtitle: String, titleSize: Int = 14) {
    Text(
        text = title,
        fontSize = titleSize.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = subtitle,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun formatDate(date: LocalDate): String =
    "${date.year} 年 ${date.monthValue} 月 ${date.dayOfMonth} 日"
