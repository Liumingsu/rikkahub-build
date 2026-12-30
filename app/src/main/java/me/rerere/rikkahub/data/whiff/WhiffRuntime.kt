package me.rerere.rikkahub.data.whiff

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.autoRecallQuery
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.ArchiveHybridRanker
import me.rerere.rikkahub.data.archive.ArchiveRrf
import me.rerere.rikkahub.data.archive.ArchiveSemanticSearch
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.archive.ChineseLexicon
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.homestead.MemoryWindowStore
import me.rerere.rikkahub.data.localmemory.LocalMemoryRecall
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.privacy.PrivacyStore
import me.rerere.rikkahub.data.recall.UnifiedRecall
import me.rerere.rikkahub.data.repository.CloudMemory
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import me.rerere.rikkahub.data.repository.MemoryCloudClient

/**
 * 旧事浮现（whiff）：每一轮普通对话开始前，自己去往昔、记忆和旧日摘要里把和此刻有关的旧事带回来。
 *
 * 与手动工具的区别：她不需要说“你还记得吗”，先生也不用手动调 archive_search / memory_search；
 * 找回来的内容作为当轮动态上下文附在请求末尾，只给这一轮看，不写进对话记录、不污染提示词缓存。
 * 来源四路并行：往昔对话原文、云端记忆、统一召回里的摘要/心跳、本机记忆；
 * 同一段旧对话、记忆或摘要浮现过以后，在 6 小时内不会在这个会话里反复浮现。
 */
object WhiffRuntime {
    private const val TAG = "WhiffRuntime"
    private const val ARCHIVE_TIMEOUT_MS = 1_100L
    private const val MEMORY_TIMEOUT_MS = 1_000L
    private const val SEMANTIC_BUDGET_MS = 450L
    private const val RECALL_TIMEOUT_MS = 1_300L
    private const val LOCAL_MEMORY_TIMEOUT_MS = 1_500L
    private const val RECALL_FETCH_LIMIT = 12
    private const val LOCAL_MEMORY_FETCH_LIMIT = 12
    private val RECALL_SOURCES = setOf(
        UnifiedRecall.SOURCE_ARCHIVE_SUMMARY,
        UnifiedRecall.SOURCE_HEARTBEAT_ROUND,
        UnifiedRecall.SOURCE_HEARTBEAT_RECORD,
    )

