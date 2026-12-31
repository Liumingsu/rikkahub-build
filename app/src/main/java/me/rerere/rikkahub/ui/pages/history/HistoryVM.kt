package me.rerere.rikkahub.ui.pages.history

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.toJavaLocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import java.time.LocalDateTime
import kotlin.uuid.Uuid

private const val TAG = "HistoryVM"

data class MessageHistoryItem(
    val conversationId: Uuid,
    val conversationTitle: String,
    val nodeId: Uuid,
    val messageId: Uuid,
    val role: MessageRole,
    val text: String,
    val time: LocalDateTime,
)

data class MessageHistoryState(
    val isLoading: Boolean = false,
    val items: List<MessageHistoryItem> = emptyList(),
    val error: String? = null,
    val assistantName: String = "",
)

class HistoryVM(
    private val conversationRepo: ConversationRepository,
    private val settingsStore: SettingsStore,
    private val chatService: ChatService,
) : ViewModel() {
    val assistant = settingsStore.settingsFlow
        .map { it.getCurrentAssistant() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val conversations = assistant.flatMapLatest { assistant ->
        conversationRepo.getConversationsOfAssistant(assistant?.id ?: Uuid.random())
    }.catch {
        Log.e(TAG, "Error: ${it.message}")
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _messageHistory = MutableStateFlow(MessageHistoryState())
    val messageHistory: StateFlow<MessageHistoryState> = _messageHistory.asStateFlow()
    private var messageHistoryJob: Job? = null

    /** 读当前助手的全部会话，把每条 user/assistant 消息摊平成 continuity 风格的聊天记录。 */
    fun refreshMessageHistory() {
        messageHistoryJob?.cancel()
        messageHistoryJob = viewModelScope.launch {
            val currentAssistant = assistant.filterNotNull().first()
            _messageHistory.value = _messageHistory.value.copy(
                isLoading = true,
                error = null,
                assistantName = currentAssistant.name,
            )
            try {
                val items = withContext(Dispatchers.IO) {
                    val summaries = conversationRepo.getConversationsOfAssistant(currentAssistant.id).first()
                    summaries.flatMap { summary ->
                        val full = conversationRepo.getConversationById(summary.id) ?: return@flatMap emptyList()
                        full.messageNodes.mapNotNull { node ->
                            val message = node.messages.getOrNull(node.selectIndex) ?: return@mapNotNull null
                            if (message.role != MessageRole.USER && message.role != MessageRole.ASSISTANT) {
                                return@mapNotNull null
                            }
                            val text = message.historyDisplayText()
                            if (text.isBlank()) return@mapNotNull null
                            MessageHistoryItem(
                                conversationId = full.id,
                                conversationTitle = full.title.ifBlank { summary.title },
                                nodeId = node.id,
                                messageId = message.id,
                                role = message.role,
                                text = text,
                                time = message.createdAt.toJavaLocalDateTime(),
                            )
                        }
                    }.sortedByDescending { it.time }
                }
                _messageHistory.value = _messageHistory.value.copy(
                    isLoading = false,
                    items = items,
                    error = null,
                )
            } catch (e: Exception) {
                Log.e(TAG, "Error loading message history: ${e.message}", e)
                _messageHistory.value = _messageHistory.value.copy(
                    isLoading = false,
                    error = e.message ?: "加载聊天记录失败",
                )
            }
        }
    }

    fun deleteConversations(conversationIds: Collection<Uuid>) {
        viewModelScope.launch {
            conversationIds.forEach { chatService.deleteConversation(it) }
            refreshMessageHistory()
        }
    }

    fun deleteAllConversations() {
        val assistant = assistant.value ?: return
        viewModelScope.launch {
            chatService.deleteConversationsOfAssistant(assistant.id)
            refreshMessageHistory()
        }
    }

    fun togglePinStatus(conversationId: Uuid) {
        viewModelScope.launch {
            chatService.toggleConversationPinned(conversationId)
        }
    }

    fun getPinnedConversations(): Flow<List<Conversation>> =
        conversationRepo.getPinnedConversations()
}

private fun UIMessage.historyDisplayText(): String {
    val text = parts.filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
        .trim()
    val extras = buildList {
        val imageCount = parts.count { it is UIMessagePart.Image }
        if (imageCount > 0) add("[图片]")
        val videoCount = parts.count { it is UIMessagePart.Video }
        if (videoCount > 0) add("[视频]")
        val audioCount = parts.count { it is UIMessagePart.Audio }
        if (audioCount > 0) add("[音频]")
        parts.filterIsInstance<UIMessagePart.Document>().forEach { add("[文件] ${it.fileName}") }
    }
    return buildList {
        if (text.isNotEmpty()) add(text)
        addAll(extras)
    }.joinToString("\n")
}
