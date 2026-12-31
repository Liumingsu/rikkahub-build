package me.rerere.rikkahub.ui.pages.home

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.onthisday.OnThisDayEntry
import me.rerere.rikkahub.data.onthisday.OnThisDayRepository
import org.koin.compose.koinInject
import java.time.LocalDate

/**
 * 首页的「那年今日」小卡片。
 *
 * 自己查库、自己记住结果；没有旧记录、还在加载、查询失败时都返回空内容，什么也不占。
 * 不弹通知、不主动打扰，只有用户点它才打开原文。
 */
@Composable
fun OnThisDayCard(modifier: Modifier = Modifier) {
    val messageNodeDao: MessageNodeDAO = koinInject()
    val today = remember { LocalDate.now() }

    // 有上次的成功结果就先拿来显示，避免从其他页面回来时卡片闪一下空白。
    var entries by remember(today) {
        mutableStateOf(OnThisDayRepository.peek(today))
    }
    var showDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(today) {
        try {
            entries = OnThisDayRepository.load(messageNodeDao, today)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 查询失败就安静地不显示，保留上一次的内容或不显示，不弹错误提示。
        }
    }

    val list = entries.orEmpty()

    // 数据被删掉或清空时，别让旧的弹窗状态留着。
    LaunchedEffect(list.isEmpty()) {
        if (list.isEmpty()) showDialog = false
    }

    if (list.isEmpty()) return

    val featured = list.first()
    val dark = isSystemInDarkTheme()
    // Claude 风格的暖色点缀：亮色用陶土棕，暗色用暖杏色。
    val accent = if (dark) Color(0xFFE7B48C) else Color(0xFFA9663D)
    val quoteBackground = accent.copy(alpha = if (dark) 0.16f else 0.08f)

    Card(
        onClick = { showDialog = true },
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = HugeIcons.Calendar03,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "那年今日",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = featured.dateLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = "${featured.speakerLabel} · ${featured.time}",
                style = MaterialTheme.typography.labelMedium,
                color = accent,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(quoteBackground, RoundedCornerShape(20.dp))
                    .padding(14.dp),
            ) {
                Text(
                    text = featured.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "看原文",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                )
            }
        }
    }

    if (showDialog) {
        OnThisDayDialog(
            today = today,
            entries = list,
            accent = accent,
            onDismiss = { showDialog = false },
        )
    }
}

@Composable
private fun OnThisDayDialog(
    today: LocalDate,
    entries: List<OnThisDayEntry>,
    accent: Color,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }

    val allText = remember(entries) {
        entries.joinToString(separator = "\n\n") { entry ->
            "${entry.dateLabel} ${entry.time} · ${entry.speakerLabel}\n${entry.text}"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "那年今日",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${today.year} 年 ${today.monthValue} 月 ${today.dayOfMonth} 日",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            SelectionContainer {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    entries.forEach { entry ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "${entry.dateLabel} ${entry.time} · ${entry.speakerLabel}",
                                style = MaterialTheme.typography.labelMedium,
                                color = accent,
                            )
                            Text(
                                text = entry.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        clipboard.setClipEntry(
                            ClipEntry(ClipData.newPlainText("那年今日", allText))
                        )
                        copied = true
                    }
                },
            ) {
                Text(if (copied) "已复制" else "复制全部")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        },
    )
}
