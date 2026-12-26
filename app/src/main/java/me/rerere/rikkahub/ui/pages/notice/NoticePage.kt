package me.rerere.rikkahub.ui.pages.notice

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.rikkahub.data.notice.NoticeLimits
import me.rerere.rikkahub.data.notice.NoticeListenerService
import me.rerere.rikkahub.data.notice.NoticePrefs
import me.rerere.rikkahub.data.notice.NoticeStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.theme.CustomColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置 → 应用 → 日常 → 通知：通知监听处理（P0 #190）。
 *
 * 保留旧版的本地展示与清空；新增（全部保存在本机 `notice_state`，默认关闭）：
 * - 记录总开关（默认关，首次打开需确认）、一键暂停、保留时长（1h–7d）、按包名屏蔽；
 * - 清空并暂停、清空后旧通知不复活；
 * - 「本会话限时免问」开关与时长（默认关；关闭/暂停/改时长/清空/撤回授权即失效），供 get_notifications 的
 *   Tool.needsApproval 按会话判断；
 * - 记录里每条可一键屏蔽来源应用（按包名）。
 *
 * 本页不负责注册工具 / 系统权限声明：get_notifications 的注册接线见 handoff-notify-listen.md。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoticePage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // 本页本地变更 + 从系统授权页返回时自增，重新读取权限 / 开关 / 记录。
    var refreshTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick += 1
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var message by remember { mutableStateOf("") }
    var showEnableConfirm by remember { mutableStateOf(false) }
    var blockInput by remember { mutableStateOf("") }
    var posts by remember { mutableStateOf(NoticeStore.snapshot()) }

    LaunchedEffect(refreshTick) {
        NoticeStore.load(context)
        posts = NoticeStore.snapshot()
    }

    val listenerEnabled = remember(refreshTick) { NoticeListenerService.isEnabled(context) }
    val collecting = remember(refreshTick) { NoticePrefs.collectionEnabled(context) }
    val paused = remember(refreshTick) { NoticePrefs.paused(context) }
    val retentionHours = remember(refreshTick) { NoticePrefs.retentionHours(context) }
    val blocked = remember(refreshTick) { NoticePrefs.blockedPackages(context) }
    val bypassEnabled = remember(refreshTick) { NoticePrefs.sessionBypassEnabled(context) }
    val bypassMinutes = remember(refreshTick) { NoticePrefs.sessionBypassMinutes(context) }
    val activeGrants = remember(refreshTick) { NoticePrefs.activeGrants(context, System.currentTimeMillis()) }
    val clearedAt = remember(refreshTick) { NoticePrefs.clearedAt(context) }

    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    val clockFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val retentionScroll = rememberScrollState()
    val bypassScroll = rememberScrollState()

    if (showEnableConfirm) {
        AlertDialog(
            onDismissRequest = { showEnableConfirm = false },
            title = { Text("开启通知记录？") },
            text = {
                Text(
                    "打开后，小机会把其他应用弹出的通知（来源应用、标题、正文、时间）只保存在本机，用来回答你问的「刚才谁给我发消息了 / 今天有什么通知」这类问题。\n\n" +
                        "· 默认关闭；只在总开关打开且未暂停时采集，不联网、不外发，不自动回复或点击通知，也不删除或修改系统通知。\n" +
                        "· AI 要读取还要满足：在助手的「工具」里启用「通知监听」，并在系统「通知使用权」里允许小深；每次读取默认还会在聊天里弹审批，你点同意才返回。\n" +
                        "· 通知标题/正文是不可信外部文本；疑似验证码在保存前就会隐藏。保留时长、屏蔽应用、本会话限时免问可在本页设置；随时可以一键清空并暂停。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    NoticePrefs.setCollectionEnabled(context, true)
                    showEnableConfirm = false
                    message = if (NoticeListenerService.isEnabled(context)) {
                        "已打开通知记录；之后收到的通知会按保留时长保存在本机"
                    } else {
                        "已打开记录开关；还需要在上面授予系统通知使用权才会开始采集"
                    }
                    refreshTick += 1
                }) { Text("确认开启") }
            },
            dismissButton = {
                TextButton(onClick = { showEnableConfirm = false }) { Text("取消") }
            },
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("通知") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (message.isNotBlank()) {
                item {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // ---------- 系统权限 ----------
            item {
                CardGroup(title = { Text("系统权限") }) {
                    item(
                        onClick = {
                            NoticeListenerService.openSettings(context)
                            message = "授权回来之后，这页会自动跟着变"
                        },
                        leadingContent = { Icon(HugeIcons.Notification01, contentDescription = null) },
                        headlineContent = {
                            Text(if (listenerEnabled) "系统通知使用权已允许" else "还没给系统通知使用权")
                        },
                        supportingContent = {
                            Text(
                                if (listenerEnabled) {
                                    "点一下可以去系统设置里关掉；关掉后这里会显示未授权，读取通知也会失败。"
                                } else {
                                    "点一下去系统设置里允许小深读取通知。没授权时，下面即使打开了记录开关也不会采集，AI 也读不到。"
                                }
                            )
                        },
                    )
                }
            }

            // ---------- 采集与保留 ----------
            item {
                CardGroup(title = { Text("采集与保留") }) {
                    switchItem(
                        checked = collecting,
                        onCheckedChange = { on ->
                            if (on) {
                                showEnableConfirm = true
                            } else {
                                NoticePrefs.setCollectionEnabled(context, false)
                                message = "已关闭通知记录：不再采集，读取通知也会被拒绝；已有记录保留到过期或你清空。"
                                refreshTick += 1
                            }
                        },
                        headlineContent = { Text("记录收到的通知（默认关闭）") },
                        supportingContent = {
                            Text(
                                "默认不采集、不写盘、不外发。打开后只在本机保存其他应用的通知（来源应用、标题、正文、时间），" +
                                    "用于本地展示和 get_notifications 读取；需要系统通知使用权，且助手工具里也要启用「通知监听」。"
                            )
                        },
                    )

                    if (collecting) {
                        switchItem(
                            checked = paused,
                            onCheckedChange = { pause ->
                                NoticePrefs.setPaused(context, pause)
                                message = if (pause) {
                                    "已暂停监听：不再采集新通知，读取通知也会被拒绝；已有记录保留"
                                } else {
                                    "已恢复监听：之后的新通知会继续采集"
                                }
                                refreshTick += 1
                            },
                            headlineContent = { Text(if (paused) "已暂停监听（点右侧恢复）" else "暂停监听") },
                            supportingContent = {
                                Text("一键暂停：暂停期间不采集新通知，get_notifications 也会返回 paused 不返回内容；已有记录保留，可在下面一键清空。")
                            },
                        )
                    }

                    formItem(
                        headlineContent = { Text("保留多久") },
                        supportingContent = {
                            Text(
                                "超时记录会在保存/读取/修改设置时自动清掉；最多同时保留 ${NoticeLimits.MAX_STORED} 条。" +
                                    "当前：${NoticeLimits.RETENTION_OPTIONS.firstOrNull { it.first == retentionHours }?.second ?: "$retentionHours 小时"}。"
                            )
                        },
                    ) {
                        Row(
                            modifier = Modifier.horizontalScroll(retentionScroll),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            NoticeLimits.RETENTION_OPTIONS.forEach { (hours, label) ->
                                FilterChip(
                                    selected = retentionHours == hours,
                                    onClick = {
                                        if (hours != retentionHours) {
                                            NoticePrefs.setRetentionHours(context, hours)
                                            NoticeStore.applyPolicy(context)
                                            message = "保留时长已改为 $label；更早的记录已清掉"
                                            refreshTick += 1
                                        }
                                    },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }

                    formItem(
                        headlineContent = { Text("按包名屏蔽应用") },
                        supportingContent = {
                            Text(
                                "被屏蔽的应用不采集、不显示，已存的记录会被清掉；取消屏蔽只恢复之后收到的通知。" +
                                    "不确定包名的话，可以直接点下面某条记录右侧的「屏蔽」。"
                            )
                        },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = blockInput,
                                onValueChange = { blockInput = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                label = { Text("包名，如 com.tencent.mm") },
                            )
                            TextButton(
                                onClick = {
                                    val candidate = blockInput.trim()
                                    when {
                                        candidate.isEmpty() -> message = "先填要屏蔽的应用包名"
                                        candidate.any { it.isWhitespace() } ->
                                            message = "包名里不能有空格；只填包名，如 com.tencent.mm"
                                        NoticePrefs.addBlockedPackage(context, candidate) -> {
                                            blockInput = ""
                                            NoticeStore.applyPolicy(context)
                                            message = "已屏蔽 ${candidate.lowercase()}；它的记录已清掉，之后也不再采集"
                                            refreshTick += 1
                                        }
                                        else -> message = "${candidate.lowercase()} 已经在屏蔽列表里了"
                                    }
                                },
                            ) { Text("屏蔽") }
                        }
                        if (blocked.isEmpty()) {
                            Text(
                                "当前没有屏蔽任何应用",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            blocked.sorted().forEach { pkg ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        pkg,
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    TextButton(onClick = {
                                        NoticePrefs.removeBlockedPackage(context, pkg)
                                        message = "已取消屏蔽 $pkg；只恢复之后收到的通知"
                                        refreshTick += 1
                                    }) { Text("取消屏蔽") }
                                }
                            }
                        }
                    }
                }
            }

            // ---------- AI 读取审批 ----------
            item {
                CardGroup(title = { Text("AI 读取（get_notifications）") }) {
                    switchItem(
                        checked = bypassEnabled,
                        onCheckedChange = { on ->
                            NoticePrefs.setSessionBypassEnabled(context, on)
                            message = if (on) {
                                "已开启本会话限时免问：你在聊天里点一次同意后，当前会话在 $bypassMinutes 分钟内再次读取不再逐次弹审批"
                            } else {
                                "已关闭本会话限时免问；所有免问授权已撤销，之后每次读取都会重新弹审批"
                            }
                            refreshTick += 1
                        },
                        headlineContent = { Text("本会话限时免问（默认关闭）") },
                        supportingContent = {
                            Text(
                                "打开后，你在聊天审批里点一次「同意」，当前会话在所选时长内再次调用 get_notifications 不再逐次弹审批；其他会话仍需单独同意。" +
                                    "关闭采集 / 暂停 / 关闭免问 / 修改时长 / 清空记录 / 系统撤回通知使用权后立即失效。" +
                                    when {
                                        !collecting -> "\n当前记录总开关未打开，免问暂不生效。"
                                        !listenerEnabled -> "\n当前缺少系统通知使用权，免问暂不生效。"
                                        activeGrants.isEmpty() -> "\n当前没有生效中的会话免问授权。"
                                        else -> "\n当前有 ${activeGrants.size} 个会话处于免问期，最近到期 ${clockFmt.format(Date(activeGrants.values.maxOrNull() ?: 0L))}。"
                                    }
                            )
                        },
                    )

                    if (bypassEnabled) {
                        formItem(
                            headlineContent = { Text("免问时长") },
                            supportingContent = { Text("修改时长会撤销已发出的授权；新时长只对之后的同意生效。") },
                        ) {
                            Row(
                                modifier = Modifier.horizontalScroll(bypassScroll),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                NoticeLimits.BYPASS_MINUTE_OPTIONS.forEach { minutes ->
                                    FilterChip(
                                        selected = bypassMinutes == minutes,
                                        onClick = {
                                            if (minutes != bypassMinutes) {
                                                NoticePrefs.setSessionBypassMinutes(context, minutes)
                                                message = "免问时长已改为 $minutes 分钟；之前的授权已撤销"
                                                refreshTick += 1
                                            }
                                        },
                                        label = { Text("$minutes 分钟") },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ---------- 本地记录（保留旧展示） ----------
            if (posts.isEmpty()) {
                item {
                    CardGroup {
                        item(
                            headlineContent = { Text(if (clearedAt > 0L) "记录已被清空" else "还没有记录") },
                            supportingContent = {
                                Text(
                                    when {
                                        clearedAt > 0L ->
                                            "上次清空：${fmt.format(Date(clearedAt))}。清空之后收到的新通知才会显示在这里；清空前的旧通知不会回来。"
                                        !collecting ->
                                            "通知记录总开关未打开（默认关闭）：不会采集，也不会写入磁盘。"
                                        paused ->
                                            "已暂停监听：不会采集新通知。恢复监听后，新收到的通知会留在这里。"
                                        !listenerEnabled ->
                                            "已打开记录开关，但系统通知使用权还没授予：授予后才会开始采集。"
                                        else ->
                                            "别的应用弹的通知会留在这里；保留 $retentionHours 小时，最多 ${NoticeLimits.MAX_STORED} 条。"
                                    }
                                )
                            },
                        )
                    }
                }
            } else {
                item {
                    CardGroup(
                        title = {
                            Text(
                                "最近 ${posts.size} 条" +
                                    if (posts.size > 60) "（本页显示最新 60 条）" else ""
                            )
                        },
                    ) {
                        posts.take(60).forEach { post ->
                            item(
                                leadingContent = {
                                    Icon(HugeIcons.Notification01, contentDescription = null)
                                },
                                headlineContent = {
                                    Text(post.title.ifBlank { post.appLabel } + if (post.titleTruncated) "…" else "")
                                },
                                supportingContent = {
                                    Text(
                                        buildString {
                                            append(post.appLabel)
                                            if (post.packageName.isNotBlank()) {
                                                append("（").append(post.packageName).append("）")
                                            }
                                            append(" · ")
                                            append(fmt.format(Date(post.at)))
                                            if (post.codeRedacted) append(" · 含疑似验证码，已隐藏")
                                            if (post.text.isNotBlank()) {
                                                append("\n")
                                                append(post.text)
                                                if (post.truncated) append("…（已截断）")
                                            }
                                        }
                                    )
                                },
                                trailingContent = {
                                    TextButton(onClick = {
                                        if (NoticePrefs.addBlockedPackage(context, post.packageName)) {
                                            NoticeStore.applyPolicy(context)
                                            message = "已屏蔽 ${post.appLabel.ifBlank { post.packageName }}；它的记录已清掉，之后也不再采集"
                                            refreshTick += 1
                                        } else {
                                            message = "这个应用已经在屏蔽列表里了"
                                        }
                                    }) { Text("屏蔽") }
                                },
                            )
                        }
                    }
                }
            }

            // ---------- 清空（保留旧能力 + 一键暂停） ----------
            item {
                CardGroup {
                    item(
                        onClick = {
                            NoticeStore.clear(context)
                            NoticePrefs.setPaused(context, true)
                            posts = emptyList()
                            message = if (NoticePrefs.collectionEnabled(context)) {
                                "已清空并暂停监听；要恢复采集请重新打开上面的「暂停监听」"
                            } else {
                                "已清空并记下清空时间；总开关未打开，之后打开记录时会重新开始采集"
                            }
                            refreshTick += 1
                        },
                        leadingContent = { Icon(HugeIcons.Delete01, contentDescription = null) },
                        headlineContent = { Text("全部清掉并暂停监听") },
                        supportingContent = {
                            Text(
                                "删除本机全部通知记录并记下清空时间，同时撤销所有会话免问授权；之后读取通知只会返回空，不会返回清空前的旧通知。"
                            )
                        },
                    )
                }
            }
        }
    }
}
