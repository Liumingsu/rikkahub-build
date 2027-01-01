package me.rerere.rikkahub.ui.pages.privacy

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.garden.GardenStore
import me.rerere.rikkahub.data.privacy.PrivacyState
import me.rerere.rikkahub.data.privacy.PrivacyStore
import me.rerere.rikkahub.data.privacy.ProbeLevel
import me.rerere.rikkahub.data.privacy.SettingChanges
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid

/** 私密聊天列表项：只保留页面展示需要的字段。 */
data class PrivacyChatItem(
    val id: String,
    val title: String,
    val updateAt: Long,
)

/** 私密后花园列表项：只保留页面展示需要的字段。 */
data class PrivacyGardenItem(
    val id: String,
    val title: String,
    val kindLabel: String,
)

/** 自检探针的展示等级。 */
enum class ProbeLevelUi { OK, INFO, WARN }

/** 自检探针的展示模型。 */
data class ProbeItemUi(
    val level: ProbeLevelUi,
    val text: String,
)

/** 修改记录的展示模型。 */
data class SettingChangeEntryUi(
    val id: String,
    val title: String,
    val createdAt: Long,
    val undone: Boolean,
    val lines: List<String>,
)

/**
 * 隐私室的状态持有者：页面只保留渲染与对话框/草稿等瞬时输入，
 * 隐私清单读写、聊天和日记读取都从这里进出。
 */
class PrivacyVM(
    private val appContext: Context,
    private val scope: CoroutineScope,
) {
    private val conversationDao: ConversationDAO by lazy {
        GlobalContext.get().get<ConversationDAO>()
    }

    private var state by mutableStateOf(PrivacyStore.load(appContext))

    val boundaryEnabled: Boolean get() = state.boundaryEnabled
    val boundaryNote: String get() = state.boundaryNote
    val defaultBoundaryNote: String = PrivacyStore.DEFAULT_BOUNDARY_NOTE

    var chats by mutableStateOf<List<PrivacyChatItem>>(emptyList())
        private set
    var chatsLoading by mutableStateOf(true)
        private set
    var gardenEntries by mutableStateOf<List<PrivacyGardenItem>>(emptyList())
        private set

    fun load(assistantId: Uuid = Uuid.NIL) {
        scope.launch {
            chats = runCatching { conversationDao.getAll().first() }
                .getOrElse { emptyList() }
                .sortedByDescending { it.updateAt }
                .map { PrivacyChatItem(id = it.id, title = it.title, updateAt = it.updateAt) }
            chatsLoading = false
            gardenEntries = runCatching { GardenStore.all(appContext, assistantId) }
                .getOrElse { emptyList() }
                .map { PrivacyGardenItem(id = it.id, title = it.title, kindLabel = it.kind.label) }
        }
    }

    private fun persist(transform: (PrivacyState) -> PrivacyState) {
        state = PrivacyStore.update(appContext, transform)
    }

    fun setBoundaryEnabled(enabled: Boolean) {
        persist { it.copy(boundaryEnabled = enabled) }
    }

    fun saveBoundaryNote(note: String) {
        persist { it.copy(boundaryNote = note) }
    }

    fun isPrivateChat(chatId: String): Boolean =
        PrivacyStore.isPrivateChat(state, chatId)

    fun setPrivateChat(chatId: String, checked: Boolean) {
        persist { s ->
            s.copy(
                privateChatIds = if (checked) s.privateChatIds + chatId
                else s.privateChatIds - chatId
            )
        }
    }

    fun isPrivateGarden(entryId: String): Boolean =
        PrivacyStore.isPrivateGarden(state, entryId)

    fun setPrivateGarden(entryId: String, checked: Boolean) {
        persist { s ->
            s.copy(
                privateGardenIds = if (checked) s.privateGardenIds + entryId
                else s.privateGardenIds - entryId
            )
        }
    }
}

/**
 * 设置小助手的状态持有者：设置流、撤销日志和自检探针都在这里访问，
 * 页面只渲染展示模型并转发按钮操作。
 */
class SettingChangesVM(
    private val appContext: Context,
    private val scope: CoroutineScope,
) {
    private val settingsStore: SettingsStore by lazy {
        GlobalContext.get().get<SettingsStore>()
    }
    private var settings = settingsStore.settingsFlow.value

    var probes by mutableStateOf(buildProbes())
        private set
    var entries by mutableStateOf(loadEntries())
        private set
    var undoingId by mutableStateOf<String?>(null)
        private set

    init {
        scope.launch {
            settingsStore.settingsFlow.collect { next ->
                if (next != settings) {
                    settings = next
                    probes = buildProbes()
                }
            }
        }
    }

    private fun buildProbes(): List<ProbeItemUi> =
        SettingChanges.probe(settings).map { probe ->
            ProbeItemUi(
                level = when (probe.level) {
                    ProbeLevel.OK -> ProbeLevelUi.OK
                    ProbeLevel.INFO -> ProbeLevelUi.INFO
                    ProbeLevel.WARN -> ProbeLevelUi.WARN
                },
                text = probe.text,
            )
        }

    private fun loadEntries(): List<SettingChangeEntryUi> {
        val log = SettingChanges.load(appContext)
        val entryLines = log.entries.associate { it.id to SettingChanges.describeEntry(it) }
        return log.entries.map { entry ->
            SettingChangeEntryUi(
                id = entry.id,
                title = entry.title,
                createdAt = entry.createdAt,
                undone = entry.undone,
                lines = entryLines[entry.id].orEmpty(),
            )
        }
    }

    fun refreshProbes() {
        probes = buildProbes()
    }

    fun undo(entryId: String) {
        if (undoingId == null) {
            undoingId = entryId
            scope.launch {
                val result = SettingChanges.undo(
                    context = appContext,
                    entryId = entryId,
                    settingsStore = settingsStore,
                )
                entries = loadEntries()
                undoingId = null
                Toast.makeText(appContext, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }
}
