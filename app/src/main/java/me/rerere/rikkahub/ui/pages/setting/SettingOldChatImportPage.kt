package me.rerere.rikkahub.ui.pages.setting

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.File01
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.theme.CustomColors

/**
 * 设置 → 旧聊天导入。
 *
 * 选一个 ChatGPT / Claude / DeepSeek 导出的文件，先在本机解析出对话列表，
 * 勾选后导入到指定助手的聊天记录里；重复导入同一文件会自动跳过已导入的对话。
 *
 * 数据访问与导入流程都在 [SettingOldChatImportVM]；页面只保留渲染、选择器 launcher
 * 与弹窗显隐。公开参数名/默认值保持原样（依赖类型的别名与 Koin 取用集中在 VM 文件）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingOldChatImportPage(
    settingsStore: OldChatSettingsStore = oldChatInjectSettingsStore(),
    conversationRepository: OldChatConversationRepository = oldChatInjectConversationRepository(),
    filesManager: OldChatFilesManager = oldChatInjectFilesManager(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm = remember(context, scope, settingsStore, conversationRepository, filesManager) {
        SettingOldChatImportVM(
            appContext = context.applicationContext,
            scope = scope,
            settingsStore = settingsStore,
            conversationRepository = conversationRepository,
            filesManager = filesManager,
        )
    }

    var showAssistantPicker by remember { mutableStateOf(false) }

    DisposableEffect(vm) {
        onDispose {
            vm.onDispose()
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vm.onFilePicked(uri)
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("旧聊天导入") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CardGroup(title = { Text("支持的来源") }) {
                item(
                    leadingContent = { CardGroupIcon(HugeIcons.FileImport) },
                    headlineContent = { Text("ChatGPT / Claude / DeepSeek") },
                    supportingContent = {
                        Text(
                            "ChatGPT：conversations.json 或官方导出 zip\n" +
                                "Claude：conversations.json\n" +
                                "DeepSeek：官方导出 zip（manifest.json + chat_sessions）\n" +
                                "文件只在本机解析，不会上传。"
                        )
                    },
                )
            }

            CardGroup(title = { Text("导入到") }) {
                item(
                    onClick = { if (!vm.isBusy) showAssistantPicker = true },
                    headlineContent = { Text(vm.selectedAssistantName.ifBlank { "未命名助手" }) },
                    supportingContent = { Text("导入后的对话会归到这个助手下面") },
                    trailingContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                "更改",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Icon(
                                imageVector = HugeIcons.ArrowRight01,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
            }

            CardGroup(title = { Text("选择导出文件") }) {
                item(
                    onClick = { if (!vm.isBusy) filePicker.launch(arrayOf("*/*")) },
                    leadingContent = { CardGroupIcon(HugeIcons.File01) },
                    headlineContent = {
                        Text(
                            text = vm.fileName ?: "选择文件",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = {
                        Text(if (vm.fileName == null) "支持 JSON 与 zip" else "点击重新选择")
                    },
                )
            }

            if (vm.isParsing || vm.isImporting) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        text = vm.progressText ?: if (vm.isParsing) "正在读取文件…" else "正在导入…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            vm.errorMessage?.let { message ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ) {
                    Text(
                        text = message,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            vm.preview?.let { loaded ->
                CardGroup(title = { Text("找到 ${loaded.conversations.size} 条对话（可勾选）") }) {
                    loaded.conversations.forEach { info ->
                        item(
                            onClick = {
                                vm.toggleConversation(info.key)
                            },
                            leadingContent = {
                                Checkbox(
                                    checked = info.alreadyImported || info.key in vm.selectedKeys,
                                    onCheckedChange = null,
                                    enabled = !info.alreadyImported && !vm.isBusy,
                                )
                            },
                            headlineContent = {
                                Text(
                                    text = info.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Text(
                                    "${info.sourceName} · ${info.messageCount} 条消息" +
                                        if (info.alreadyImported) " · 已导入过" else ""
                                )
                            },
                        )
                    }
                }

                if (loaded.emptyConversationCount > 0) {
                    Text(
                        text = "另有 ${loaded.emptyConversationCount} 条空对话已跳过。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = { vm.selectAll() },
                        enabled = !vm.isBusy,
                    ) { Text("全选") }
                    TextButton(
                        onClick = { vm.clearSelection() },
                        enabled = !vm.isBusy,
                    ) { Text("不选") }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "已选 ${vm.selectedKeys.size} 条",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Button(
                    onClick = { vm.startImport() },
                    enabled = !vm.isBusy && vm.selectedKeys.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (vm.isImporting) "正在导入…" else "导入选中的 ${vm.selectedKeys.size} 条对话")
                }

                if (loaded.warnings.isNotEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("解析提示", style = MaterialTheme.typography.titleSmall)
                            loaded.warnings.take(6).forEach { warning ->
                                Text(warning, style = MaterialTheme.typography.bodySmall)
                            }
                            if (loaded.warnings.size > 6) {
                                Text(
                                    "还有 ${loaded.warnings.size - 6} 条提示未显示",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }

            vm.result?.let { summary ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("导入完成", style = MaterialTheme.typography.titleMedium)
                        Text("已导入 ${summary.imported} 条对话。", style = MaterialTheme.typography.bodyMedium)
                        if (summary.skippedExisting > 0) {
                            Text(
                                "跳过 ${summary.skippedExisting} 条已经导入过的对话。",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (summary.skippedEmpty > 0) {
                            Text("跳过 ${summary.skippedEmpty} 条空对话。", style = MaterialTheme.typography.bodyMedium)
                        }
                        if (summary.missingAttachments > 0) {
                            Text(
                                "有 ${summary.missingAttachments} 个附件没能导入，已用文字占位。",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        summary.warnings.take(6).forEach { warning ->
                            Text(warning, style = MaterialTheme.typography.bodySmall)
                        }
                        if (summary.warnings.size > 6) {
                            Text(
                                "还有 ${summary.warnings.size - 6} 条提示未显示",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAssistantPicker) {
        AlertDialog(
            onDismissRequest = { showAssistantPicker = false },
            title = { Text("导入到哪个助手") },
            text = {
                if (vm.assistantOptions.isEmpty()) {
                    Text("现在还没有助手，请先创建一个助手。")
                } else {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        vm.assistantOptions.forEach { assistant ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = assistant.selected,
                                        onClick = {
                                            vm.selectAssistant(assistant.id)
                                            showAssistantPicker = false
                                        },
                                    )
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected = assistant.selected, onClick = null)
                                Text(
                                    text = assistant.name.ifBlank { "未命名助手" },
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAssistantPicker = false }) { Text("取消") }
            },
        )
    }
}
