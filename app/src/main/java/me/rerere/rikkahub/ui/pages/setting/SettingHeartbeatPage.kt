package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Favourite
import me.rerere.hugeicons.stroke.Home01
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.Message01
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.NotificationOff01
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Sun01
import me.rerere.hugeicons.stroke.Touch01
import me.rerere.hugeicons.stroke.Zap
import me.rerere.rikkahub.data.heartbeat.HeartbeatTriggers
import me.rerere.rikkahub.data.heartbeat.HeartbeatWorker
import me.rerere.rikkahub.data.heartbeat.SentinelEngine
import me.rerere.rikkahub.data.heartbeat.SentinelIcons
import me.rerere.rikkahub.data.heartbeat.SentinelRule
import me.rerere.rikkahub.data.heartbeat.SentinelStore
import me.rerere.rikkahub.data.heartbeat.SentinelTicker
import me.rerere.rikkahub.data.heartbeat.SentinelType
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.theme.CustomColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingHeartbeatPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var state by remember { mutableStateOf(SentinelStore.load(context)) }
    var sensesVersion by remember { mutableStateOf(0) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var lastWakeText by remember { mutableStateOf("") }
    val now = System.currentTimeMillis()

    fun refresh() {
        state = SentinelStore.load(context)
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("哨兵") },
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                SentinelHero(
                    enabled = state.masterEnabled,
                    state = state,
                    lastWakeText = lastWakeText,
                    onToggle = { SentinelTicker.setMaster(context, it); refresh() },
                    onTest = {
                        HeartbeatWorker.runOnceNow(context, "")
                        lastWakeText = "已经叫过先生了，稍等一下看对话或通知"
                    },
                )
            }

            item {
                CardGroup(title = { Text("哨兵") }) {
                    if (state.rules.isEmpty()) {
                        item(
                            headlineContent = { Text("还没有哨兵") },
                            supportingContent = { Text("跟先生说「晚上十一点叫我睡觉」，他会自己排一个") },
                        )
                    } else {
                        state.rules.forEach { rule ->
                            item(
                                onClick = { editingId = rule.id },
                                leadingContent = { SentinelIconBadge(rule.icon) },
                                headlineContent = { Text(rule.name.ifBlank { "未命名哨兵" }) },
                                supportingContent = {
                                    val fired = rule.firedByDay[SentinelStore.dayKey(now)] ?: 0
                                    Text("${ruleWhenText(rule)} · 今天醒了 $fired 次")
                                },
                                trailingContent = {
                                    Switch(
                                        checked = rule.enabled,
                                        onCheckedChange = {
                                            SentinelStore.setEnabled(context, rule.id, it)
                                            refresh()
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }

            item {
                CardGroup(title = { Text("什么能叫醒先生") }) {
                    val senses = remember(sensesVersion) {
                        HeartbeatTriggers.senses.map { it to HeartbeatTriggers.isOn(context, it) }
                    }
                    senses.forEach { (reason, on) ->
                        switchItem(
                            checked = on,
                            onCheckedChange = {
                                HeartbeatTriggers.setOn(context, reason, it)
                                sensesVersion++
                            },
                            headlineContent = { Text(HeartbeatTriggers.label(reason)) },
                            supportingContent = { Text(senseHint(reason)) },
                        )
                    }
                }
            }

            item {
                val token = remember { SentinelStore.ingressToken(context) }
                CardGroup(title = { Text("外部口令") }) {
                    item(
                        headlineContent = { Text("别的程序也能叫醒先生") },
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

            if (state.recentWakes.isNotEmpty()) {
                item {
                    CardGroup(title = { Text("最近醒来") }) {
                        state.recentWakes.takeLast(5).reversed().forEach { record ->
                            item(
                                headlineContent = { Text(record.ruleName.ifBlank { "醒来" }) },
                                supportingContent = {
                                    Text("${SentinelEngine.nowText(record.atMs)} · ${record.text}")
                                },
                            )
                        }
                    }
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

            item {
                Text(
                    "哨兵由先生自己排，他也能自己改名、换图标、关掉。这里你随时能看能改。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }
    }

    val editing = state.rules.firstOrNull { it.id == editingId }
    if (editing != null) {
        SentinelEditDialog(
            rule = editing,
            onDismiss = { editingId = null },
            onSave = { updated ->
                SentinelStore.replaceRule(context, updated)
                editingId = null
                refresh()
            },
            onDelete = {
                SentinelStore.removeRule(context, editing.id)
                editingId = null
                refresh()
            },
        )
    }
}

@Composable
private fun SentinelHero(
    enabled: Boolean,
    state: me.rerere.rikkahub.data.heartbeat.SentinelState,
    lastWakeText: String,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(
                            if (enabled) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (enabled) HugeIcons.Notification01 else HugeIcons.NotificationOff01,
                        contentDescription = null,
                        tint = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (enabled) "哨兵在值班" else "哨兵在休息",
                        style = MaterialTheme.typography.titleMediumEmphasized,
                    )
                    val today = state.recentWakes.count { SentinelStore.dayKey(it.atMs) == SentinelStore.dayKey(System.currentTimeMillis()) }
                    val last = state.recentWakes.lastOrNull()
                    Text(
                        text = if (enabled) {
                            "今天醒过 $today 次" + (last?.let { " · 最近 ${SentinelEngine.nowText(it.atMs)}" } ?: "")
                        } else {
                            "打开总开关，哨兵就会按规则叫醒先生"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = enabled, onCheckedChange = onToggle)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = onTest) {
                    Icon(HugeIcons.Pulse01, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("叫先生一次")
                }
                Text(
                    text = lastWakeText.ifBlank { "立刻试一次，看通知或对话" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SentinelIconBadge(key: String) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = sentinelIconVector(key),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SentinelEditDialog(
    rule: SentinelRule,
    onDismiss: () -> Unit,
    onSave: (SentinelRule) -> Unit,
    onDelete: () -> Unit,
) {
    var name by remember(rule.id) { mutableStateOf(rule.name) }
    var icon by remember(rule.id) { mutableStateOf(SentinelIcons.normalize(rule.icon)) }
    var type by remember(rule.id) { mutableStateOf(rule.type) }
    var prompt by remember(rule.id) { mutableStateOf(rule.prompt) }
    var minutesText by remember(rule.id) { mutableStateOf("") }
    var intervalText by remember(rule.id) { mutableStateOf(((rule.intervalMs ?: 0L) / 60_000L).takeIf { it > 0 }?.toString() ?: "") }
    var idleText by remember(rule.id) { mutableStateOf(((rule.thresholdMs ?: 0L) / 60_000L).takeIf { it > 0 }?.toString() ?: "") }
    var dailyAt by remember(rule.id) { mutableStateOf(rule.dailyAt.orEmpty()) }
    var quietStart by remember(rule.id) { mutableStateOf(rule.quietStart.orEmpty()) }
    var quietEnd by remember(rule.id) { mutableStateOf(rule.quietEnd.orEmpty()) }
    var maxText by remember(rule.id) { mutableStateOf(rule.maxPerDay.toString()) }
    var cooldownText by remember(rule.id) { mutableStateOf((rule.cooldownMs / 60_000L).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("改这条哨兵") },
        text = {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(30) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("名字") },
                    singleLine = true,
                )
                Text("图标", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SentinelIcons.choices.forEach { key ->
                        val selected = key == icon
                        Surface(
                            onClick = { icon = key },
                            shape = CircleShape,
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = sentinelIconVector(key),
                                    contentDescription = SentinelIcons.label(key),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
                Text("什么时候叫", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        SentinelType.ONCE to "一次",
                        SentinelType.INTERVAL to "每隔一会",
                        SentinelType.CHAT_IDLE to "她安静时",
                        SentinelType.DAILY to "每天",
                    ).forEach { (t, label) ->
                        FilterChip(
                            selected = type == t,
                            onClick = { type = t },
                            label = { Text(label) },
                        )
                    }
                }
                when (type) {
                    SentinelType.ONCE -> {
                        if (rule.dueAtMs != null) {
                            Text(
                                "现在是 ${SentinelEngine.nowText(rule.dueAtMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedTextField(
                            value = minutesText,
                            onValueChange = { minutesText = it.filter { c -> c.isDigit() }.take(5) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("改到多少分钟后（留空不改）") },
                            singleLine = true,
                        )
                    }
                    SentinelType.INTERVAL -> OutlinedTextField(
                        value = intervalText,
                        onValueChange = { intervalText = it.filter { c -> c.isDigit() }.take(5) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("每隔多少分钟") },
                        singleLine = true,
                    )
                    SentinelType.CHAT_IDLE -> OutlinedTextField(
                        value = idleText,
                        onValueChange = { idleText = it.filter { c -> c.isDigit() }.take(5) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("她安静多少分钟后") },
                        singleLine = true,
                    )
                    SentinelType.DAILY -> OutlinedTextField(
                        value = dailyAt,
                        onValueChange = { dailyAt = it.take(5) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("每天几点（HH:mm）") },
                        singleLine = true,
                    )
                }
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it.take(500) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("醒来说什么 / 做什么") },
                    minLines = 3,
                    maxLines = 6,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = quietStart,
                        onValueChange = { quietStart = it.take(5) },
                        modifier = Modifier.weight(1f),
                        label = { Text("免打扰开始") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = quietEnd,
                        onValueChange = { quietEnd = it.take(5) },
                        modifier = Modifier.weight(1f),
                        label = { Text("免打扰结束") },
                        singleLine = true,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxText,
                        onValueChange = { maxText = it.filter { c -> c.isDigit() }.take(2) },
                        modifier = Modifier.weight(1f),
                        label = { Text("每天最多几次") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = cooldownText,
                        onValueChange = { cooldownText = it.filter { c -> c.isDigit() }.take(4) },
                        modifier = Modifier.weight(1f),
                        label = { Text("两次之间隔几分钟") },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val now = System.currentTimeMillis()
                    val newMinutes = minutesText.toLongOrNull()
                    val updated = rule.copy(
                        name = name.trim().ifBlank { rule.name },
                        icon = icon,
                        type = type,
                        prompt = prompt.trim(),
                        dueAtMs = when {
                            type == SentinelType.ONCE && newMinutes != null -> now + newMinutes * 60_000L
                            else -> rule.dueAtMs
                        },
                        intervalMs = intervalText.toLongOrNull()?.times(60_000L) ?: rule.intervalMs,
                        thresholdMs = idleText.toLongOrNull()?.times(60_000L) ?: rule.thresholdMs,
                        dailyAt = dailyAt.trim().ifBlank { rule.dailyAt },
                        quietStart = quietStart.trim().ifBlank { null },
                        quietEnd = quietEnd.trim().ifBlank { null },
                        maxPerDay = maxText.toIntOrNull() ?: rule.maxPerDay,
                        cooldownMs = cooldownText.toLongOrNull()?.times(60_000L) ?: rule.cooldownMs,
                    )
                    onSave(updated)
                },
            ) { Text("保存") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDelete) {
                    Text("删掉", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

private fun ruleWhenText(rule: SentinelRule): String = when (rule.type) {
    SentinelType.DAILY -> "每天 ${rule.dailyAt.orEmpty()}"
    SentinelType.INTERVAL -> "每 ${(rule.intervalMs ?: 0) / 60_000} 分钟"
    SentinelType.CHAT_IDLE -> "她安静 ${(rule.thresholdMs ?: 0) / 60_000} 分钟后"
    SentinelType.ONCE -> rule.dueAtMs?.let { "在 ${SentinelEngine.nowText(it)}" } ?: "一次"
}

private fun sentinelIconVector(key: String): ImageVector = when (SentinelIcons.normalize(key)) {
    "moon" -> HugeIcons.Moon02
    "sun" -> HugeIcons.Sun01
    "star" -> HugeIcons.Sparkles
    "heart" -> HugeIcons.Favourite
    "clock" -> HugeIcons.Clock01
    "home" -> HugeIcons.Home01
    "zap" -> HugeIcons.Zap
    "idea" -> HugeIcons.Idea01
    "chat" -> HugeIcons.Message01
    "phone" -> HugeIcons.SmartPhone01
    "hand" -> HugeIcons.Touch01
    else -> HugeIcons.Notification01
}

private fun senseHint(reason: String): String = when (reason) {
    HeartbeatTriggers.UNLOCK -> "她解锁手机后，有机会叫先生一次"
    HeartbeatTriggers.BATTERY -> "她手机电量低的时候"
    HeartbeatTriggers.CHARGE -> "她把充电器插上时"
    HeartbeatTriggers.OPEN -> "她打开 Elowen 时"
    HeartbeatTriggers.TOUCH -> "她碰一下手机屏幕（默认关）"
    HeartbeatTriggers.INGRESS -> "外部口令：别的程序或快捷指令传来一件事"
    else -> ""
}
