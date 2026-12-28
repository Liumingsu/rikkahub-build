package me.rerere.rikkahub.ui.pages.setting.components

import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Zap
import me.rerere.rikkahub.data.followup.FollowUpItem
import me.rerere.rikkahub.data.followup.FollowUpPlanner
import me.rerere.rikkahub.data.followup.FollowUpScheduler
import me.rerere.rikkahub.data.followup.FollowUpStore
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.switchItem
import java.time.ZoneId

/**
 * 哨兵页的「主动跟进」卡片。
 *
 * 默认关闭；先生可以在聊天里把还没结果的事记进待续清单，也可以让她用消息菜单把一句话记下来。
 * 自动回来问每天最多一次、最多问三次；「现在跟进一次」不受开关、时间和间隔限制。
 */
@Composable
fun FollowUpCard() {
    val context = LocalContext.current
    var state by remember { mutableStateOf(FollowUpStore.load(context)) }
    var confirmItem by remember { mutableStateOf<FollowUpItem?>(null) }

    fun refresh() {
        state = FollowUpStore.load(context)
    }

    LaunchedEffect(context) {
        FollowUpScheduler.ensureScheduled(context)
        refresh()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        FollowUpScheduler.ensureScheduled(context)
        refresh()
    }

    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val todayKey = FollowUpPlanner.dayKey(now, zone)
    val pending = FollowUpPlanner.pending(state.items).sortedBy { it.nextDueAt }
    val shown = pending.take(6)
    val earliest = pending.firstOrNull()
    val triggeredToday = state.lastAutoDay == todayKey
    val statusText = when {
        !state.enabled -> "已关闭。打开后他才会按自己的时间回来；手动试一次仍然可用。"
        earliest == null -> "暂时没有要续上的事。聊天时他可以把还没结果的事记进来。"
        triggeredToday -> "今天已经回来跟进过一次了，下一次最早在 ${
            FollowUpPlanner.formatDateTime(earliest.nextDueAt, zone)
        }。"
        else -> "下一次最早在 ${
            FollowUpPlanner.formatDateTime(earliest.nextDueAt, zone)
        }，会避开你在聊天和静默时段。"
    }
    val badge = when {
        !state.enabled -> "已关闭"
        pending.isEmpty() -> "空闲"
        triggeredToday -> "今天已跟进"
        else -> "已开启"
    }

    CardGroup(title = { Text("主动跟进") }) {
        switchItem(
            checked = state.enabled,
            onCheckedChange = { checked ->
                FollowUpScheduler.setEnabled(context, checked)
                refresh()
            },
            leadingContent = {
                CardGroupIcon(
                    icon = HugeIcons.Sparkles,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            },
            headlineContent = { Text("让他之后回来跟进") },
            supportingContent = {
                Text(
                    "她聊到还没结果的事，或明确让你之后问时，你可以记进待续清单。到点只回原对话轻轻问一次，" +
                        "最多 3 次；自动每天最多 1 次，还会受上面的主动消息规则约束。默认关闭。"
                )
            },
        )
        item(
            headlineContent = { Text("状态") },
            supportingContent = { Text(statusText) },
            trailingContent = { CardGroupValue(text = badge) },
        )
        shown.forEach { entry ->
            val dueText = if (entry.nextDueAt > 0L) {
                FollowUpPlanner.formatDateTime(entry.nextDueAt, zone)
            } else {
                "还没排好"
            }
            val supporting = buildString {
                append(entry.question.take(120))
                if (entry.question.length > 120) append("…")
                append("\n下一次：$dueText · 已问过 ${entry.attempts} 次，最多 ${FollowUpPlanner.MAX_ATTEMPTS} 次 · 点击标为完成")
                if (entry.lastError.isNotBlank()) append("\n上次：${entry.lastError}")
            }
            item(
                onClick = { confirmItem = entry },
                headlineContent = { Text(entry.title) },
                supportingContent = { Text(supporting) },
                trailingContent = { CardGroupValue(text = "完成") },
            )
        }
        if (pending.size > shown.size) {
            item(
                headlineContent = { Text("还有 ${pending.size - shown.size} 条待续") },
                supportingContent = { Text("先生可以在对话里用 follow_up_list 查看剩下的。") },
            )
        }
        item(
            onClick = {
                val started = FollowUpScheduler.triggerNow(context)
                Toast.makeText(
                    context,
                    if (started) {
                        "已经请先生现在回来跟进，稍等片刻看看原对话"
                    } else {
                        "现在没有待续的事"
                    },
                    Toast.LENGTH_LONG,
                ).show()
                refresh()
            },
            leadingContent = {
                CardGroupIcon(
                    icon = HugeIcons.Zap,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            },
            headlineContent = { Text("现在跟进一次") },
            supportingContent = {
                Text(
                    "不等定时，立刻回原会话问最早的一条待续；手动试一次不受开关、时间和间隔限制，" +
                        "也不会占用自动跟进的每日一次。"
                )
            },
        )
    }

    confirmItem?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmItem = null },
            title = { Text("把这件事标为完成？") },
            text = { Text("「${target.title}」会从待续清单里结束，以后不会再自动回来问。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmItem = null
                        FollowUpStore.complete(context, target.id, "她自己在设置里标为已完成")
                        FollowUpScheduler.reschedule(context)
                        refresh()
                    }
                ) {
                    Text("完成")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmItem = null }) {
                    Text("再等等")
                }
            },
        )
    }
}
