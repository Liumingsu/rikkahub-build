package me.rerere.rikkahub.ui.pages.presence

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import kotlin.uuid.Uuid
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.rikkahub.data.presence.PRESENCE_DEFAULT_MEETING_PROMPT
import me.rerere.rikkahub.data.presence.PresenceScheduler
import me.rerere.rikkahub.data.presence.PresenceSettings
import me.rerere.rikkahub.data.presence.PresenceStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.base64Encode
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTonalButton

/**
 * 想见你 / Presence 设置页。
 *
 * 上半是 44 的定时推送（每天 / 隔 N 小时 / 静了多久），下半是 50 的见面模式
 * （约见 / 起床 / 睡前 + 倒数 + 开场白）。所有通知都是本地的，不调模型。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresencePage() {
    val context = LocalContext.current
    val nav = LocalNavController.current
    val appSettings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var settings by remember(assistantId) { mutableStateOf(PresenceStore.load(context, assistantId)) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var picking by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf("") }
    var intervalHoursText by remember {
        mutableStateOf(((settings.intervalMinutes + 59) / 60).coerceAtLeast(1).toString())
    }
    var idleMinutesText by remember { mutableStateOf(settings.idleMinutes.toString()) }
    var meetingPromptText by remember { mutableStateOf(settings.meetingPrompt) }
    var wakePromptText by remember { mutableStateOf(settings.wakePrompt) }
    var sleepPromptText by remember { mutableStateOf(settings.sleepPrompt) }
    var notifEnabled by remember {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }

    fun commit(transform: (PresenceSettings) -> PresenceSettings) {
        settings = PresenceStore.update(context, assistantId) { transform(it) }
        PresenceScheduler.reschedule(context, assistantId)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notifEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        notice = if (granted || notifEnabled) "通知已开" else "还没给通知权限，去系统设置里打开"
    }

    fun requestOrOpenNotifications() {
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            notice = "去系统设置里把通知打开"
        }
    }

    // 进页面先把闹钟挂上（进程被杀过 / 手滑关过都不会丢）；顺便每秒刷新倒数和通知权限状态
    LaunchedEffect(assistantId) {
        settings = PresenceStore.load(context, assistantId)
        PresenceScheduler.reschedule(context, assistantId)
        while (true) {
            nowMs = System.currentTimeMillis()
            val enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
            if (enabled != notifEnabled) notifEnabled = enabled
            delay(1_000L)
        }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("想见你") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                AssistantScopeBar(
                    settings = appSettings,
                    selectedAssistantId = assistantId,
                    onSelectAssistant = { scopeState.value = it },
                )
            }
            // 通知权限
            item {
                CardGroup(title = { Text("通知") }) {
                    item(
                        onClick = { requestOrOpenNotifications() },
                        leadingContent = { Icon(HugeIcons.Pulse01, contentDescription = null) },
                        headlineContent = { Text(if (notifEnabled) "通知已开" else "通知没开，先去开一下") },
                        supportingContent = {
                            Text(
                                if (notifEnabled) "到点会用「心跳」渠道弹出提醒"
                                else "点这里开启，或去系统设置里打开通知"
                            )
                        },
                    )
                    if (!PresenceScheduler.exactAlarmAvailable(context)) {
                        item(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                            .setData(Uri.parse("package:${context.packageName}"))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            },
                            headlineContent = { Text("精确闹钟没开") },
                            supportingContent = { Text("点这里去开；不开的话，提醒可能晚几分钟") },
                        )
                    }
                }
            }

            // 44 总开关 + 试一下
            item {
                CardGroup(title = { Text("主动来找我") }) {
                    switchItem(
                        checked = settings.enabled,
                        onCheckedChange = { value -> commit { it.copy(enabled = value) } },
                        leadingContent = { Icon(HugeIcons.Pulse01, contentDescription = null) },
                        headlineContent = { Text("Presence 定时推送") },
                        supportingContent = {
                            Text(
                                if (settings.enabled) "会按下面的规则弹「他来找你」或「想你了」"
                                else "关着：不会按规则发通知"
                            )
                        },
                    )
                    item(
                        onClick = {
                            val ok = PresenceScheduler.fireTest(context, assistantId)
                            notifEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
                            notice = if (ok) "刚弹了一条，看通知栏" else "通知没发出去，先开通知权限（见上面）"
                        },
                        headlineContent = { Text("现在试一下") },
                        supportingContent = { Text(notice.ifBlank { "立刻弹一条，确认通知能出来" }) },
                    )
                }
            }

            // 44 的三条规则 + 免打扰
            item {
                CardGroup(title = { Text("什么时候来找我") }) {
                    switchItem(
                        checked = settings.dailyEnabled,
                        onCheckedChange = { value -> commit { it.copy(dailyEnabled = value) } },
                        leadingContent = { Icon(HugeIcons.Clock01, contentDescription = null) },
                        headlineContent = { Text("每天固定时间") },
                        supportingContent = { Text("每天 ${settings.dailyAt} 来找你") },
                    )
                    item(
                        onClick = { picking = "daily" },
                        headlineContent = { Text("固定时间") },
                        supportingContent = { Text("点一下改时间") },
                        trailingContent = { Text(settings.dailyAt) },
                    )
                    switchItem(
                        checked = settings.intervalEnabled,
                        onCheckedChange = { value ->
                            commit {
                                it.copy(
                                    intervalEnabled = value,
                                    intervalAnchorAt = if (value) System.currentTimeMillis() else it.intervalAnchorAt,
                                )
                            }
                        },
                        leadingContent = { Icon(HugeIcons.Clock01, contentDescription = null) },
                        headlineContent = { Text("隔多久来一次") },
                        supportingContent = { Text("每 ${settings.intervalMinutes / 60} 小时来一次") },
                    )
                    formItem(
                        headlineContent = { Text("间隔") },
                        supportingContent = { Text("填 1 到 24 之间的小时数") },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            MoonlightOutlinedTextField(
                                value = intervalHoursText,
                                onValueChange = { intervalHoursText = it.filter { c -> c.isDigit() }.take(2) },
                                modifier = Modifier.weight(1f),
                                label = { Text("小时") },
                                singleLine = true,
                            )
                            MoonlightTextButtonCompat(
                                onClick = {
                                    val hours = (intervalHoursText.toIntOrNull() ?: (settings.intervalMinutes / 60))
                                        .coerceIn(1, 24)
                                    intervalHoursText = hours.toString()
                                    commit { it.copy(intervalMinutes = hours * 60) }
                                },
                            ) { Text("保存") }
                        }
                    }
                    switchItem(
                        checked = settings.idleEnabled,
                        onCheckedChange = { value ->
                            commit {
                                it.copy(
                                    idleEnabled = value,
                                    idleAnchorAt = if (value) System.currentTimeMillis() else it.idleAnchorAt,
                                    idleNotifiedFor = if (value) 0L else it.idleNotifiedFor,
                                )
                            }
                        },
                        leadingContent = { Icon(HugeIcons.Clock01, contentDescription = null) },
                        headlineContent = { Text("多久没说话") },
                        supportingContent = { Text("安静 ${settings.idleMinutes} 分钟后提醒一次；你开口后重新计时") },
                    )
                    formItem(
                        headlineContent = { Text("安静阈值") },
                        supportingContent = { Text("填 15 到 1440 之间的分钟数") },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            MoonlightOutlinedTextField(
                                value = idleMinutesText,
                                onValueChange = { idleMinutesText = it.filter { c -> c.isDigit() }.take(4) },
                                modifier = Modifier.weight(1f),
                                label = { Text("分钟") },
                                singleLine = true,
                            )
                            MoonlightTextButtonCompat(
                                onClick = {
                                    val minutes = (idleMinutesText.toIntOrNull() ?: settings.idleMinutes)
                                        .coerceIn(15, 1440)
                                    idleMinutesText = minutes.toString()
                                    commit { it.copy(idleMinutes = minutes) }
                                },
                            ) { Text("保存") }
                        }
                    }
                    switchItem(
                        checked = settings.quietEnabled,
                        onCheckedChange = { value -> commit { it.copy(quietEnabled = value) } },
                        leadingContent = { Icon(HugeIcons.Clock01, contentDescription = null) },
                        headlineContent = { Text("免打扰时段") },
                        supportingContent = {
                            Text(
                                if (settings.quietStart == settings.quietEnd) {
                                    "起止一样 = 不启用免打扰"
                                } else {
                                    "${settings.quietStart} 到 ${settings.quietEnd} 之间不主动发通知；见面模式照常"
                                }
                            )
                        },
                    )
                    item(
                        onClick = { picking = "quietStart" },
                        headlineContent = { Text("免打扰开始") },
                        trailingContent = { Text(settings.quietStart) },
                    )
                    item(
                        onClick = { picking = "quietEnd" },
                        headlineContent = { Text("免打扰结束") },
                        trailingContent = { Text(settings.quietEnd) },
                    )
                }
            }

            // 50 见面模式
            item {
                val moment = PresenceStore.nextMeeting(settings, nowMs)
                val zone = ZoneId.systemDefault()
                CardGroup(title = { Text("想见你 · 见面模式") }) {
                    switchItem(
                        checked = settings.meetingModeEnabled,
                        onCheckedChange = { value -> commit { it.copy(meetingModeEnabled = value) } },
                        leadingContent = { Icon(HugeIcons.Calendar03, contentDescription = null) },
                        headlineContent = { Text("开启见面模式") },
                        supportingContent = { Text("约见、起床、睡前三件小事，到点叫你来见面") },
                    )
                    item(
                        headlineContent = {
                            Text(if (moment != null) "下一次：${moment.label}" else "还没有约好的见面")
                        },
                        supportingContent = {
                            if (moment != null) {
                                val zdt = Instant.ofEpochMilli(moment.atMs).atZone(zone)
                                val atText = PresenceStore.formatClock(zdt.hour * 60 + zdt.minute)
                                Text("$atText · 还有 ${PresenceStore.formatCountdown(moment.atMs - nowMs)}")
                            } else {
                                Text("打开下面的约见 / 起床 / 睡前，并选个时间")
                            }
                        },
                    )
                    switchItem(
                        checked = settings.meetingEnabled,
                        onCheckedChange = { value -> commit { it.copy(meetingEnabled = value) } },
                        headlineContent = { Text("约见时刻") },
                        supportingContent = { Text("每天 ${settings.meetingAt}") },
                    )
                    item(
                        onClick = { picking = "meeting" },
                        headlineContent = { Text("约见时间") },
                        trailingContent = { Text(settings.meetingAt) },
                    )
                    switchItem(
                        checked = settings.wakeEnabled,
                        onCheckedChange = { value -> commit { it.copy(wakeEnabled = value) } },
                        headlineContent = { Text("起床时刻") },
                        supportingContent = { Text("每天 ${settings.wakeAt}") },
                    )
                    item(
                        onClick = { picking = "wake" },
                        headlineContent = { Text("起床时间") },
                        trailingContent = { Text(settings.wakeAt) },
                    )
                    switchItem(
                        checked = settings.sleepEnabled,
                        onCheckedChange = { value -> commit { it.copy(sleepEnabled = value) } },
                        headlineContent = { Text("睡前时刻") },
                        supportingContent = { Text("每天 ${settings.sleepAt}") },
                    )
                    item(
                        onClick = { picking = "sleep" },
                        headlineContent = { Text("睡前时间") },
                        trailingContent = { Text(settings.sleepAt) },
                    )
                    formItem(
                        headlineContent = { Text("见面时的开场白") },
                        supportingContent = { Text("进对话时填进输入框，不自动发送；留空就用默认的") },
                    ) {
                        MoonlightOutlinedTextField(
                            value = meetingPromptText,
                            onValueChange = { meetingPromptText = it.take(200) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("约见开场白") },
                        )
                        MoonlightOutlinedTextField(
                            value = wakePromptText,
                            onValueChange = { wakePromptText = it.take(200) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("起床开场白") },
                        )
                        MoonlightOutlinedTextField(
                            value = sleepPromptText,
                            onValueChange = { sleepPromptText = it.take(200) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("睡前开场白") },
                        )
                        MoonlightTextButtonCompat(
                            onClick = {
                                commit {
                                    it.copy(
                                        meetingPrompt = meetingPromptText.trim().take(200),
                                        wakePrompt = wakePromptText.trim().take(200),
                                        sleepPrompt = sleepPromptText.trim().take(200),
                                    )
                                }
                            },
                        ) { Text("保存开场白") }
                    }
                }
            }

            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MoonlightTonalButton(
                        onClick = {
                            val prompt = settings.meetingPrompt.ifBlank { PRESENCE_DEFAULT_MEETING_PROMPT }
                            navigateToChatPage(nav, initText = prompt.base64Encode())
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("现在就进入见面") }
                    Text(
                        "会开一段新对话，把开场白填进输入框，你按发送才开始。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                Text(
                    "到点提醒都是本机发的，不联网、不调模型。点普通通知会回到最近的对话；" +
                        "点「见面」通知会开一段新对话并带上开场白。开机后会自动重新挂上提醒。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    picking?.let { target ->
        val initial = when (target) {
            "daily" -> settings.dailyAt
            "quietStart" -> settings.quietStart
            "quietEnd" -> settings.quietEnd
            "meeting" -> settings.meetingAt
            "wake" -> settings.wakeAt
            "sleep" -> settings.sleepAt
            else -> "12:00"
        }
        ClockPickerDialog(
            title = when (target) {
                "daily" -> "每天几点来找你"
                "quietStart" -> "免打扰开始"
                "quietEnd" -> "免打扰结束"
                "meeting" -> "约见时刻"
                "wake" -> "起床时刻"
                "sleep" -> "睡前时刻"
                else -> "选个时间"
            },
            initial = initial,
            onDismiss = { picking = null },
        ) { picked ->
            picking = null
            val minute = PresenceStore.parseClockMinutes(picked) ?: return@ClockPickerDialog
            val clock = PresenceStore.formatClock(minute)
            commit {
                when (target) {
                    "daily" -> it.copy(dailyAt = clock)
                    "quietStart" -> it.copy(quietStart = clock)
                    "quietEnd" -> it.copy(quietEnd = clock)
                    "meeting" -> it.copy(meetingAt = clock)
                    "wake" -> it.copy(wakeAt = clock)
                    "sleep" -> it.copy(sleepAt = clock)
                    else -> it
                }
            }
        }
    }
}

/**
 * 给主页 / 小手机页面贴的倒数小卡片：没开见面模式时什么都不显示。
 * 用法（HomePage 接入见报告）：PresenceCountdownCard(onClick = { nav.navigate(Screen.Presence) })
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresenceCountdownCard(
    modifier: Modifier = Modifier,
    assistantId: Uuid? = null,
    onClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val scopeId = assistantId ?: me.rerere.rikkahub.ui.context.LocalAssistantScopeId.current
    var settings by remember(scopeId) { mutableStateOf(PresenceStore.load(context, scopeId)) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }

    LaunchedEffect(scopeId) {
        while (true) {
            settings = PresenceStore.load(context, scopeId)
            nowMs = System.currentTimeMillis()
            delay(15_000L)
        }
    }

    val moment = PresenceStore.nextMeeting(settings, nowMs)
    if (moment != null) {
        val zdt = Instant.ofEpochMilli(moment.atMs).atZone(ZoneId.systemDefault())
        val atText = PresenceStore.formatClock(zdt.hour * 60 + zdt.minute)
        Card(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    HugeIcons.Calendar03,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "下一次见面 · ${moment.label}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "$atText · 还有 ${PresenceStore.formatCountdown(moment.atMs - nowMs)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClockPickerDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onPicked: (String) -> Unit,
) {
    val (hour, minute) = remember(initial) { clockPair(initial, "12:00") }
    key(initial) {
        val timeState = rememberTimePickerState(
            initialHour = hour,
            initialMinute = minute,
            is24Hour = true,
        )
        MoonlightAlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TimePicker(state = timeState)
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        onPicked(PresenceStore.formatClock(timeState.hour * 60 + timeState.minute))
                    },
                ) { Text("就这个时间") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = onDismiss) { Text("算了") }
            },
        )
    }
}

private fun clockPair(raw: String, fallback: String): Pair<Int, Int> {
    val minute = PresenceStore.parseClockMinutes(raw)
        ?: PresenceStore.parseClockMinutes(fallback)
        ?: (12 * 60)
    return (minute / 60) to (minute % 60)
}