    /**
     * 取回这一轮的 whiff 文本；没有命中、关闭、私密会话或本轮不是普通用户轮次时返回 null。
     * 往昔检索和云端记忆检索互不依赖：任意一路失败只让这一路缺席，不拖垮正常聊天。
     */
    suspend fun recall(
        context: Context,
        settings: Settings,
        assistant: Assistant,
        conversation: Conversation,
        autoRecallAllowed: Boolean,
        alreadyInContext: String = "",
        includeLocalMemory: Boolean = true,
    ): String? {
        if (!autoRecallAllowed || !assistant.enableWhiff) return null
        val current = autoRecallQuery(conversation) ?: return null

        val privacy = try {
            PrivacyStore.load(context)
        } catch (e: Exception) {
            Log.w(TAG, "whiff skipped: privacy state unavailable", e)
            return null
        }
        val currentSessionId = conversation.id.toString()
        if (PrivacyStore.isPrivateChat(privacy, currentSessionId)) return null

        val query = WhiffPlanner.buildQuery(current, recentTexts(conversation)) ?: return null
        val cloudAllowed = settings.cloudMemoryEnabled && MemoryCloudClient.isConfigured()
        val coolingKeys = WhiffCooldownStore.recentKeys(context, currentSessionId)

        // 四路各设上限：往昔最多 1.1s、云端记忆最多 1s、摘要/心跳最多 1.3s、本机记忆最多 1.5s；
        // 任一路慢/失败只让这一路缺席，不影响其他来源
        return coroutineScope {
            val archiveDeferred = async(Dispatchers.Default) {
                try {
                    withTimeoutOrNull(ARCHIVE_TIMEOUT_MS) {
                        archiveRecall(context, currentSessionId, privacy.privateChatIds, query, coolingKeys)
                    } ?: emptyList()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "archive whiff failed", e)
                    emptyList()
                }
            }
            val memoryDeferred = async {
                if (!cloudAllowed) {
                    emptyList<CloudMemory>()
                } else {
                    try {
                        withTimeoutOrNull(MEMORY_TIMEOUT_MS) {
                            // 先多取一些，再按冷却过滤，避免前几名刚好都在冷却里而整路空掉
                            MemoryCloudClient.searchBrief(
                                q = query,
                                k = WhiffPlanner.MAX_MEMORIES * 4,
                                character = CloudMemoryIdentity.characterFor(assistant),
                            )
                        } ?: emptyList()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "cloud memory whiff failed", e)
                        emptyList()
                    }
                }
            }
            val summaryDeferred = async {
                try {
                    withTimeoutOrNull(RECALL_TIMEOUT_MS) {
                        UnifiedRecall.search(
                            context = context,
                            query = query,
                            limit = RECALL_FETCH_LIMIT,
                            assistantId = assistant.id.toString(),
                            includeLocalMemory = false,
                            includeHeartbeatFinal = false,
                            allowedSources = RECALL_SOURCES,
                        ).hits
                    } ?: emptyList()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "summary/heartbeat whiff failed", e)
                    emptyList()
                }
            }
            val localMemoryDeferred = async {
                if (!includeLocalMemory) {
                    emptyList<WhiffRecallNote>()
                } else {
                    try {
                        withTimeoutOrNull(LOCAL_MEMORY_TIMEOUT_MS) {
                            LocalMemoryRecall.recall(
                                context = context,
                                assistantId = assistant.id.toString(),
                                query = query,
                                limit = LOCAL_MEMORY_FETCH_LIMIT,
                                privateChatIds = privacy.privateChatIds,
                            ).hits.map { hit ->
                                val entry = hit.entry
                                WhiffRecallNote(
                                    id = "lm:${entry.id}",
                                    source = UnifiedRecall.SOURCE_LOCAL_MEMORY,
                                    label = "本机记忆",
                                    title = entry.summary.trim(),
                                    text = entry.content.trim(),
                                    ts = if (entry.updatedAt > 0L) entry.updatedAt else entry.createdAt,
                                )
                            }
                        } ?: emptyList()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "local memory whiff failed", e)
                        emptyList()
                    }
                }
            }
            val archive = archiveDeferred.await()
            val memories = WhiffPlanner.filterCoolingMemories(memoryDeferred.await(), coolingKeys)
            val recallNotes = summaryDeferred.await().map { hit ->
                val doc = hit.doc
                WhiffRecallNote(
                    id = doc.id,
                    source = doc.source,
                    label = hit.sourceLabel,
                    title = doc.title,
                    text = doc.text,
                    ts = doc.ts,
                )
            } + localMemoryDeferred.await()
            val formatted = WhiffPlanner.formatBlockWithKeys(
                archive = archive,
                memories = memories,
                alreadyInContext = alreadyInContext,
                coolingKeys = coolingKeys,
                recallNotes = WhiffPlanner.filterRelevantNotes(query, recallNotes),
            )
            if (formatted.text.isBlank()) {
                null
            } else {
                WhiffCooldownStore.remember(context, currentSessionId, formatted.usedKeys)
                // 留一份只供本会话回看的日志：catch_whiff 能看到当时真正浮上来并注入的旧事，
                // 不等于重新搜索，也不会写进记忆库。
                WhiffRecallLogStore.append(
                    context = context,
                    conversationId = currentSessionId,
                    query = query,
                    text = formatted.text,
                )
                formatted.text
            }
        }
    }

    private suspend fun archiveRecall(
        context: Context,
        currentSessionId: String,
        privateSessionIds: Set<String>,
        query: String,
        coolingKeys: Set<String>,
    ): List<ArchiveEntry> {
        val state = withContext(Dispatchers.IO) { ArchiveStore.load(context) }
        val allCandidates = WhiffPlanner.archiveCandidates(
            entries = state.entries,
            currentSessionId = currentSessionId,
            privateSessionIds = privateSessionIds,
            now = System.currentTimeMillis(),
        )
        val candidates = WhiffPlanner.filterCoolingArchive(allCandidates, coolingKeys)
        if (candidates.isEmpty()) return emptyList()

        return withContext(Dispatchers.IO) {
            ensureActive()
            ChineseLexicon.ensureLoaded(context)
            ensureActive()
            val phraseIndex = ChineseLexicon.phraseIndex(ChineseLexicon.phraseCandidates(query))
            val lexical = ArchiveRrf.lexicalSearch(
                candidates,
                query,
                limit = WhiffPlanner.MAX_ARCHIVE_ENTRIES * 6,
                phraseIndex = phraseIndex,
            )
            ensureActive()
            // 语义一路只锦上添花：本地离线模型已经就绪时才试，不触发模型加载或远程请求；
            // 最多让出 450ms，没赶上就只用词法结果，保证每轮说话不被检索拖住。
            val semantic = if (ArchiveEmbeddingRuntime.state.value is ArchiveEmbeddingRuntime.State.Ready) {
                withTimeoutOrNull(SEMANTIC_BUDGET_MS) {
                    ArchiveSemanticSearch.searchLocal(context, candidates, query).outcome
                }
            } else {
                null
            }
            val hybrid = ArchiveHybridRanker.rank(
                lexical,
                semantic = semantic,
                limit = WhiffPlanner.MAX_ARCHIVE_ENTRIES * 2,
            )
            val picked = WhiffPlanner.pickArchive(hybrid.hits.map { it.entry })
            // 下一条回复从“未按冷却过滤”的全量候选里找：若紧邻回复 A1 还在冷却，就宁可不补，
            // 不能因为 A1 被滤掉而把更晚的 A2 接在她的那句话后面。
            val expanded = WhiffPlanner.expandWithReplies(picked, allCandidates, coolingKeys)
            // 让家园记忆窗亮一下：这几条往昔刚刚自己浮上来（只亮内存，不记账）
            if (expanded.isNotEmpty()) MemoryWindowStore.litIds(expanded.map { it.id })
            expanded
        }
    }

    /** 最近几轮真实说过的话（按时间从旧到新），给“在吗/嗯/抱抱”这种短句补上下文。 */
    private fun recentTexts(conversation: Conversation): List<String> {
        val messages = conversation.currentMessages
        if (messages.size <= 1) return emptyList()
        return messages.dropLast(1).takeLast(8).mapNotNull { message ->
            if (message.role != MessageRole.USER && message.role != MessageRole.ASSISTANT) return@mapNotNull null
            if (message.isSynthetic || message.isNoticeOnly || message.isContextCheckpoint) return@mapNotNull null
            if (message.getTools().isNotEmpty()) return@mapNotNull null
            val text = message.parts
                .filterIsInstance<UIMessagePart.Text>()
                .joinToString("\n") { it.text }
                .trim()
            text.ifEmpty { null }
        }
    }
}
