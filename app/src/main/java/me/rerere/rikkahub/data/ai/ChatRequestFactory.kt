package me.rerere.rikkahub.data.ai

import me.rerere.rikkahub.data.privacy.PrivacyStore
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.limitContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.ChatToolFactory
import me.rerere.rikkahub.data.ai.tools.groups.buildToolGroupCatalog
import me.rerere.rikkahub.data.ai.tools.groups.resolveExposedTools
import me.rerere.rikkahub.data.ai.transformers.Base64ImageToLocalFileTransformer
import me.rerere.rikkahub.data.ai.transformers.DocumentAsPromptTransformer
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.LorebookEntryEvaluation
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
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadPlanner
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import me.rerere.rikkahub.data.localmemory.LocalMemoryInjection
import me.rerere.rikkahub.data.memory.MemoryInjectionRuntime
import me.rerere.rikkahub.data.recall.UnifiedRecall
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.usage.TurnReceiptRecorder
import me.rerere.rikkahub.data.voice.VoiceModeRuntime
import me.rerere.rikkahub.data.whiff.WhiffRuntime
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.uuid.Uuid

private const val TAG = "ChatRequestFactory"
private const val CLOUD_MEMORY_FALLBACK =
    "【本次没取到记忆】（云端记忆暂时没取到，别当成没有；想回忆什么可以先用 memory_search 或 memory_context 查一下）"
private const val MEMORY_USAGE_HINT =
    "（以上记忆来自小手机云端记忆库；记忆库是你自己的，写不写由你定：想留就用 memory_write，记错了用 memory_update 改原来那条，不想留了用 memory_delete 移出。诉诉让你记住、提醒或安排事情时，也先写一条记忆，再视需要调待办或未来指令工具。）"
private const val MAX_TOOL_RECEIPTS = 6
private const val TOOL_RECEIPT_OUTPUT_CHARS = 360

/** 最近已经执行过的工具回执，供完整历史被压缩后继续作为动态层带给模型。 */
private fun buildToolReceiptLines(messages: List<UIMessage>): List<String> {
    val lines = mutableListOf<String>()
    messages.forEach { message ->
        message.parts.filterIsInstance<UIMessagePart.Tool>().forEach { tool ->
            if (!tool.isExecuted || tool.toolName.isBlank()) return@forEach
            val output = tool.output.filterIsInstance<UIMessagePart.Text>()
                .joinToString(" ") { it.text }
                .replace(Regex("\\s+"), " ")
                .trim()
            if (output.isBlank()) return@forEach
            val input = tool.input.replace(Regex("\\s+"), " ").trim().take(120)
            val line = buildString {
                append("- ")
                append(tool.toolName)
                if (input.isNotBlank() && input != "{}") {
                    append("（").append(input).append("）")
                }
                append(" → ")
                append(output.take(TOOL_RECEIPT_OUTPUT_CHARS))
                if (output.length > TOOL_RECEIPT_OUTPUT_CHARS) append("…")
            }
            lines += line
        }
    }
    return lines.distinct().takeLast(MAX_TOOL_RECEIPTS)
}

private fun buildToolReceiptBlock(lines: List<String>): String =
    "以下是你之前调用工具留下的回执（历史动作，不是本轮新动作；只是提醒你之前做过/知道什么，需要细节或重新确认时再用工具查原始来源）：\n" +
        lines.joinToString("\n")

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
    val tools: List<Tool>,
    /** 本轮从云端记忆库取回的提示块；云端记忆未启用或本轮无正常用户消息时为 null */
    val cloudMemoryBlock: String? = null,
    /** 新窗第一轮：从往昔带过来的最近几轮对话（内部消息，只进请求不进对话记录） */
    val archiveHandoff: List<UIMessage> = emptyList(),
    /** 本轮本机长期记忆注入块；自动回忆开关关闭/非正常用户轮次/无命中时为 null */
    val localMemoryBlock: String? = null,
    /** 完整对话里最近已经执行的工具回执（不含尚未执行的调用）。 */
    val toolReceiptLines: List<String> = emptyList(),
    /** 本轮旧事浮现（whiff）块：往昔原文、云端记忆、摘要/心跳、本机记忆；助手关闭、私密会话、非普通用户轮次或无命中时为 null */
    val whiffBlock: String? = null,
    /** 本轮独立统一召回块；仅在助手关闭 whiff 时使用（开启时并入 whiffBlock） */
    val unifiedRecallBlock: String? = null,
    /** 先生读完全部往昔与旧心跳后留下的压缩总摘要；只在先生的对话里固定带上 */
    val selfSummaryBlock: String? = null,
    /** 普通对话按业务域延迟提供工具；约定白名单等固定工具集合的轮次为 false，原样直给。 */
    val toolGroupingEnabled: Boolean = false,
)

