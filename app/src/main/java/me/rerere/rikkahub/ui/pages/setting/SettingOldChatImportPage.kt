package me.rerere.rikkahub.ui.pages.setting

import android.content.Context
import android.net.Uri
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
import androidx.compose.runtime.collectAsState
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
import androidx.core.net.toUri
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.File01
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.files.saveUploadFromBytes
import me.rerere.rikkahub.data.model.bindConfig
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.sync.importer.OldChatImportException
import me.rerere.rikkahub.data.sync.importer.OldChatImportResult
import me.rerere.rikkahub.data.sync.importer.OldChatImporter
import me.rerere.rikkahub.data.sync.importer.OldChatPreview
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject

/**
 * 设置 → 旧聊天导入。
 *
 * 选一个 ChatGPT / Claude / DeepSeek 导出的文件，先在本机解析出对话列表，
 * 勾选后导入到指定助手的聊天记录里；重复导入同一文件会自动跳过已导入的对话。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingOldChatImportPage(
    settingsStore: SettingsStore = koinInject(),
    conversationRepository: ConversationRepository = koinInject(),
    filesManager: FilesManager = koinInject(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by settingsStore.settingsFlow.collectAsState()

    var targetAssistantId by remember { mutableStateOf<Uuid?>(null) }
    val selectedAssistantId = targetAssistantId ?: settings.assistantId
    val selectedAssistant = settings.assistants.firstOrNull { it.id == selectedAssistantId }
        ?: settings.getCurrentAssistant()

    var fileName by remember { mutableStateOf<String?>(null) }
    var tempFile by remember { mutableStateOf<File?>(null) }
    var preview by remember { mutableStateOf<OldChatPreview?>(null) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isParsing by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var progressText by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<OldChatImportResult?>(null) }
    var showAssistantPicker by remember { mutableStateOf(false) }
    val isBusy = isParsing || isImporting

    DisposableEffect(Unit) {
        onDispose {
            tempFile?.delete()
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || isParsing || isImporting) return@rememberLauncherForActivityResult
        scope.launch {
            errorMessage = null
            result = null
            preview = null
            selectedKeys = emptySet()
            isParsing = true
            val previous = tempFile
            tempFile = null
            previous?.delete()
            try {
                val originalName = filesManager.getFileNameFromUri(uri) ?: "所选文件"
                val copied = copyUriToCache(context, uri)
                tempFile = copied
                fileName = originalName
                progressText = "正在读取文件…"
                val loaded = OldChatImporter.preview(
                    file = copied,
                    isExisting = { id -> conversationRepository.existsConversationById(id) },
                    onProgress = { count -> progressText = "已读出 $count 条对话…" },
                )
                preview = loaded
                selectedKeys = loaded.conversations.filter { !it.alreadyImported }.map { it.key }.toSet()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = e.message?.takeIf { it.isNotBlank() }
                    ?: "读取或解析文件失败，请确认选择的是正确的导出文件。"
            } finally {
                isParsing = false
                progressText = null
            }
        }
    }

    fun startImport() {
        val file = tempFile ?: return
        val keys = selectedKeys
        if (keys.isEmpty()) {
            errorMessage = "请先勾选要导入的对话。"
            return
        }
        scope.launch {
            errorMessage = null
            result = null
            isImporting = true
            progressText = "正在准备导入…"
            try {
                val currentSettings = settingsStore.awaitLoaded()
                val targetId = targetAssistantId ?: currentSettings.assistantId
                val targetAssistant = currentSettings.getAssistantById(targetId)
                    ?: throw OldChatImportException("找不到要导入到的助手，请重新选择。")
                val summary = OldChatImporter.import(
                    file = file,
                    assistantId = targetAssistant.id,
                    selectedKeys = keys,
                    shouldImportConversation = { id -> !conversationRepository.existsConversationById(id) },
                    saveAttachment = { attachment ->
                        val entity = filesManager.saveUploadFromBytes(
                            bytes = attachment.bytes,
                            displayName = attachment.fileName,
                            mimeType = attachment.mimeType,
                        )
                        filesManager.getFile(entity).toUri().toString()
                    },
                    onConversation = { conversation ->
                        conversationRepository.insertConversation(conversation.bindConfig(currentSettings))
                    },
                    onProgress = { done, total ->
                        progressText = if (total > 0) "正在导入 $done / $total…" else "正在导入，已处理 $done 条…"
                    },
                )
                result = summary
                val handled = summary.handledKeys
                val loaded = preview
                if (loaded != null) {
                    preview = loaded.copy(
                        conversations = loaded.conversations.map { info ->
                            if (info.key in handled) info.copy(alreadyImported = true) else info
                        }
                    )
                    selectedKeys = selectedKeys - handled
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "导入失败，请稍后再试。"
            } finally {
                isImporting = false
                progressText = null
            }
        }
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
                    onClick = { if (!isBusy) showAssistantPicker = true },
                    headlineContent = { Text(selectedAssistant.name.ifBlank { "未命名助手" }) },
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
                    onClick = { if (!isBusy) filePicker.launch(arrayOf("*/*")) },
                    leadingContent = { CardGroupIcon(HugeIcons.File01) },
                    headlineContent = {
                        Text(
                            text = fileName ?: "选择文件",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = {
                        Text(if (fileName == null) "支持 JSON 与 zip" else "点击重新选择")
                    },
                )
            }

            if (isParsing || isImporting) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        text = progressText ?: if (isParsing) "正在读取文件…" else "正在导入…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            errorMessage?.let { message ->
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

            preview?.let { loaded ->
                CardGroup(title = { Text("找到 ${loaded.conversations.size} 条对话（可勾选）") }) {
                    loaded.conversations.forEach { info ->
                        item(
                            onClick = {
                                if (!isBusy && !info.alreadyImported) {
                                    selectedKeys = toggleKey(selectedKeys, info.key)
                                }
                            },
                            leadingContent = {
                                Checkbox(
                                    checked = info.alreadyImported || info.key in selectedKeys,
                                    onCheckedChange = null,
                                    enabled = !info.alreadyImported && !isBusy,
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
                                    "${info.source.displayName} · ${info.messageCount} 条消息" +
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
                        onClick = {
                            selectedKeys = loaded.conversations
                                .filter { !it.alreadyImported }
                                .map { it.key }
                                .toSet()
                        },
                        enabled = !isBusy,
                    ) { Text("全选") }
                    TextButton(
                        onClick = { selectedKeys = emptySet() },
                        enabled = !isBusy,
                    ) { Text("不选") }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "已选 ${selectedKeys.size} 条",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Button(
                    onClick = { startImport() },
                    enabled = !isBusy && selectedKeys.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (isImporting) "正在导入…" else "导入选中的 ${selectedKeys.size} 条对话")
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

            result?.let { summary ->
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
                if (settings.assistants.isEmpty()) {
                    Text("现在还没有助手，请先创建一个助手。")
                } else {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        settings.assistants.forEach { assistant ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = assistant.id == selectedAssistantId,
                                        onClick = {
                                            targetAssistantId = assistant.id
                                            showAssistantPicker = false
                                        },
                                    )
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected = assistant.id == selectedAssistantId, onClick = null)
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

private fun toggleKey(selected: Set<String>, key: String): Set<String> =
    if (key in selected) selected - key else selected + key

private suspend fun copyUriToCache(context: Context, uri: Uri): File = withContext(Dispatchers.IO) {
    val target = File.createTempFile("old_chat_import_", ".tmp", context.cacheDir)
    try {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("无法读取所选文件，请重新选择。")
        input.use { source ->
            target.outputStream().use { destination ->
                source.copyTo(destination, DEFAULT_BUFFER_SIZE)
            }
        }
        target
    } catch (e: Exception) {
        target.delete()
        throw e
    }
}
