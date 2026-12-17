package me.rerere.rikkahub.data.ai

import me.rerere.rikkahub.data.privacy.PrivacyStore
import me.rerere.rikkahub.data.memory.NowCardOptions
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.agent.AgentHooks
import me.rerere.ai.agent.AgentRequest
import me.rerere.ai.agent.RetryPolicy
import me.rerere.ai.agent.StepRequest
import me.rerere.ai.agent.expandNotices
import me.rerere.ai.agent.withRetry
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.limitContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.prompts.buildMemoryConflictPrompt
import me.rerere.rikkahub.data.ai.prompts.buildMemoryPrompt
import me.rerere.rikkahub.data.ai.tools.ChatToolFactory
import me.rerere.rikkahub.data.ai.transformers.Base64ImageToLocalFileTransformer
import me.rerere.rikkahub.data.ai.transformers.DocumentAsPromptTransformer
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.NowPlayingTransformer
import me.rerere.rikkahub.data.ai.transformers.OcrTransformer
import me.rerere.rikkahub.data.ai.transformers.OutputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.PlaceholderTransformer
import me.rerere.rikkahub.data.ai.transformers.PresenceTransformer
import me.rerere.rikkahub.data.ai.transformers.PromptInjectionTransformer
import me.rerere.rikkahub.data.ai.transformers.RegexOutputTransformer
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.ai.transformers.ThinkTagTransformer
import me.rerere.rikkahub.data.ai.transformers.TimeReminderTransformer
import me.rerere.rikkahub.data.ai.transformers.WorkspaceReminderTransformer
import me.rerere.rikkahub.data.ai.transformers.onGenerationFinish
import me.rerere.rikkahub.data.ai.transformers.transformThinkTags
import me.rerere.rikkahub.data.ai.transformers.transforms
import me.rerere.rikkahub.data.ai.transformers.visualTransforms
import me.rerere.rikkahub.data.archive.ArchiveHandoff
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.memory.MemoryConflict
import me.rerere.rikkahub.data.memory.MemoryConflictStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.data.voice.VoiceModeRuntime
import kotlin.time.Clock
import kotlin.uuid.Uuid

private const val TAG = "ChatRequestFactory"
private const val CLOUD_MEMORY_FALLBACK =
    "【本次没取到记忆】（云端记忆暂时没取到，别当成没有；想回忆什么可以先用 memory_search 或 memory_context 查一下）"

/**
 * 一轮对话的请求上下文，按会话固定的配置解析一次。
 *
 * 正常对话和压缩用同一份上下文组装请求，系统提示词、工具定义、参数和 sessionId 都相同，
 * 压缩请求的前缀才能和上一轮对话一致，命中提示词缓存。
 */
class ChatTurnContext(
    val settings: Settings,
    val assistant: Assistant,
    val model: Model,
    val providerSetting: ProviderSetting,
    val conversationId: Uuid,
    val conversationSystemPrompt: String?,
    val workspaceCwd: String?,
    val memories: List<MemoryFile>,
    val tools: List<Tool>,
    /** 本轮自动召回渲染好的提示块；仅 AutoRecallMode.ON 且有结果时非空，SHADOW/OFF 为 null */
    val autoRecallBlock: String? = null,
    /** 该记忆库当前的冲突记录；无冲突时为空 */
    val conflicts: List<MemoryConflict> = emptyList(),
    /** 本轮从云端记忆库取回的提示块；云端记忆未启用或本轮无正常用户消息时为 null */
    val cloudMemoryBlock: String? = null,
    /** 云端记忆已启用（即便本轮未拿到块）时不要再注入本地记忆提示词 */
    val cloudMemoryActive: Boolean = false,
    /** 新窗第一轮：从往昔带过来的最近几轮对话（内部消息，只进请求不进对话记录） */
    val archiveHandoff: List<UIMessage> = emptyList(),
)

