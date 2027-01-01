package me.rerere.rikkahub.data.schedule

import android.content.Context
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.active.ActiveRuleStore
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/** 一次性的「给未来的指令」和周期性的「约定」共用同一条存储、同一套本地 Worker 通知链。 */
enum class FutureInstructionStatus {
    PENDING, FIRED, PAUSED, CANCELLED,
}

enum class FutureInstructionDelivery {
    NONE, CHAT, NOTIFICATION, FAILED,
}

@Serializable
data class FutureInstruction(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val instruction: String,
    /** 一次性：计划触发时刻；约定：最近一次计划触发点（创建时为首个触发点）。 */
    val triggerAt: Long,
    /** 创建时绑定的原会话；执行时优先回到这里（约定必须回到这里，不换成别的会话）。 */
    val conversationId: String? = null,
    /** 创建时记录的所属助手 id；约定继承原会话的助手配置。 */
    val assistantId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val status: FutureInstructionStatus = FutureInstructionStatus.PENDING,
    val firedAt: Long? = null,
    val delivery: FutureInstructionDelivery = FutureInstructionDelivery.NONE,
    /** 非空即「约定」；旧的、或一次性指令为 null，行为与以前一致。 */
    val agreement: AgreementRule? = null,
    /** 下一次定时触发点；暂停、取消、到期、一次性已触发后为 null。 */
    val nextTriggerAt: Long? = null,
    val pausedAt: Long? = null,
    /** "user" 表示用户手动暂停；否则是停用原因（已到结束日期 / 次数已用完）。 */
    val pausedReason: String? = null,
    val cancelledAt: Long? = null,
    val stopReason: String? = null,
    /** 实际执行次数（成功+失败；跳过的不算）。 */
    val executions: Int = 0,
    val successCount: Int = 0,
    val skippedCount: Int = 0,
    val failureCount: Int = 0,
    val lastRunAt: Long? = null,
    val lastRunStatus: AgreementRunStatus? = null,
    val lastRunReason: String? = null,
    /** 最近 50 次触发记录（幂等日志）。 */
    val runs: List<AgreementRun> = emptyList(),
) {
    val isAgreement: Boolean get() = agreement != null
    val isPausedByUser: Boolean get() = status == FutureInstructionStatus.PAUSED && (pausedReason == null || pausedReason == PAUSE_USER)
    val hasInFlightRun: Boolean get() = runs.lastOrNull()?.status == AgreementRunStatus.CLAIMED || lastRunStatus == AgreementRunStatus.CLAIMED

    companion object {
        const val PAUSE_USER = "user"
    }
}

@Serializable
data class FutureInstructionState(
    val items: List<FutureInstruction> = emptyList(),
)

/** Worker 拿到的一次占用凭证；之后的结算（finishAgreementRun / setDelivery）只认它。 */
data class InstructionClaim(
    val item: FutureInstruction,
    val triggerKey: String,
    val scheduledAt: Long,
    val forced: Boolean,
    val manual: Boolean,
    val isAgreement: Boolean,
)

