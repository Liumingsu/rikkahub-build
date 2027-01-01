package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.chrisbanes.haze.HazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.hugeicons.stroke.Settings02
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.TransactionHistory
import me.rerere.hugeicons.stroke.UserCircle
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.ai.ChatTopBarCapsule
import me.rerere.rikkahub.ui.components.ui.UIAvatar

// 推理强度的紫色点缀：各预设主题的 tertiary 是棕/琥珀色而非紫色，这里单独取一个薰衣草紫
private val ReasoningPurple = Color(0xFF8B7CE8)
private val AruMenuButtonSize = 36.dp
private val AruMenuIconSize = 20.dp

/**
 * Aru 式左上角菜单：收起态是 [助手头像][⋯]；点 ⋯ 横向展开成一排 9 个图标按钮：
 * ⋯ 收起、头像 助手设置、齿轮 对话设置、对话地图、历史记录、心跳时间线、✓ 多选消息、紫色推理强度、鲸鱼选择模型。
 * 展开状态由调用方持有，展开时顶栏中间标题隐藏，避免在约 360dp 手机宽度上挤压。
 * 宽度核算：9 × 36dp = 324dp，加上 Row 内边距 8dp 与胶囊外边距 12dp 共 344dp，360dp 屏仍放得下。
 */
@Composable
internal fun AruTopBarNavigation(
    settings: Settings,
    assistant: Assistant,
    hazeState: HazeState,
    showCapsuleBackground: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onOpenHome: () -> Unit,
    onOpenAssistantSettings: () -> Unit,
    onOpenConversationSettings: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenHeartbeat: () -> Unit,
    onShowOverview: () -> Unit,
    onMultiSelect: () -> Unit,
    onShowReasoningPicker: () -> Unit,
    onShowModelPicker: () -> Unit,
) {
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
                        icon = HugeIcons.UserCircle,
                        contentDescription = "助手设置",
                        onClick = {
                            onExpandedChange(false)
                            onOpenAssistantSettings()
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
                        icon = HugeIcons.TransactionHistory,
                        contentDescription = "历史记录",
                        onClick = {
                            onExpandedChange(false)
                            onOpenHistory()
                        },
                    )
                    AruMenuIconButton(
                        icon = HugeIcons.Pulse01,
                        contentDescription = "心跳时间线",
                        onClick = {
                            onExpandedChange(false)
                            onOpenHeartbeat()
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
                            onClick = onOpenHome,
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
