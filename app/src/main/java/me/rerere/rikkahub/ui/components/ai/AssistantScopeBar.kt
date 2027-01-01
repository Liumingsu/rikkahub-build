package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId
import me.rerere.rikkahub.ui.context.LocalSettings
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.activeAssistants
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import kotlin.uuid.Uuid

/**
 * ELO-002 通用「正在查看哪位助手」身份条。
 *
 * - 明确显示所选助手的名字与 UUID 短码：两个同名「先生」也能分清。
 * - 切换后由调用方按新 id 整页重新加载，绝不展示多助手混合列表。
 * - 热区 ≥ 48dp，纯 Compose 现有组件，遵循 DESIGN.md 的深色玻璃与细描边风格。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScopeBar(
    settings: Settings,
    selectedAssistantId: Uuid,
    onSelectAssistant: (Uuid) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "正在查看",
) {
    val context = LocalContext.current
    val selected = remember(settings.assistants, selectedAssistantId) {
        settings.activeAssistants.firstOrNull { it.id == selectedAssistantId }
    }
    var showPicker by remember { mutableStateOf(false) }
    var showLegacyPicker by remember { mutableStateOf(false) }
    var legacySelectionRequired by remember {
        mutableStateOf(LegacyOwnerStore.isSelectionRequired(context))
    }
    val sheetState = rememberModalBottomSheetState()

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = settings.activeAssistants.isNotEmpty()) { showPicker = true },
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected != null) {
                UIAvatar(
                    name = selected.name.ifBlank { "未命名助手" },
                    value = selected.avatar,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    text = if (selected == null) "未选择助手" else
                        "${selected.name.ifBlank { "未命名助手" }}  ·  ${shortUuid(selected.id)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "切换 ▾",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }

    // ELO-002：未选择旧共享数据唯一继承者前，旧数据不被任何助手认领，由用户显式选一个。
    if (legacySelectionRequired && settings.activeAssistants.isNotEmpty()) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(16.dp))
                .clickable { showLegacyPicker = true },
            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.94f),
            shape = RoundedCornerShape(16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "旧共享数据尚未归属任何助手 · 点此选择唯一继承者",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "选择 ▾",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }

    if (showLegacyPicker) {
        ModalBottomSheet(
            onDismissRequest = { showLegacyPicker = false },
            sheetState = rememberModalBottomSheetState(),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = "选择旧共享数据的唯一继承助手",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            Text(
                text = "选定后旧记忆、旧后花园等只归这一位助手；其他助手从空数据开始。此操作不可改选。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            HorizontalDivider()
            settings.activeAssistants.forEach { assistant ->
                ListItem(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable {
                            LegacyOwnerStore.selectLegacyOwner(
                                context,
                                assistant.id,
                                settings.activeAssistants.map { it.id }.toSet(),
                            )
                            legacySelectionRequired = false
                            showLegacyPicker = false
                        },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    leadingContent = {
                        UIAvatar(
                            name = assistant.name.ifBlank { "未命名助手" },
                            value = assistant.avatar,
                            modifier = Modifier.size(32.dp),
                        )
                    },
                    headlineContent = { Text(assistant.name.ifBlank { "未命名助手" }, maxLines = 1) },
                    supportingContent = { Text("ID ${shortUuid(assistant.id)}", maxLines = 1) },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showPicker) {
        ModalBottomSheet(
            onDismissRequest = { showPicker = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = "选择要查看的助手（数据按助手 UUID 独立）",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            HorizontalDivider()
            settings.activeAssistants.forEach { assistant ->
                ListItem(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable {
                            onSelectAssistant(assistant.id)
                            showPicker = false
                        },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    leadingContent = {
                        UIAvatar(
                            name = assistant.name.ifBlank { "未命名助手" },
                            value = assistant.avatar,
                            modifier = Modifier.size(32.dp),
                        )
                    },
                    headlineContent = {
                        Text(
                            text = assistant.name.ifBlank { "未命名助手" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = {
                        Text(text = "ID ${shortUuid(assistant.id)}", maxLines = 1)
                    },
                    trailingContent = {
                        if (assistant.id == selectedAssistantId) Text(text = "✓")
                    },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun shortUuid(id: Uuid): String {
    val raw = id.toString().replace("-", "")
    return raw.take(8)
}

/** 页面初始助手：仅用于 UI 初始显示值，不允许充当持久化归属或工具执行依据。 */
@Composable
fun rememberAssistantScope(): androidx.compose.runtime.MutableState<Uuid> {
    val settings = LocalSettings.current
    return remember { mutableStateOf(settings.getCurrentAssistant().id) }
}

/** 把所选助手 UUID 注入整页子树，所有子 composable 从 LocalAssistantScopeId 读取。 */
@Composable
fun AssistantScopedContent(
    assistantId: Uuid,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalAssistantScopeId provides assistantId) {
        content()
    }
}

/** 子页面只读身份标识：显示当前上下文的助手名与 UUID 短码，切换请回到主入口。 */
@Composable
fun AssistantScopeLabel(
    assistantId: Uuid,
    modifier: Modifier = Modifier,
    label: String = "正在查看",
) {
    val settings = LocalSettings.current
    val selected = settings.assistants.firstOrNull { it.id == assistantId }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp)),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$label：${selected?.name?.ifBlank { "未命名助手" } ?: "未选择助手"}${if (selected != null) "  ·  ${shortUuid(selected.id)}" else ""}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
