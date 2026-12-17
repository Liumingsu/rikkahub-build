package me.rerere.rikkahub.ui.pages.backup.tabs

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.toast.ToastType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.FileExport
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.WebDavConfig
import me.rerere.rikkahub.data.sync.BackupInventory
import me.rerere.rikkahub.data.sync.importer.DeepSeekImportResult
import me.rerere.rikkahub.data.sync.readBackupInventory
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.backup.BackupVM
import me.rerere.rikkahub.ui.pages.backup.components.BackupActionIcon
import me.rerere.rikkahub.utils.shareFile
import me.rerere.rikkahub.ui.pages.backup.components.backupContentItem
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun ImportExportTab(
    vm: BackupVM,
    onShowRestartDialog: () -> Unit
) {
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val selectedBackupItems by vm.localBackupItems.collectAsStateWithLifecycle()
    var isExporting by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var showImportConfirmDialog by remember { mutableStateOf(false) }
    var deepSeekImportResult by remember { mutableStateOf<DeepSeekImportResult?>(null) }
    // 本地备份：选完文件先落成临时文件、读清单，等用户点「恢复这份备份」再动数据
    var pendingLocalRestore by remember { mutableStateOf<File?>(null) }
    var pendingInventory by remember { mutableStateOf<BackupInventory?>(null) }

    // 导入类型：local、chatbox、cherry、deepseek
    var importType by remember { mutableStateOf("local") }

    // 创建文件保存的launcher
    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        uri?.let { targetUri ->
            scope.launch {
                isExporting = true
                runCatching {
                    // 导出文件
                    val exportFile = vm.exportToFile()

                    // 复制到用户选择的位置
                    context.contentResolver.openOutputStream(targetUri)?.use { outputStream ->
                        FileInputStream(exportFile).use { inputStream ->
                            inputStream.copyTo(outputStream)
                        }
                    }

                    // 清理临时文件
                    exportFile.delete()

                    toaster.show(
                        context.getString(R.string.backup_page_backup_success),
                        type = ToastType.Success
                    )
                }.onFailure { e ->
                    e.printStackTrace()
                    toaster.show(
                        context.getString(R.string.backup_page_restore_failed, e.message ?: ""),
                        type = ToastType.Error
                    )
                }
                isExporting = false
            }
        }
    }

    // 创建文件选择的launcher
    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { sourceUri ->
            scope.launch {
                isRestoring = true
                // 本地备份先落临时文件、读清单；用户在确认框里点了「恢复」才真的恢复
                var awaitingRestoreConfirm = false
                runCatching {
                    when (importType) {
                        "local" -> {
                            // 本地备份导入：先把 zip 落到临时文件，再读清单给用户看。
                            // 真正的恢复挪到确认框的「恢复这份备份」里，取消就删掉临时文件。
                            val tempFile =
                                File(context.cacheDir, "temp_restore_${System.currentTimeMillis()}.zip")

                            try {
                                val copied = context.contentResolver.openInputStream(sourceUri)?.use { inputStream ->
                                    FileOutputStream(tempFile).use { outputStream ->
                                        inputStream.copyTo(outputStream)
                                    }
                                }
                                check(copied != null) { "无法打开所选文件" }

                                // 只读 zip 目录 + 两个小 JSON 的开头，不解压整包
                                val inventory = withContext(Dispatchers.IO) {
                                    readBackupInventory(tempFile)
                                }

                                // 上一条还没确认的临时文件别留着
                                pendingLocalRestore?.delete()
                                pendingLocalRestore = tempFile
                                pendingInventory = inventory
                                awaitingRestoreConfirm = true
                            } catch (e: Throwable) {
                                // 拷贝或读清单失败也要清掉临时文件，不在缓存里攒垃圾
                                tempFile.delete()
                                throw e
                            }
                        }

                        "chatbox" -> {
                            // Chatbox Backup v2：处理 ZIP 文件
                            val tempFile =
                                File(context.cacheDir, "temp_chatbox_${System.currentTimeMillis()}.zip")

                            try {
                                context.contentResolver.openInputStream(sourceUri)?.use { inputStream ->
                                    FileOutputStream(tempFile).use { outputStream ->
                                        inputStream.copyTo(outputStream)
                                    }
                                }

                                vm.restoreFromChatBox(tempFile)
                            } finally {
                                tempFile.delete()
                            }
                        }

                        "deepseek" -> {
                            deepSeekImportResult = vm.restoreFromDeepSeek(sourceUri)
                        }

                        "cherry" -> {
                            // Cherry Studio导入：处理zip文件
                            val tempFile =
                                File(context.cacheDir, "temp_cherry_${System.currentTimeMillis()}.zip")

                            context.contentResolver.openInputStream(sourceUri)?.use { inputStream ->
                                FileOutputStream(tempFile).use { outputStream ->
                                    inputStream.copyTo(outputStream)
                                }
                            }

                            // 从Cherry Studio备份恢复
                            vm.restoreFromCherryStudio(tempFile)

                            // 清理临时文件
                            tempFile.delete()
                        }
                    }

                    if (!awaitingRestoreConfirm && importType != "deepseek") {
                        toaster.show(
                            context.getString(R.string.backup_page_restore_success),
                            type = ToastType.Success
                        )
                        onShowRestartDialog()
                    }
                }.onFailure { e ->
                    e.printStackTrace()
                    toaster.show(
                        context.getString(R.string.backup_page_restore_failed, e.message ?: ""),
                        type = ToastType.Error
                    )
                }
                isRestoring = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CardGroup(
            title = { Text(stringResource(R.string.backup_page_local_backup_export)) },
        ) {
            backupContentItem(
                options = WebDavConfig.BackupItem.entries,
                selected = selectedBackupItems,
                onChange = { vm.updateLocalBackupItems(it) },
            ) { item ->
                when (item) {
                    WebDavConfig.BackupItem.DATABASE -> stringResource(R.string.backup_page_chat_records)
                    WebDavConfig.BackupItem.FILES -> stringResource(R.string.backup_page_files)
                }
            }
            item(
                onClick = if (!isExporting) {
                    {
                        val timestamp = LocalDateTime.now()
                            .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
                        createDocumentLauncher.launch("rikkahub_backup_$timestamp.zip")
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_local_backup_export)) },
                supportingContent = {
                    Column {
                        Text(
                            if (isExporting) {
                                stringResource(R.string.backup_page_exporting)
                            } else {
                                stringResource(R.string.backup_page_export_desc)
                            }
                        )
                        Text(
                            text = me.rerere.rikkahub.data.export.BackupCatalog.SENSITIVE_DATA_WARNING,
                            fontSize = 12.sp,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                },
                leadingContent = { BackupActionIcon(HugeIcons.FileExport, loading = isExporting) },
            )

            item(
                onClick = if (!isRestoring) {
                    {
                        showImportConfirmDialog = true
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_local_backup_import)) },
                supportingContent = {
                    Text(
                        if (isRestoring && importType == "local") {
                            stringResource(R.string.backup_page_importing)
                        } else {
                            stringResource(R.string.backup_page_import_desc)
                        }
                    )
                },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "local")
                },
            )
        }

        CardGroup(
            title = { Text(stringResource(R.string.backup_page_import_from_other_app)) },
        ) {
            item(
                onClick = if (!isRestoring) {
                    {
                        importType = "deepseek"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_import_from_deepseek)) },
                supportingContent = {
                    Text(stringResource(R.string.backup_page_import_deepseek_desc))
                },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "deepseek")
                },
            )

            item(
                onClick = if (!isRestoring) {
                    {
                        importType = "chatbox"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_import_from_chatbox)) },
                supportingContent = { Text(stringResource(R.string.backup_page_import_chatbox_desc)) },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "chatbox")
                },
            )

            item(
                onClick = if (!isRestoring) {
                    {
                        importType = "cherry"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_import_from_cherry_studio)) },
                supportingContent = { Text(stringResource(R.string.backup_page_import_cherry_studio_desc)) },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "cherry")
                },
            )
        }

        // 恢复前的退路：BackupManager 在开始恢复前，会把当时的数据另存一份到 cacheDir/pre-restore。
        // 这里只给看和分享，不给删——真恢复出问题时，这是唯一能退回去的东西。
        val preRestoreFiles = remember(isRestoring) {
            runCatching {
                File(context.cacheDir, "pre-restore")
                    .listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".zip") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(5)
            }.getOrNull().orEmpty()
        }

        CardGroup(
            title = { Text("恢复前的退路") },
        ) {
            if (preRestoreFiles.isEmpty()) {
                item(
                    headlineContent = { Text("还没有") },
                    supportingContent = { Text("以后每次恢复前，App 会自动把当时的数据存一份放这里。") },
                    leadingContent = { BackupActionIcon(HugeIcons.FileExport, loading = false) },
                )
            } else {
                preRestoreFiles.forEach { file ->
                    item(
                        onClick = {
                            runCatching { shareFile(context, file) }
                                .onFailure {
                                    toaster.show(
                                        "分享失败：${it.message ?: "未知原因"}",
                                        type = ToastType.Error
                                    )
                                }
                        },
                        headlineContent = { Text(file.name.removeSuffix(".zip")) },
                        supportingContent = {
                            Text("${file.length() / 1024 / 1024} MB · 点一下可以分享出去")
                        },
                        leadingContent = { BackupActionIcon(HugeIcons.FileExport, loading = false) },
                    )
                }
            }
        }
    }

    deepSeekImportResult?.let { result ->
        AlertDialog(
            onDismissRequest = { deepSeekImportResult = null },
            title = { Text(stringResource(R.string.backup_page_import_deepseek_complete)) },
            text = {
                Text(
                    stringResource(
                        R.string.backup_page_import_deepseek_summary,
                        result.importedConversations,
                        result.skippedExistingConversations,
                        result.skippedEmptyConversations,
                        result.missingAttachments,
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { deepSeekImportResult = null }) {
                    Text(stringResource(R.string.confirm))
                }
            },
        )
    }

    if (showImportConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showImportConfirmDialog = false },
            title = { Text(stringResource(R.string.backup_page_local_backup_import)) },
            text = { Text(stringResource(R.string.backup_page_import_overwrite_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showImportConfirmDialog = false
                        importType = "local"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportConfirmDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // 取消 / 关掉清单：删掉临时文件，别留下垃圾
    val discardPendingRestore: () -> Unit = {
        pendingInventory = null
        pendingLocalRestore?.delete()
        pendingLocalRestore = null
    }

    val inventory = pendingInventory
    val pendingFile = pendingLocalRestore
    if (inventory != null && pendingFile != null) {
        AlertDialog(
            onDismissRequest = discardPendingRestore,
            title = { Text("这份备份里有什么") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (inventory.error != null) {
                        Text("这个文件读不出来，可能不是备份。")
                        Text("原因：${inventory.error}")
                    } else {
                        BackupInventoryLine(
                            label = "对话记录（数据库）",
                            present = inventory.hasDatabase,
                            size = inventory.databaseSize,
                        )
                        BackupInventoryLine(
                            label = "往昔记忆（archive/state.json）",
                            present = inventory.hasArchive,
                            size = inventory.archiveSize,
                            countApprox = inventory.archiveCountApprox,
                        )
                        BackupInventoryLine(
                            label = "后花园（garden/entries.json）",
                            present = inventory.hasGarden,
                            size = inventory.gardenSize,
                            countApprox = inventory.gardenCountApprox,
                        )
                        BackupInventoryLine(
                            label = "家园存档（homestead/state.json）",
                            present = inventory.hasHomestead,
                            size = 0L,
                        )
                        BackupInventoryLine(
                            label = "设置（settings.json）",
                            present = inventory.hasSettings,
                            size = 0L,
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text("其他文件：${inventory.otherFileCount} 个 · ${formatBytes(inventory.otherBytes)}")
                        Text("合计：${inventory.fileCount} 个文件 · ${formatBytes(inventory.totalBytes)}")
                        Text("恢复时会按上方「本地备份」里勾选的项目来恢复。")
                    }
                }
            },
            confirmButton = {
                if (inventory.error != null) {
                    TextButton(onClick = discardPendingRestore) {
                        Text("知道了")
                    }
                } else {
                    TextButton(
                        onClick = {
                            pendingInventory = null
                            pendingLocalRestore = null
                            scope.launch {
                                isRestoring = true
                                runCatching {
                                    vm.restoreFromLocalFile(pendingFile)
                                    toaster.show(
                                        context.getString(R.string.backup_page_restore_success),
                                        type = ToastType.Success
                                    )
                                    onShowRestartDialog()
                                }.onFailure { e ->
                                    e.printStackTrace()
                                    toaster.show(
                                        context.getString(R.string.backup_page_restore_failed, e.message ?: ""),
                                        type = ToastType.Error
                                    )
                                }
                                // 恢复成功或失败，临时文件都不再需要
                                pendingFile.delete()
                                isRestoring = false
                            }
                        }
                    ) {
                        Text("恢复这份备份")
                    }
                }
            },
            dismissButton = {
                // 读不出来的时候只留一个「知道了」，不给「取消」这种看不出区别的按钮
                if (inventory.error == null) {
                    TextButton(onClick = discardPendingRestore) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            },
        )
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.CHINA, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.CHINA, "%.1f MB", mb)
    return String.format(Locale.CHINA, "%.2f GB", mb / 1024.0)
}

/** 清单里的一行：没有就写「没有」，有就带大小，能数条数的再带「约 N 条」。 */
@Composable
private fun BackupInventoryLine(
    label: String,
    present: Boolean,
    size: Long,
    countApprox: Int? = null,
) {
    val text = if (!present) {
        "$label：没有"
    } else {
        buildString {
            append(label).append("：有")
            if (size > 0L) append(" · ").append(formatBytes(size))
            if (countApprox != null && countApprox > 0) {
                append(" · 约 ").append(countApprox).append(" 条")
            }
        }
    }
    Text(text)
}
