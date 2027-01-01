package me.rerere.rikkahub.ui.pages.setting.components

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.chrisbanes.haze.HazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Message01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Zap
import me.rerere.rikkahub.data.followup.FollowUpItem
import me.rerere.rikkahub.data.followup.FollowUpPlanner
import me.rerere.rikkahub.data.followup.FollowUpScheduler
import me.rerere.rikkahub.data.followup.FollowUpStatus
import me.rerere.rikkahub.data.followup.FollowUpStore
import me.rerere.rikkahub.ui.pages.home.HomeSkin
import java.time.Instant
import java.time.ZoneId
import kotlin.uuid.Uuid

/**
 * 哨兵页的「主动跟进」：她聊到还没结果的事，或明确让之后问时，记进待续清单；
 * 到点先生只回原对话轻轻问一次，最多 3 次。默认关闭，手动试一次不受限制。
 */
@Composable
internal fun FollowUpCard(skin: HomeSkin, hazeState: HazeState, assistantId: Uuid) {
    val context = LocalContext.current
    var state by remember(assistantId) { mutableStateOf(FollowUpStore.load(context, assistantId)) }
    var confirmItem by remember { mutableStateOf<FollowUpItem?>(null) }

    fun refresh() {
        state = FollowUpStore.load(context, assistantId)
    }

    LaunchedEffect(context) {
        FollowUpScheduler.ensureScheduled(context, assistantId)
        refresh()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        FollowUpScheduler.ensureScheduled(context, assistantId)
        refresh()
    }

    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val todayKey = FollowUpPlanner.dayKey(now, zone)
    val pending = remember(state) { state.items.filter { it.status == FollowUpStatus.PENDING }.sortedBy { it.nextDueAt } }
    val shown = pending.take(6)
    val earliest = pending.firstOrNull()
    val triggeredToday = state.lastAutoDay == todayKey
    val statusText = when {
        !state.enabled -> "已关闭。打开后他才会按自己的时间回来；手动试一次仍然可用。"
        pending.isEmpty() -> "暂时没有要续上的事。聊天时他可以把还没结果的事记进来。"
        triggeredToday ->
            "今天已经回来跟进过一次了，下一次最早在 ${FollowUpPlanner.formatDateTime(earliest!!.nextDueAt, zone)}。"
        else ->
            "下一次最早在 ${FollowUpPlanner.formatDateTime(earliest!!.nextDueAt, zone)}，会避开你在聊天和静默时段。"
    }
    val statusBadge = when {
        !state.enabled -> "已关闭"
        pending.isEmpty() -> "空闲"
        triggeredToday -> "今天已跟进"
        else -> "已开启"
    }

    SentinelGlassCard(skin = skin, hazeState = hazeState) {
        SentinelGlassRow(
            skin = skin,
            icon = HugeIcons.Sparkles,
            title = "主动跟进",
            subtitle = "她聊到还没结果的事，或明确让你之后问时，你可以记进待续清单。到点只回原对话轻轻问一次，最多 3 次；自动每天最多 1 次，还会受上面的主动消息规则约束。默认关闭。",
            trailingContent = {
                SentinelGlassSwitch(
                    checked = state.enabled,
                    onCheckedChange = { checked ->
                        FollowUpStore.setEnabled(context, assistantId, checked)
                        FollowUpScheduler.reschedule(context, assistantId)
                        refresh()
                    },
                    skin = skin,
                )
            },
        )
        SentinelGlassDivider(skin)
        SentinelGlassRow(
            skin = skin,
            icon = HugeIcons.Clock01,
            title = "状态",
            subtitle = statusText,
            trailingContent = {
                SentinelStatusPill(
                    text = statusBadge,
                    skin = skin,
                    highlighted = state.enabled,
                )
            },
        )
        SentinelGlassDivider(skin)

        shown.forEach { entry ->
            val dueText = FollowUpPlanner.formatDateTime(entry.nextDueAt, zone)
            val support = buildString {
                append(entry.question.take(120))
                if (entry.question.length > 120) append('…')
                append('\n')
                append("下一次：").append(dueText)
                append(" · 已问过 ").append(entry.attempts)
                append(" 次，最多 ").append(FollowUpPlanner.MAX_ATTEMPTS).append(" 次")
                append(" · 点击标为完成")
                if (entry.lastError.isNotBlank()) {
                    append('\n')
                    append("上次：").append(entry.lastError)
                }
            }
            SentinelGlassRow(
                skin = skin,
                icon = HugeIcons.Message01,
                title = entry.title,
                subtitle = support,
                onClick = { confirmItem = entry },
                trailingContent = {
                    SentinelStatusPill(text = "完成", skin = skin)
                },
            )
            SentinelGlassDivider(skin)
        }

        if (pending.size > shown.size) {
            SentinelGlassRow(
                skin = skin,
                title = "还有 ${pending.size - shown.size} 条待续",
                subtitle = "先生可以在对话里用 follow_up_list 查看剩下的。",
            )
            SentinelGlassDivider(skin)
        }

        SentinelGlassRow(
            skin = skin,
            icon = HugeIcons.Zap,
            title = "现在跟进一次",
            subtitle = "不等定时，立刻回原会话问最早的一条待续；手动试一次不受开关、时间和间隔限制，也不会占用自动跟进的每日一次。",
            onClick = {
                val started = FollowUpScheduler.triggerNow(context, assistantId)
                Toast.makeText(
                    context,
                    if (started) "已经请先生现在回来跟进，稍等片刻看看原对话" else "现在没有待续的事",
                    Toast.LENGTH_LONG,
                ).show()
                refresh()
            },
            trailingContent = {
                SentinelStatusPill(text = "试一下", skin = skin, highlighted = true)
            },
        )
    }

    confirmItem?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmItem = null },
            title = { Text("把这件事标为完成？") },
            text = {
                Text("「${target.title.ifBlank { target.question.take(30) }}」会从待续清单里收起，先生之后不会再自动追问。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmItem = null
                        FollowUpStore.complete(context, assistantId, target.id, "她自己在设置里标为已完成")
                        FollowUpScheduler.reschedule(context, assistantId)
                        refresh()
                    },
                ) {
                    Text("标为完成")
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
