package me.rerere.rikkahub.ui.pages.setting.components

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.chrisbanes.haze.HazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Zap
import me.rerere.rikkahub.data.proactive.ProactiveLifePlanner
import me.rerere.rikkahub.data.proactive.ProactiveLifeScheduler
import me.rerere.rikkahub.data.proactive.ProactiveLifeStore
import me.rerere.rikkahub.ui.pages.home.HomeSkin
import kotlin.uuid.Uuid

/**
 * 哨兵页的「主动生活」：给先生一小段自己的时间，可以写日记、写信，或在她日记下留一句话。
 *
 * 默认关闭；手动「现在试一次」不受开关、时间窗和每日一次限制，也不会改自动记录。
 * 外观与首页共用同一份液态玻璃皮肤，业务逻辑仍全部走原来的 Store / Scheduler。
 */
@Composable
internal fun ProactiveLifeCard(skin: HomeSkin, hazeState: HazeState, assistantId: Uuid) {
    val context = LocalContext.current
    var status by remember(assistantId) { mutableStateOf(ProactiveLifeStore.status(context, assistantId)) }

    fun refresh(ensureSchedule: Boolean = false) {
        if (ensureSchedule) {
            ProactiveLifeScheduler.ensureScheduled(context, assistantId)
        }
        status = ProactiveLifeStore.status(context, assistantId)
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

    SentinelGlassCard(skin = skin, hazeState = hazeState) {
        SentinelGlassRow(
            skin = skin,
            icon = HugeIcons.Sparkles,
            title = "主动生活",
            subtitle = "每天最多一次，在 09:00–22:00 里随机醒来；可以写日记、写信，或在你日记下留一句话；没话说也可以不做。需要先生已开启花园工具。默认关闭。",
            trailingContent = {
                SentinelGlassSwitch(
                    checked = status.enabled,
                    onCheckedChange = { checked ->
                        ProactiveLifeScheduler.setEnabled(context, assistantId, checked)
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
                    highlighted = status.enabled,
                )
            },
        )
        SentinelGlassDivider(skin)
        SentinelGlassRow(
            skin = skin,
            icon = HugeIcons.Zap,
            title = "现在试一次",
            subtitle = "不用等定时，立刻给先生一次自己的时间；开关关着也能试，稍后看看花园或对话。手动试一次不会改动自动的每日记录和下一次时间。",
            onClick = {
                val started = ProactiveLifeScheduler.triggerNow(context, assistantId)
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
            trailingContent = {
                SentinelStatusPill(text = "试一下", skin = skin, highlighted = true)
            },
        )
    }
}
