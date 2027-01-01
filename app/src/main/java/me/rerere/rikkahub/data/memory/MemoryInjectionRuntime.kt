package me.rerere.rikkahub.data.memory

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import me.rerere.rikkahub.data.repository.CloudMemory
import me.rerere.rikkahub.data.repository.MemoryLocalStore

/**
 * #220 云端记忆注入运行时：把「云端召回块 + 本地全量快照 + 用户开关/档位」交给 [MemoryInjectionPlanner]，
 * 并把本轮 trace 写入 [MemoryInjectionPrefs] 供记忆库页解释。只做云端记忆注入，不碰本地长期记忆（#213）。
 *
 * 调用点（ChatRequestFactory.createContext）在云端召回成功拿到非空 block 后调用 [planAndRecord]；
 * 超时/失败/空块仍走原来的 CLOUD_MEMORY_FALLBACK 文案，但会先 [recordFallback] 记录原因；
 * 未启用 / 非普通用户轮次被跳过时记录 [recordDisabled] / [recordSkipped]，页面能看到「本轮为什么没有注入」。
 *
 * 任何本地规划异常都不影响聊天：由调用方 catch 后回退到云端原文透传（见 ChatRequestFactory）。
 */
object MemoryInjectionRuntime {
    private const val TAG = "MemoryInjectionRuntime"

    private fun appContext(context: Context): Context = context.applicationContext ?: context

    private fun baseTrace(
        context: Context,
        status: MemoryInjectionStatus,
        note: String,
        atMillis: Long,
        snapshotUsed: Boolean = false,
        snapshotSyncedAt: Long? = null,
    ): MemoryInjectionTrace {
        val budget = MemoryInjectionPrefs.budgetMode(context).budget
        val enabled = MemoryInjectionPrefs.enabledTypes(context)
        return MemoryInjectionTrace(
            atMillis = atMillis,
            status = status,
            note = note,
            totalBudget = budget.totalTokens,
            regularBudget = budget.regularTokens,
            pinBudget = budget.pinTokens,
            coreBudget = budget.coreTokens,
            snapshotUsed = snapshotUsed,
            snapshotSyncedAt = snapshotSyncedAt,
            enabledTypes = MemoryType.ORDERED.filter { it in enabled },
            privacyLayerEnabled = MemoryInjectionPrefs.includeIntimate(context),
        )
    }

    /**
     * 规划本轮注入块并记录 trace。返回最终要附加的 block；null 表示预算小到连最短提示都放不下
     * （此时调用方不再附加云端记忆段落；trace.status = BUDGET_TOO_SMALL）。
     *
     * [cloudBlock] 云端 `/rest/context` 返回的原始渲染块；[recalledIds] 可选，用于 trace 的命中 id（云端块默认已解析）。
     */
    suspend fun planAndRecord(
        context: Context,
        cloudBlock: String,
        recalledIds: List<String> = emptyList(),
        now: Long = System.currentTimeMillis(),
        character: String? = null,
    ): MemoryInjectionResult {
        val ctx = appContext(context)
        val budget = MemoryInjectionPrefs.budgetMode(ctx).budget
        val enabled = MemoryInjectionPrefs.enabledTypes(ctx)
        var snapshot: List<MemoryRecord>? = null
        var syncedAt: Long? = null
        var snapshotError = ""
        try {
            val scope = character?.takeIf { me.rerere.rikkahub.data.identity.AssistantIdentity.isValidScope(it) }
            val local = if (scope != null) MemoryLocalStore.load(ctx, scope) else null
            if (local != null) {
                // 快照按 scope 独立建库；注入前再按 scope 二次校验，绝不混入别的助手。
                snapshot = local.items
                    .filter { it.character == scope }
                    .map { it.toInjectionRecord() }
                syncedAt = local.syncedAt
            } else {
                snapshotError = "本地记忆快照尚未同步或不可用"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "load local memory snapshot failed; inject without snapshot", e)
            snapshotError = "本地快照读取失败（${e.javaClass.simpleName}）"
        }
        val result = MemoryInjectionPlanner.plan(
            MemoryInjectionRequest(
                block = cloudBlock,
                snapshot = snapshot,
                snapshotSyncedAt = syncedAt,
                enabledTypes = enabled,
                includeIntimate = MemoryInjectionPrefs.includeIntimate(ctx),
                budget = budget,
                atMillis = now,
                recalledIds = recalledIds,
                snapshotError = snapshotError,
            )
        )
        MemoryInjectionPrefs.saveTrace(ctx, result.trace)
        return result
    }

    /** 云端超时 / 请求失败 / 空块：沿用原回退文案，同时记录原因供记忆库页解释。 */
    fun recordFallback(context: Context, reason: String, now: Long = System.currentTimeMillis()) {
        val ctx = appContext(context)
        MemoryInjectionPrefs.saveTrace(ctx, baseTrace(ctx, MemoryInjectionStatus.FALLBACK, reason.ifBlank { "云端记忆请求超时或失败，走原回退" }, now))
    }

    /** 非普通用户轮次（工具续轮 / 仅通知 / 重生成 / 压缩）未请求云记忆。 */
    fun recordSkipped(context: Context, reason: String, now: Long = System.currentTimeMillis()) {
        val ctx = appContext(context)
        MemoryInjectionPrefs.saveTrace(ctx, baseTrace(ctx, MemoryInjectionStatus.SKIPPED, reason.ifBlank { "本轮不是普通用户轮次，未请求云端记忆" }, now))
    }

    /** 云端记忆总开关关闭或地址/口令未配置。 */
    fun recordDisabled(context: Context, reason: String, now: Long = System.currentTimeMillis()) {
        val ctx = appContext(context)
        MemoryInjectionPrefs.saveTrace(ctx, baseTrace(ctx, MemoryInjectionStatus.DISABLED, reason.ifBlank { "云端记忆总开关已关闭或未配置" }, now))
    }
}

/** 本地全量快照里的 [CloudMemory] → 纯逻辑 [MemoryRecord]（只做字段映射，不改语义）。 */
internal fun CloudMemory.toInjectionRecord(): MemoryRecord = MemoryRecord(
    id = id,
    layer = layer,
    title = title,
    content = content,
    tags = tags,
    at = at,
    importance = importance,
    summary = summary,
    pinned = pinned,
    protected = protected,
    foreign = foreign,
    happenedAt = happenedAt,
    source = source,
)
