package me.rerere.rikkahub.ui.pages.setting.components

import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import me.rerere.rikkahub.data.proactive.ProactiveLifePlanner
import me.rerere.rikkahub.data.proactive.ProactiveLifeScheduler
import me.rerere.rikkahub.data.proactive.ProactiveLifeStore
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.switchItem

/**
 * 哨兵页的「主动生活」卡片：给先生一小段自己的时间，可以写日记、写信，或在她日记下留一句话。
 *
 * 默认关闭；手动「现在试一次」不受开关、时间窗和每日一次限制，也不会改自动记录。
 */
@Composable
fun ProactiveLifeCard() {
    val context = LocalContext.current
    var status by remember { mutableStateOf(ProactiveLifeStore.status(context)) }

    fun refresh(ensureSchedule: Boolean = false) {
        if (ensureSchedule) {
            ProactiveLifeScheduler.ensureScheduled(context)
        }
        status = ProactiveLifeStore.status(context)
    }

    LaunchedEffect(context) {
        refresh(ensureSchedule = true)
    }
    // 从对话/花园切回来、或页面重新可见时，刷新今天是否已经触发过。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refresh(ensureSchedule = true)
    }

    val now = System.currentTimeMillis()
    val triggeredToday = status.lastTriggerDay == ProactiveLifePlanner.dayKey(now)
    val statusText = when {
        triggeredToday -> "今天已拥有过自己的时间"
        !status.enabled -> "已关闭"
        status.nextTriggerAt > 0L ->
            "下次大概 ${ProactiveLifePlanner.formatDateTime(status.nextTriggerAt)}"
        else -> "下次时间还没排好，稍后会自动补上"
    }
    val statusBadge = when {
        !status.enabled -> "已关闭"
        triggeredToday -> "今天已拥有"
        else -> "已开启"
    }

    CardGroup(title = { Text("主动生活") }) {
        switchItem(
            checked = status.enabled,
            onCheckedChange = { checked ->
                ProactiveLifeScheduler.setEnabled(context, checked)
                refresh()
            },
            leadingContent = {
                CardGroupIcon(
                    icon = HugeIcons.Sparkles,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            },
            headlineContent = { Text("给他自己的时间") },
            supportingContent = {
                Text(
                    "每天最多一次，在 09:00–22:00 里随机醒来；可以写日记、写信，或在你日记下留一句话；" +
                        "没话说也可以不做。需要先生已开启花园工具。默认关闭。"
                )
            },
        )
        item(
            headlineContent = { Text("状态") },
            supportingContent = { Text(statusText) },
            trailingContent = { CardGroupValue(text = statusBadge) },
        )
        item(
            onClick = {
                val started = ProactiveLifeScheduler.triggerNow(context)
                Toast.makeText(
                    context,
                    if (started) {
                        "已经给先生留了一点自己的时间，稍后看看花园或对话"
                    } else {
                        "还没找到最近的对话；先和先生说句话，稍后再试"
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
            headlineContent = { Text("现在试一次") },
            supportingContent = {
                Text(
                    "不用等定时，立刻给先生一次自己的时间；开关关着也能试，稍后看看花园或对话。" +
                        "手动试一次不会改动自动的每日记录和下一次时间。"
                )
            },
        )
    }
}
