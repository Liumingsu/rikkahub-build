package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FavouriteCircle
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.R
import me.rerere.ui.components.Tooltip
import kotlin.uuid.Uuid

/**
 * 消息多选（用于导出）的状态。放在外面是为了让顶栏菜单也能直接进入多选。
 */
@Stable
class ChatSelectionState {
    var selecting by mutableStateOf(false)
    val selectedItems = mutableStateListOf<Uuid>()
    private var anchorId: Uuid? = null

    fun start(ids: List<Uuid>) {
        selectedItems.clear()
        selectedItems.addAll(ids)
        anchorId = ids.firstOrNull()
        selecting = true
    }

    fun cancel() {
        selecting = false
        selectedItems.clear()
        anchorId = null
    }

    fun isAllSelected(ids: List<Uuid>): Boolean =
        selectedItems.isNotEmpty() && ids.all { it in selectedItems }

    // 全部选中时清空，否则补齐成全选
    fun toggleAll(ids: List<Uuid>) {
        val allSelected = isAllSelected(ids)
        selectedItems.clear()
        if (!allSelected) {
            selectedItems.addAll(ids)
        }
        anchorId = if (allSelected) null else ids.firstOrNull()
    }

    /**
     * 微信式区间连选：第一次点只选该条并立锚点；之后点另一条，把锚点到目标之间
     * 的消息整段并入已选；再次点锚点则取消它并清锚点。已选中的非锚点条目被点按时
     * 单独取消，避免全选进入后无法逐条排除。
     * 返回本次是否发生了区间选择（用于让调用方给出触感/提示）。
     */
    fun toggleRange(id: Uuid, orderedIds: List<Uuid>): Boolean {
        if (id !in orderedIds) return false
        val anchor = anchorId
        if (anchor == null || anchor !in orderedIds) {
            if (id in selectedItems) selectedItems.remove(id) else selectedItems.add(id)
            anchorId = if (id in selectedItems) id else null
            return false
        }
        if (anchor == id) {
            selectedItems.remove(id)
            anchorId = null
            return false
        }
        if (id in selectedItems) {
            selectedItems.remove(id)
            return false
        }
        val from = orderedIds.indexOf(anchor)
        val to = orderedIds.indexOf(id)
        val range = if (from <= to) orderedIds.subList(from, to + 1) else orderedIds.subList(to, from + 1)
        range.forEach { item -> if (item !in selectedItems) selectedItems.add(item) }
        return true
    }

    /** 当前选择按会话顺序排列；导出与引用都以此为准。 */
    fun orderedSelection(orderedIds: List<Uuid>): List<Uuid> =
        orderedIds.filter { it in selectedItems }
}

@Composable
fun rememberChatSelectionState(): ChatSelectionState = remember { ChatSelectionState() }

/**
 * 多选时浮在底部的工具栏：取消、全选/取消全选、确认。
 */
@Composable
internal fun ChatSelectionToolbar(
    state: ChatSelectionState,
    allIds: List<Uuid>,
    onConfirm: () -> Unit,
    onQuote: (() -> Unit)? = null,
    onCopy: (() -> Unit)? = null,
    onFavorite: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = state.selecting,
        modifier = modifier,
        enter = slideInVertically(
            initialOffsetY = { it * 2 },
        ),
        exit = slideOutVertically(
            targetOffsetY = { it * 2 },
        ),
    ) {
        HorizontalFloatingToolbar(
            expanded = true,
        ) {
            Tooltip(
                tooltip = {
                    Text(stringResource(R.string.chat_page_clear_selection))
                }
            ) {
                IconButton(onClick = { state.cancel() }) {
                    Icon(HugeIcons.Cancel01, null)
                }
            }
            // 图标看不出是全选，直接写文字；全部选中时变成取消全选
            TextButton(onClick = { state.toggleAll(allIds) }) {
                Text(
                    stringResource(
                        if (state.isAllSelected(allIds)) R.string.chat_page_deselect_all
                        else R.string.chat_page_select_all
                    )
                )
            }
            if (onQuote != null) {
                TextButton(
                    onClick = onQuote,
                    enabled = state.selectedItems.isNotEmpty(),
                ) {
                    Text("引用${if (state.selectedItems.isEmpty()) "" else " ${state.selectedItems.size}"}")
                }
            }
            // 批量复制、收藏、删除收进溢出菜单：窄屏上不把原有的取消/全选/引用/确认挤出工具栏。
            val hasBatchActions = onCopy != null || onFavorite != null || onDelete != null
            if (hasBatchActions) {
                var menuExpanded by remember { mutableStateOf(false) }
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        enabled = state.selectedItems.isNotEmpty(),
                    ) {
                        Icon(
                            imageVector = HugeIcons.MoreVertical,
                            contentDescription = "更多批量操作",
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        if (onCopy != null) {
                            DropdownMenuItem(
                                text = { Text("复制所选") },
                                leadingIcon = { Icon(HugeIcons.Copy01, null) },
                                onClick = {
                                    menuExpanded = false
                                    onCopy()
                                },
                            )
                        }
                        if (onFavorite != null) {
                            DropdownMenuItem(
                                text = { Text("收藏所选") },
                                leadingIcon = { Icon(HugeIcons.FavouriteCircle, null) },
                                onClick = {
                                    menuExpanded = false
                                    onFavorite()
                                },
                            )
                        }
                        if (onDelete != null) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "删除所选",
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = HugeIcons.Delete01,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }
            Tooltip(
                tooltip = {
                    Text(stringResource(R.string.confirm))
                }
            ) {
                FilledIconButton(onClick = onConfirm) {
                    Icon(HugeIcons.Tick01, null)
                }
            }
        }
    }
}
