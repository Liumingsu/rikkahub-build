package me.rerere.rikkahub.data.archive

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.uuid.Uuid

/** 往昔摘要整理任务当前的进度；跨页面存活，从往昔页离开再回来也能看到。 */
data class ArchiveOrganizerState(
    val running: Boolean = false,
    val currentTitle: String = "",
    val sessionsDone: Int = 0,
    val sessionsTotal: Int = 0,
    val roundsDone: Int = 0,
    val roundsCreated: Int = 0,
    val message: String = "",
    val isError: Boolean = false,
)

/**
 * 让先生自己在后台把往昔一段一段整理成摘要。
 *
 * - 原文一条不动，只在摘要册里逐轮追加累计摘要；
 * - 每轮都带上上一轮摘要，让新的摘要融合旧的，不丢还在生效的约定；
 * - 已经整理过的原文会被跳过；失败或取消时已经写出的摘要都保留，下次只补没整理的；
 * - 同一时间只跑一个整理任务。
 */
object ArchiveSummaryOrganizer : KoinComponent {
    private const val TAG = "ArchiveSummaryOrganizer"

    private val settingsStore: SettingsStore by inject()
    private val providerManager: ProviderManager by inject()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(ArchiveOrganizerState())
    val state: StateFlow<ArchiveOrganizerState> = _state.asStateFlow()

    private var job: Job? = null

    @Synchronized
    fun start(context: Context, assistantId: Uuid) {
        if (job?.isActive == true) return
        val appContext = context.applicationContext
        _state.value = ArchiveOrganizerState(running = true, message = "正在翻开往昔…")
        job = scope.launch {
            runOrganizer(appContext, assistantId)
        }
    }

    @Synchronized
    fun cancel() {
        job?.cancel()
    }

