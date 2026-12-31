package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.LocalDarkMode

/**
 * 压缩检查点：不再显示成“系统摘要”，而是先生本人发出的一条消息——头像、名字、气泡和自然正文。
 * 它按 [UIMessage.createdAt] 落在当时的时间位置；发送给模型时从最后一个检查点开始取上下文。
 * 默认折叠成三行，点气泡展开；展开后可编辑或删除。删除后旧历史重新参与发送。
 */
@Composable
fun ChatMessageContextCheckpoint(
    message: UIMessage,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    assistant: Assistant? = null,
    model: Model? = null,
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    val settings = LocalSettings.current
    val displaySetting = settings.displaySetting
    val darkMode = LocalDarkMode.current
    val hasBackdrop = LocalChatBackdrop.current
    val darkChatSurface = darkMode || (hasBackdrop && LocalChatOverlayText.current)
    val customBubbleColor =
        (if (darkMode) displaySetting.assistantBubbleColorDark else displaySetting.assistantBubbleColorLight)
            ?.let { Color(it.toInt()) }
    val bubbleColor = customBubbleColor ?: if (darkChatSurface) {
        Color(0xFF0D1328)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        customBubbleColor != null -> if (customBubbleColor.luminance() > 0.5f) {
            Color(0xFF1A1A1A)
        } else {
            Color(0xFFF2F2F2)
        }

        darkChatSurface -> Color(0xFFE8E8E8)
        else -> MaterialTheme.colorScheme.onSurface
    }
    // 旧版检查点是 USER 角色；展示时仍按先生本人来画头像
    val displayMessage = remember(message) {
        if (message.role == MessageRole.ASSISTANT) message else message.copy(role = MessageRole.ASSISTANT)
    }
    val summary = remember(message) { message.toText().trim() }
    val senderName = assistant?.name?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.assistant_page_default_assistant)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChatMessageAssistantAvatar(
                message = displayMessage,
                loading = false,
                model = model,
                assistant = assistant,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (displaySetting.showSenderName) {
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = chatOverlayTextColor(MaterialTheme.colorScheme.onSurfaceVariant),
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                Surface(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = bubbleColor,
                    contentColor = contentColor,
                ) {
                    Column(
                        modifier = Modifier.padding(start = 10.dp, top = 6.dp, end = 10.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodyLarge,
                            color = contentColor,
                            maxLines = if (expanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (expanded) {
                                TextButton(
                                    onClick = onEdit,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.edit),
                                        color = contentColor,
                                    )
                                }
                                TextButton(
                                    onClick = onDelete,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.delete),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            Icon(
                                imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                                contentDescription = if (expanded) "收起" else "展开",
                                modifier = Modifier.size(16.dp),
                                tint = contentColor.copy(alpha = 0.6f),
                            )
                        }
                    }
                }
            }
        }
    }
}
