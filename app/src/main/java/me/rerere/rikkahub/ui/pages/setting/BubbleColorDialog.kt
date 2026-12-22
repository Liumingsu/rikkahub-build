package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.rikkahub.data.datastore.DisplaySetting

// 未自定义时取色器显示的初始色，仅作参考，不代表气泡当前实际颜色
private val LightUserBubbleDefault = Color(0xFF1B1B20)
private val LightAssistantBubbleDefault = Color(0xFFFEFFFF)
private val DarkUserBubbleDefault = Color(0xFF18233D)
private val DarkAssistantBubbleDefault = Color(0xFF0D1328)

private fun Color.toArgbLong(): Long = toArgb().toLong() and 0xFFFFFFFFL

/**
 * 气泡颜色设置弹窗：按浅色 / 深色分区，分别自定义「你」与「先生」的气泡底色。
 * 改动立即写回 DisplaySetting；null 表示沿用主题默认色。
 */
@Composable
internal fun BubbleColorDialog(
    displaySetting: DisplaySetting,
    onDisplaySettingChange: (DisplaySetting) -> Unit,
    onDismiss: () -> Unit,
) {
    val lightUserColor = displaySetting.userBubbleColorLight?.let { Color(it.toInt()) }
    val lightAssistantColor = displaySetting.assistantBubbleColorLight?.let { Color(it.toInt()) }
    val darkUserColor = displaySetting.userBubbleColorDark?.let { Color(it.toInt()) }
    val darkAssistantColor = displaySetting.assistantBubbleColorDark?.let { Color(it.toInt()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.35f))
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f),
                tonalElevation = 2.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "气泡颜色",
                                style = MaterialTheme.typography.titleLargeEmphasized,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "分别设置浅色、深色模式下你与先生的气泡底色。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = HugeIcons.Cancel01,
                                contentDescription = "关闭",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            text = "未自定义时，浅色主题用浅色气泡（底图为深色且开启「浅色浮层文字」时改用深色玻璃气泡），" +
                                "深色主题用深色玻璃气泡；拖动或输入颜色后会立即保存，" +
                                "正文会自动改用对比更清晰的深色或浅色文字。" +
                                "「默认」状态下取色器显示的是建议初始色，不会改变气泡。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        BubbleColorSection(
                            title = "浅色",
                            subtitle = "浅色模式下生效",
                            userColor = lightUserColor,
                            assistantColor = lightAssistantColor,
                            defaultUserColor = LightUserBubbleDefault,
                            defaultAssistantColor = LightAssistantBubbleDefault,
                            onUserColorChange = {
                                onDisplaySettingChange(
                                    displaySetting.copy(userBubbleColorLight = it.toArgbLong())
                                )
                            },
                            onAssistantColorChange = {
                                onDisplaySettingChange(
                                    displaySetting.copy(assistantBubbleColorLight = it.toArgbLong())
                                )
                            },
                            onUserReset = {
                                onDisplaySettingChange(displaySetting.copy(userBubbleColorLight = null))
                            },
                            onAssistantReset = {
                                onDisplaySettingChange(displaySetting.copy(assistantBubbleColorLight = null))
                            },
                            onResetSection = {
                                onDisplaySettingChange(
                                    displaySetting.copy(
                                        userBubbleColorLight = null,
                                        assistantBubbleColorLight = null,
                                    )
                                )
                            },
                        )
                        BubbleColorSection(
                            title = "深色",
                            subtitle = "深色模式下生效",
                            userColor = darkUserColor,
                            assistantColor = darkAssistantColor,
                            defaultUserColor = DarkUserBubbleDefault,
                            defaultAssistantColor = DarkAssistantBubbleDefault,
                            onUserColorChange = {
                                onDisplaySettingChange(
                                    displaySetting.copy(userBubbleColorDark = it.toArgbLong())
                                )
                            },
                            onAssistantColorChange = {
                                onDisplaySettingChange(
                                    displaySetting.copy(assistantBubbleColorDark = it.toArgbLong())
                                )
                            },
                            onUserReset = {
                                onDisplaySettingChange(displaySetting.copy(userBubbleColorDark = null))
                            },
                            onAssistantReset = {
                                onDisplaySettingChange(displaySetting.copy(assistantBubbleColorDark = null))
                            },
                            onResetSection = {
                                onDisplaySettingChange(
                                    displaySetting.copy(
                                        userBubbleColorDark = null,
                                        assistantBubbleColorDark = null,
                                    )
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BubbleColorSection(
    title: String,
    subtitle: String,
    userColor: Color?,
    assistantColor: Color?,
    defaultUserColor: Color,
    defaultAssistantColor: Color,
    onUserColorChange: (Color) -> Unit,
    onAssistantColorChange: (Color) -> Unit,
    onUserReset: () -> Unit,
    onAssistantReset: () -> Unit,
    onResetSection: () -> Unit,
) {
    val hasCustom = userColor != null || assistantColor != null
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onResetSection, enabled = hasCustom) {
                Text("恢复本区默认")
            }
        }
        BubbleColorField(
            label = "你",
            color = userColor,
            defaultColor = defaultUserColor,
            onColorChange = onUserColorChange,
            onReset = onUserReset,
        )
        BubbleColorField(
            label = "先生",
            color = assistantColor,
            defaultColor = defaultAssistantColor,
            onColorChange = onAssistantColorChange,
            onReset = onAssistantReset,
        )
    }
}

@Composable
private fun BubbleColorField(
    label: String,
    color: Color?,
    defaultColor: Color,
    onColorChange: (Color) -> Unit,
    onReset: () -> Unit,
) {
    val isCustom = color != null
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.width(8.dp))
                BubbleColorStateBadge(isCustom = isCustom)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onReset, enabled = isCustom) {
                    Text("恢复默认")
                }
            }
            // ColorPickerRow 自带色球预览与 HSL 输入，null 时显示建议初始色；只有用户改动才会回调保存
            ColorPickerRow(
                color = color ?: defaultColor,
                onColorChange = onColorChange,
            )
        }
    }
}

@Composable
private fun BubbleColorStateBadge(isCustom: Boolean) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (isCustom) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        contentColor = if (isCustom) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            text = if (isCustom) "已自定义" else "默认",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}
