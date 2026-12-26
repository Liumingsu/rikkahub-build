package me.rerere.rikkahub.data.localmemory

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.privacy.PrivacyStore

/**
 * 本机记忆注入编排（供 ChatRequestFactory 调用；只读 + 命中计数，不修改内容）。
 *
 * 接入方式（lead 接线）：在 `ChatTurnContext` 里带一个 `localMemoryBlock: String?`，
 * 在 `createContext` 中当 `autoRecallAllowed` 且是正常用户轮次时调用：
 *
 * ```
 * val localMemoryBlock = if (autoRecallAllowed) {
 *     withTimeoutOrNull(2_500L) {
 *         LocalMemoryInjection.buildBlock(
 *             context = context,
 *             assistantId = assistant.id.toString(),
 *             conversationId = conversation.id.toString(),
 *             query = autoRecallQuery(conversation),
 *         )
 *     }
 * } else null
 * ```
 *
 * 然后在 `buildStep` 的 `runtimeSections` 里（云端记忆之后、记忆使用说明之前）加：
 * `turn.localMemoryBlock?.takeIf { it.isNotBlank() }?.let { runtimeSections.add(ChatContextSection("本机历史资料", it)) }`。
 *
 * 语义：
 * - 用户开关 [LocalMemoryPrefs.State.recallEnabled] 默认关闭；关闭则返回空计划，不读库、不注入。
 * - [query] 为空/空白（无正常用户轮次、通知轮次等）→ 不注入，避免在非用户轮次引入不稳定内容。
 * - 私密会话直接不注入；私密条目与来自私密会话的条目也不会参与。
 * - 注入内容包含「本机历史资料；可能不完整或已过时」声明与“只是线索、不是已确认事实”引导，
 *   由 [LocalMemoryInjectionPlanner] 统一生成；本程序只把它作为独立参考段落，不并入系统规则/不冒充用户消息。
 * - 语义召回失败自动回退关键词（[LocalMemoryRecall] 内部保证总预算与异常兜底），此函数任何异常都返回空，
 *   不影响聊天主流程。
 * - 命中（非置顶）的选中条目 `hit_count+1`，失败忽略。
 */
object LocalMemoryInjection {
    private const val TAG = "LocalMemoryInjection"

    fun recallEnabled(context: Context): Boolean = LocalMemoryPrefs.load(context).recallEnabled

    /**
     * 生成注入计划；任何异常（除协程取消）都返回空计划，保证聊天不被本机记忆阻塞或打断。
     */
    suspend fun plan(
        context: Context,
        assistantId: String?,
        conversationId: String?,
        query: String?,
        now: Long = System.currentTimeMillis(),
        privateChatIds: Set<String>? = null,
    ): LocalMemoryInjectionPlan {
        val scope = assistantId?.trim().orEmpty()
        if (scope.isEmpty()) return LocalMemoryInjectionPlan()
        if (query.isNullOrBlank()) return LocalMemoryInjectionPlan()
        return try {
            if (!LocalMemoryPrefs.load(context).recallEnabled) return LocalMemoryInjectionPlan()
            val privateIds = privateChatIds ?: runCatching { PrivacyStore.load(context).privateChatIds }
                .getOrDefault(emptySet())
            // 私密会话本身不自动注入本机记忆。
            if (!conversationId.isNullOrBlank() && conversationId.trim() in privateIds) {
                return LocalMemoryInjectionPlan()
            }
            val outcome = LocalMemoryRecall.recall(
                context = context,
                assistantId = scope,
                query = query,
                limit = LocalMemoryLimits.RECALL_LIMIT,
                privateChatIds = privateIds,
            )
            val entries = withContext(Dispatchers.IO) {
                runCatching { LocalMemoryStore.list(context, scope, includeDeleted = false) }.getOrNull()
            } ?: emptyList()
            val plan = LocalMemoryInjectionPlanner.plan(
                entries = entries,
                hits = outcome.hits,
                privateChatIds = privateIds,
            )
            // 命中计数：只统计非置顶的召回命中；置顶每轮固定注入，不应累计「命中多次」。
            val hitIds = plan.selections
                .filter { it.kind != LocalMemoryInjectionKind.PINNED }
                .map { it.id }
            if (hitIds.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    runCatching { LocalMemoryStore.touchHits(context, scope, hitIds, now) }
                        .onFailure { Log.w(TAG, "touchHits failed", it) }
                }
            }
            plan
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "local memory injection skipped after error", t)
            LocalMemoryInjectionPlan()
        }
    }

    /**
     * 返回给聊天动态上下文使用的注入块（空串 = 本轮不注入）。
     * 调用方应把它放进独立参考段（见类注释），不要并入 system prompt。
     */
    suspend fun buildBlock(
        context: Context,
        assistantId: String?,
        conversationId: String?,
        query: String?,
        now: Long = System.currentTimeMillis(),
    ): String = plan(context, assistantId, conversationId, query, now).block
}
