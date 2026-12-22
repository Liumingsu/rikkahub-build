package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.rikkahub.R

private const val NOTICE_FALLBACK_TITLE = "通知"

/**
 * 空闲时单独开一轮的运行时通知。角色是 user 但不是用户说的话，
 * 所以不显示成气泡，也不能编辑；展开后显示发给模型的原文。
 *
 * 外观和 Aru 的 p2 一样：不套卡片，只有居中的一行「小图标 + 名字 + 小箭头」，
 * 名字直接取 notice.title（游戏名/功能名，由发通知的一方写好），点一下展开。
 */
@Composable
fun ChatMessageNotices(
    message: UIMessage,
    onRetry: (() -> Unit)?,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val notices = remember(message.parts) { message.parts.filterIsInstance<UIMessagePart.Notice>() }
    val titles = remember(notices) { notices.map { it.title.trim() }.filter { it.isNotEmpty() }.distinct() }
    // 多条通知一起到达时，标题去重后并排显示；展开区里每条再各自标一次名字
    val headerTitle = titles.joinToString(" · ").ifBlank { NOTICE_FALLBACK_TITLE }
    val showPerNoticeTitle = titles.size > 1

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 无气泡、无卡片：整行内容居中，只有文字和图标
        Row(
            modifier = Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable { expanded = !expanded }
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Notification01,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = chatOverlayTextColor(MaterialTheme.colorScheme.onSurfaceVariant),
            )
            Text(
                text = headerTitle,
                style = MaterialTheme.typography.labelMedium,
                color = chatOverlayTextColor(MaterialTheme.colorScheme.onSurfaceVariant),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            // 和「思考与行动」右侧一样的展开/收起箭头
            Icon(
                imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = chatOverlayTextColor(MaterialTheme.colorScheme.onSurfaceVariant),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                notices.forEach { notice ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (showPerNoticeTitle) {
                            Text(
                                text = notice.title.ifBlank { NOTICE_FALLBACK_TITLE },
                                style = MaterialTheme.typography.labelSmall,
                                color = chatOverlayTextColor(MaterialTheme.colorScheme.onSurfaceVariant),
                            )
                        }
                        Text(
                            text = notice.text,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = chatOverlayTextColor(MaterialTheme.colorScheme.onSurfaceVariant),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (onRetry != null) {
                        TextButton(onClick = onRetry) {
                            Text(
                                text = stringResource(R.string.chat_page_notice_retry),
                                color = chatOverlayTextColor(LocalContentColor.current),
                            )
                        }
                    }
                    TextButton(onClick = onDelete) {
                        Text(
                            text = stringResource(R.string.delete),
                            color = chatOverlayTextColor(LocalContentColor.current),
                        )
                    }
                }
            }
        }
    }
}
