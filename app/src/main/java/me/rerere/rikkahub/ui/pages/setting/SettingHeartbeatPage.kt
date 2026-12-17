package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.rikkahub.data.active.ActiveRuleStore
import me.rerere.rikkahub.data.active.PresenceStore
import me.rerere.rikkahub.data.active.parseClockMinutes
import me.rerere.rikkahub.data.heartbeat.HeartbeatScheduler
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.data.heartbeat.SentinelEngine
import me.rerere.rikkahub.data.heartbeat.SentinelStore
import me.rerere.rikkahub.data.heartbeat.SentinelTicker
import me.rerere.rikkahub.data.heartbeat.SentinelType
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.pages.wake.WakeTraceCard
import me.rerere.rikkahub.ui.theme.CustomColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingHeartbeatPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var state by remember { mutableStateOf(SentinelStore.load(context)) }
    var lastWakeText by remember { mutableStateOf("") }

    fun refresh() {
        state = SentinelStore.load(context)
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("心跳") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                CardGroup(title = { Text("总开关") }) {
                    item(
                        onClick = {
                            SentinelTicker.setMaster(context, !state.masterEnabled)
                            refresh()
                        },
                        leadingContent = { Icon(HugeIcons.Pulse01, contentDescription = null) },
                        supportingContent = {
                            Text(if (state.masterEnabled) "它会按排好的规则来找你" else "现在不会主动找你")
                        },
                        headlineContent = { Text("让它自己来找我") },
                        trailingContent = { Switch(checked = state.masterEnabled, onCheckedChange = null) },
                    )
                    item(
                        onClick = {
                            val ok = HeartbeatScheduler.triggerNow(context)
                            lastWakeText = if (ok) {
                                "刚弹了一条，看通知栏"
                            } else {
                                "通知没发出去，请到系统设置里允许小深的通知"
                            }
                        },
                        headlineContent = { Text("现在试一下") },
                        supportingContent = { Text(lastWakeText.ifBlank { "立刻弹一条，确认通知能出来" }) },
                    )
                }
            }

            if (state.rules.isEmpty()) {
                item {
                    CardGroup(title = { Text("排好的规则") }) {
                        item(
                            headlineContent = { Text("还没有") },
                            supportingContent = { Text("跟它说「十一点半提醒我睡觉」，它自己会排进来") },
                        )
                    }
                }
            } else {
                item {
                    CardGroup(title = { Text("排好的规则") }) {
                        state.rules.forEach { rule ->
                            item(
                                onClick = {
                                    SentinelStore.setEnabled(context, rule.id, !rule.enabled)
                                    refresh()
                                },
                                leadingContent = { Icon(HugeIcons.Clock01, contentDescription = null) },
                                headlineContent = { Text(rule.name.ifBlank { rule.type.name }) },
                                supportingContent = {
                                    val whenText = when (rule.type) {
                                        SentinelType.DAILY -> "每天 ${rule.dailyAt.orEmpty()}"
                                        SentinelType.INTERVAL ->
                                            "每 ${(rule.intervalMs ?: 0) / 60_000} 分钟"
                                        SentinelType.CHAT_IDLE ->
                                            "她安静 ${(rule.thresholdMs ?: 0) / 60_000} 分钟"
                                        SentinelType.ONCE -> "一次性"
                                    }
                                    val fired = rule.firedByDay[SentinelStore.dayKey(System.currentTimeMillis())] ?: 0
                                    Text("$whenText · 今天响了 $fired 次 · ${rule.prompt.take(20)}")
                                },
                                trailingContent = { Switch(checked = rule.enabled, onCheckedChange = null) },
                            )
                        }
                    }
                }
            }

            item {
                var rules by remember { mutableStateOf(ActiveRuleStore.load(context)) }
                var quietStart by remember { mutableStateOf(rules.settings.quietStart) }
                var quietEnd by remember { mutableStateOf(rules.settings.quietEnd) }
                var limitText by remember { mutableStateOf(rules.settings.dailyLimit.toString()) }
                var intervalText by remember { mutableStateOf(rules.settings.minIntervalMinutes.toString()) }
                CardGroup(title = { Text("主动消息规则") }) {
                    switchItem(
                        checked = rules.settings.enabled,
                        onCheckedChange = { value ->
                            ActiveRuleStore.setEnabled(context, value)
                            rules = ActiveRuleStore.load(context)
                        },
                        headlineContent = { Text("启用主动消息") },
                        supportingContent = { Text("关掉后心跳和规则都不会主动找你，也不发通知") },
                    )
                    formItem(
                        headlineContent = { Text("静默时段") },
                        supportingContent = { Text("这段时间不主动发消息，跨午夜也行；填一样的值等于关掉这条") },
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
                                ActiveRuleStore.setQuiet(context, quietStart, quietEnd)
                                rules = ActiveRuleStore.load(context)
                            },
                        ) { Text("保存静默时段") }
                    }
                    formItem(
                        headlineContent = { Text("每日上限") },
                        supportingContent = { Text("一天最多主动发几条；0 表示不限制") },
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
                                    val n = limitText.toIntOrNull() ?: rules.settings.dailyLimit
                                    ActiveRuleStore.setDailyLimit(context, n)
                                    rules = ActiveRuleStore.load(context)
                                },
                            ) { Text("保存") }
                        }
                    }
                    formItem(
                        headlineContent = { Text("最小间隔") },
                        supportingContent = { Text("两条主动消息之间至少隔多久；0 表示不限制") },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedTextField(
                                value = intervalText,
                                onValueChange = { intervalText = it.filter { c -> c.isDigit() }.take(4) },
                                modifier = Modifier.weight(1f),
                                label = { Text("分钟") },
                                singleLine = true,
                            )
                            TextButton(
                                onClick = {
                                    val n = intervalText.toIntOrNull() ?: rules.settings.minIntervalMinutes
                                    ActiveRuleStore.setMinInterval(context, n)
                                    rules = ActiveRuleStore.load(context)
                                },
                            ) { Text("保存") }
                        }
                    }
                    formItem(
                        headlineContent = { Text("暂停") },
                        supportingContent = {
                            val now = System.currentTimeMillis()
                            val text = when {
                                rules.settings.pausedUntilMs > now ->
                                    "已暂停到 ${SentinelEngine.nowText(rules.settings.pausedUntilMs)}"
                                rules.settings.skipNextOnce -> "下一次主动消息会被跳过（只跳一次）"
                                else -> "现在没有暂停"
                            }
                            Text(text)
                        },
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = {
                                    ActiveRuleStore.skipNextOnce(context)
                                    rules = ActiveRuleStore.load(context)
                                },
                            ) { Text("跳过下一次") }
                            TextButton(
                                onClick = {
                                    ActiveRuleStore.pauseUntil(context, System.currentTimeMillis() + 60 * 60_000L)
                                    rules = ActiveRuleStore.load(context)
                                },
                            ) { Text("暂停 1 小时") }
                            TextButton(
                                enabled = rules.settings.pausedUntilMs > 0L || rules.settings.skipNextOnce,
                                onClick = {
                                    ActiveRuleStore.resume(context)
                                    rules = ActiveRuleStore.load(context)
                                },
                            ) { Text("恢复") }
                        }
                    }
                }
            }

            item {
                var presence by remember { mutableStateOf(PresenceStore.load(context)) }
                var mood by remember { mutableStateOf(presence.manualMood) }
                var note by remember { mutableStateOf(presence.manualNote) }
                var energy by remember { mutableStateOf(presence.manualEnergy) }
                CardGroup(title = { Text("此刻状态") }) {
                    switchItem(
                        checked = presence.enabled,
                        onCheckedChange = { value ->
                            PresenceStore.setEnabled(context, value)
                            presence = PresenceStore.load(context)
                        },
                        headlineContent = { Text("让「先生」知道此刻状态") },
                        supportingContent = { Text("每次对话前由本机算好时间段和状态，塞一小块提示词；不额外调模型") },
                    )
                    formItem(
                        headlineContent = { Text("手动状态") },
                        supportingContent = { Text("你填的会写进状态块；留空就只看时间和最近聊天") },
                    ) {
                        OutlinedTextField(
                            value = mood,
                            onValueChange = { mood = it.take(40) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("现在的心情/状态，如：有点累、在加班") },
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = note,
                            onValueChange = { note = it.take(80) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("想让它记住的一句备注（可选）") },
                            singleLine = true,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("精力 $energy/5")
                            Slider(
                                value = energy.toFloat(),
                                onValueChange = { v -> energy = v.toInt().coerceIn(1, 5) },
                                valueRange = 1f..5f,
                                steps = 3,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        TextButton(
                            onClick = {
                                PresenceStore.setManual(context, mood, energy, note)
                                presence = PresenceStore.load(context)
                            },
                        ) { Text("保存此刻状态") }
                    }
                }
            }

            item { WakeTraceCard() }

            item {
                val token = remember { SentinelStore.ingressToken(context) }
                CardGroup(title = { Text("外部事件") }) {
                    item(
                        headlineContent = { Text("别的程序也能叫醒它") },
                        supportingContent = { Text("口令：$token") },
                    )
                    item(
                        headlineContent = { Text("怎么用") },
                        supportingContent = {
                            Text(
                                "adb shell am broadcast -a me.rerere.rikkahub.SENTINEL_INGRESS " +
                                    "--es token $token --es title 通知 --es text \"她刚到家\""
                            )
                        },
                    )
                }
            }

            if (state.recentSkips.isNotEmpty()) {
                item {
                    CardGroup(title = { Text("最近没打扰") }) {
                        state.recentSkips.takeLast(5).reversed().forEach { record ->
                            item(
                                headlineContent = { Text(record.ruleName.ifBlank { "规则" }) },
                                supportingContent = {
                                    Text("${SentinelEngine.nowText(record.atMs)} · ${record.reason}")
                                },
                            )
                        }
                    }
                }
            }

            if (state.recentWakes.isNotEmpty()) {
                item {
                    CardGroup(title = { Text("最近醒过") }) {
                        state.recentWakes.takeLast(5).reversed().forEach { record ->
                            item(
                                headlineContent = { Text(record.ruleName.ifBlank { "醒来" }) },
                                supportingContent = { Text("${SentinelEngine.nowText(record.atMs)} · ${record.text}") },
                            )
                        }
                    }
                }
            }

            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "规则由它自己排：跟它说「十一点半提醒我睡觉」，它会用 sentinel_create 记下来。你也能在这个页面临时关掉。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
