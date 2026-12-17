package me.rerere.rikkahub.ui.pages.assistant.detail

import android.util.Log
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.ai.MemoryConsolidationStatus
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.memory.MemoryConflict
import me.rerere.rikkahub.data.memory.MemoryConflictStore
import me.rerere.rikkahub.data.memory.MemoryTrash
import me.rerere.rikkahub.data.memory.TrashedMemory
import me.rerere.rikkahub.data.memory.UnresolvedItem
import me.rerere.rikkahub.data.memory.UnresolvedStore
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import kotlin.uuid.Uuid

private const val TAG = "AssistantDetailVM"

class AssistantDetailVM(
    private val id: String,
    private val settingsStore: SettingsStore,
    private val memoryRepository: MemoryRepository,
    private val memoryConsolidationScheduler: MemoryConsolidationScheduler,
    private val filesManager: FilesManager,
    private val skillManager: SkillManager,
    private val workspaceRepository: WorkspaceRepository,
) : ViewModel() {
    private val assistantId = Uuid.parse(id)

    private val _skills = MutableStateFlow<List<SkillMetadata>>(emptyList())
    val skills = _skills.asStateFlow()

    private val _trash = MutableStateFlow<List<TrashedMemory>>(emptyList())
    val trash = _trash.asStateFlow()

    private val _unresolved = MutableStateFlow<List<UnresolvedItem>>(emptyList())
    val unresolved = _unresolved.asStateFlow()

    private val _conflicts = MutableStateFlow<List<MemoryConflict>>(emptyList())
    val conflicts = _conflicts.asStateFlow()

    val settings: StateFlow<Settings> =
        settingsStore.settingsFlow.stateIn(viewModelScope, SharingStarted.Eagerly, Settings.dummy())

    val mcpServerConfigs = settingsStore
        .settingsFlow.map { settings ->
            settings.mcpServers
        }.stateIn(
            scope = viewModelScope, started = SharingStarted.Eagerly, initialValue = emptyList()
        )

    val assistant: StateFlow<Assistant> = settingsStore
        .settingsFlow
        .map { settings ->
            settings.assistants.find { it.id == assistantId } ?: Assistant()
        }.stateIn(
            scope = viewModelScope, started = SharingStarted.Eagerly, initialValue = Assistant()
        )

    val memories = assistant
        .flatMapLatest { currentAssistant ->
            memoryRepository.getFilesFlow(memoryIdOf(currentAssistant))
        }
        .stateIn(
            scope = viewModelScope, started = SharingStarted.Eagerly, initialValue = emptyList()
        )

    val memoryConsolidation: StateFlow<MemoryConsolidationStatus> = assistant
        .flatMapLatest { currentAssistant ->
            memoryConsolidationScheduler.statusOf(memoryIdOf(currentAssistant))
        }
        .stateIn(
            scope = viewModelScope, started = SharingStarted.Eagerly, initialValue = MemoryConsolidationStatus()
        )

    val providers = settingsStore
        .settingsFlow
        .map { settings ->
            settings.providers
        }.stateIn(
            scope = viewModelScope, started = SharingStarted.Eagerly, initialValue = emptyList()
        )

    val tags = settingsStore
        .settingsFlow
        .map { settings ->
            settings.assistantTags
        }.stateIn(
            scope = viewModelScope, started = SharingStarted.Eagerly, initialValue = emptyList()
        )

    val workspaces: StateFlow<List<WorkspaceEntity>> = workspaceRepository
        .listFlow()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList(),
        )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _skills.value = skillManager.listSkills()
            _trash.value = MemoryTrash.list(memoryIdOf(assistant.value))
            _unresolved.value = UnresolvedStore.list()
            _conflicts.value = memoryRepository.scanConflicts(memoryIdOf(assistant.value))
        }
    }

    fun updateTags(tagIds: List<Uuid>, tags: List<Tag>) {
        viewModelScope.launch {
            settingsStore.update { it.copy(assistantTags = tags) }
            update(
                assistant.value.copy(
                    tags = tagIds.toList()
                )
            )
            Log.d(TAG, "updateTags: ${tagIds.joinToString(",")}")
            cleanupUnusedTags()
        }
    }

    fun cleanupUnusedTags() {
        viewModelScope.launch {
            settingsStore.update { settings ->
                val validTagIds = settings.assistantTags.map { it.id }.toSet()

                // 清理 assistant 中的无效 tag id
                val cleanedAssistants = settings.assistants.map { assistant ->
                    val validTags = assistant.tags.filter { tagId ->
                        validTagIds.contains(tagId)
                    }
                    if (validTags.size != assistant.tags.size) {
                        assistant.copy(tags = validTags)
                    } else {
                        assistant
                    }
                }

                // 获取清理后的 assistant 中使用的 tag id
                val usedTagIds = cleanedAssistants.flatMap { it.tags }.toSet()

                // 清理未使用的 tags
                val cleanedTags = settings.assistantTags.filter { tag ->
                    usedTagIds.contains(tag.id)
                }

                // 检查是否需要更新
                val needUpdateAssistants = cleanedAssistants != settings.assistants
                val needUpdateTags = cleanedTags.size != settings.assistantTags.size

                if (needUpdateAssistants || needUpdateTags) {
                    settings.copy(
                        assistants = cleanedAssistants,
                        assistantTags = cleanedTags
                    )
                } else {
                    settings
                }
            }
        }
    }

    fun update(assistant: Assistant) {
        viewModelScope.launch {
            var replaced: Assistant? = null
            settingsStore.update { settings ->
                settings.copy(
                    assistants = settings.assistants.map {
                        if (it.id == assistant.id) {
                            replaced = it
                            assistant
                        } else {
                            it
                        }
                    })
            }
            replaced?.let { old ->
                checkAvatarDelete(old = old, new = assistant) // 删除旧头像
                checkBackgroundDelete(old = old, new = assistant) // 删除旧背景
            }
        }
    }

    // 助手还没加载出来时 assistant 是个占位对象，记忆库要按页面拿到的 assistantId 来定位
    private fun memoryIdOf(assistant: Assistant) = if (assistant.useGlobalMemory) {
        MemoryRepository.GLOBAL_MEMORY_ID
    } else {
        assistantId.toString()
    }

    /** 当前助手读写的记忆库 */
    val memoryId: String get() = memoryIdOf(assistant.value)

    /** 整理所有待整理的对话，并把整个记忆库清理一遍 */
    fun organizeMemory() {
        memoryConsolidationScheduler.organize(memoryId)
    }

    fun deleteMemory(memory: MemoryFile) {
        viewModelScope.launch {
            val memoryId = memoryIdOf(assistant.value)
            memoryRepository.deleteFile(memoryId, memory.path)
            _trash.value = withContext(Dispatchers.IO) { MemoryTrash.list(memoryId) }
        }
    }

    /** 从回收站找回：整份内容恢复到原路径（同名文件已存在时按版本冲突处理，不会覆盖）。 */
    fun restoreTrashed(item: TrashedMemory) {
        viewModelScope.launch {
            val memoryId = memoryIdOf(assistant.value)
            if (item.memoryId != memoryId) return@launch
            val result = memoryRepository.writeFile(
                assistantId = memoryId,
                path = item.path,
                content = item.content,
                ifVersion = MemoryRepository.NEW_FILE_VERSION,
            )
            if (result is MemoryWriteResult.Success) {
                withContext(Dispatchers.IO) { MemoryTrash.remove(item.id) }
            }
            _trash.value = withContext(Dispatchers.IO) { MemoryTrash.list(memoryId) }
        }
    }

    fun removeTrashed(item: TrashedMemory) {
        val memoryId = memoryIdOf(assistant.value)
        viewModelScope.launch(Dispatchers.IO) {
            MemoryTrash.remove(item.id)
            _trash.value = MemoryTrash.list(memoryId)
        }
    }

    fun refreshTrash() {
        val memoryId = memoryIdOf(assistant.value)
        viewModelScope.launch(Dispatchers.IO) {
            _trash.value = MemoryTrash.list(memoryId)
        }
    }

    fun addUnresolved(title: String, detail: String) {
        viewModelScope.launch(Dispatchers.IO) {
            UnresolvedStore.add(title, detail)
            _unresolved.value = UnresolvedStore.list()
        }
    }

    fun toggleUnresolved(item: UnresolvedItem) {
        viewModelScope.launch(Dispatchers.IO) {
            UnresolvedStore.setResolved(item.id, !item.resolved)
            _unresolved.value = UnresolvedStore.list()
        }
    }

    fun removeUnresolved(item: UnresolvedItem) {
        viewModelScope.launch(Dispatchers.IO) {
            UnresolvedStore.remove(item.id)
            _unresolved.value = UnresolvedStore.list()
        }
    }

    /** 重新扫一遍当前记忆库，页面在记忆变化时调用。 */
    fun refreshConflicts() {
        val memoryId = memoryIdOf(assistant.value)
        viewModelScope.launch(Dispatchers.IO) {
            _conflicts.value = memoryRepository.scanConflicts(memoryId)
        }
    }

    /** 记下用户对一条冲突的选择（以新为准 / 以旧为准 / 两条都留）。 */
    fun resolveConflict(conflict: MemoryConflict, status: String) {
        val memoryId = memoryIdOf(assistant.value)
        viewModelScope.launch(Dispatchers.IO) {
            MemoryConflictStore.resolve(conflict.id, status)
            _conflicts.value = MemoryConflictStore.list(memoryId)
        }
    }

    fun checkAvatarDelete(old: Assistant, new: Assistant) {
        if (old.avatar is Avatar.Image && old.avatar != new.avatar) {
            filesManager.deleteChatFiles(listOf(old.avatar.url.toUri()))
        }
    }

    fun checkBackgroundDelete(old: Assistant, new: Assistant) {
        val oldBackground = old.background
        val newBackground = new.background

        if (oldBackground != null && oldBackground != newBackground) {
            try {
                val oldUri = oldBackground.toUri()
                if (oldUri.scheme == "content" || oldUri.scheme == "file") {
                    filesManager.deleteChatFiles(listOf(oldUri))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to delete background file: $oldBackground", e)
            }
        }
    }
}
