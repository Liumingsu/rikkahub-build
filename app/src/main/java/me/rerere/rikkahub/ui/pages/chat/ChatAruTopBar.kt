package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DrawerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.Settings02
import me.rerere.hugeicons.stroke.Share04
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.ui.components.ai.ChatTopBarCapsule
import me.rerere.rikkahub.ui.components.ui.UIAvatar

// 推理强度的紫色点缀：各预设主题的 tertiary 是棕/琥珀色而非紫色，这里单独取一个薰衣草紫
private val ReasoningPurple = Color(0xFF8B7CE8)
private val AruMenuButtonSize = 36.dp
private val AruMenuIconSize = 20.dp

/**
 * Aru 式左上角菜单：收起态是 [助手头像][⋯]；点 ⋯ 横向展开成一排 7 个图标按钮：
 * ⋯ 收起、+ 新建对话、齿轮 对话设置、对话地图、✓ 多选消息、紫色推理强度、鲸鱼选择模型。
 * 展开状态由调用方持有，展开时顶栏中间标题隐藏，避免在约 360dp 手机宽度上挤压。
 */
@Composable
internal fun AruTopBarNavigation(
    settings: Settings,
    assistant: Assistant,
    drawerState: DrawerState,
    drawerEnabled: Boolean,
    hazeState: HazeState,
    showCapsuleBackground: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onNewChat: () -> Unit,
    onOpenConversationSettings: () -> Unit,
    onShowOverview: () -> Unit,
    onMultiSelect: () -> Unit,
    onShowReasoningPicker: () -> Unit,
    onShowModelPicker: () -> Unit,
) {
    val scope = rememberCoroutineScope()

    BackHandler(enabled = expanded) {
        onExpandedChange(false)
    }

    ChatTopBarCapsule(
        hazeState = hazeState,
        displaySetting = settings.displaySetting,
        showBackground = showCapsuleBackground || expanded,
        modifier = Modifier.padding(start = 8.dp, end = 4.dp),
    ) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            Row(
                modifier = Modifier.padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (expanded) {
                    AruMoreDotsButton(
                        label = "收起菜单",
                        onClick = { onExpandedChange(false) },
                    )
                    AruMenuIconButton(
                        icon = HugeIcons.Add01,
                        contentDescription = "新建对话",
                        onClick = {
                            onExpandedChange(false)
                            onNewChat()
                        },
                    )
                    AruMenuIconButton(
                        icon = HugeIcons.Settings02,
                        contentDescription = "对话设置",
                        onClick = {
                            onExpandedChange(false)
                            onOpenConversationSettings()
                        },
                    )
                    AruMenuIconButton(
                        icon = HugeIcons.LeftToRightListBullet,
                        contentDescription = "对话地图",
                        onClick = {
                            onExpandedChange(false)
                            onShowOverview()
                        },
                    )
                    AruMenuIconButton(
                        icon = HugeIcons.Tick01,
                        contentDescription = "多选消息",
                        onClick = {
                            onExpandedChange(false)
                            onMultiSelect()
                        },
                    )
                    AruMenuIconButton(
                        icon = HugeIcons.Idea01,
                        contentDescription = "推理强度",
                        tint = ReasoningPurple,
                        onClick = {
                            onExpandedChange(false)
                            onShowReasoningPicker()
                        },
                    )
                    AruModelButton(onClick = {
                        onExpandedChange(false)
                        onShowModelPicker()
                    })
                } else {
                    Box(
                        modifier = Modifier.size(AruMenuButtonSize),
                        contentAlignment = Alignment.Center,
                    ) {
                        UIAvatar(
                            name = assistant.name,
                            value = assistant.avatar,
                            loading = false,
                            modifier = Modifier.size(30.dp),
                            onClick = {
                                if (drawerEnabled) {
                                    scope.launch { drawerState.open() }
                                }
                            },
                        )
                    }
                    AruMoreDotsButton(
                        label = "展开菜单",
                        onClick = { onExpandedChange(true) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AruMenuIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = LocalContentColor.current,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(AruMenuButtonSize),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(AruMenuIconSize),
            tint = tint,
        )
    }
}

// 水平三点 ⋯ 自己画，避免依赖未在仓库里确认过的 HugeIcons 图标名
@Composable
private fun AruMoreDotsButton(
    label: String,
    onClick: () -> Unit,
) {
    val dotColor = LocalContentColor.current
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(AruMenuButtonSize)
            .semantics { this.contentDescription = label },
    ) {
        Row(
            modifier = Modifier.size(AruMenuIconSize),
            horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
        }
    }
}

// 选择模型：固定显示 DeepSeek 小鲸鱼（原色 SVG 资产），不随当前模型变化
@Composable
private fun AruModelButton(
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val whaleModel = remember(context) {
        ImageRequest.Builder(context)
            .data("file:///android_asset/icons/deepseek-color.svg")
            .build()
    }
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(AruMenuButtonSize),
    ) {
        AsyncImage(
            model = whaleModel,
            contentDescription = "选择模型",
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * Aru 的「对话设置」精简版：置顶对话、导出对话、删除对话，以及应用设置入口。
 * 置顶/导出/删除沿用旧顶栏菜单的规则：空会话（还没有消息、未落库）时置灰不可用。
 * 导出 = 进入多选并默认全选；删除 = 走页面原有的删除确认弹窗。
 */
@Composable
internal fun ChatConversationSettingsSheet(
    conversation: Conversation,
    onDismiss: () -> Unit,
    onTogglePin: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val hasMessages = conversation.messageNodes.isNotEmpty()
    val disabledColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val itemCount = 4

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "对话设置",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                // 置顶对话：整行点击切换，开关只显示状态
                SegmentedListItem(
                    onClick = { if (hasMessages) onTogglePin() },
                    shapes = ListItemDefaults.segmentedShapes(index = 0, count = itemCount),
                    leadingContent = {
                        Icon(
                            imageVector = HugeIcons.Pin,
                            contentDescription = null,
                            tint = if (hasMessages) LocalContentColor.current else disabledColor,
                        )
                    },
                    trailingContent = {
                        Switch(
                            checked = conversation.isPinned,
                            onCheckedChange = null,
                            enabled = hasMessages,
                        )
                    },
                ) {
                    Text(
                        text = "置顶对话",
                        color = if (hasMessages) LocalContentColor.current else disabledColor,
                    )
                }
                // 导出对话：进入多选并默认全选，沿用旧顶栏菜单的行为
                SegmentedListItem(
                    onClick = { if (hasMessages) onExport() },
                    shapes = ListItemDefaults.segmentedShapes(index = 1, count = itemCount),
                    leadingContent = {
                        Icon(
                            imageVector = HugeIcons.Share04,
                            contentDescription = null,
                            tint = if (hasMessages) LocalContentColor.current else disabledColor,
                        )
                    },
                ) {
                    Text(
                        text = "导出对话",
                        color = if (hasMessages) LocalContentColor.current else disabledColor,
                    )
                }
                // 删除对话
                SegmentedListItem(
                    onClick = { if (hasMessages) onDelete() },
                    shapes = ListItemDefaults.segmentedShapes(index = 2, count = itemCount),
                    leadingContent = {
                        Icon(
                            imageVector = HugeIcons.Delete01,
                            contentDescription = null,
                            tint = if (hasMessages) MaterialTheme.colorScheme.error else disabledColor,
                        )
                    },
                ) {
                    Text(
                        text = "删除对话",
                        color = if (hasMessages) MaterialTheme.colorScheme.error else disabledColor,
                    )
                }
                // 应用设置入口
                SegmentedListItem(
                    onClick = onOpenAppSettings,
                    shapes = ListItemDefaults.segmentedShapes(index = 3, count = itemCount),
                    leadingContent = {
                        Icon(
                            imageVector = HugeIcons.Settings02,
                            contentDescription = null,
                        )
                    },
                    trailingContent = {
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                        )
                    },
                ) {
                    Text("应用设置")
                }
            }
        }
    }
}
