package me.rerere.rikkahub.ui.pages.notify

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import me.rerere.rikkahub.data.notify.NotifyUserAuditEntry
import me.rerere.rikkahub.data.notify.NotifyUserLimits
import me.rerere.rikkahub.data.notify.NotifyUserNotifier
import me.rerere.rikkahub.data.notify.NotifyUserPermission
import me.rerere.rikkahub.data.notify.NotifyUserPrefs
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置 → 应用 → 主动通知：总开关（默认关，首次打开需确认）、通知权限状态与授权入口、
 * 宿主硬限制说明、待发提醒列表（可取消）与发送审计记录（只存本地，可清空）。
 *
 * 这个页面只管「AI 按用户明确要求发来的自定义本地通知」；不改也不复用「通知」页（消息通知读取）的逻辑。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotifyUserPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // 任何本地变更或从系统设置返回后自增，重新读取开关 / 权限 / 待发 / 审计状态。
    var refreshTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 只有用户点「允许通知」才申请（Android 13+ 的 POST_NOTIFICATIONS）；进入页面不主动弹权限框。
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshTick++ }

    var showEnableConfirm by remember { mutableStateOf(false) }

    val masterEnabled = remember(refreshTick) { NotifyUserPrefs.masterEnabled(context) }
    val permission = remember(refreshTick) { NotifyUserNotifier.permissionState(context) }
    val pending = remember(refreshTick) { NotifyUserPrefs.pending(context) }
    val audit = remember(refreshTick) { NotifyUserPrefs.audit(context) }

    if (showEnableConfirm) {
        AlertDialog(
            onDismissRequest = { showEnableConfirm = false },
            title = { Text("确认打开主动通知？") },
            text = {
                Text(
                    "打开后，只有你在助手工具里启用「主动通知」、并且你在对话里明确要求发通知/提醒，或你们事先约定了触发条件时，它才会发一条本地通知或定时提醒；每次调用还会先在聊天里弹出原生工具审批，你点同意后才会执行。\n\n" +
                        "它不会自动发消息、不会读验证码、不会联网；静默时段（23:00–07:00）、勿扰、应用在前台或缺少权限时不会弹系统通知，只会在聊天里轻提示或明确失败。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    NotifyUserPrefs.setMasterEnabled(context, true)
                    showEnableConfirm = false
                    refreshTick++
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
                title = { Text("主动通知") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                CardGroup(title = { Text("总开关（默认关闭）") }) {
                    item(
                        headlineContent = { Text("允许 AI 按我的明确要求发本地通知 / 提醒") },
                        supportingContent = {
                            Text(
                                "默认关闭。关闭时工具即使被调用也不会发任何东西，只记一条审计（拒绝原因：总开关未开）。\n" +
                                    "还需要当前助手在「工具」里启用「主动通知」；权限、静默时段、频率与去重等硬限制由宿主检查，模型改不了。"
                            )
                        },
                        trailingContent = {
                            Switch(
                                checked = masterEnabled,
                                onCheckedChange = { on ->
                                    if (on) {
                                        showEnableConfirm = true
                                    } else {
                                        NotifyUserPrefs.setMasterEnabled(context, false)
                                        refreshTick++
                                    }
                                },
                            )
                        },
                    )
                }
            }

            item {
                CardGroup(title = { Text("通知权限") }) {
                    when (permission) {
                        NotifyUserPermission.GRANTED -> item(
                            headlineContent = { Text("已允许发送系统通知") },
                            supportingContent = {
                                Text("Android 13 及以上需要 POST_NOTIFICATIONS；当前系统通知可用。若之后在系统设置里关闭，这里会显示失败原因且不弹通知。")
                            },
                        )

                        NotifyUserPermission.RUNTIME_DENIED -> item(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= 33) {
                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            headlineContent = {
                                Text("缺少通知权限 · 点此允许", color = MaterialTheme.colorScheme.error)
                            },
                            supportingContent = {
                                Text(
                                    "Android 13 及以上必须授予 POST_NOTIFICATIONS，否则通知发不出去（不会伪造权限，也不会假装发送成功）。\n" +
                                        "点这一项会弹出系统授权框；如果之前选了「不再询问」，请到系统应用通知设置里手动开启。"
                                )
                            },
                        )

                        NotifyUserPermission.SYSTEM_DISABLED -> item(
                            onClick = { openAppNotificationSettings(context) },
                            headlineContent = {
                                Text("系统通知被关闭 · 点此去系统设置", color = MaterialTheme.colorScheme.error)
                            },
                            supportingContent = {
                                Text("系统设置里 Elowen 的通知总开关关着，或该渠道被关闭；到系统应用通知设置里开启后再回来试。点这一项会打开系统设置页。")
                            },
                        )
                    }
                }
            }

            item {
                CardGroup(title = { Text("发送规则（宿主硬限制）") }) {
                    item(
                        headlineContent = { Text("内容与时间") },
                        supportingContent = {
                            Text(
                                "标题 1–${NotifyUserLimits.MAX_TITLE_CHARS} 字、正文 1–${NotifyUserLimits.MAX_BODY_CHARS} 字；可延迟 1–${NotifyUserLimits.MAX_DELAY_SECONDS} 秒（24 小时内）提醒，0 或不填为立即。\n" +
                                    "普通消息用默认重要级别渠道，提醒用单独的提醒渠道；两者都不会全屏强弹，也不会设置全屏 Intent。"
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("限流、去重与每日上限") },
                        supportingContent = {
                            Text(
                                "全局：${NotifyUserLimits.MIN_INTERVAL_SECONDS} 秒内最多 1 条；\n" +
                                    "同一助手：${NotifyUserLimits.DEDUPE_WINDOW_SECONDS / 60} 分钟内相同内容视为重复，不重复发；\n" +
                                    "同一助手：每天最多 ${NotifyUserLimits.MAX_PER_ASSISTANT_PER_DAY} 条（本地自然日，跨天重置）。\n" +
                                    "被限流、去重、静默、勿扰、缺权限拒绝的都不会弹，但会留下审计记录并告诉模型原因，不一定要模型重试。"
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("应用在前台 / 静默时段 / 勿扰") },
                        supportingContent = {
                            Text(
                                "应用在前台：不弹系统通知，改为聊天内轻提示（提示里带标题与正文），但仍计入配额并留审计。\n" +
                                    "静默时段：本地时间 23:00–07:00（含 23:00，不含 07:00），不弹系统通知，只尝试聊天内轻提示。\n" +
                                    "系统勿扰（仅闹钟 / 仅优先 / 无打扰）：不弹系统通知，只尝试聊天内轻提示。\n" +
                                    "到点的延迟提醒会重新走完整检查；若当时被静默/勿扰/权限/限流拦下，不会强行弹出，也不会自动重试。"
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("覆盖、取消与隔离") },
                        supportingContent = {
                            Text(
                                "同一助手 + 同一会话：新通知覆盖旧通知（同一个通知槽位，不会堆叠），新的待发提醒替换旧的待发提醒。\n" +
                                    "不同会话 / 不同助手各有独立槽位，互不覆盖。\n" +
                                    "每次调用还须你在聊天里通过原生工具审批（needsApproval）；不点同意不会进入执行，总开关关闭时即使审批通过也只会记一条拒绝审计。\n" +
                                    "通知使用独立 tag「${NotifyUserLimits.NOTIFICATION_TAG}」和 ${NotifyUserLimits.NOTIFICATION_ID_BASE}–${NotifyUserLimits.NOTIFICATION_ID_BASE + NotifyUserLimits.NOTIFICATION_ID_SPAN - 1} 的 id 段，不会覆盖聊天、待办、哨兵、未来指令等已有通知。\n" +
                                    "点击通知会回到对应的会话；这里只负责发送，不读取验证码、不自动发消息、不联网，也不改「通知」页（190）的读取逻辑。"
                            )
                        },
                    )
                }
            }

            item {
                CardGroup(title = { Text("待发提醒（${pending.size}）") }) {
                    if (pending.isEmpty()) {
                        item(
                            headlineContent = { Text("没有待发提醒") },
                            supportingContent = { Text("模型按你的明确要求安排延迟提醒后会出现在这里，到点前可以取消。") },
                        )
                    } else {
                        pending.forEach { pendingItem ->
                            item(
                                headlineContent = { Text(pendingItem.title) },
                                supportingContent = {
                                    Text(
                                        "${formatEpoch(pendingItem.fireAtMillis)} 提醒 · ${priorityLabel(pendingItem.priority)}\n" +
                                            "正文：${pendingItem.body}\n" +
                                            "安排于 ${formatEpoch(pendingItem.scheduledAtMillis)}；到点时仍会检查前台、静默时段、勿扰、权限、限流与去重。"
                                    )
                                },
                                trailingContent = {
                                    TextButton(onClick = {
                                        NotifyUserNotifier.cancelPending(context, pendingItem.assistantId, pendingItem.conversationId)
                                        refreshTick++
                                    }) { Text("取消") }
                                },
                            )
                        }
                    }
                }
            }

            item {
                CardGroup(title = { Text("审计记录（最近 ${NotifyUserLimits.MAX_AUDIT_ENTRIES} 条，只存本地）") }) {
                    if (audit.isEmpty()) {
                        item(
                            headlineContent = { Text("还没有发送记录") },
                            supportingContent = { Text("每次成功发送、定时、取消、拒绝、限流、静默或失败都会记在这里，方便回看模型有没有乱发通知。") },
                        )
                    } else {
                        audit.forEach { entry ->
                            item(
                                headlineContent = {
                                    Text("${auditOutcomeLabel(entry.outcome)} · ${entry.title.ifBlank { "（无标题）" }}")
                                },
                                supportingContent = { Text(auditSupporting(entry)) },
                            )
                        }
                    }
                    item(
                        onClick = {
                            NotifyUserPrefs.clearAudit(context)
                            refreshTick++
                        },
                        headlineContent = { Text("清空发送记录") },
                        supportingContent = { Text("只清空上面的审计记录；不会改变总开关、待发提醒或配额（限流/每日上限仍生效）。") },
                    )
                }
            }
        }
    }
}

private fun openAppNotificationSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= 26) {
        Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(android.net.Uri.parse("package:${context.packageName}"))
    }
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun formatEpoch(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

private fun priorityLabel(wire: String): String = when (wire) {
    "reminder" -> "提醒"
    else -> "普通"
}

private fun auditSupporting(entry: NotifyUserAuditEntry): String = buildString {
    append(formatEpoch(entry.at))
    append(" · ").append(priorityLabel(entry.priority))
    if (entry.bodyPreview.isNotBlank()) append("\n正文：").append(entry.bodyPreview)
    if (entry.detail.isNotBlank()) append("\n").append(entry.detail)
    entry.notificationId?.let { append("\n通知 id：").append(it) }
    if (entry.conversationId.isNotBlank()) append("\n会话：").append(entry.conversationId.take(8))
}

private fun auditOutcomeLabel(outcome: String): String = when (outcome) {
    "sent" -> "已发系统通知"
    "in_app" -> "聊天内轻提示"
    "scheduled" -> "已安排定时提醒"
    "cancelled" -> "已取消待发"
    "invalid" -> "拒绝：参数不合法"
    "rejected" -> "拒绝：未获批准"
    "master_disabled" -> "拒绝：总开关未开"
    "permission_required" -> "失败：缺通知权限"
    "notifications_disabled" -> "失败：系统通知关闭"
    "rate_limited" -> "限流：发得太快"
    "daily_limit" -> "限流：今日达上限"
    "duplicate" -> "去重：重复内容"
    "quiet_hours" -> "未弹：静默时段"
    "dnd" -> "未弹：勿扰模式"
    "failed" -> "失败：系统拒绝或调度失败"
    else -> outcome
}
