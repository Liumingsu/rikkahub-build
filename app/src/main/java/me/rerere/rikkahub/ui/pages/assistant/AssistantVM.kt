package me.rerere.rikkahub.ui.pages.assistant

import android.content.Context
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.activeAssistants
import me.rerere.rikkahub.data.dream.DreamWorker
import me.rerere.rikkahub.data.followup.FollowUpScheduler
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopStore
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopWorker
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.data.heartbeat.HeartbeatWorker
import me.rerere.rikkahub.data.notify.NotifyUserNotifier
import me.rerere.rikkahub.data.presence.PresenceScheduler
import me.rerere.rikkahub.data.proactive.ProactiveLifeScheduler
import me.rerere.rikkahub.data.schedule.FutureInstructionStore
import me.rerere.rikkahub.data.schedule.FutureInstructionWorker
import me.rerere.rikkahub.data.todo.TodoAlarm
import me.rerere.rikkahub.data.todo.TodoStore
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.service.ChatService

class AssistantVM(
    private val settingsStore: SettingsStore,
    private val chatService: ChatService,
    private val filesManager: FilesManager,
    private val appScope: AppScope,
    private val context: Context,
) : ViewModel() {
    val settings: StateFlow<Settings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, Settings.dummy())

    fun updateSettings(fn: (Settings) -> Settings) {
        viewModelScope.launch {
            settingsStore.update(fn)
        }
    }

    fun addAssistant(assistant: Assistant) {
        viewModelScope.launch {
            settingsStore.update { it.copy(assistants = it.assistants.plus(assistant)) }
        }
    }

    fun removeAssistant(assistant: Assistant) {
        // 助手从列表移除后用户无法再次触发清理，放到应用级作用域里，离开页面也要跑完
        appScope.launch {
            // 在同一次更新里按最新列表检查，连续删除时不会把最后一个助手也删掉
            var removed: Assistant? = null
            settingsStore.update { settings ->
                val target = settings.assistants.find { it.id == assistant.id }
                if (target == null || settings.assistants.size <= 1) return@update settings
                // 至少要留一个可聊的助手；归档助手可以删，但最后一个活跃助手不能删
                if (target.archivedAt == null && settings.activeAssistants.size <= 1) return@update settings
                removed = target
                settings.copy(assistants = settings.assistants.filter { it.id != target.id })
            }
            // 只有真的删掉了才清理关联数据
            val target = removed ?: return@launch
            cleanupAssistantFiles(target)
            chatService.deleteConversationsOfAssistant(target.id)
        }
    }

    private fun cleanupAssistantFiles(assistant: Assistant) {
        val uris = buildList {
            (assistant.avatar as? Avatar.Image)?.let { add(it.url.toUri()) }
            assistant.background?.let { add(it.toUri()) }
        }

        if (uris.isNotEmpty()) {
            filesManager.deleteChatFiles(uris)
        }
    }

    fun copyAssistant(assistant: Assistant) {
        viewModelScope.launch {
            val copiedAssistant = assistant.copy(
                id = kotlin.uuid.Uuid.random(),
                name = "${assistant.name} (Clone)",
                avatar = if (assistant.avatar is Avatar.Image) Avatar.Dummy else assistant.avatar,
                archivedAt = null,
            )
            settingsStore.update { it.copy(assistants = it.assistants.plus(copiedAssistant)) }
        }
    }

    /** 归档助手：保留所有数据与对话，停止后台任务，并从活跃选择器中隐藏。 */
    fun archiveAssistant(assistant: Assistant) {
        viewModelScope.launch {
            var archived = false
            settingsStore.update { settings ->
                val target = settings.assistants.find { it.id == assistant.id }
                if (target == null || target.archivedAt != null) return@update settings
                if (settings.activeAssistants.size <= 1) return@update settings
                val now = System.currentTimeMillis()
                val updated = settings.assistants.map {
                    if (it.id == target.id) it.copy(archivedAt = now) else it
                }
                val nextCurrent = if (settings.assistantId == target.id) {
                    updated.firstOrNull { it.archivedAt == null }?.id ?: settings.assistantId
                } else {
                    settings.assistantId
                }
                archived = true
                settings.copy(assistants = updated, assistantId = nextCurrent)
            }
            if (archived) cancelAssistantWork(assistant.id)
        }
    }

    fun restoreAssistant(assistant: Assistant) {
        viewModelScope.launch {
            var restored = false
            settingsStore.update { settings ->
                val target = settings.assistants.find { it.id == assistant.id } ?: return@update settings
                if (target.archivedAt == null) return@update settings
                restored = true
                settings.copy(assistants = settings.assistants.map {
                    if (it.id == assistant.id) it.copy(archivedAt = null) else it
                })
            }
            if (restored) resumeAssistantWork(assistant.id)
        }
    }

    private fun cancelAssistantWork(id: kotlin.uuid.Uuid) {
        val app = context.applicationContext
        HeartbeatWorker.cancel(app, id)
        HeartbeatLoopWorker.cancel(app, id)
        DreamWorker.cancel(app, id)
        FollowUpScheduler.cancelAll(app, id)
        PresenceScheduler.cancel(app, id)
        ProactiveLifeScheduler.cancel(app, id)
        runCatching {
            FutureInstructionStore.all(app, id).forEach { FutureInstructionWorker.cancel(app, it.id) }
        }
        runCatching {
            TodoStore.load(app, id)
            TodoStore.items(id).value.forEach { TodoAlarm.cancel(app, it.id, id) }
        }
        runCatching { NotifyUserNotifier.cancelAllPending(app, id.toString()) }
    }

    /** 恢复归档助手后，把它原本开启的定时器与队列按各自启停状态重新挂回。 */
    private fun resumeAssistantWork(id: kotlin.uuid.Uuid) {
        val app = context.applicationContext
        runCatching {
            val settings = settingsStore.settingsFlow.value
            if (settings.getAssistantById(id)?.archivedAt != null) return
            if (HeartbeatLoopStore.isEnabled(app, id)) HeartbeatLoopWorker.ensureScheduled(app, id)
            if (HeartbeatStore.isEnabled(app, id)) HeartbeatWorker.ensureScheduled(app, id)
            DreamWorker.ensureScheduled(app, id)
            FollowUpScheduler.reschedule(app, id)
            FollowUpScheduler.ensureScheduled(app, id)
            PresenceScheduler.reschedule(app, id)
            ProactiveLifeScheduler.ensureScheduled(app, id)
            FutureInstructionWorker.rescheduleAll(app)
            TodoAlarm.rescheduleAll(app)
        }
    }
}
