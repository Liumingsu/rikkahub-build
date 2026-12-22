package me.rerere.rikkahub.ui.pages.wake

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import me.rerere.rikkahub.data.active.parseClockMinutes
import me.rerere.rikkahub.data.wake.MIN_INTERVAL_CEIL
import me.rerere.rikkahub.data.wake.MIN_INTERVAL_FLOOR
import me.rerere.rikkahub.data.wake.WakeTraceDecision
import me.rerere.rikkahub.data.wake.WakeTraceEntry
import me.rerere.rikkahub.data.wake.WakeTraceGate
import me.rerere.rikkahub.data.wake.WakeTraceMode
import me.rerere.rikkahub.data.wake.WakeTraceStore
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem

/**
 * 设置页里的「醒来留痕」一块：三态档位、静默时段、每日上限、最小间隔，
 * 加上「此刻会怎样」的只读摘要和按天分组的醒来进行径时间线。
 *
 * 单独成文件是为了不改设置页那一大坨；设置页里只要 item { WakeTraceCard() } 一行。
 * 数据全在本机，没有通知权限也只是少弹一条，不会崩。
 *
 * 呈现方式借鉴 Wake-Trace 的行径页（PolyForm NC，只借布局/交互/配色/文案思路，代码全部重写）：
 * 三态用带颜色的小圆点区分、按天分组的时间线、点开一条看详情；判定仍然只走 WakeTraceGate。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WakeTraceCard() {
    val context = LocalContext.current
    var state by remember { mutableStateOf(WakeTraceStore.load(context)) }
    var quietStart by remember { mutableStateOf(state.settings.quietStart) }
    var quietEnd by remember { mutableStateOf(state.settings.quietEnd) }
    var limitText by remember { mutableStateOf(state.settings.dailyLimit.toString()) }
    var intervalText by remember { mutableStateOf(state.settings.minIntervalMinutes.toString()) }
    var expandedEntryId by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }

    fun refresh() {
        state = WakeTraceStore.load(context)
        now = System.currentTimeMillis()
    }

    // 只读现状：此刻醒来会落到哪一档、今天送到眼前几条、现在是否在静默时段。
    // 判定本身仍然只走 WakeTraceGate，界面不另写一套规则，免得两边说法对不上。
    val decision = remember(state, now) { WakeTraceGate.check(context, now) }
    val sentToday = remember(state, now) { WakeTraceStore.sentToday(state, now) }
    val quietNow = remember(state, now) { WakeTraceGate.isQuietTime(state.settings, now) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CardGroup(title = { Text("此刻") }) {
            item(
                headlineContent = { Text("现在若醒来") },
                supportingContent = { Text(nowDecisionText(decision)) },
            )
            item(
                headlineContent = { Text("今天已送到眼前") },
                supportingContent = { Text(limitHintText(sentToday, state.settings.dailyLimit)) },
            )
        }

        CardGroup(title = { Text("醒来留痕") }) {
            switchItem(
                checked = state.settings.enabled,
                onCheckedChange = { value ->
                    WakeTraceStore.setEnabled(context, value)
                    refresh()
                },
                headlineContent = { Text("开启醒来三态") },
                supportingContent = {
                    Text(
                        if (state.settings.enabled) {
                            "这一下醒到哪一档，按下面的设置来"
                        } else {
                            "关着时还走原来的主动消息规则，不会多一条"
                        }
                    )
                },
            )

            formItem(
                headlineContent = { Text("最多醒到哪一档") },
                supportingContent = { Text(modeHint(state.settings.mode)) },
            ) {
                val modes = listOf(
                    WakeTraceMode.SILENT,
                    WakeTraceMode.TRACE,
                    WakeTraceMode.MESSAGE,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = state.settings.mode == mode,
                            onClick = {
                                WakeTraceStore.setMode(context, mode)
                                refresh()
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                        ) {
                            Text(modeShort(mode), maxLines = 1)
                        }
                    }
                }
            }

            formItem(
                headlineContent = { Text("静默时段") },
                supportingContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("这段时间只记不打扰；跨午夜也行，填一样的值等于关掉")
                        Text(
                            text = quietNowText(
                                state.settings.quietStart,
                                state.settings.quietEnd,
                                quietNow,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (quietNow) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                },
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = quietStart,
                        onValueChange = { quietStart = it.take(5) },
                        modifier = Modifier.weight(1f),
                        label = { Text("开始 HH:mm") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = quietEnd,
                        onValueChange = { quietEnd = it.take(5) },
                        modifier = Modifier.weight(1f),
                        label = { Text("结束 HH:mm") },
                        singleLine = true,
                    )
                }
                if (parseClockMinutes(quietStart.trim()) == null || parseClockMinutes(quietEnd.trim()) == null) {
                    Text(
                        "时间格式要像 23:00 / 07:00",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                TextButton(
                    onClick = {
                        WakeTraceStore.setQuiet(context, quietStart, quietEnd)
                        quietStart = quietStart.trim()
                        quietEnd = quietEnd.trim()
                        refresh()
                    },
                ) { Text("保存静默时段") }
            }

            formItem(
                headlineContent = { Text("每日上限") },
                supportingContent = { Text("一天最多真正送到眼前几条；只留痕的不算；0 表示不限制") },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = limitText,
                        onValueChange = { limitText = it.filter { c -> c.isDigit() }.take(2) },
                        modifier = Modifier.weight(1f),
                        label = { Text("条/天") },
                        singleLine = true,
                    )
                    TextButton(
                        onClick = {
                            val n = limitText.toIntOrNull() ?: state.settings.dailyLimit
                            WakeTraceStore.setDailyLimit(context, n)
                            limitText = WakeTraceStore.load(context).settings.dailyLimit.toString()
                            refresh()
                        },
                    ) { Text("保存") }
                }
                Text(
                    text = limitHintText(sentToday, state.settings.dailyLimit),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            formItem(
                headlineContent = { Text("最小间隔") },
                supportingContent = {
                    Text("两条之间至少隔 $MIN_INTERVAL_FLOOR 到 $MIN_INTERVAL_CEIL 分钟，由它自己挑一个数")
                },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = intervalText,
                        onValueChange = { intervalText = it.filter { c -> c.isDigit() }.take(3) },
                        modifier = Modifier.weight(1f),
                        label = { Text("分钟") },
                        singleLine = true,
                    )
                    TextButton(
                        onClick = {
                            val n = intervalText.toIntOrNull() ?: state.settings.minIntervalMinutes
                            WakeTraceStore.setMinInterval(context, n)
                            intervalText = WakeTraceStore.load(context).settings.minIntervalMinutes.toString()
                            refresh()
                        },
                    ) { Text("保存") }
                }
                Text(
                    text = if (state.lastMessageAtMs <= 0L) {
                        "还没有真正送到眼前的记录"
                    } else {
                        "上次真正送到眼前：${timeText(state.lastMessageAtMs)}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val recentEntries = state.entries.takeLast(30).reversed()
        if (recentEntries.isEmpty()) {
            CardGroup(title = { Text("行径时间线") }) {
                item(
                    headlineContent = { Text("时间线还空着") },
                    supportingContent = {
                        Text("它还没有醒过，或者醒了没留下话。下一次醒来后，这里会按天留下记录。")
                    },
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "最近 ${recentEntries.size} 条，新的在上面；点一条看详情",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                recentEntries.groupBy { dayKeyOf(it.atMs) }.forEach { (_, dayEntries) ->
                    CardGroup(title = { Text(dayTitle(dayEntries.first().atMs, now)) }) {
                        dayEntries.forEach { entry ->
                            val expanded = expandedEntryId == entry.id
                            item(
                                onClick = {
                                    expandedEntryId = if (expanded) null else entry.id
                                },
                                leadingContent = { OutcomeDot(entry.outcome) },
                                overlineContent = {
                                    Text(
                                        text = "${clockText(entry.atMs)} · ${sourceText(entry)}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                headlineContent = {
                                    Text(
                                        text = entryTitle(entry),
                                        maxLines = if (expanded) 4 else 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (expanded) {
                                            DetailLine("最后落在哪一档", outcomeText(entry))
                                            if (entry.suppressedReason.isNotBlank()) {
                                                DetailLine("为什么没打扰", entry.suppressedReason.trim())
                                            }
                                            DetailLine(
                                                "留下的那句",
                                                entry.content.trim().ifBlank { "这次醒来没有留下正文。" },
                                            )
                                        } else {
                                            Text(entryPreview(entry))
                                        }
                                    }
                                },
                                trailingContent = {
                                    Text(
                                        text = if (expanded) "收起" else "详情",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            )
                        }
                    }
                }
            }
            CardGroup {
                item(
                    onClick = {
                        WakeTraceStore.clearHistory(context)
                        expandedEntryId = null
                        refresh()
                    },
                    headlineContent = { Text("清空时间线") },
                    supportingContent = { Text("设置不会动，只清记录") },
                )
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun OutcomeDot(mode: WakeTraceMode) {
    Box(
        modifier = Modifier
            .size(12.dp)
            .background(modeColor(mode), CircleShape),
    )
}

@Composable
private fun modeColor(mode: WakeTraceMode): Color = when (mode) {
    WakeTraceMode.SILENT -> MaterialTheme.colorScheme.outline
    WakeTraceMode.TRACE -> MaterialTheme.colorScheme.tertiary
    WakeTraceMode.MESSAGE -> MaterialTheme.colorScheme.primary
}

private fun nowDecisionText(decision: WakeTraceDecision): String {
    if (!decision.managed) {
        return "总开关关着：仍按原来的主动消息规则走，下面的三档、静默时段和上限暂时不生效。"
    }
    val reason = decision.reason.trim()
    return if (reason.isNotBlank()) {
        "会被拦成「${modeShort(decision.outcome)}」：$reason"
    } else {
        "可以醒到「${modeShort(decision.outcome)}」"
    }
}

private fun limitHintText(sentToday: Int, dailyLimit: Int): String = when {
    dailyLimit <= 0 -> "今天已送到眼前 $sentToday 条，没有设上限"
    sentToday >= dailyLimit -> "今天已送到眼前 $sentToday 条，已到上限 $dailyLimit 条；后面的只记不打扰"
    else -> "今天已送到眼前 $sentToday 条，上限 $dailyLimit 条，还剩 ${dailyLimit - sentToday} 条额度"
}

private fun quietNowText(start: String, end: String, quietNow: Boolean): String {
    val s = parseClockMinutes(start.trim())
    val e = parseClockMinutes(end.trim())
    if (s == null || e == null) return "当前填的时间格式不对，静默时段不会生效"
    if (s == e) return "起止相同，等于没有静默时段"
    return if (quietNow) {
        "现在正处于静默时段，醒了也只记不打扰"
    } else {
        "现在不在静默时段，到点会自动只记不打扰"
    }
}

private fun dayKeyOf(ms: Long): String =
    SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date(ms))

private fun dayTitle(ms: Long, nowMs: Long): String {
    val calendar = Calendar.getInstance().apply { timeInMillis = ms }
    val week = WEEKDAY_NAMES[(calendar.get(Calendar.DAY_OF_WEEK) - 1).coerceIn(0, 6)]
    val date = SimpleDateFormat("M月d日", Locale.CHINA).format(Date(ms))
    return when (dayKeyOf(ms)) {
        dayKeyOf(nowMs) -> "今天 · $date $week"
        dayKeyOf(nowMs - 86_400_000L) -> "昨天 · $date $week"
        else -> "$date $week"
    }
}

private val WEEKDAY_NAMES = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")

private fun sourceText(entry: WakeTraceEntry): String {
    val source = entry.source.trim().ifBlank { "未知来源" }
    val rule = entry.ruleName.trim()
    return if (rule.isBlank()) source else "$source · $rule"
}

private fun entryTitle(entry: WakeTraceEntry): String {
    val content = entry.content.trim()
    if (content.isNotBlank()) {
        val firstLine = content.lineSequence().firstOrNull()?.trim().orEmpty()
        val clipped = clipText(
            firstLine.trimEnd('。', '！', '？', '.', '!', '?', '；', ';', '，', ','),
            24,
        )
        return clipped.ifBlank { "一次没留下话的醒来" }
    }
    return if (entry.suppressedReason.isNotBlank()) "没出声" else "一次没留下话的醒来"
}

private fun entryPreview(entry: WakeTraceEntry): String {
    val content = entry.content.trim()
    if (content.isNotBlank()) return clipText(content.replace('\n', ' '), 80)
    val reason = entry.suppressedReason.trim()
    if (reason.isNotBlank()) return reason
    return "这次醒来没有留下正文。"
}

private fun outcomeText(entry: WakeTraceEntry): String {
    val reached = if (entry.delivered) "已经送到眼前" else "没有送到眼前"
    return "${modeShort(entry.outcome)} · $reached"
}

private fun clipText(text: String, max: Int): String {
    val trimmed = text.trim()
    if (trimmed.length <= max) return trimmed
    if (max <= 1) return trimmed.take(max)
    return trimmed.take(max - 1) + "…"
}

private fun modeShort(mode: WakeTraceMode): String = when (mode) {
    WakeTraceMode.SILENT -> "只记录"
    WakeTraceMode.TRACE -> "只留痕"
    WakeTraceMode.MESSAGE -> "正常通知"
}

private fun modeHint(mode: WakeTraceMode): String = when (mode) {
    WakeTraceMode.SILENT -> "醒了也不出声，只在本机记一笔"
    WakeTraceMode.TRACE -> "时间线上留一句，不弹通知、不写进对话"
    WakeTraceMode.MESSAGE -> "照常弹通知或写进对话"
}

private fun timeText(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ms))

private fun clockText(ms: Long): String =
    SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(ms))
