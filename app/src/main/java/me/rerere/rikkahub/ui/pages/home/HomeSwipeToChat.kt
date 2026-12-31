package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * 主页向左滑（RTL 下方向相反）进入对话，阈值与聊天页概览手势保持一致：
 * 松手时速度超过 400dp/s，或累计位移超过自身宽度的 20%。
 *
 * 只在朝对话的方向上消费触摸：反方向（向右，LTR）不接管，留给 ModalNavigationDrawer 拉出侧边抽屉。
 * 过横向 touch slop 后改在 Initial 阶段先消费，避免纵向滚网格或斜着拖时两处同时响应；
 * 长按拖组件（detectDragGesturesAfterLongPress）在移动时先消费事件，会取消这里的 slop 检测，互不抢手势。
 */
@Composable
internal fun Modifier.homeSwipeToChat(
    enabled: Boolean,
    onSwipeToChat: () -> Unit,
): Modifier {
    val currentEnabled = rememberUpdatedState(enabled)
    val currentOnSwipeToChat = rememberUpdatedState(onSwipeToChat)
    val layoutDirection = LocalLayoutDirection.current
    return pointerInput(layoutDirection) {
        // 手指往左（LTR）是进入对话的方向
        val sign = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
        val flingThreshold = 400.dp.toPx()
        val enterDistanceFraction = 0.2f

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!currentEnabled.value) return@awaitEachGesture

            var slop = 0f
            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                val towardsChat = -over * sign > 0f
                if (towardsChat) {
                    change.consume()
                    slop = over
                }
            } ?: return@awaitEachGesture

            val width = size.width.toFloat().coerceAtLeast(1f)
            val tracker = VelocityTracker()
            tracker.addPointerInputChange(drag)

            var distance = -slop * sign
            var completed = false
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes
                    .firstOrNull { it.id == drag.id } ?: break
                tracker.addPointerInputChange(change)
                if (change.changedToUpIgnoreConsumed()) {
                    completed = true
                    break
                }
                distance += -change.positionChangeIgnoreConsumed().x * sign
                change.consume()
            }

            // 正值表示朝对话方向
            val velocity = -tracker.calculateVelocity().x * sign
            if (completed && (velocity > flingThreshold || distance > width * enterDistanceFraction)) {
                currentOnSwipeToChat.value()
            }
        }
    }
}