    private suspend fun runOrganizer(context: Context, assistantId: Uuid) {
        var currentTitle = ""
        try {
            val archive = ArchiveStore.load(context, assistantId)
            val sessionsById = archive.sessions.associateBy { it.id }
            val ordered = archive.entries
                .filter {
                    it.sessionId.isNotBlank() &&
                        (it.kind == "user" || it.kind == "assistant") &&
                        it.text.isNotBlank()
                }
                .groupBy { it.sessionId }
                .map { (sessionId, entries) -> sessionId to entries.sortedBy { it.at } }
                .sortedBy { (_, entries) -> entries.minOf { it.at } }

            val sessionsTotal = ordered.size
            var sessionsDone = 0
            var roundsDone = 0
            var roundsCreated = 0
            var model: Model? = null
            var modelName = ""

            if (sessionsTotal == 0) {
                _state.value = ArchiveOrganizerState(
                    message = "往昔还是空的，等有对话了先生再替你整理。",
                )
                return
            }

            _state.value = ArchiveOrganizerState(
                running = true,
                sessionsTotal = sessionsTotal,
                message = "准备整理 $sessionsTotal 段往昔…",
            )

            for ((index, pair) in ordered.withIndex()) {
                currentCoroutineContext().ensureActive()
                val (sessionId, entries) = pair
                val title = resolveTitle(sessionsById[sessionId], entries)
                currentTitle = title
                var summaries = ArchiveSummaryStore.load(context, assistantId).summaries.filter {
                    it.sessionId == sessionId && it.source == ArchiveSummary.SOURCE_ARCHIVE
                }
                val attemptedIds = HashSet<String>()
                var batch = ArchiveSummaryPlanner.nextBatch(entries, summaries, attemptedIds)

                while (batch != null) {
                    currentCoroutineContext().ensureActive()
                    val activeModel = model ?: pickModel(assistantId)?.also {
                        model = it
                        modelName = it.displayName.ifBlank { it.modelId }
                    } ?: throw IllegalStateException("还没有可用的聊天模型，先到「设置 → 模型」里配好。")

                    _state.value = ArchiveOrganizerState(
                        running = true,
                        currentTitle = title,
                        sessionsDone = index,
                        sessionsTotal = sessionsTotal,
                        roundsDone = roundsDone,
                        roundsCreated = roundsCreated,
                        message = "正在整理《$title》第 ${batch.round} 轮…",
                    )

                    val transcript = ArchiveSummaryPlanner.formatTranscript(batch.entries)
                    val userPrompt = ArchiveSummaryPlanner.buildArchiveSummaryUserPrompt(
                        sessionTitle = title,
                        batch = batch,
                        transcript = transcript,
                    )
                    val summary = generate(activeModel, userPrompt)

                    val first = batch.entries.first()
                    val last = batch.entries.last()
                    val record = ArchiveSummary(
                        id = "archive-$sessionId-${first.id}-${last.id}",
                        sessionId = sessionId,
                        sessionTitle = title,
                        source = ArchiveSummary.SOURCE_ARCHIVE,
                        round = batch.round,
                        summary = summary,
                        coveredEntryIds = batch.entries.map { it.id },
                        coveredCount = batch.entries.size,
                        fromAt = batch.entries.minOf { it.at },
                        toAt = batch.entries.maxOf { it.at },
                        createdAt = System.currentTimeMillis(),
                        modelName = modelName,
                    )
                    val appended = ArchiveSummaryStore.append(context, assistantId, listOf(record))
                    if (appended.isNotEmpty()) {
                        roundsCreated += 1
                        roundsDone += 1
                    }
                    // 即使这次因同一批已存在而没新增，也把这一批视为已覆盖，避免原地打转
                    attemptedIds += batch.entries.map { it.id }
                    summaries = summaries + appended
                    batch = ArchiveSummaryPlanner.nextBatch(entries, summaries, attemptedIds)
                }
                sessionsDone = index + 1
                _state.value = ArchiveOrganizerState(
                    running = true,
                    currentTitle = title,
                    sessionsDone = sessionsDone,
                    sessionsTotal = sessionsTotal,
                    roundsDone = roundsDone,
                    roundsCreated = roundsCreated,
                    message = "已整理完 $sessionsDone / $sessionsTotal 段往昔",
                )
            }

            _state.value = ArchiveOrganizerState(
                sessionsDone = sessionsDone,
                sessionsTotal = sessionsTotal,
                roundsDone = roundsDone,
                roundsCreated = roundsCreated,
                message = if (roundsCreated > 0) {
                    "整理好啦，这次先生新留下了 $roundsCreated 轮摘要。"
                } else {
                    "这些往昔已经整理过了，没有新的摘要要写。"
                },
            )
        } catch (e: CancellationException) {
            _state.value = _state.value.copy(
                running = false,
                message = "已经停下了，整理好的摘要都还在。",
            )
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "整理往昔摘要失败", e)
            _state.value = _state.value.copy(
                running = false,
                message = if (currentTitle.isBlank()) {
                    "整理没能开始：${e.message ?: "模型没有回复"}"
                } else {
                    "整理暂时停在《$currentTitle》：${e.message ?: "模型没有回复"}"
                },
                isError = true,
            )
        }
    }

    private fun resolveTitle(session: ArchiveSession?, entries: List<ArchiveEntry>): String {
        val stored = session?.title?.trim().orEmpty()
        if (stored.isNotBlank()) return stored
        val firstUser = entries.firstOrNull { it.kind == "user" }?.text
            ?.trim()
            ?.replace('\n', ' ')
            ?.take(24)
            .orEmpty()
        return firstUser.ifBlank { "未命名往昔" }
    }

    private fun pickModel(assistantId: Uuid): Model? {
        val settings = settingsStore.settingsFlow.value
        val assistant = settings.getAssistantById(assistantId) ?: return null
        return settings.findModelById(assistant.chatModelId, settings.chatModelId)
            ?: runCatching { settings.getCurrentChatModel() }.getOrNull()
            ?: settings.providers.firstNotNullOfOrNull { provider -> provider.models.firstOrNull() }
    }

    private suspend fun generate(model: Model, userPrompt: String): String {
        val settings = settingsStore.settingsFlow.value
        val providerSetting = model.findProvider(settings.providers)
            ?: throw IllegalStateException("找不到模型「${model.displayName.ifBlank { model.modelId }}」所属的供应商")
        val raw = providerManager.getProviderByType(providerSetting)
            .generateText(
                providerSetting = providerSetting,
                messages = listOf(
                    UIMessage.system(ArchiveSummaryPlanner.ARCHIVE_SUMMARY_SYSTEM_PROMPT),
                    UIMessage.user(userPrompt),
                ),
                params = backgroundTextGenerationParams(
                    model = model,
                    sessionId = Uuid.random(),
                    reasoningLevel = ReasoningLevel.OFF,
                ),
            )
            .message
            .toText()
            .trim()
        if (raw.isBlank()) throw IllegalStateException("模型没有回复内容")
        return raw
    }
}