/** 把会话变成发给模型的请求：系统提示词、上下文裁剪、输入输出转换都在这里 */
class ChatRequestFactory(
    private val context: Context,
    private val providerManager: ProviderManager,
    private val usageRecorder: UsageRecorder,
    private val chatToolFactory: ChatToolFactory,
    templateTransformer: TemplateTransformer,
    workspaceRepository: WorkspaceRepository,
    private val turnReceiptRecorder: TurnReceiptRecorder? = null,
) {
    private val _requestContexts = MutableStateFlow<Map<Uuid, ChatRequestSnapshot>>(emptyMap())

    /** 每个会话最后一次实际请求的快照，供「本轮上下文」查看器读取 */
    val requestContexts: StateFlow<Map<Uuid, ChatRequestSnapshot>> = _requestContexts.asStateFlow()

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
     * 解析本轮的助手、模型、云端记忆和工具；MCP 服务名不合法时抛出 InvalidMcpServerNamesException。
     *
     * [autoRecallAllowed] 默认 true；上下文压缩、助手重新生成轮显式传 false，跳过云端记忆注入。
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
        val toolAssembly = chatToolFactory.createTools(
            settings = settings,
            assistant = assistant,
            model = model,
            conversationId = conversation.id,
            workspaceCwd = conversation.workspaceCwd,
        )
        // #217 × #220：当前会话若在「隐私室」标为私密，不自动向云端请求记忆（避免把私密会话的 query 发出去）；
        // 与本地长期记忆的隐私门槛同口径（conversation.id.toString()）；主动工具 memory_search 不受影响。
        val privateConversation = runCatching {
            conversation.id.toString() in PrivacyStore.load(context).privateChatIds
        }.getOrDefault(false)
        val cloudActive = settings.cloudMemoryEnabled && MemoryCloudClient.isConfigured() && !privateConversation
        /** 本轮云端记忆为何没走本地预算器（null = 正常拿到原文块，或本轮不适用 / 本来就没启用）。 */
        var cloudMemoryFallbackReason: String? = null
        // #220：云端召回仍走原路径（k/recent/candidates、10s 超时、失败静默回退），只把拿到的 block 交给本地预算器
        // 做「固定类型顺序 + 分层预算 + 摘要优先 + 必带不截断」；超时/失败/空块仍返回原 CLOUD_MEMORY_FALLBACK 文案。
        val rawCloudMemoryBlock: String? = if (cloudActive) {
            val query = if (autoRecallAllowed) autoRecallQuery(conversation) else null
            val lastNode = conversation.messageNodes.lastOrNull()
            val lastMessage = lastNode?.messages?.getOrNull(lastNode.selectIndex)
            val noticeTurn = query == null &&
                lastMessage?.role == MessageRole.USER && lastMessage.isNoticeOnly
            if (query == null && !noticeTurn) {
                Log.i(TAG, "cloud memory skipped: no normal user turn")
                runCatching {
                    MemoryInjectionRuntime.recordSkipped(
                        context,
                        "本轮不是普通用户轮次（工具续轮 / 仅通知 / 重生成等），未请求云端记忆",
                    )
                }.onFailure { Log.w(TAG, "record memory skipped trace failed", it) }
                null
            } else {
                try {
                    val fetched = withTimeoutOrNull(10_000) {
                        if (noticeTurn) {
                            // 独处/心跳这类没有用户输入的轮：给最近发生的 + 刚捞到的素材
                            MemoryCloudClient.context(q = "", k = 0, recent = 4, candidates = 6, character = CloudMemoryIdentity.characterFor(assistant))
                        } else {
                            MemoryCloudClient.context(q = query.orEmpty(), k = 6, recent = 3, candidates = 3, character = CloudMemoryIdentity.characterFor(assistant))
                        }
                    }
                    when {
                        fetched == null -> {
                            cloudMemoryFallbackReason = "云端记忆请求超时（10 秒），沿用原回退文案；聊天照常发出"
                            null
                        }
                        fetched.isBlank() -> {
                            cloudMemoryFallbackReason = "云端返回空记忆块，沿用原回退文案；聊天照常发出"
                            null
                        }
                        else -> fetched
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "cloud memory context failed", e)
                    cloudMemoryFallbackReason = "云端记忆请求失败（${e.javaClass.simpleName}），沿用原回退文案；聊天照常发出"
                    null
                }
            }
        } else {
            if (privateConversation) {
                runCatching {
                    MemoryInjectionRuntime.recordSkipped(
                        context,
                        "当前会话已标为私密（隐私室），默认不自动注入云端记忆；需要时可用 memory_search 按需取回",
                    )
                }.onFailure { Log.w(TAG, "record memory privacy skipped trace failed", it) }
            } else if (!settings.cloudMemoryEnabled) {
                runCatching { MemoryInjectionRuntime.recordDisabled(context, "设置里「聊天使用云端记忆」总开关已关闭") }
                    .onFailure { Log.w(TAG, "record memory disabled trace failed", it) }
            } else {
                runCatching { MemoryInjectionRuntime.recordDisabled(context, "云端记忆地址或口令未配置（BuildConfig）") }
                    .onFailure { Log.w(TAG, "record memory disabled trace failed", it) }
            }
            null
        }
        // 先生每轮固定带上他读完往昔后留下的压缩总摘要；这是“他自己是谁”的底稿，不靠话题碰巧命中。
        // 总摘要只属于先生（liuxingzhou）；统一召回不再返回它，避免重复或串给别的助手。
        val selfSummaryBlock: String? = if (
            CloudMemoryIdentity.characterFor(assistant) == CloudMemoryIdentity.JIAREN
        ) {
            runCatching {
                val read = HeartbeatSelfReadStore.load(context)
                HeartbeatSelfReadPlanner.heartbeatSelfSummary(read)
                    .trim()
                    .takeIf { it.isNotBlank() }
            }.onFailure {
                Log.w(TAG, "load self-read summary for chat failed", it)
            }.getOrNull()
        } else {
            null
        }
        val cloudMemoryBlock: String? = when {
            cloudMemoryFallbackReason != null -> {
                val reason = cloudMemoryFallbackReason.orEmpty()
                runCatching { MemoryInjectionRuntime.recordFallback(context, reason) }
                    .onFailure { Log.w(TAG, "record memory fallback trace failed", it) }
                CLOUD_MEMORY_FALLBACK
            }
            rawCloudMemoryBlock != null -> try {
                // 本地预算器异常不影响聊天：退回云端原文透传（旧行为）
                MemoryInjectionRuntime.planAndRecord(
                    context = context,
                    cloudBlock = rawCloudMemoryBlock,
                    character = CloudMemoryIdentity.characterFor(assistant),
                ).block
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "cloud memory injection planner failed; pass raw cloud block", e)
                rawCloudMemoryBlock
            }
            else -> null
        }
        val localMemoryBlock: String? = if (autoRecallAllowed) {
            val localQuery = autoRecallQuery(conversation)
            if (localQuery != null) {
                withTimeoutOrNull(2_500) {
                    LocalMemoryInjection.buildBlock(
                        context = context,
                        assistantId = assistant.id.toString(),
                        conversationId = conversation.id.toString(),
                        query = localQuery,
                    )
                }?.takeIf { it.isNotBlank() }
            } else null
        } else null
        // 最近执行过的工具回执：被压缩/裁出窗口之后，仍作为动态层让模型知道自己做过什么。
        val toolReceiptLines = buildToolReceiptLines(conversation.currentMessages)
        // whiff 开启时，摘要/心跳的统一召回并入“旧事浮现（whiff）”，不再单独再注入一遍；
        // 关闭 whiff 的助手仍保留原来的独立统一召回块。
        val unifiedRecallBlock: String? = if (
            autoRecallAllowed && !privateConversation && !assistant.enableWhiff
        ) {
            val recallQuery = autoRecallQuery(conversation)
            if (recallQuery != null) {
                withTimeoutOrNull(2_000) {
                    val result = UnifiedRecall.search(
                        context = context,
                        query = recallQuery,
                        limit = 8,
                        assistantId = assistant.id.toString(),
                        // 本机记忆若已由专用注入块带进本轮，就不再在统一块里重复一次。
                        includeLocalMemory = localMemoryBlock.isNullOrBlank(),
                        // 总摘要已固定注入先生对话；不再让统一召回重复带回，也不向别的助手返回先生的自述。
                        includeHeartbeatFinal = false,
                    )
                    UnifiedRecall.buildBlock(result)
                }?.takeIf { it.isNotBlank() }
            } else null
        } else null
        // 新窗开头几轮：把往昔里最近一段对话的最后几轮原样带进请求，接上之前的语气和内容
        val ownMessageCount = conversation.currentMessages.count {
            (it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT) && !it.isNoticeOnly
        }
        val archiveHandoff: List<UIMessage> = if (ArchiveHandoff.shouldAttach(ownMessageCount)) {
            withContext(Dispatchers.IO) {
                // 自动收录后往昔里也有本窗自己的消息：交接时排除本窗，免得把本窗当往昔带回来
                ArchiveHandoff.buildMessages(context, excludeSessionId = conversation.id.toString())
            }
        } else {
            emptyList()
        }
        // 本轮请求里已经带上的云端记忆、本机记忆、旧日摘要或往昔交接，不再让 whiff 重复说一遍
        val alreadyInContext = buildString {
            cloudMemoryBlock?.takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
            localMemoryBlock?.takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
            unifiedRecallBlock?.takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
            selfSummaryBlock?.takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
            archiveHandoff.forEach { message ->
                message.parts.filterIsInstance<UIMessagePart.Text>().forEach { part ->
                    append(part.text).append('\n')
                }
            }
        }
        // 旧事浮现（whiff）：每轮自动把往昔、云端记忆、摘要/心跳和本机记忆里相关的旧事带回请求；失败静默跳过
        val whiffBlock: String? = if (assistant.enableWhiff) {
            try {
                WhiffRuntime.recall(
                    context = context,
                    settings = settings,
                    assistant = assistant,
                    conversation = conversation,
                    autoRecallAllowed = autoRecallAllowed,
                    alreadyInContext = alreadyInContext,
                    // 本机记忆若已由专用注入块带进本轮，就不再在 whiff 里重复一次。
                    includeLocalMemory = localMemoryBlock.isNullOrBlank(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "whiff recall failed", e)
                null
            }
        } else null
        return ChatTurnContext(
            settings = settings,
            assistant = assistant,
            model = model,
            providerSetting = provider,
            conversationId = conversation.id,
            conversationSystemPrompt = conversation.customSystemPrompt,
            workspaceCwd = conversation.workspaceCwd,
            tools = toolAssembly.tools,
            cloudMemoryBlock = cloudMemoryBlock,
            archiveHandoff = archiveHandoff,
            localMemoryBlock = localMemoryBlock,
            toolReceiptLines = toolReceiptLines,
            whiffBlock = whiffBlock,
            unifiedRecallBlock = unifiedRecallBlock,
            selfSummaryBlock = selfSummaryBlock,
            toolGroupingEnabled = toolAssembly.groupToolsEnabled,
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
            tools = exposedToolsForStep(turn, messages),
            stream = turn.assistant.streamOutput,
            retry = turn.settings.retryPolicy(),
        )
        val hooks = object : AgentHooks {
            override suspend fun prepareStep(messages: List<UIMessage>): StepRequest {
                Log.i(TAG, "prepareStep: ${turn.model.id}")
                return buildStep(turn, messages, processingStatus, recordSnapshot = true)
            }

            override suspend fun previewStep(message: UIMessage, newPartsFrom: Int) =
                message.transformNewParts(newPartsFrom) {
                    it.visualTransforms(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                }

            override suspend fun finishStep(message: UIMessage, newPartsFrom: Int): UIMessage {
                val finished = message.transformNewParts(newPartsFrom) {
                    it.transforms(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                        .visualTransforms(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                        .onGenerationFinish(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                }
                recordRequestUsage(turn.conversationId, finished.lastUsage ?: finished.usage)
                runCatching {
                    turnReceiptRecorder?.onStepFinished(
                        conversationId = turn.conversationId.toString(),
                        message = finished,
                        usedStreaming = turn.assistant.streamOutput,
                    )
                }
                return finished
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

    /**
     * 用当前助手、当前模型和完整上下文在后台重写一批历史思考。
     * 只把它当作一次内部整理请求：不携带工具定义，也不把整理结果写进聊天消息。
     */
    suspend fun generateReasoningOptimization(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        instruction: String,
    ): String {
        val work = CoroutineScope(Dispatchers.IO).async {
            requestReasoningOptimization(turn, messages, instruction)
        }
        return try {
            work.await()
        } finally {
            work.cancel()
        }
    }

    private suspend fun requestReasoningOptimization(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        instruction: String,
    ): String {
        val (requestMessages, params) = buildStep(turn, messages)
        val result = withRetry(
            policy = turn.settings.retryPolicy(),
            onRetry = { Log.w(TAG, "Reasoning optimization request failed, retrying in ${it.delay}", it.cause) },
        ) {
            usageRecorder.wrap(
                providerManager.getProviderByType(turn.providerSetting),
                UsageTag(UsageSource.COMPRESSION, turn.assistant.id, turn.conversationId),
            ).generateText(
                providerSetting = turn.providerSetting,
                messages = requestMessages + UIMessage.user(instruction),
                params = params.copy(
                    maxTokens = null,
                    tools = emptyList(),
                    deepSeekReasoningFilter = null,
                ),
            )
        }
        return result.message.parts
            .filterIsInstance<UIMessagePart.Text>()
            .joinToString("\n") { it.text }
            .trim()
    }

    /**
     * 本步实际暴露给模型的工具。
     *
     * 普通对话默认按业务域分组，只暴露两个元工具，当前助手消息里成功拉取过的组再逐组追加；
     * 新的一轮或新回复不会有可继承的助手消息，因此自动回到两个元工具。
     * 约定白名单轮（[ChatTurnContext.toolGroupingEnabled] 为 false）保持原样直给。
     */
    private fun exposedToolsForStep(turn: ChatTurnContext, messages: List<UIMessage>): List<Tool> {
        // 模型本身不支持工具调用时，连元工具也不提供；不同提供商本来也会丢弃 tools，这里提前从上下文与提示词中拿掉。
        if (ModelAbility.TOOL !in turn.model.abilities) return emptyList()
        if (!turn.toolGroupingEnabled) return turn.tools
        val catalog = buildToolGroupCatalog(turn.tools)
        if (catalog.groups.isEmpty()) return emptyList()
        val currentAssistantMessage = messages.lastOrNull()
            ?.takeIf { it.role == MessageRole.ASSISTANT }
        return resolveExposedTools(catalog, currentAssistantMessage) { tool ->
            tool.systemPrompt(turn.model, messages)
        }
    }

    /** 一步请求实际发出的消息和参数；正常对话和压缩共用，二者的请求前缀必须一致才能命中提示词缓存 */
    private suspend fun buildStep(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        processingStatus: MutableStateFlow<String?> = MutableStateFlow(null),
        recordSnapshot: Boolean = false,
    ): StepRequest {
        val assistant = turn.assistant
        val stepTools = exposedToolsForStep(turn, messages)
        val systemSections = mutableListOf<ChatContextSection>()
        val lorebookDecisions = mutableListOf<LorebookEntryEvaluation>()
        // 每轮会变的自我记忆、云端记忆、本机记忆、自动回想、语音提示和当轮时间/状态，
        // 不写进 system（避免破坏提示词缓存），统一声明为动态层后拼到历史末尾。
        val runtimeLayers = mutableListOf<ContextLayer>().apply {
            turn.selfSummaryBlock?.takeIf { it.isNotBlank() }?.let { block ->
                add(ContextLayer(ContextLayerKind.SELF_MEMORY, block))
            }
            turn.cloudMemoryBlock?.takeIf { it.isNotBlank() }?.let { block ->
                add(ContextLayer(ContextLayerKind.CLOUD_MEMORY, block))
                if (block != CLOUD_MEMORY_FALLBACK) {
                    add(ContextLayer(ContextLayerKind.MEMORY_GUIDE, MEMORY_USAGE_HINT))
                }
            }
            val receipts = (turn.toolReceiptLines + buildToolReceiptLines(messages))
                .distinct()
                .takeLast(MAX_TOOL_RECEIPTS)
            if (receipts.isNotEmpty()) {
                add(ContextLayer(ContextLayerKind.TOOL_RECEIPTS, buildToolReceiptBlock(receipts)))
            }
            turn.localMemoryBlock?.takeIf { it.isNotBlank() }?.let { block ->
                add(ContextLayer(ContextLayerKind.LOCAL_MEMORY, block))
            }
            turn.unifiedRecallBlock?.takeIf { it.isNotBlank() }?.let { block ->
                add(ContextLayer(ContextLayerKind.UNIFIED_RECALL, block))
            }
            turn.whiffBlock?.takeIf { it.isNotBlank() }?.let { block ->
                add(ContextLayer(ContextLayerKind.WHIFF, block))
            }
            VoiceModeRuntime.promptFor(turn.conversationId)?.takeIf { it.isNotBlank() }?.let { prompt ->
                add(ContextLayer(ContextLayerKind.VOICE, prompt))
            }
        }
        val transformedMessages = buildList {
            val system = buildString {
                val usingConversationPrompt =
                    assistant.allowConversationSystemPrompt && !turn.conversationSystemPrompt.isNullOrBlank()
                val effectiveSystemPrompt =
                    if (usingConversationPrompt) turn.conversationSystemPrompt.orEmpty() else assistant.systemPrompt
                if (effectiveSystemPrompt.isNotBlank()) {
                    append(effectiveSystemPrompt)
                    systemSections.add(
                        ChatContextSection(
                            label = if (usingConversationPrompt) "对话指令" else "助手提示词",
                            content = effectiveSystemPrompt,
                        )
                    )
                }
                val privacyBlock = PrivacyStore.buildPromptBlock(context)
                if (privacyBlock.isNotBlank()) {
                    appendLine()
                    append(privacyBlock)
                    systemSections.add(ChatContextSection("隐私提示", privacyBlock))
                }
                val userPreferences = assistant.userPreferences.trim()
                if (userPreferences.isNotEmpty()) {
                    appendLine()
                    append(ContextInjection.USER_PREFERENCES_HINT)
                    appendLine()
                    append(userPreferences)
                    systemSections.add(ChatContextSection("长期偏好（userPreferences）", userPreferences))
                }
                // 工具prompt
                stepTools.forEach { tool ->
                    val toolPrompt = tool.systemPrompt(turn.model, messages)
                    if (toolPrompt.isNotBlank()) {
                        appendLine()
                        append(toolPrompt)
                        systemSections.add(ChatContextSection("工具说明 · ${tool.name}", toolPrompt))
                    }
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
            onLorebookDecisions = { decisions -> lorebookDecisions.addAll(decisions) },
        ).expandNotices()
        // 引用快照只在请求副本里注入，不改写会话消息；放在变换器之后保证按最终用户文本拼接
        val quotedMessages = transformedMessages.map { it.withQuotePrompt() }
        // 把紧贴最后一条真实 user 的当轮时间/状态/在听消息挪到末尾；历史里的旧注入保持原位
        val (stableMessages, ambientLayers) = extractLastTurnAmbient(quotedMessages)
        val conversationMessages = if (turn.archiveHandoff.isEmpty()) {
            stableMessages
        } else {
            // 往昔交接的几轮接在系统提示词后面、本轮对话前面，像之前就聊过一样
            val leadingSystem = if (stableMessages.firstOrNull()?.role == MessageRole.SYSTEM) 1 else 0
            buildList {
                addAll(stableMessages.take(leadingSystem))
                addAll(turn.archiveHandoff)
                addAll(stableMessages.drop(leadingSystem))
            }
        }
        val dynamicLayers = ambientLayers + runtimeLayers
        val dynamicSections = ContextInjection.toSections(dynamicLayers)
        val dynamicTail = ContextInjection.buildMessage(dynamicLayers)
        val requestMessages = if (dynamicTail == null) {
            conversationMessages
        } else {
            // 放在最后一条真实 user 之后：工具续轮时它后面还会有本轮的助手调用/工具结果，
            // 这样同一轮各步的前缀保持稳定，模型也是在读到这条上下文后才继续干活
            val lastUserIndex = conversationMessages.indexOfLast {
                it.role == MessageRole.USER && !it.isSynthetic
            }
            buildList {
                if (lastUserIndex < 0) {
                    addAll(conversationMessages)
                    add(dynamicTail)
                } else {
                    addAll(conversationMessages.take(lastUserIndex + 1))
                    add(dynamicTail)
                    addAll(conversationMessages.drop(lastUserIndex + 1))
                }
            }
        }
        val params = TextGenerationParams(
            model = turn.model,
            temperature = assistant.temperature,
            topP = assistant.topP,
            maxTokens = assistant.maxTokens,
            tools = stepTools,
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
            deepSeekReasoningFilter = assistant.deepSeekReasoningFilter,
        )
        if (recordSnapshot) {
            val tools = stepTools.map { tool ->
                val parameters = runCatching { tool.parameters()?.toString().orEmpty() }.getOrDefault("")
                ChatContextTool(
                    name = tool.name,
                    description = tool.description,
                    parameters = parameters,
                )
            }
            val snapshotMessages = requestMessages.map { it.toChatContextMessage() }
            val totalChars = snapshotMessages.sumOf { it.chars } + tools.sumOf { it.chars }
            val toolSource = stepTools.joinToString("\n") { tool ->
                val parameters = runCatching { tool.parameters()?.toString().orEmpty() }.getOrDefault("")
                "${tool.name}\n${tool.description}\n$parameters"
            }
            val prefixSource = buildString {
                requestMessages
                    .filter { it.role == MessageRole.SYSTEM }
                    .forEach { append(it.toText()).append('\n') }
                append(toolSource)
            }
            val fullSource = buildString {
                requestMessages.forEach { message ->
                    append(message.role.name)
                    append('\n')
                    append(message.toChatContextMessage().text)
                    append("\n\n")
                }
                append(toolSource)
            }
            val snapshot = ChatRequestSnapshot(
                at = System.currentTimeMillis(),
                conversationId = turn.conversationId.toString(),
                modelName = turn.model.displayName.ifBlank { turn.model.modelId },
                sections = systemSections.toList(),
                dynamicSections = dynamicSections.toList(),
                injections = buildContextInjections(turn, lorebookDecisions),
                evaluatedInjections = lorebookDecisions.size,
                tools = tools,
                messages = snapshotMessages,
                totalChars = totalChars,
                estimatedTokens = (totalChars + 1) / 2,
                fingerprint = shortHash(fullSource),
                prefixFingerprint = shortHash(prefixSource),
            )
            _requestContexts.update { it + (turn.conversationId to snapshot) }
        }
        // 工具分组后每步的声明与执行都必须用这一份工具列表；不能只写进 params 而让 AgentLoop 沿用初始列表。
        return StepRequest(requestMessages, params, tools = stepTools)
    }

    /** 取出紧贴最后一条真实 user 的当轮合成注入（时间/状态/在听），并返回移走后的消息 */
    private fun extractLastTurnAmbient(
        messages: List<UIMessage>,
    ): Pair<List<UIMessage>, List<ContextLayer>> {
        val lastUserIndex = messages.indexOfLast { it.role == MessageRole.USER && !it.isSynthetic }
        if (lastUserIndex <= 0) return messages to emptyList()
        val indices = mutableListOf<Int>()
        val layers = mutableListOf<ContextLayer>()
        var index = lastUserIndex - 1
        while (index >= 0) {
            val message = messages[index]
            if (!message.isSynthetic) break
            val text = message.toText()
            val kind = ContextInjection.ambientKind(text) ?: break
            indices.add(index)
            layers.add(ContextLayer(kind, text))
            index--
        }
        if (indices.isEmpty()) return messages to emptyList()
        indices.reverse()
        layers.reverse()
        val removed = indices.toSet()
        return messages.filterIndexed { i, _ -> i !in removed } to layers
    }

    private fun recordRequestUsage(conversationId: Uuid, usage: TokenUsage?) {
        if (usage == null) return
        _requestContexts.update { contexts ->
            val snapshot = contexts[conversationId] ?: return@update contexts
            contexts + (conversationId to snapshot.copy(
                promptTokens = usage.promptTokens,
                completionTokens = usage.completionTokens,
                cachedTokens = usage.cachedTokens,
            ))
        }
    }

    private fun shortHash(text: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(text.toByteArray())
            .take(6)
            .joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun buildContextInjections(
        turn: ChatTurnContext,
        lorebookDecisions: List<LorebookEntryEvaluation>,
    ): List<ChatContextInjection> {
        val result = mutableListOf<ChatContextInjection>()
        turn.settings.modeInjections
            .filter { it.enabled && turn.assistant.modeInjectionIds.contains(it.id) }
            .forEach { entry ->
                result.add(
                    ChatContextInjection(
                        name = entry.name.ifBlank { entry.id.toString() },
                        source = "模式",
                        matchedKeyword = null,
                        reason = "模式已开启",
                        position = entry.position.name,
                        role = entry.role.name,
                        content = entry.content,
                    )
                )
            }
        lorebookDecisions
            .filter { it.injected }
            .forEach { evaluation ->
                val entry = evaluation.entry
                val lorebookName = turn.settings.lorebooks
                    .firstOrNull { lorebook -> lorebook.entries.any { it.id == entry.id } }
                    ?.name
                    ?.ifBlank { null }
                    ?: "世界书"
                result.add(
                    ChatContextInjection(
                        name = entry.name.ifBlank { entry.id.toString() },
                        source = lorebookName,
                        matchedKeyword = evaluation.matchedKeyword,
                        reason = evaluation.reason,
                        position = entry.position.name,
                        role = entry.role.name,
                        content = entry.content,
                    )
                )
            }
        return result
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

/** 寒暄和语气词：整句只有这些词时不用查询云端记忆。 */
private val SMALL_TALK_WORDS = setOf(
    "你好", "您好", "在吗", "在么", "在不在", "哈喽", "嗨", "早上好", "早安", "上午好", "中午好",
    "下午好", "晚上好", "晚安", "早", "hi", "hello", "hey", "hiya",
    "好的", "好", "嗯", "嗯嗯", "哦", "噢", "喔", "啊", "好呀", "好啊", "行", "可以", "ok", "okay",
    "哈哈", "哈哈哈", "呵呵", "嘿嘿", "谢谢", "多谢", "感谢", "辛苦了", "不客气", "没事",
    "拜拜", "再见", "回见", "么么", "抱抱",
)

private const val SMALL_TALK_TRIM_CHARS = "，。！？!?.,~～…、:：;；\"'“”‘’()（）[]【】<>《》"

/** 寒暄、语气词、单字不值得查云端记忆。 */
internal fun isSmallTalk(query: String): Boolean {
    val compact = query.filterNot { it.isWhitespace() || it in SMALL_TALK_TRIM_CHARS }
    if (compact.isEmpty()) return true
    if (compact.length <= 1) return true
    val lower = compact.lowercase()
    if (lower in SMALL_TALK_WORDS) return true
    val stripped = lower.dropLastWhile { it in "呀啊吧呢吖啦" }
    return stripped.isNotEmpty() && stripped in SMALL_TALK_WORDS
}

/**
 * 从会话末尾取本轮正常用户轮的纯文本查询。
 *
 * 只在“最后一条是真正的 USER 消息”时返回非空：工具结果续轮携带 Tool 部分、
 * 助手重新生成轮的末条是 ASSISTANT，仅通知轮只有 Notice、压缩检查点会被排除。
 */
internal fun autoRecallQuery(conversation: Conversation): String? {
    val node = conversation.messageNodes.lastOrNull() ?: return null
    val message = node.messages.getOrNull(node.selectIndex) ?: return null
    if (message.role != MessageRole.USER) return null
    if (message.isContextCheckpoint || message.isNoticeOnly) return null
    if (message.isSynthetic) return null
    if (message.getTools().isNotEmpty()) return null
    val text = message.parts
        .filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
        .trim()
    return text.ifEmpty { null }
}
