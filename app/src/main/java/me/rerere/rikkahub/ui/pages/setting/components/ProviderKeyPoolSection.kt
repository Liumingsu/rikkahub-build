package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import me.rerere.ai.provider.ProviderKey
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.supportsQuota
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Key01
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.ViewOff
import me.rerere.rikkahub.ui.components.ai.ProviderQuotaText
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupScope

/**
 * 把密钥掩码成 `sk-****1234` 这种形式，界面不展示完整 key。
 * 长度很短时也至少保留 `****`，不会把整条密钥露出来。
 */
internal fun maskProviderKey(key: String): String {
    val trimmed = key.trim()
    return when {
        trimmed.isEmpty() -> "（空）"
        trimmed.length <= 4 -> "****"
        trimmed.length <= 8 -> "${trimmed.take(1)}****${trimmed.takeLast(2)}"
        else -> "${trimmed.take(3)}****${trimmed.takeLast(4)}"
    }
}

/**
 * 供应商密钥池配置区：列出每条密钥（备注、掩码、启用开关、删除），并提供添加对话框。
 *
 * 密钥池为空时只显示提示，不迁移、不清空旧的单个 [ProviderSetting.ApiKey.apiKey]。
 * 支持额度查询的供应商会给每条启用的 key 单独查一次额度（缓存键包含 key 的 hash）。
 */
@Composable
fun ProviderKeyPoolSection(
    provider: ProviderSetting.ApiKey,
    onEdit: (ProviderSetting.ApiKey) -> Unit,
) {
    var showAddDialog by remember { mutableStateOf(false) }
    val keyPool = provider.keyPool

    CardGroup(title = { Text("密钥池") }) {
        if (keyPool.isEmpty()) {
            item(
                leadingContent = { CardGroupIcon(HugeIcons.Key01) },
                headlineContent = { Text("还没有密钥池，下面单个 API Key 仍可用") },
            )
        } else {
            keyPool.forEach { entry ->
                keyPoolItem(
                    provider = provider,
                    entry = entry,
                    onKeyPoolChange = { updated -> onEdit(provider.withKeyPool(updated)) },
                )
            }
        }
        item(
            onClick = { showAddDialog = true },
            leadingContent = { CardGroupIcon(HugeIcons.Add01) },
            headlineContent = { Text("添加密钥") },
            supportingContent = {
                Text(
                    if (provider.supportsQuota) {
                        "添加后参与轮换；每条启用的密钥会单独显示余额/用量"
                    } else {
                        "添加后参与轮换；旧 API Key 保留，密钥池为空时继续用它"
                    }
                )
            },
        )
    }

    if (showAddDialog) {
        AddProviderKeyDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { label, key ->
                onEdit(provider.withKeyPool(keyPool + ProviderKey(label = label, key = key)))
                showAddDialog = false
            },
        )
    }
}

private fun CardGroupScope.keyPoolItem(
    provider: ProviderSetting.ApiKey,
    entry: ProviderKey,
    onKeyPoolChange: (List<ProviderKey>) -> Unit,
) {
    val title = entry.label.trim().ifEmpty { maskProviderKey(entry.key) }
    val usableKey = entry.key.trim()
    item(
        leadingContent = { CardGroupIcon(HugeIcons.Key01) },
        headlineContent = { Text(title) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(maskProviderKey(entry.key))
                when {
                    !entry.enabled -> Text("已停用，不参与轮换")
                    usableKey.isEmpty() -> Text("密钥为空，不参与轮换")
                    provider.supportsQuota -> ProviderQuotaText(
                        providerSetting = provider,
                        apiKeyOverride = usableKey,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = entry.enabled,
                    onCheckedChange = { enabled ->
                        onKeyPoolChange(
                            provider.keyPool.map { keyEntry ->
                                if (keyEntry.id == entry.id) keyEntry.copy(enabled = enabled) else keyEntry
                            }
                        )
                    },
                )
                IconButton(
                    onClick = {
                        onKeyPoolChange(provider.keyPool.filterNot { it.id == entry.id })
                    },
                ) {
                    Icon(HugeIcons.Delete01, contentDescription = "删除密钥")
                }
            }
        },
    )
}

@Composable
private fun AddProviderKeyDialog(
    onDismiss: () -> Unit,
    onConfirm: (label: String, key: String) -> Unit,
) {
    var label by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val trimmedKey = key.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加密钥") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("备注（可选）") },
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("API Key") },
                    visualTransformation = if (visible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(
                                imageVector = if (visible) HugeIcons.ViewOff else HugeIcons.View,
                                contentDescription = if (visible) "隐藏密钥" else "显示密钥",
                            )
                        }
                    },
                )
                if (key.isNotEmpty() && trimmedKey.isEmpty()) {
                    Text(
                        text = "密钥不能为空",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(label.trim(), trimmedKey) },
                enabled = trimmedKey.isNotBlank(),
            ) {
                Text("添加")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