object FutureInstructionStore {
    private const val DIR = "future_instruction"
    private const val FILE_NAME = "state.json"
    const val MAX_ITEMS = 200
    const val MAX_INSTRUCTION_LENGTH = 500
    const val MAX_TITLE_LENGTH = 40
    const val MAX_RUNS_PER_ITEM = 50
    /** 允许 Worker 提前 1 秒被系统唤起。 */
    const val EARLY_TOLERANCE_MS = 1_000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    private fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR)

    private fun file(context: Context): File = File(dir(context), FILE_NAME)

    /** 只认条目上记录的助手 UUID；无归属的旧条目只归旧共享池的唯一继承者。 */
    private fun ownedBy(context: Context, item: FutureInstruction, assistantId: Uuid): Boolean =
        if (item.assistantId == null) LegacyOwnerStore.legacyOwnerId(context) == assistantId
        else item.assistantId == assistantId.toString()

    private fun normalize(item: FutureInstruction): FutureInstruction {
        // 旧版没有 nextTriggerAt：一次性待触发项的下一触发点就是 triggerAt。
        if (item.agreement == null && item.nextTriggerAt == null && item.status == FutureInstructionStatus.PENDING) {
            return item.copy(nextTriggerAt = item.triggerAt)
        }
        return item
    }

    private fun load(context: Context): FutureInstructionState {
        val f = file(context)
        if (!f.exists()) return FutureInstructionState()
        return runCatching {
            val state = json.decodeFromString(FutureInstructionState.serializer(), f.readText())
            state.copy(items = state.items.map(::normalize))
        }.getOrElse {
            // 坏档别直接覆盖：留两份备份，再从空状态开始。
            runCatching {
                f.parentFile?.mkdirs()
                val stamp = System.currentTimeMillis()
                f.copyTo(File(f.parentFile, "state.json.bad-$stamp"), overwrite = true)
                f.parentFile?.listFiles()?.filter { it.name.startsWith("state.json.bad-") }
                    ?.sortedByDescending { it.name }?.drop(2)?.forEach { it.delete() }
            }
            FutureInstructionState()
        }
    }

    private fun save(context: Context, state: FutureInstructionState) {
        val f = file(context)
        runCatching {
            f.parentFile?.mkdirs()
            val text = json.encodeToString(FutureInstructionState.serializer(), state)
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                // 某些文件系统不支持覆盖式 rename：退回直接写。
                try {
                    java.nio.file.Files.move(
                        tmp.toPath(), f.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (_: Throwable) {
                    f.writeText(text)
                    tmp.delete()
                }
            }
        }
    }

    private fun replace(state: FutureInstructionState, updated: FutureInstruction): FutureInstructionState =
        state.copy(items = state.items.map { if (it.id == updated.id) updated else it })

    private fun appendRun(runs: List<AgreementRun>, run: AgreementRun): List<AgreementRun> =
        (runs + run).takeLast(MAX_RUNS_PER_ITEM)

    private fun prune(items: List<FutureInstruction>): List<FutureInstruction> {
        if (items.size <= MAX_ITEMS) return items
        val keep = items.toMutableList()
        // 先丢最旧的已结束项，再丢最旧的待触发项。
        keep.filter { it.status != FutureInstructionStatus.PENDING }
            .sortedBy { it.cancelledAt ?: it.firedAt ?: it.createdAt }
            .take(keep.size - MAX_ITEMS)
            .forEach { victim -> keep.removeAll { it.id == victim.id } }
        while (keep.size > MAX_ITEMS) {
            keep.removeAt(keep.indices.minByOrNull { keep[it].createdAt } ?: 0)
        }
        return keep
    }

    fun all(context: Context, assistantId: Uuid): List<FutureInstruction> =
        synchronized(lock) { load(context).items.filter { ownedBy(context, it, assistantId) } }

    fun get(context: Context, assistantId: Uuid, id: String): FutureInstruction? =
        synchronized(lock) { load(context).items.firstOrNull { it.id == id && ownedBy(context, it, assistantId) } }

    fun pending(context: Context, assistantId: Uuid): List<FutureInstruction> =
        all(context, assistantId).filter { it.status == FutureInstructionStatus.PENDING }

    fun titleOf(item: FutureInstruction): String =
        item.title.ifBlank { if (item.isAgreement) "约定" else "给未来的指令" }

    // ---------------------------------------------------------------------
    // 校验
    // ---------------------------------------------------------------------

    fun validate(instruction: String, triggerAt: Long, now: Long = System.currentTimeMillis()): String? {
        val text = instruction.trim()
        if (text.isBlank()) return "指令内容不能为空"
        if (text.length > MAX_INSTRUCTION_LENGTH) return "指令太长了，最多 $MAX_INSTRUCTION_LENGTH 个字"
        if (triggerAt <= now + EARLY_TOLERANCE_MS) return "这个时间已经过去了，请选一个晚一点的时间"
        return null
    }

    /**
     * 校验约定。executions 传「这条约定已经执行了几次」，编辑时必须保证新的最多次数仍大于它。
     * 时间/日期都按本地时区。
     */
    fun validateAgreement(
        instruction: String,
        title: String,
        rule: AgreementRule,
        executions: Int = 0,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String? {
        val text = instruction.trim()
        if (text.isBlank()) return "约定内容不能为空"
        if (text.length > MAX_INSTRUCTION_LENGTH) return "约定内容太长了，最多 $MAX_INSTRUCTION_LENGTH 个字"
        if (title.trim().length > MAX_TITLE_LENGTH) return "标题太长了，最多 $MAX_TITLE_LENGTH 个字"
        val start = AgreementSchedule.startDateTime(rule) ?: return "开始日期或时间格式不对"
        val end = rule.endDate?.takeIf { it.isNotBlank() }?.let(AgreementSchedule::parseDate)
        if (rule.endDate != null && rule.endDate.isNotBlank() && end == null) return "结束日期格式不对，请用 yyyy-MM-dd"
        if (end != null && end.isBefore(start.toLocalDate())) return "结束日期不能早于开始日期"
        when (rule.repeat) {
            AgreementRepeat.DAILY -> Unit
            AgreementRepeat.INTERVAL -> if (!AgreementSchedule.isIntervalValid(rule)) {
                return "间隔要在 ${AgreementSchedule.MIN_INTERVAL_MINUTES} 分钟到 7 天之间"
            }
        }
        if (rule.maxExecutions != null) {
            if (rule.maxExecutions < 1) return "最多执行次数至少是 1 次"
            if (rule.maxExecutions > AgreementSchedule.MAX_EXECUTIONS_LIMIT) {
                return "最多执行次数不能超过 ${AgreementSchedule.MAX_EXECUTIONS_LIMIT} 次"
            }
            if (rule.maxExecutions <= executions) {
                return "最多执行次数要比已经执行的 $executions 次多"
            }
        }
        val qs = rule.quietStart.trim()
        val qe = rule.quietEnd.trim()
        if (qs.isNotEmpty() || qe.isNotEmpty()) {
            val s = parseClockMinutes(qs)
            val e = parseClockMinutes(qe)
            if (s == null || e == null) return "静默时段要同时填开始和结束，格式 HH:mm（如 23:00 和 07:00）"
            if (s == e) return "静默时段的开始和结束不能相同"
        }
        val first = AgreementSchedule.nextTriggerAfter(rule, now, zone)
            ?: return "按现在的时间，这条约定不会再触发了；请把结束日期或时间往后调"
        if (first <= now + EARLY_TOLERANCE_MS) return "下一次触发时间已经过去了，请调整开始时间或时间点"
        return null
    }

    private fun parseClockMinutes(raw: String): Int? {
        val parts = raw.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    // ---------------------------------------------------------------------
    // 创建 / 编辑
    // ---------------------------------------------------------------------

    /** 新建一条一次性指令（兼容旧行为：conversationId 为空时，触发时才取当时的 lastConversationId）。 */
    fun create(
        context: Context,
        instruction: String,
        triggerAt: Long,
        title: String = "",
        conversationId: String? = null,
        assistantId: String? = null,
        now: Long = System.currentTimeMillis(),
    ): FutureInstruction? {
        if (validate(instruction, triggerAt, now) != null) return null
        val created = synchronized(lock) {
            val state = load(context)
            val item = FutureInstruction(
                title = title.trim().take(MAX_TITLE_LENGTH),
                instruction = instruction.trim(),
                triggerAt = triggerAt,
                conversationId = conversationId,
                assistantId = assistantId,
                createdAt = now,
                nextTriggerAt = triggerAt,
            )
            val next = state.copy(items = prune(state.items + item))
            save(context, next)
            item
        }
        FutureInstructionWorker.schedule(context, created)
        return created
    }

    /**
     * 新建一条周期约定：绑定 [origin] 的原会话与原助手；首次触发点由规则和 now 计算。
     * 调用前请先用 [validateAgreement] 拿到人话错误。
     */
    fun createAgreement(
        context: Context,
        instruction: String,
        title: String,
        rule: AgreementRule,
        origin: AgreementOrigin,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): FutureInstruction? {
        if (validateAgreement(instruction, title, rule, now = now, zone = zone) != null) return null
        val first = AgreementSchedule.nextTriggerAfter(rule, now, zone) ?: return null
        val created = synchronized(lock) {
            val state = load(context)
            val item = FutureInstruction(
                title = title.trim().take(MAX_TITLE_LENGTH),
                instruction = instruction.trim(),
                triggerAt = first,
                conversationId = origin.conversationId,
                assistantId = origin.assistantId ?: LegacyOwnerStore.legacyOwnerId(context)?.toString(),
                createdAt = now,
                agreement = rule,
                nextTriggerAt = first,
                runs = emptyList(),
            )
            val next = state.copy(items = prune(state.items + item))
            save(context, next)
            item
        }
        FutureInstructionWorker.schedule(context, created)
        return created
    }

    /**
     * 编辑约定（待触发或已暂停都可以）。不重置执行计数与触发记录；
     * 待触发项重算下一次；已暂停项保持暂停，之后点「恢复」会按新规则重算。
     * 返回更新后的条目；失败返回 null（另可用 validateAgreement 取原因）。
     */
    fun updateAgreement(
        context: Context,
        assistantId: Uuid,
        id: String,
        instruction: String,
        title: String,
        rule: AgreementRule,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): FutureInstruction? {
        val updated = synchronized(lock) {
            val state = load(context)
            val item = state.items.firstOrNull { it.id == id && ownedBy(context, it, assistantId) } ?: return@synchronized null
            val oldRule = item.agreement ?: return@synchronized null
            if (item.status != FutureInstructionStatus.PENDING && item.status != FutureInstructionStatus.PAUSED) {
                return@synchronized null
            }
            if (validateAgreement(instruction, title, rule, item.executions, now, zone) != null) return@synchronized null
            val nextFirst = AgreementSchedule.nextTriggerAfter(rule, now, zone) ?: return@synchronized null
            val updatedItem = if (item.status == FutureInstructionStatus.PENDING) {
                item.copy(
                    instruction = instruction.trim(),
                    title = title.trim().take(MAX_TITLE_LENGTH),
                    agreement = rule,
                    triggerAt = nextFirst,
                    nextTriggerAt = nextFirst,
                )
            } else {
                val resumable = AgreementSchedule.canResume(rule, item.executions, now, zone)
                item.copy(
                    instruction = instruction.trim(),
                    title = title.trim().take(MAX_TITLE_LENGTH),
                    agreement = rule,
                    nextTriggerAt = null,
                    pausedReason = if (resumable) FutureInstruction.PAUSE_USER else item.pausedReason,
                    stopReason = if (resumable) null else item.stopReason,
                )
            }
            save(context, replace(state, updatedItem))
            updatedItem
        } ?: return null
        if (updated.status == FutureInstructionStatus.PENDING) {
            FutureInstructionWorker.schedule(context, updated)
        } else {
            FutureInstructionWorker.cancel(context, updated.id)
        }
        return updated
    }

    // ---------------------------------------------------------------------
    // 页面操作：取消 / 暂停 / 恢复
    // ---------------------------------------------------------------------

    /** 取消待触发或已暂停的条目；已触发/已取消的返回 false。 */
    fun cancel(context: Context, assistantId: Uuid, id: String, now: Long = System.currentTimeMillis()): Boolean {
        val ok = synchronized(lock) {
            val state = load(context)
            val item = state.items.firstOrNull { it.id == id && ownedBy(context, it, assistantId) } ?: return@synchronized false
            val cancellable = when (item.status) {
                FutureInstructionStatus.PENDING -> true
                FutureInstructionStatus.PAUSED -> item.agreement != null
                else -> false
            }
            if (!cancellable) return@synchronized false
            val updated = item.copy(
                status = FutureInstructionStatus.CANCELLED,
                nextTriggerAt = null,
                cancelledAt = now,
                stopReason = if (item.agreement != null) "user" else item.stopReason,
            )
            save(context, replace(state, updated))
            true
        }
        // 旧行为：cancel 总是顺带清掉唯一任务。
        FutureInstructionWorker.cancel(context, id)
        return ok
    }

    /** 手动暂停待触发的约定：清空下次时间并撤掉本地任务。 */
    fun pause(context: Context, assistantId: Uuid, id: String, now: Long = System.currentTimeMillis()): Boolean {
        val ok = synchronized(lock) {
            val state = load(context)
            val item = state.items.firstOrNull { it.id == id && ownedBy(context, it, assistantId) } ?: return@synchronized false
            if (item.status != FutureInstructionStatus.PENDING || item.agreement == null) return@synchronized false
            val updated = item.copy(
                status = FutureInstructionStatus.PAUSED,
                nextTriggerAt = null,
                pausedAt = now,
                pausedReason = FutureInstruction.PAUSE_USER,
                stopReason = null,
            )
            save(context, replace(state, updated))
            true
        }
        if (ok) FutureInstructionWorker.cancel(context, id)
        return ok
    }

    /**
     * 恢复已暂停的约定：按当前时刻重算下一次（停机期间错过的点不补发）。
     * 已到结束日期或次数已用完时返回 null，保持暂停。
     */
    fun resume(context: Context, assistantId: Uuid, id: String, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): FutureInstruction? {
        val updated = synchronized(lock) {
            val state = load(context)
            val item = state.items.firstOrNull { it.id == id && ownedBy(context, it, assistantId) } ?: return@synchronized null
            val rule = item.agreement ?: return@synchronized null
            if (item.status != FutureInstructionStatus.PAUSED) return@synchronized null
            if (!AgreementSchedule.canResume(rule, item.executions, now, zone)) return@synchronized null
            val next = AgreementSchedule.nextTriggerAfter(rule, now, zone) ?: return@synchronized null
            val updatedItem = item.copy(
                status = FutureInstructionStatus.PENDING,
                nextTriggerAt = next,
                pausedAt = null,
                pausedReason = null,
                stopReason = null,
            )
            save(context, replace(state, updatedItem))
            updatedItem
        } ?: return null
        FutureInstructionWorker.schedule(context, updated)
        return updated
    }

    // ---------------------------------------------------------------------
    // 占用 / 结算（幂等）
    // ---------------------------------------------------------------------

    private fun onceKey(item: FutureInstruction): String = "once:${item.id}:${item.triggerAt}"

    /**
     * 占用一个触发点。
     *  - forced=true：用户点「现在试一下 / 立即执行」或通知的立即运行；一次性指令必须仍 PENDING；约定必须是 PENDING。
     *    约定手动执行不移动原定日程，记为 manual，key 为 manual:<id>:<now>。
     *  - forced=false：定时触发或崩溃恢复；必须到点（1 秒容差）；同一触发点已有终态记录则返回 null；
     *    已有 CLAIMED 记录（上次进程中途死掉）则允许沿用同一 key 重入，不会多记一条。
     *  - 约定到期 / 次数已用完：写入一条 SKIPPED(EXPIRED/EXHAUSTED) 记录并按到期动作停用，返回 null。
     * 返回 null 时 Worker 应直接 success，不再重试，也不会发通知。
     */
    fun claim(
        context: Context,
        assistantId: Uuid,
        id: String,
        forced: Boolean = false,
        recover: Boolean = false,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): InstructionClaim? = synchronized(lock) {
        val state = load(context)
        val item = state.items.firstOrNull { it.id == id && ownedBy(context, it, assistantId) } ?: return@synchronized null
        val rule = item.agreement

        if (rule == null) {
            // ---- 一次性（保持旧语义）----
            val key = onceKey(item)
            val existing = item.runs.firstOrNull { it.triggerKey == key }
            if (existing != null) {
                // 只允许「上次占用后进程死掉」的重入；已结算的绝不重发。
                if (existing.status != AgreementRunStatus.CLAIMED || item.status != FutureInstructionStatus.FIRED) {
                    return@synchronized null
                }
                return@synchronized InstructionClaim(
                    item = item,
                    triggerKey = key,
                    scheduledAt = existing.scheduledAt,
                    forced = existing.manual || forced,
                    manual = existing.manual,
                    isAgreement = false,
                )
            }
            if (item.status != FutureInstructionStatus.PENDING) return@synchronized null
            if (!forced && !recover && now + EARLY_TOLERANCE_MS < item.triggerAt) return@synchronized null
            val run = AgreementRun(
                triggerKey = key,
                scheduledAt = item.triggerAt,
                claimedAt = now,
                status = AgreementRunStatus.CLAIMED,
                manual = forced,
            )
            val updated = item.copy(
                status = FutureInstructionStatus.FIRED,
                firedAt = now,
                nextTriggerAt = null,
                runs = appendRun(item.runs, run),
            )
            save(context, replace(state, updated))
            return@synchronized InstructionClaim(
                item = updated,
                triggerKey = key,
                scheduledAt = item.triggerAt,
                forced = forced,
                manual = forced,
                isAgreement = false,
            )
        }

        // ---- 约定 ----
        if (forced || recover) {
            // 手动立即执行
            if (forced) {
                if (item.status != FutureInstructionStatus.PENDING) return@synchronized null
                // 已有一条正在投递（定时或上一次手动）时不叠跑，避免同一时刻两条任务互相覆盖。
                if (item.runs.lastOrNull()?.status == AgreementRunStatus.CLAIMED) return@synchronized null
                if (!AgreementSchedule.canResume(rule, item.executions, now, zone)) return@synchronized null
                val key = "manual:${item.id}:$now"
                if (item.runs.any { it.triggerKey == key }) return@synchronized null
                val run = AgreementRun(
                    triggerKey = key,
                    scheduledAt = now,
                    claimedAt = now,
                    status = AgreementRunStatus.CLAIMED,
                    manual = true,
                )
                val updated = item.copy(runs = appendRun(item.runs, run))
                save(context, replace(state, updated))
                return@synchronized InstructionClaim(updated, key, now, forced = true, manual = true, isAgreement = true)
            }
            // 崩溃恢复：找到最近一条仍 CLAIMED 的记录，沿用同一个 key 重入；不另开触发点。
            if (recover) {
                val inflight = item.runs.lastOrNull()?.takeIf { it.status == AgreementRunStatus.CLAIMED }
                    ?: return@synchronized null
                return@synchronized InstructionClaim(
                    item = item,
                    triggerKey = inflight.triggerKey,
                    scheduledAt = inflight.scheduledAt,
                    forced = false,
                    manual = inflight.manual,
                    isAgreement = true,
                )
            }
        }

        // 定时触发
        if (item.status != FutureInstructionStatus.PENDING) return@synchronized null
        val due = item.nextTriggerAt ?: return@synchronized null
        if (now + EARLY_TOLERANCE_MS < due) return@synchronized null
        val key = "agreement:${item.id}:$due"
        val existing = item.runs.firstOrNull { it.triggerKey == key }
        if (existing != null) {
            if (existing.status != AgreementRunStatus.CLAIMED) return@synchronized null
            return@synchronized InstructionClaim(item, key, due, forced = false, manual = false, isAgreement = true)
        }
        // 用「实际开始执行的时刻」判断到期：结束日期后才被系统唤起的任务不能再补发。
        val expiredByDate = AgreementSchedule.isExpiredByDate(rule, maxOf(now, due), zone)
        val exhausted = rule.maxExecutions != null && item.executions >= rule.maxExecutions
        if (expiredByDate || exhausted) {
            val why = if (expiredByDate) AgreementReasons.EXPIRED else AgreementReasons.EXHAUSTED
            val run = AgreementRun(
                triggerKey = key,
                scheduledAt = due,
                claimedAt = now,
                finishedAt = now,
                status = AgreementRunStatus.SKIPPED,
                reason = why,
                manual = false,
            )
            var updated = item.copy(
                runs = appendRun(item.runs, run),
                skippedCount = item.skippedCount + 1,
                lastRunAt = now,
                lastRunStatus = AgreementRunStatus.SKIPPED,
                lastRunReason = why,
                nextTriggerAt = null,
            )
            updated = applyExpiry(updated, rule, why, now)
            save(context, replace(state, updated))
            FutureInstructionWorker.cancel(context, id)
            return@synchronized null
        }
        // 先推进下一次再交给 Worker：同一触发点重复调度会因 nextTriggerAt 已变 / 已有终态记录而被挡住。
        val next = AgreementSchedule.nextTriggerAfter(rule, maxOf(now, due), zone)
        val run = AgreementRun(
            triggerKey = key,
            scheduledAt = due,
            claimedAt = now,
            status = AgreementRunStatus.CLAIMED,
            manual = false,
        )
        val updated = item.copy(
            triggerAt = due,
            nextTriggerAt = next,
            runs = appendRun(item.runs, run),
        )
        save(context, replace(state, updated))
        InstructionClaim(updated, key, due, forced = false, manual = false, isAgreement = true)
    }

    private fun applyExpiry(item: FutureInstruction, rule: AgreementRule, reason: String, now: Long): FutureInstruction =
        when (rule.expiryAction) {
            AgreementExpiry.CANCEL -> item.copy(
                status = FutureInstructionStatus.CANCELLED,
                nextTriggerAt = null,
                cancelledAt = now,
                stopReason = reason,
            )

            AgreementExpiry.PAUSE -> item.copy(
                status = FutureInstructionStatus.PAUSED,
                nextTriggerAt = null,
                pausedAt = now,
                pausedReason = reason,
                stopReason = reason,
            )
        }

    /**
     * 结算一次约定的触发记录；重复调用幂等（只认第一条 CLAIMED 记录）。
     *  - SUCCESS / FAILED：executions+1，并检查次数用尽/到结束日期 → 按到期动作停用。
     *  - SKIPPED：skippedCount+1，不消耗执行次数。
     *  - 结束后若仍 PENDING：下一次已到/已过（执行耗时超过间隔）则从 now 重算，跳过错过的点；
     *    无下一次则按到期动作停用。最后安排下一次或撤掉任务。
     */
    fun finishAgreementRun(
        context: Context,
        assistantId: Uuid,
        claim: InstructionClaim,
        status: AgreementRunStatus,
        delivery: FutureInstructionDelivery,
        reason: String = AgreementReasons.OK,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): FutureInstruction? {
        if (status == AgreementRunStatus.CLAIMED) return null
        val updated = synchronized(lock) {
            val state = load(context)
            val item = state.items.firstOrNull { it.id == claim.item.id && ownedBy(context, it, assistantId) } ?: return@synchronized null
            val rule = item.agreement ?: return@synchronized null
            val runIdx = item.runs.indexOfFirst { it.triggerKey == claim.triggerKey }
            if (runIdx < 0) return@synchronized null
            val run = item.runs[runIdx]
            if (run.status != AgreementRunStatus.CLAIMED) return@synchronized item // 已结算：幂等
            val finishedRun = run.copy(status = status, finishedAt = now, reason = reason)
            val runs = item.runs.toMutableList().also { it[runIdx] = finishedRun }

            var next = item.copy(
                runs = runs,
                lastRunAt = now,
                lastRunStatus = status,
                lastRunReason = reason,
            )
            next = when (status) {
                AgreementRunStatus.SUCCESS -> next.copy(
                    executions = item.executions + 1,
                    successCount = item.successCount + 1,
                    delivery = if (delivery != FutureInstructionDelivery.NONE) delivery else item.delivery,
                    firedAt = item.firedAt ?: now,
                )

                AgreementRunStatus.FAILED -> next.copy(
                    executions = item.executions + 1,
                    failureCount = item.failureCount + 1,
                    delivery = if (delivery != FutureInstructionDelivery.NONE) delivery else item.delivery,
                )

                AgreementRunStatus.SKIPPED -> next.copy(
                    skippedCount = item.skippedCount + 1,
                )

                AgreementRunStatus.CLAIMED -> next
            }

            // 用完了 / 到结束日期：按到期动作停用（只有仍待触发时才需要）。
            if (next.status == FutureInstructionStatus.PENDING) {
                val max = rule.maxExecutions
                if (max != null && next.executions >= max) {
                    next = applyExpiry(next, rule, AgreementReasons.EXHAUSTED, now)
                } else if (AgreementSchedule.isExpiredByDate(rule, now, zone)) {
                    next = applyExpiry(next, rule, AgreementReasons.EXPIRED, now)
                } else {
                    val scheduledNext = next.nextTriggerAt
                    if (scheduledNext == null || scheduledNext <= now + EARLY_TOLERANCE_MS) {
                        val recomputed = AgreementSchedule.nextTriggerAfter(rule, now, zone)
                        next = if (recomputed == null) {
                            applyExpiry(next, rule, AgreementReasons.EXPIRED, now)
                        } else {
                            next.copy(nextTriggerAt = recomputed)
                        }
                    }
                }
            }
            save(context, replace(state, next))
            next
        } ?: return null
        if (updated.status == FutureInstructionStatus.PENDING && updated.nextTriggerAt != null) {
            FutureInstructionWorker.schedule(context, updated)
        } else {
            FutureInstructionWorker.cancel(context, updated.id)
        }
        return updated
    }

    /** 一次性指令：记下投递结果，并把占用的触发记录结算为终态。 */
    fun setDelivery(context: Context, assistantId: Uuid, id: String, delivery: FutureInstructionDelivery, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val state = load(context)
            val item = state.items.firstOrNull { it.id == id && ownedBy(context, it, assistantId) } ?: return@synchronized
            val runIdx = item.runs.indexOfLast { it.status == AgreementRunStatus.CLAIMED }
            var updated = item.copy(delivery = delivery)
            if (runIdx >= 0) {
                val run = item.runs[runIdx]
                val status = if (delivery == FutureInstructionDelivery.FAILED || delivery == FutureInstructionDelivery.NONE) {
                    AgreementRunStatus.FAILED
                } else {
                    AgreementRunStatus.SUCCESS
                }
                val runs = item.runs.toMutableList()
                runs[runIdx] = run.copy(status = status, finishedAt = now)
                updated = updated.copy(
                    runs = runs,
                    lastRunAt = now,
                    lastRunStatus = status,
                    lastRunReason = if (status == AgreementRunStatus.FAILED) AgreementReasons.DELIVERY_FAILED else AgreementReasons.OK,
                )
            }
            save(context, replace(state, updated))
        }
    }

    /** 已记录成功投递时记一笔到全局每日上限（仅定时约定；手动立即执行不计）。 */
    fun markDailySent(context: Context, assistantId: Uuid, item: FutureInstruction, now: Long = System.currentTimeMillis()) {
        runCatching { ActiveRuleStore.markSent(context, assistantId, "agreement:${item.id}", now) }
    }

    /**
     * 恢复调度时发现 PENDING 约定没有 nextTriggerAt 也没有进行中的记录：从 now 重算，
     * 没有下一次就按到期动作停用。返回更新后的条目。
     */
    fun recoverSchedule(context: Context, assistantId: Uuid, id: String, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): FutureInstruction? {
        val updated = synchronized(lock) {
            val state = load(context)
            val item = state.items.firstOrNull { it.id == id && ownedBy(context, it, assistantId) } ?: return@synchronized null
            val rule = item.agreement ?: return@synchronized null
            if (item.status != FutureInstructionStatus.PENDING) return@synchronized item
            if (item.nextTriggerAt != null) return@synchronized item
            if (item.runs.lastOrNull()?.status == AgreementRunStatus.CLAIMED) return@synchronized item
            val next = AgreementSchedule.nextTriggerAfter(rule, now, zone)
            val updatedItem = if (next == null) {
                applyExpiry(item, rule, AgreementReasons.EXPIRED, now)
            } else {
                item.copy(nextTriggerAt = next)
            }
            save(context, replace(state, updatedItem))
            updatedItem
        } ?: return null
        if (updated.status == FutureInstructionStatus.PENDING && updated.nextTriggerAt != null) {
            FutureInstructionWorker.schedule(context, updated)
        } else {
            FutureInstructionWorker.cancel(context, updated.id)
        }
        return updated
    }

    // ---------------------------------------------------------------------
    // 展示辅助
    // ---------------------------------------------------------------------

    fun parseTriggerTime(raw: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { return it }
        runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { ZonedDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { LocalDateTime.parse(text.replace('T', ' '), DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) }
            .getOrNull()?.let { return it.atZone(zone).toInstant().toEpochMilli() }
        runCatching { LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME) }
            .getOrNull()?.let { return it.atZone(zone).toInstant().toEpochMilli() }
        runCatching { LocalDate.parse(text) }
            .getOrNull()?.let { return it.atTime(9, 0).atZone(zone).toInstant().toEpochMilli() }
        return null
    }

    fun formatTrigger(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(ms).atZone(zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

    fun statusLabel(status: FutureInstructionStatus): String = when (status) {
        FutureInstructionStatus.PENDING -> "等触发"
        FutureInstructionStatus.FIRED -> "已触发"
        FutureInstructionStatus.PAUSED -> "已暂停"
        FutureInstructionStatus.CANCELLED -> "已取消"
    }

    /** 单条条目的人话状态；约定会区分「已暂停」「已到期/次数用完停用」。 */
    fun statusLabel(item: FutureInstruction): String = when (item.status) {
        FutureInstructionStatus.PENDING -> "等触发"
        FutureInstructionStatus.FIRED -> "已触发"
        FutureInstructionStatus.PAUSED -> if (item.isPausedByUser) "已暂停" else "已停用（${item.pausedReason ?: "已结束"}）"
        FutureInstructionStatus.CANCELLED -> "已取消"
    }

    fun deliveryLabel(delivery: FutureInstructionDelivery): String = when (delivery) {
        FutureInstructionDelivery.NONE -> "未触发"
        FutureInstructionDelivery.CHAT -> "已写进对话"
        FutureInstructionDelivery.NOTIFICATION -> "已发通知"
        FutureInstructionDelivery.FAILED -> "对话和通知都没走通"
    }

    fun runStatusLabel(status: AgreementRunStatus?): String = when (status) {
        AgreementRunStatus.CLAIMED -> "执行中"
        AgreementRunStatus.SUCCESS -> "成功"
        AgreementRunStatus.SKIPPED -> "跳过"
        AgreementRunStatus.FAILED -> "失败"
        null -> ""
    }

    /** 规则摘要：重复方式 + 起止 + 次数 + 静默 + 到期动作。 */
    fun ruleSummary(rule: AgreementRule): String = buildString {
        append(AgreementSchedule.repeatLabel(rule))
        append(" · 从 ").append(rule.startDate)
        rule.endDate?.takeIf { it.isNotBlank() }?.let { append(" 到 ").append(it) }
        rule.maxExecutions?.let { append(" · 最多 ").append(it).append(" 次") }
        if (rule.quietStart.isNotBlank() && rule.quietEnd.isNotBlank()) {
            append(" · 静默 ").append(rule.quietStart).append("–").append(rule.quietEnd)
        }
        append(" · 到期").append(if (rule.expiryAction == AgreementExpiry.CANCEL) "取消" else "暂停")
    }

    /** 「每 N 小时」输入换算成分钟；非数字/越界返回 null。 */
    fun hoursToMinutes(raw: String): Int? {
        val hours = raw.trim().toDoubleOrNull() ?: return null
        if (hours <= 0.0 || hours.isNaN() || hours.isInfinite()) return null
        val minutes = kotlin.math.round(hours * 60.0).toInt()
        if (minutes !in AgreementSchedule.MIN_INTERVAL_MINUTES..AgreementSchedule.MAX_INTERVAL_MINUTES) return null
        return minutes
    }

    fun minutesToHoursText(minutes: Int): String {
        val h = minutes / 60.0
        return if (h == h.toLong().toDouble()) h.toLong().toString() else "%.2f".format(h).trimEnd('0').trimEnd('.')
    }
}
