package me.rerere.rikkahub.ui.pages.setting

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.Settings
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
import org.koin.compose.koinInject

/**
 * 页面参数仍沿用原来的类型（typealias 保持公开签名不变），
 * 这样页面文件本身不需要直接 import data/Koin。
 */
typealias OldChatSettingsStore = SettingsStore
typealias OldChatConversationRepository = ConversationRepository
typealias OldChatFilesManager = FilesManager

/** 默认参数里的 Koin 取用集中放在 VM 文件里，页面只保留同名参数与默认调用。 */
@Composable
fun oldChatInjectSettingsStore(): SettingsStore = koinInject()

@Composable
fun oldChatInjectConversationRepository(): ConversationRepository = koinInject()

@Composable
fun oldChatInjectFilesManager(): FilesManager = koinInject()

/** 助手选择器的一行：只带 id、名称与是否选中，页面不接触 Assistant。 */
data class OldChatAssistantUi(
    val id: Uuid,
    val name: String,
    val selected: Boolean,
)

/** 预览里一条对话的展示信息，页面不接触 OldChatConversationInfo。 */
data class OldChatConversationUi(
    val key: String,
    val title: String,
    val sourceName: String,
    val messageCount: Int,
    val alreadyImported: Boolean,
)

/** 预览展示模型：页面只读字符串、布尔量与数量。 */
data class OldChatPreviewUi(
    val conversations: List<OldChatConversationUi>,
    val emptyConversationCount: Int,
    val warnings: List<String>,
)

/** 导入结果展示模型。 */
data class OldChatImportResultUi(
    val imported: Int,
    val skippedExisting: Int,
    val skippedEmpty: Int,
    val missingAttachments: Int,
    val warnings: List<String>,
)

private fun OldChatPreview.toUi(): OldChatPreviewUi = OldChatPreviewUi(
    conversations = conversations.map { info ->
        OldChatConversationUi(
            key = info.key,
            title = info.title,
            sourceName = info.source.displayName,
            messageCount = info.messageCount,
            alreadyImported = info.alreadyImported,
        )
    },
    emptyConversationCount = emptyConversationCount,
    warnings = warnings,
)

private fun OldChatImportResult.toUi(): OldChatImportResultUi = OldChatImportResultUi(
    imported = imported,
    skippedExisting = skippedExisting,
    skippedEmpty = skippedEmpty,
    missingAttachments = missingAttachments,
    warnings = warnings,
)

/**
 * 设置 → 旧聊天导入的状态持有者：文件拷贝/解析、预览、勾选、导入、助手与设置读取都在这里。
 * 用页面传入的 [CoroutineScope]（rememberCoroutineScope）承载协程，页面离开组合时工作随之取消；
 * 不新增 Koin 绑定，依赖由公开页面参数的既有默认值传入。
 */
class SettingOldChatImportVM(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val settingsStore: SettingsStore,
    private val conversationRepository: ConversationRepository,
    private val filesManager: FilesManager,
) {
    // 设置只在 VM 内读；页面只拿 assistantOptions / selectedAssistantName 两个展示字段
    private var settings: Settings = settingsStore.settingsFlow.value
    private var targetAssistantId: Uuid? = null
    var assistantOptions by mutableStateOf<List<OldChatAssistantUi>>(emptyList())
        private set
    var selectedAssistantName by mutableStateOf("")
        private set

    // 文件、预览、进度与结果
    var fileName by mutableStateOf<String?>(null)
        private set
    private var tempFile: File? = null
    var preview by mutableStateOf<OldChatPreviewUi?>(null)
        private set
    var selectedKeys by mutableStateOf<Set<String>>(emptySet())
        private set
    var isParsing by mutableStateOf(false)
        private set
    var isImporting by mutableStateOf(false)
        private set
    val isBusy: Boolean get() = isParsing || isImporting
    var errorMessage by mutableStateOf<String?>(null)
        private set
    var progressText by mutableStateOf<String?>(null)
        private set
    var result by mutableStateOf<OldChatImportResultUi?>(null)
        private set

    init {
        // 与原页面 collectAsState() 的初始值一致：先取 settingsFlow 当前值，再持续收集更新
        applySettings(settingsStore.settingsFlow.value)
        scope.launch {
            settingsStore.settingsFlow.collect { next -> applySettings(next) }
        }
    }

    private fun applySettings(next: Settings) {
        settings = next
        recomputeAssistant()
    }

    private fun recomputeAssistant() {
        val current = settings
        val selectedAssistantId = targetAssistantId ?: current.assistantId
        val selectedAssistant = current.assistants.firstOrNull { it.id == selectedAssistantId }
            ?: current.getCurrentAssistant()
        selectedAssistantName = selectedAssistant.name
        assistantOptions = current.assistants.map { assistant ->
            OldChatAssistantUi(
                id = assistant.id,
                name = assistant.name,
                selected = assistant.id == selectedAssistantId,
            )
        }
    }

    fun selectAssistant(id: Uuid) {
        targetAssistantId = id
        recomputeAssistant()
    }

    /**
     * 页面选择器拿到 URI 后交给这里。忙碌时忽略；其余流程与原文件选择回调完全一致。
     */
    fun onFilePicked(uri: Uri) {
        if (isParsing || isImporting) return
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
                val copied = copyUriToCache(appContext, uri)
                tempFile = copied
                fileName = originalName
                progressText = "正在读取文件…"
                val loaded = OldChatImporter.preview(
                    file = copied,
                    isExisting = { id -> conversationRepository.existsConversationById(id) },
                    onProgress = { count -> progressText = "已读出 $count 条对话…" },
                )
                preview = loaded.toUi()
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

    fun toggleConversation(key: String) {
        if (isBusy) return
        val info = preview?.conversations?.firstOrNull { it.key == key } ?: return
        if (info.alreadyImported) return
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }

    fun selectAll() {
        val loaded = preview ?: return
        selectedKeys = loaded.conversations
            .filter { !it.alreadyImported }
            .map { it.key }
            .toSet()
    }

    fun clearSelection() {
        selectedKeys = emptySet()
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
                result = summary.toUi()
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

    /** 页面离开组合时清理临时文件（对应原页面的 DisposableEffect）。 */
    fun onDispose() {
        tempFile?.delete()
    }
}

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