/** 把会话变成发给模型的请求：系统提示词、上下文裁剪、输入输出转换都在这里 */
class ChatRequestFactory(
    private val context: Context,
    private val providerManager: ProviderManager,
    private val usageRecorder: UsageRecorder,
    private val chatToolFactory: ChatToolFactory,
    private val memoryRepository: MemoryRepository,
    templateTransformer: TemplateTransformer,
    workspaceRepository: WorkspaceRepository,
) {
    private val inputTransformers: List<InputMessageTransformer> = listOf(
        TimeReminderTransformer,
        PromptInjectionTransformer,
        PlaceholderTransformer,
        DocumentAsPromptTransformer,
        OcrTransformer,
        templateTransformer,
        WorkspaceReminderTransformer(workspaceRepository),
        PresenceTransformer,
        NowPlayingTransformer,
    )

    private val outputTransformers: List<OutputMessageTransformer> = listOf(
        ThinkTagTransformer,
        Base64ImageToLocalFileTransformer,
        RegexOutputTransformer,
    )

    /**
     * 解析本轮的助手、模型、记忆和工具；MCP 服务名不合法时抛出 InvalidMcpServerNamesException。
     *
     * [autoRecallAllowed] 默认 true；上下文压缩路径显式传 false。
     * 工具结果续轮、仅通知轮、助手重新生成轮（末条为 ASSISTANT）由 [autoRecallQuery] 根据会话末尾消息自行排除。
     */
    suspend fun createContext(
        settings: Settings,
        conversation: Conversation,
        autoRecallAllowed: Boolean = true,
    ): ChatTurnContext {
        // 模型、思考级别、搜索、工具等以会话上固定的配置为准
        val assistant = settings.getAssistantOf(conversation)
        val model = settings.getChatModelOf(conversation)
            ?: throw IllegalStateException("No chat model selected")
        val provider = model.findProvider(settings.providers) ?: error("Provider not found")
        val tools = chatToolFactory.createTools(
            settings = settings,
            assistant = assistant,
            model = model,
            conversationId = conversation.id,
            workspaceCwd = conversation.workspaceCwd,
        )
        val cloudActive = settings.cloudMemoryEnabled && MemoryCloudClient.isConfigured()
        val recallMode = assistant.autoRecallMode
        val memoryConflicts = if (!cloudActive && assistant.enableMemory) {
            withContext(Dispatchers.IO) { MemoryConflictStore.list(assistant.memoryId) }
        } else {
            emptyList()
        }
        val recallBlock: String? = if (!cloudActive && autoRecallAllowed && recallMode != AutoRecallMode.OFF) {
            val query = autoRecallQuery(conversation)
            if (query == null) {
                Log.i(TAG, "autoRecall skipped: no normal user turn (mode=${recallMode.name})")
                null
            } else {
                prefetchAutoRecall(
                    tools = tools,
                    query = query,
                    mode = recallMode,
                    assistantId = assistant.id.toString(),
                    maxEntries = assistant.autoRecallMaxEntries,
                    cooldownHours = assistant.autoRecallCooldownHours,
                    skipGreeting = assistant.autoRecallSkipGreeting,
                    conflictMemoryId = assistant.memoryId.takeIf { assistant.enableMemory },
                )
            }
        } else {
            null
        }
        val cloudMemoryBlock: String? = if (cloudActive) {
            val query = autoRecallQuery(conversation)
            val lastNode = conversation.messageNodes.lastOrNull()
            val lastMessage = lastNode?.messages?.getOrNull(lastNode.selectIndex)
            val noticeTurn = query == null &&
                lastMessage?.role == MessageRole.USER && lastMessage.isNoticeOnly
            if (query == null && !noticeTurn) {
                Log.i(TAG, "cloud memory skipped: no normal user turn")
                null
            } else {
                try {
                    withTimeoutOrNull(10_000) {
                        if (noticeTurn) {
                            // 独处/心跳这类没有用户输入的轮：给最近发生的 + 刚捞到的素材
                            MemoryCloudClient.context(q = "", k = 0, recent = 4, candidates = 6)
                        } else {
                            MemoryCloudClient.context(q = query.orEmpty(), k = 6, recent = 3, candidates = 3)
                        }
                    }?.takeIf { it.isNotBlank() } ?: CLOUD_MEMORY_FALLBACK
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "cloud memory context failed", e)
                    CLOUD_MEMORY_FALLBACK
                }
            }
        } else {
            null
        }
        // 新窗开头几轮：把往昔里最近一段对话的最后几轮原样带进请求，接上之前的语气和内容
        val ownMessageCount = conversation.currentMessages.count {
            (it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT) && !it.isNoticeOnly
        }
        val archiveHandoff: List<UIMessage> = if (ArchiveHandoff.shouldAttach(ownMessageCount)) {
            withContext(Dispatchers.IO) { ArchiveHandoff.buildMessages(context) }
        } else {
            emptyList()
        }
        return ChatTurnContext(
            settings = settings,
            assistant = assistant,
            model = model,
            providerSetting = provider,
            conversationId = conversation.id,
            conversationSystemPrompt = conversation.customSystemPrompt,
            workspaceCwd = conversation.workspaceCwd,
            memories = if (!cloudActive && assistant.enableMemory) {
                PrivacyStore.filterMemoryFiles(
                    context,
                    assistant.memoryId,
                    memoryRepository.getFiles(assistant.memoryId),
                )
            } else emptyList(),
            tools = tools,
            autoRecallBlock = recallBlock,
            conflicts = memoryConflicts,
            cloudMemoryBlock = cloudMemoryBlock,
            cloudMemoryActive = cloudActive,
            archiveHandoff = archiveHandoff,
        )
    }

    /**
     * 本轮交给 runAgent 的请求和钩子。[messages] 的最后一条是助手消息时从它继续，否则新建一条助手消息。
     * [processingStatus] 用来显示 OCR 这类输入转换的进度；[takePendingParts] 取出要在请求模型前写进助手消息的通知。
     * [pauseAfterTools] 在一批工具执行完之后调用，返回 true 时这次运行以 Paused 结束。
     */
    fun createAgent(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        processingStatus: MutableStateFlow<String?>,
        takePendingParts: suspend () -> List<UIMessagePart> = { emptyList() },
        pauseAfterTools: (UIMessage) -> Boolean = { false },
    ): Pair<AgentRequest, AgentHooks> {
        val request = AgentRequest(
            provider = usageRecorder.wrap(
                providerManager.getProviderByType(turn.providerSetting),
                UsageTag(UsageSource.CHAT, turn.assistant.id, turn.conversationId),
            ),
            providerSetting = turn.providerSetting,
            messages = messages,
            tools = turn.tools,
            stream = turn.assistant.streamOutput,
            retry = turn.settings.retryPolicy(),
        )
        val hooks = object : AgentHooks {
            override suspend fun prepareStep(messages: List<UIMessage>): StepRequest {
                Log.i(TAG, "prepareStep: ${turn.model.id}")
                return buildStep(turn, messages, processingStatus)
            }

            override suspend fun previewStep(message: UIMessage, newPartsFrom: Int) =
                message.transformNewParts(newPartsFrom) {
                    it.visualTransforms(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                }

            override suspend fun finishStep(message: UIMessage, newPartsFrom: Int) =
                message.transformNewParts(newPartsFrom) {
                    it.transforms(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                        .visualTransforms(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                        .onGenerationFinish(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                }

            override suspend fun pendingParts() = takePendingParts()

            override suspend fun shouldPause(message: UIMessage) = pauseAfterTools(message)
        }
        return request to hooks
    }

    /**
     * 生成压缩摘要。
     *
     * 请求按正常对话组装（系统提示词、工具定义、参数和 sessionId 都相同），只在末尾追加压缩指令，
     * 前缀与上一轮对话一致，可以命中提示词缓存，模型也能看到工具调用和结果。
     * 工具定义必须保留：它属于请求前缀，去掉或改动 tool_choice 都会让缓存失效。
     */
    suspend fun generateCompressionSummary(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        compressPrompt: String,
    ): String {
        // 组装请求要把全部历史过一遍输入转换器，长对话要算好几秒：不能放在调用方的主线程上，
        // 这段纯计算里也检查不到取消。放进独立的协程，调用方取消时 await 立刻返回、不用等它算完；
        // 没算完的那份同时被取消，在下一个挂起点停下，最迟在发出请求之前
        val work = CoroutineScope(Dispatchers.IO).async { requestCompressionSummary(turn, messages, compressPrompt) }
        return try {
            work.await()
        } finally {
            work.cancel()
        }
    }

    private suspend fun requestCompressionSummary(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        compressPrompt: String,
    ): String {
        val (requestMessages, params) = buildStep(turn, messages)
        // 压缩指令不经过输入转换器，模板转换器会把其中的花括号当成模板语法
        val result = withRetry(
            policy = turn.settings.retryPolicy(),
            onRetry = { Log.w(TAG, "Compression request failed, retrying in ${it.delay}", it.cause) },
        ) {
            usageRecorder.wrap(
                providerManager.getProviderByType(turn.providerSetting),
                UsageTag(UsageSource.COMPRESSION, turn.assistant.id, turn.conversationId),
            ).generateText(
                providerSetting = turn.providerSetting,
                messages = requestMessages + UIMessage.user(compressPrompt),
                // 助手的输出上限是给聊天回复定的，结构化摘要写不完会被截断；max_tokens 不属于请求前缀，改了不影响缓存
                params = params.copy(maxTokens = null),
            )
        }
        val summary = result.message.compressionSummaryOrNull()
            ?: error(context.getString(R.string.chat_page_compress_tool_call_response))
        return summary.ifBlank { error("Failed to generate compressed summary") }
    }

    /** 一步请求实际发出的消息和参数；正常对话和压缩共用，二者的请求前缀必须一致才能命中提示词缓存 */
    private suspend fun buildStep(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        processingStatus: MutableStateFlow<String?> = MutableStateFlow(null),
    ): StepRequest {
        val assistant = turn.assistant
        val transformedMessages = buildList {
            val system = buildString {
                val effectiveSystemPrompt =
                    if (assistant.allowConversationSystemPrompt && !turn.conversationSystemPrompt.isNullOrBlank()) {
                        turn.conversationSystemPrompt
                    } else {
                        assistant.systemPrompt
                    }
                if (effectiveSystemPrompt.isNotBlank()) {
                    append(effectiveSystemPrompt)
                }

                // 记忆
                if (!turn.cloudMemoryBlock.isNullOrBlank()) {
                    appendLine()
                    append(turn.cloudMemoryBlock)
                    if (turn.cloudMemoryBlock != CLOUD_MEMORY_FALLBACK) {
                        appendLine()
                        append("（以上记忆来自小手机云端记忆库；记忆库是你自己的，写不写由你定：想留就用 memory_write，记错了用 memory_update 改原来那条，不想留了用 memory_delete 移出。诉诉让你记住、提醒或安排事情时，也先写一条记忆，再视需要调待办或未来指令工具。）")
                    }
                } else if (!turn.cloudMemoryActive && assistant.enableMemory) {
                    appendLine()
                    append(
                        buildMemoryPrompt(
                            files = turn.memories,
                            memoryId = turn.assistant.memoryId,
                            conversationId = turn.conversationId.toString(),
                            nowCard = NowCardOptions(
                                enabled = turn.assistant.enableNowCard,
                                closingEnabled = turn.assistant.enableNowCardClosing,
                            ),
                        )
                    )
                    if (turn.conflicts.isNotEmpty()) {
                        appendLine()
                        append(buildMemoryConflictPrompt(turn.conflicts))
                    }
                }
                val privacyBlock = PrivacyStore.buildPromptBlock(context)
                if (privacyBlock.isNotBlank()) {
                    appendLine()
                    append(privacyBlock)
                }
                // 自动召回（仅 ON 时非空；紧跟内置记忆之后、工具说明之前）
                turn.autoRecallBlock?.let { block ->
                    appendLine()
                    append(block)
                }
                // 工具prompt
                turn.tools.forEach { tool ->
                    appendLine()
                    append(tool.systemPrompt(turn.model, messages))
                }
                // 语音通话模式：只在系统提示词末尾注入一次（稳定前缀，不随轮次追加），
                // 通话结束后不再注入；调用首轮与结束各引起一次前缀变化，期间每轮相同
                VoiceModeRuntime.promptFor(turn.conversationId)?.let { prompt ->
                    appendLine()
                    append(prompt)
                }
            }
            if (system.isNotBlank()) {
                add(UIMessage.system(prompt = system).copy(isSynthetic = true))
            }
            addAll(messages.limitContext(assistant.contextMessageLimit).withContinuationHint())
        }.transforms(
            transformers = inputTransformers,
            context = context,
            model = turn.model,
            assistant = assistant,
            settings = turn.settings,
            processingStatus = processingStatus,
            workspaceCwd = turn.workspaceCwd,
        ).expandNotices()
        val requestMessages = if (turn.archiveHandoff.isEmpty()) {
            transformedMessages
        } else {
            // 往昔交接的几轮接在系统提示词后面、本轮对话前面，像之前就聊过一样
            val leadingSystem = if (transformedMessages.firstOrNull()?.role == MessageRole.SYSTEM) 1 else 0
            buildList {
                addAll(transformedMessages.take(leadingSystem))
                addAll(turn.archiveHandoff)
                addAll(transformedMessages.drop(leadingSystem))
            }
        }
        val params = TextGenerationParams(
            model = turn.model,
            temperature = assistant.temperature,
            topP = assistant.topP,
            maxTokens = assistant.maxTokens,
            tools = turn.tools,
            reasoningLevel = assistant.reasoningLevel,
            customHeaders = buildList {
                addAll(assistant.customHeaders)
                addAll(turn.model.customHeaders)
            },
            customBody = buildList {
                addAll(assistant.customBodies)
                addAll(turn.model.customBodies)
            },
            sessionId = turn.conversationId.toString(),
        )
        return StepRequest(requestMessages, params)
    }
}

private const val CONTINUATION_HINT =
    "The conversation history before this point was replaced by the summary above. " +
        "If a task was in progress, continue it from where it left off: do not reply to the summary itself, " +
        "and do not ask the user to repeat anything."

/**
 * 检查点后面不是用户消息时（一轮中途压缩，后面直接是助手的回复或什么都没有），告诉模型接着干活，
 * 否则它会把摘要当成用户发来的内容去回应。
 *
 * 按"后面不是用户消息"而不是"在末尾"判断：这一轮之后的请求里检查点仍然带着这段话，前缀不变，不影响提示词缓存。
 */
internal fun List<UIMessage>.withContinuationHint(): List<UIMessage> {
    val index = indexOfLast { it.isContextCheckpoint }
    if (index < 0 || getOrNull(index + 1)?.role == MessageRole.USER) return this
    val checkpoint = this[index]
    return toMutableList().also {
        it[index] = checkpoint.copy(parts = checkpoint.parts + UIMessagePart.Text(CONTINUATION_HINT))
    }
}

/**
 * 取出压缩请求回复里的摘要正文。
 *
 * 指令要求不调用工具，模型仍可能发起调用。这时附带的文本只是"我先看看文件"之类的说明，
 * 当成摘要保存会让之后的请求丢掉全部历史，所以返回 null 交给调用方报错。
 * 压缩请求不经过输出转换器，正文开头的 <think> 思考内容也要在这里剥掉，否则会存进摘要。
 */
internal fun UIMessage.compressionSummaryOrNull(): String? {
    if (getTools().isNotEmpty()) return null
    return listOf(this)
        .transformThinkTags(now = Clock.System.now(), generationFinished = true)
        .single()
        .toText()
        .trim()
}

/**
 * 输出转换只处理这一步新生成的 part：之前步骤的内容已经处理过，再处理一遍会让正则这类改写叠加，
 * 也能让每一步开头的 <think> 都被识别出来。
 */
internal suspend fun UIMessage.transformNewParts(
    newPartsFrom: Int,
    transform: suspend (List<UIMessage>) -> List<UIMessage>,
): UIMessage {
    val transformed = transform(listOf(copy(parts = parts.drop(newPartsFrom)))).single()
    return transformed.copy(parts = parts.take(newPartsFrom) + transformed.parts)
}

/** 标题、建议、记忆整理这类后台请求的参数：只带模型自己的自定义请求头和请求体 */
internal fun backgroundTextGenerationParams(
    model: Model,
    sessionId: Uuid,
    reasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
): TextGenerationParams = TextGenerationParams(
    model = model,
    reasoningLevel = reasoningLevel,
    customHeaders = model.customHeaders,
    customBody = model.customBodies,
    sessionId = sessionId.toString(),
)

internal fun Settings.retryPolicy() =
    if (networkSetting.enableAutoRetry) RetryPolicy.NETWORK else RetryPolicy.NONE
