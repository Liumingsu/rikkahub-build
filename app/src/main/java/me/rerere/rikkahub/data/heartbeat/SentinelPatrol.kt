package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import java.io.File
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.Serializable
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.active.ActiveRuleGate
import me.rerere.rikkahub.data.ai.ChatDelivery
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.isAssistantArchived
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.gadgetbridge.GadgetbridgeReader
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.wake.WakeTrace
import me.rerere.rikkahub.data.wake.WakeTraceGate
import me.rerere.rikkahub.data.wake.WakeTraceMode
import me.rerere.rikkahub.data.wake.WakeTraceStore
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.isPhoneUseCheckedInSystem
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * 哨兵「自主查岗」：不再等固定时间点，而是看真实行为信号决定要不要醒。
 *
 * 一次 tick（每 15 分钟，由 [SentinelPatrolWorker] 驱动）走完整闭环：
 *   1. 采集信号：手环异常（Gadgetbridge）、道晚安后仍用机、深夜持续用机、某应用用得过久（UsageStats）
 *   2. 过闸门：冷却 / 每日上限 / 勿扰总开关 / 暂停 / 她正在聊天 / Wake-Trace 档位
 *   3. 在授权且安全的前提下后台截屏（Phone Use 无障碍），失败就降级为纯文字
 *   4. 把「时间 + 信号 + 最近对话 + 截图」作为 Notice 投进真实会话，让 Agent 自己决定说什么
 *   5. 按配置用全屏通知把人拉回对话窗口；通知不可用时退回普通高优先级通知
 *
 * 规则控制一律复用现有那套，不另起炉灶：
 * - 哨兵总开关：SentinelStore.masterEnabled（关掉则什么都不做）
 * - 勿扰/暂停/每日上限/最小间隔/「她正在聊天」/同日去重：ActiveRuleGate
 * - Wake-Trace 打开时，静默、上限、间隔、SILENT/TRACE/MESSAGE 档位按 WakeTraceGate 走
 *   查岗信号本身可能就发生在静默时段（深夜、道晚安后），所以这里对两个闸门都传 ignoreQuietHours=true，
 *   绕开的只是"静默"这一条，其余约束照旧。
 */
object SentinelPatrol : KoinComponent {

    internal const val SOURCE = "查岗"
    private const val FILE_NAME = "patrol.json"
    private const val KEEP_DAYS_MS = 7L * 24 * 60 * 60 * 1000

    private val settingsStore: SettingsStore by inject()
    private val conversationRepository: ConversationRepository by inject()
    private val chatDelivery: ChatDelivery by inject()
    private val phoneUseManager: PhoneUseManager by inject()
    private val filesManager: FilesManager by inject()

    // ---- 配置与状态 ----

    /** 一次查岗的结果，给工具/状态页看，不含用户内容。 */
    data class PatrolStatusSnapshot(
        val masterEnabled: Boolean,
        val config: SentinelPatrolConfig,
        val state: SentinelPatrolState,
        val usageAccess: Boolean,
        val screenshotSupported: Boolean,
        val screenshotPermission: Boolean,
        val healthSourceAvailable: Boolean,
    )

    fun runtimeStatus(context: Context, assistantId: Uuid): PatrolStatusSnapshot {
        val app = context.applicationContext
        val state = SentinelPatrolStore.load(app, assistantId)
        return PatrolStatusSnapshot(
            masterEnabled = SentinelStore.load(app, assistantId).masterEnabled,
            config = state.config,
            state = state,
            usageAccess = SentinelPatrolSignals.hasUsageAccess(app),
            screenshotSupported = PhoneUseManager.isSupported,
            screenshotPermission = runCatching { isPhoneUseCheckedInSystem(app) }.getOrDefault(false),
            healthSourceAvailable = runCatching { GadgetbridgeReader.dbFileExists("") }.getOrDefault(false),
        )
    }

    /** 供工具/后续设置页修改配置；写入前统一收窄到安全范围。 */
    fun updateConfig(context: Context, assistantId: Uuid, transform: (SentinelPatrolConfig) -> SentinelPatrolConfig): SentinelPatrolConfig =
        SentinelPatrolStore.update(context.applicationContext, assistantId) { state ->
            state.copy(config = transform(state.config).normalized())
        }.config

    fun recordFailure(context: Context, assistantId: Uuid, error: Throwable) {
        val app = context.applicationContext
        runCatching {
            SentinelPatrolStore.update(app, assistantId) { state ->
                state.copy(
                    lastResult = "error:${error.javaClass.simpleName}",
                    lastResultAtMs = System.currentTimeMillis(),
                )
            }
        }
    }

    // ---- 主流程 ----

    /** 跑一次巡检。返回简短状态字符串（给工具/日志用），不抛业务异常。 */
    suspend fun tick(context: Context, assistantId: Uuid, nowMs: Long = System.currentTimeMillis()): String {
        val app = context.applicationContext
        return try {
            withContext(Dispatchers.IO) { tickInternal(app, assistantId, nowMs) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordFailure(app, assistantId, e)
            "error:${e.javaClass.simpleName}"
        }
    }

    private suspend fun tickInternal(app: Context, assistantId: Uuid, nowMs: Long): String {
        if (settingsStore.settingsFlow.value.isAssistantArchived(assistantId)) return "archived"
        val masterEnabled = SentinelStore.load(app, assistantId).masterEnabled
        var state = SentinelPatrolStore.load(app, assistantId)
        val cfg = state.config.normalized()
        if (state.config != cfg) {
            state = state.copy(config = cfg)
            SentinelPatrolStore.save(app, assistantId, state)
        }
        if (!masterEnabled) return "master_off"
        if (!cfg.enabled) return "patrol_off"

        // 1) 采集信号：对话快照（用于晚安检测 + 给 Agent 的最近对话）只读最近几段会话。
        val snapshot = runCatching { loadDialogue(app, assistantId, nowMs) }.getOrElse { e ->
            if (e is CancellationException) throw e
            DialogueSnapshot()
        }
        val health = SentinelPatrolSignals.probeHealth(cfg, nowMs)
        val usageAvailable = SentinelPatrolSignals.hasUsageAccess(app)
        val usageSignals = if (usageAvailable) {
            runCatching {
                SentinelPatrolSignals.collectUsageSignals(
                    context = app,
                    cfg = cfg,
                    nowMs = nowMs,
                    goodnightAtMs = snapshot.goodnightAtMs,
                    goodnightText = snapshot.goodnightText,
                )
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                emptyList()
            }
        } else {
            emptyList()
        }
        val candidates = buildList {
            health.observation?.let { add(it) }
            addAll(usageSignals)
        }
        val observationSummary = buildString {
            append("usage=").append(if (usageAvailable) "ok" else "no_permission")
            append("; health=").append(health.status)
            append("; goodnight=").append(if (snapshot.goodnightAtMs != null) "seen" else "none")
            append("; signals=").append(
                if (candidates.isEmpty()) "none" else candidates.joinToString(",") { it.kind.key }
            )
        }

        if (candidates.isEmpty()) {
            SentinelPatrolStore.save(
                app,
                assistantId,
                state.copy(lastObservationAtMs = nowMs, lastObservationSummary = observationSummary),
            )
            return "no_signal"
        }

        // 2) 查岗自己的克制：全局冷却、每日次数、单信号冷却。被拦下时不消耗信号与配额。
        val dayKey = SentinelStore.dayKey(nowMs)
        val firedToday = state.firedByDay[dayKey] ?: 0
        val cooldownMs = cfg.cooldownMinutes * 60_000L
        if (state.lastFiredAtMs > 0 && nowMs - state.lastFiredAtMs in 0 until cooldownMs) {
            val why = "查岗冷却中（两次至少间隔 ${cfg.cooldownMinutes} 分钟）"
            saveSkip(app, assistantId, state, observationSummary, why, nowMs)
            return "cooldown"
        }
        if (firedToday >= cfg.maxPerDay) {
            val why = "今天已自主查岗 $firedToday 次（上限 ${cfg.maxPerDay}）"
            saveSkip(app, assistantId, state, observationSummary, why, nowMs)
            return "daily_limit"
        }
        val signalCooldownMs = cfg.signalCooldownMinutes * 60_000L
        val ready = candidates.filter { obs ->
            val last = state.signalLastFiredAtMs[obs.kind.key] ?: 0L
            last <= 0L || nowMs - last >= signalCooldownMs
        }
        val observation = ready.firstOrNull()
        if (observation == null) {
            val why = "信号（${candidates.joinToString("、") { it.kind.label }}）都在冷却中"
            saveSkip(app, assistantId, state, observationSummary, why, nowMs)
            return "signal_cooldown"
        }

        // 3) Wake-Trace 与全局克制规则。夜间信号允许绕开静默，其余约束（暂停、上限、间隔、正在聊天、去重）照旧。
        val kind = observation.kind
        val ruleName = "查岗·${kind.label}"
        val gateText = "$ruleName：${observation.detail}"
        val trace = WakeTraceGate.check(app, nowMs = nowMs, ignoreQuietHours = true)
        if (trace.managed && trace.outcome == WakeTraceMode.SILENT) {
            val why = trace.reason.ifBlank { "按设置只记录，不打扰" }
            saveSkip(app, assistantId, state, observationSummary, why, nowMs, ruleName)
            WakeTraceStore.record(
                app,
                WakeTrace.silent(source = SOURCE, ruleName = ruleName, reason = why, fact = observation.detail, atMs = nowMs),
            )
            return "trace_silent"
        }
        val gate = ActiveRuleGate.check(
            context = app,
            assistantId = assistantId,
            text = gateText,
            nowMs = nowMs,
            ignoreRateLimits = trace.managed,
            ignoreQuietHours = true,
        )
        if (!gate.allowed) {
            saveSkip(app, assistantId, state, observationSummary, gate.reason, nowMs, ruleName)
            if (trace.managed) {
                WakeTraceStore.record(
                    app,
                    WakeTrace.silent(source = SOURCE, ruleName = ruleName, reason = gate.reason, fact = observation.detail, atMs = nowMs),
                )
            }
            return "gate_denied"
        }

        // 只留痕档位：算查岗发生过（避免 15 分钟后又来一遍），但不截屏、不写对话、不弹通知。
        if (trace.managed && trace.outcome == WakeTraceMode.TRACE) {
            recordPatrolFired(app, assistantId, state, observation, observationSummary, nowMs, result = "trace_only")
            SentinelStore.recordWake(app, assistantId, ruleName, "自主查岗只留痕：${kind.label}")
            WakeTraceStore.record(
                app,
                WakeTrace.trace(
                    source = SOURCE,
                    ruleName = ruleName,
                    content = "自主查岗·${kind.label}：${observation.detail}",
                    fact = observation.detail,
                    atMs = nowMs,
                ),
            )
            return "trace_only"
        }

        // 4) 闸门都过了才截屏：没通过就不碰屏幕。截不到/没权限/敏感界面都降级成纯文字。
        val shot = if (cfg.screenshotEnabled) {
            runCatching { SentinelPatrolSignals.captureScreenshot(app, phoneUseManager, filesManager, nowMs) }
                .getOrElse { e ->
                    if (e is CancellationException) throw e
                    PatrolScreenshot(null, "failed", "截屏异常（${e.javaClass.simpleName}）")
                }
        } else {
            PatrolScreenshot(null, "disabled", "查岗截屏开关已关闭")
        }

        // 5) 投给 Agent：拼检查上下文，放进她最近在聊的那个会话里，由 Agent 自己决定说什么。
        val title = "自主查岗 · ${kind.label}"
        val prompt = buildPrompt(nowMs, kind, observation, snapshot, shot)
        val targetConversationId = runCatching { resolveTargetConversation(app, assistantId, snapshot.newestConversationId) }
            .getOrNull()
        val notice = UIMessagePart.Notice(
            title = title,
            text = prompt,
            images = listOfNotNull(shot.url),
        )
        val delivered = if (targetConversationId != null) {
            runCatching {
                chatDelivery.postNotice(
                    conversationId = targetConversationId,
                    key = "patrol:${kind.key}:$nowMs",
                    notice = notice,
                )
                true
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                false
            }
        } else {
            false
        }

        // 6) 拉回对话：全屏通知（需通知权限 + Android 14+ 的「全屏通知」权限），失败/无权限时降级为高优先级横幅。
        val pull = if (cfg.pullToApp) {
            runCatching {
                SentinelPatrolNotifier.pullBack(
                    context = app,
                    assistantId = assistantId,
                    conversationId = targetConversationId?.toString(),
                    title = "Elowen 在等你回来",
                )
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                SentinelPatrolNotifier.Result(false, false, "通知异常（${e.javaClass.simpleName}）")
            }
        } else {
            null
        }
        val fallbackShown = if (!delivered && pull?.delivered != true) {
            runCatching {
                HeartbeatNotifier.show(app, assistantId, title, "点开回到 Elowen 的对话。")
            }.getOrDefault(false)
        } else {
            false
        }

        val reached = delivered || pull?.delivered == true || fallbackShown
        val resultNote = buildString {
            append("agent=").append(if (delivered) "queued" else "failed")
            append(";screenshot=").append(shot.status)
            append(";pull=").append(
                when {
                    pull == null -> "disabled"
                    pull.fullScreen -> "fullscreen"
                    pull.delivered -> "banner"
                    else -> "failed"
                }
            )
            if (fallbackShown) append(";fallback_notify=ok")
        }

        if (!reached) {
            // 一个出口都没送出去：不记"已查岗"，下次 15 分钟后再试；把原因留在状态和跳过记录里。
            val why = "查岗没能送达（Agent 对话：${if (delivered) "ok" else "失败"}；通知：${pull?.reason?.ifBlank { "失败" } ?: "未开启"}）"
            SentinelPatrolStore.save(
                app,
                assistantId,
                state.copy(
                    lastObservationAtMs = nowMs,
                    lastObservationSummary = observationSummary,
                    lastSkipReason = why,
                    lastSkipAtMs = nowMs,
                    lastResult = resultNote,
                    lastResultAtMs = nowMs,
                ),
            )
            SentinelStore.recordSkips(app, assistantId, listOf(SOURCE to why))
            if (trace.managed) {
                WakeTraceStore.record(
                    app,
                    WakeTrace.silent(source = SOURCE, ruleName = ruleName, reason = why, fact = observation.detail, atMs = nowMs),
                )
            }
            return "delivery_failed"
        }

        // 7) 记账：查岗冷却/次数/信号冷却 + 现有两套闸门的记账 + 本地留痕（不含截图内容）。
        recordPatrolFired(app, assistantId, state, observation, observationSummary, nowMs, result = resultNote)
        SentinelStore.recordWake(app, assistantId, ruleName, "自主查岗·${kind.label}：${observation.detail}")
        ActiveRuleGate.markSent(app, assistantId, gate, nowMs)
        if (trace.managed) {
            WakeTraceStore.markMessage(app, nowMs)
            WakeTraceStore.record(
                app,
                WakeTrace.message(
                    source = SOURCE,
                    ruleName = ruleName,
                    content = "自主查岗·${kind.label}：${observation.detail}",
                    fact = observation.detail,
                    atMs = nowMs,
                ),
            )
        }
        return "fired:${kind.key}:$resultNote"
    }

    private fun recordPatrolFired(
        app: Context,
        assistantId: Uuid,
        state: SentinelPatrolState,
        observation: PatrolObservation,
        observationSummary: String,
        nowMs: Long,
        result: String,
    ) {
        val dayKey = SentinelStore.dayKey(nowMs)
        val keepFrom = SentinelStore.dayKey(nowMs - KEEP_DAYS_MS)
        SentinelPatrolStore.save(
            app,
            assistantId,
            state.copy(
                lastFiredAtMs = nowMs,
                firedByDay = (state.firedByDay + (dayKey to ((state.firedByDay[dayKey] ?: 0) + 1)))
                    .filterKeys { it >= keepFrom },
                signalLastFiredAtMs = state.signalLastFiredAtMs + (observation.kind.key to nowMs),
                lastObservationAtMs = nowMs,
                lastObservationSummary = observationSummary,
                lastSkipReason = "",
                lastResult = result,
                lastResultAtMs = nowMs,
            ),
        )
    }

    private fun saveSkip(
        app: Context,
        assistantId: Uuid,
        state: SentinelPatrolState,
        observationSummary: String,
        reason: String,
        nowMs: Long,
        ruleName: String = SOURCE,
    ) {
        val next = state.copy(
            lastObservationAtMs = nowMs,
            lastObservationSummary = observationSummary,
            lastSkipReason = reason,
            lastSkipAtMs = nowMs,
        )
        SentinelPatrolStore.save(app, assistantId, next)
        // 同一原因最多每 30 分钟记一条，免得每 15 分钟刷屏"正在聊天/冷却中"。
        if (state.lastSkipReason != reason || nowMs - state.lastSkipAtMs >= 30 * 60_000L) {
            SentinelStore.recordSkips(app, assistantId, listOf(ruleName to reason))
        }
    }

    // ---- 对话上下文 ----

    private data class DialogueSnapshot(
        val recentSummary: String = "",
        val goodnightAtMs: Long? = null,
        val goodnightText: String = "",
        val newestConversationId: kotlin.uuid.Uuid? = null,
    )

    private val goodnightRegex = Regex(
        "晚安|睡了|睡觉|去睡|先睡|睡啦|要睡|睡觉去|去睡觉|good\\s*night|goodnight",
        RegexOption.IGNORE_CASE,
    )

    private suspend fun loadDialogue(app: Context, assistantId: Uuid, nowMs: Long): DialogueSnapshot {
        // ELO-002：只读目标助手自己的最近会话，绝不 flatMap 所有助手。
        val conversations = conversationRepository.getRecentConversations(assistantId, limit = 4)
            .sortedByDescending { it.updateAt }
        if (conversations.isEmpty()) return DialogueSnapshot()

        val newest = conversations.first()
        val recentSummary = summarizeConversation(newest)

        // 找最近一条"晚安"类用户消息（只认傍晚到凌晨说的，8 小时内有效）。
        val zone = TimeZone.currentSystemDefault()
        val localZone = ZoneId.systemDefault()
        var goodnightAt: Long? = null
        var goodnightText = ""
        outer@ for (conversation in conversations.take(8)) {
            for (message in conversation.currentMessages.asReversed()) {
                if (message.role != MessageRole.USER) continue
                val atMs = runCatching { message.createdAt.toInstant(zone).toEpochMilliseconds() }.getOrNull()
                    ?: continue
                if (atMs > nowMs || nowMs - atMs > GOODNIGHT_MAX_AGE_MS) continue
                val hour = Instant.ofEpochMilli(atMs).atZone(localZone).hour
                if (hour in 5 until 20) continue
                val text = message.parts.filterIsInstance<UIMessagePart.Text>()
                    .joinToString(" ") { it.text }
                    .trim()
                if (text.isEmpty() || !goodnightRegex.containsMatchIn(text)) continue
                goodnightAt = atMs
                goodnightText = text
                break@outer
            }
        }
        return DialogueSnapshot(
            recentSummary = recentSummary,
            goodnightAtMs = goodnightAt,
            goodnightText = goodnightText,
            newestConversationId = newest.id,
        )
    }

    private fun summarizeConversation(conversation: Conversation): String {
        val lines = conversation.currentMessages
            .filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
            .filter { message -> message.parts.any { it is UIMessagePart.Text } }
            .takeLast(6)
            .mapNotNull { message ->
                val text = message.parts.filterIsInstance<UIMessagePart.Text>()
                    .joinToString(" ") { it.text }
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (text.isEmpty()) {
                    null
                } else {
                    val who = if (message.role == MessageRole.USER) "她" else "你"
                    "$who：${patrolClip(text, 80)}"
                }
            }
        return lines.joinToString("\n")
    }

    private suspend fun resolveTargetConversation(
        app: Context,
        assistantId: Uuid,
        fallbackId: kotlin.uuid.Uuid?,
    ): kotlin.uuid.Uuid? {
        // ELO-002：绝不使用全局 lastConversationId；只接受属于该助手的会话。
        val owned = listOfNotNull(fallbackId) +
            conversationRepository.getRecentConversations(assistantId, limit = 4).map { it.id }
        return owned.distinct().firstOrNull { id ->
            runCatching { chatDelivery.getConversation(id)?.assistantId == assistantId }.getOrDefault(false)
        }
    }

    private fun buildPrompt(
        nowMs: Long,
        kind: PatrolSignalKind,
        observation: PatrolObservation,
        snapshot: DialogueSnapshot,
        shot: PatrolScreenshot,
    ): String = buildString {
        append("你自己醒了，是在主动查岗——不是她叫你，也不是定时规则到点。现在 ")
        append(SentinelEngine.nowText(nowMs))
        append("。\n")
        append("你注意到的信号：")
        append(kind.label)
        append(" —— ")
        append(observation.detail)
        append("\n")
        append("最近你们的对话（节选）：\n")
        append(snapshot.recentSummary.ifBlank { "（最近没取到对话内容）" })
        append("\n")
        if (shot.url != null) {
            append("这次附了一张此刻屏幕的截图，只用于这一次查岗；回复时别复述截图里的敏感隐私内容。\n")
        } else {
            append("这次没有截图（${shot.note}），只能依据上面的信号和最近的对话来判断。\n")
        }
        append("要不要出声、说什么，由你自己决定：想提醒她就自然地对她说一句；觉得现在不适合打扰，就别硬凑长文。")
    }
}

internal fun patrolClip(text: String, max: Int): String {
    val trimmed = text.trim()
    if (trimmed.length <= max) return trimmed
    if (max <= 1) return trimmed.take(max)
    return trimmed.take(max - 1) + "…"
}

// ---- 配置 ----

@Serializable
data class SentinelPatrolConfig(
    /** 自主查岗总开关（仍需哨兵总开关打开）。 */
    val enabled: Boolean = true,
    /** 查岗时是否用全屏通知把人拉回对话窗口；关掉则只走 Agent 消息/普通通知。 */
    val pullToApp: Boolean = true,
    /** 两次查岗之间至少间隔多少分钟。 */
    val cooldownMinutes: Int = 90,
    /** 每天最多自主查岗几次。 */
    val maxPerDay: Int = 3,
    /** 同一个信号两次触发之间至少间隔多少分钟。 */
    val signalCooldownMinutes: Int = 180,
    /** 是否用「某个应用最近用得过久」信号。 */
    val appOveruseEnabled: Boolean = true,
    /** 最近窗口内某应用前台达到多少分钟算过久。 */
    val appOveruseMinutes: Int = 45,
    /** 「最近」的回看窗口（分钟）。 */
    val appOveruseWindowMinutes: Int = 60,
    /** 是否用「道晚安后还在玩」信号。 */
    val goodnightEnabled: Boolean = true,
    /** 说完晚安后还用了多少分钟手机才算异常。 */
    val goodnightGraceMinutes: Int = 20,
    /** 是否用「深夜持续用机」信号。 */
    val lateNightEnabled: Boolean = true,
    /** 深夜时段开始（本地时间整点，含）。 */
    val lateNightStartHour: Int = 0,
    /** 深夜时段结束（本地时间整点，不含）；start == end 视为关闭。 */
    val lateNightEndHour: Int = 5,
    /** 深夜窗口内累计亮屏使用多少分钟算持续用机。 */
    val lateNightMinutes: Int = 40,
    /** 是否读取手环健康数据（Gadgetbridge 本地库）。 */
    val healthEnabled: Boolean = true,
    /** 手环采样超过多少分钟算过期。 */
    val healthFreshMinutes: Int = 20,
    /** 夜间心率达到多少 bpm 算异常。 */
    val healthHighHeartRate: Int = 115,
    /** 压力值达到多少算异常（Gadgetbridge 0–100）。 */
    val healthHighStress: Int = 80,
    /** 血氧低于等于多少算异常（%）。 */
    val healthLowSpo2: Int = 90,
    /** 查岗时是否尝试后台截屏（无权限/敏感界面自动降级为纯文字）。 */
    val screenshotEnabled: Boolean = true,
) {
    fun normalized(): SentinelPatrolConfig {
        val overuse = appOveruseMinutes.coerceIn(10, 240)
        return copy(
            cooldownMinutes = cooldownMinutes.coerceIn(15, 360),
            maxPerDay = maxPerDay.coerceIn(1, 6),
            signalCooldownMinutes = signalCooldownMinutes.coerceIn(30, 720),
            appOveruseMinutes = overuse,
            appOveruseWindowMinutes = appOveruseWindowMinutes.coerceIn(15, 360).coerceAtLeast(overuse),
            goodnightGraceMinutes = goodnightGraceMinutes.coerceIn(10, 120),
            lateNightStartHour = lateNightStartHour.coerceIn(0, 23),
            lateNightEndHour = lateNightEndHour.coerceIn(0, 23),
            lateNightMinutes = lateNightMinutes.coerceIn(10, 240),
            healthFreshMinutes = healthFreshMinutes.coerceIn(5, 60),
            healthHighHeartRate = healthHighHeartRate.coerceIn(80, 200),
            healthHighStress = healthHighStress.coerceIn(40, 100),
            healthLowSpo2 = healthLowSpo2.coerceIn(70, 99),
        )
    }
}

@Serializable
data class SentinelPatrolState(
    val config: SentinelPatrolConfig = SentinelPatrolConfig(),
    /** 上一次真正查岗（含只留痕）的时间。 */
    val lastFiredAtMs: Long = 0L,
    /** yyyyMMdd -> 当天查岗次数。 */
    val firedByDay: Map<String, Int> = emptyMap(),
    /** 信号 key -> 上次触发时间。 */
    val signalLastFiredAtMs: Map<String, Long> = emptyMap(),
    val lastObservationAtMs: Long = 0L,
    /** 最近一次巡检看到了什么（只记信号名/可用性，不含对话或截图内容）。 */
    val lastObservationSummary: String = "",
    val lastSkipReason: String = "",
    val lastSkipAtMs: Long = 0L,
    /** 最近一次结果，如 agent=queued;screenshot=attached;pull=fullscreen。 */
    val lastResult: String = "",
    val lastResultAtMs: Long = 0L,
)

enum class PatrolSignalKind(val key: String, val label: String) {
    HEALTH_ANOMALY("health_anomaly", "手环数据有点反常"),
    GOODNIGHT_SCROLL("goodnight_scroll", "道晚安后还在亮屏"),
    LATE_NIGHT("late_night", "深夜还在用手机"),
    APP_OVERUSE("app_overuse", "玩某个应用有点久了"),
}

internal data class PatrolObservation(
    val kind: PatrolSignalKind,
    val detail: String,
)

internal const val GOODNIGHT_MAX_AGE_MS = 8L * 60 * 60 * 1000

object SentinelPatrolStore {
    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "heartbeat/patrol.json")

    @Synchronized
    fun load(context: Context, assistantId: Uuid): SentinelPatrolState {
        val f = file(context, assistantId)
        if (!f.exists()) return SentinelPatrolState()
        return runCatching {
            sentinelJson.decodeFromString<SentinelPatrolState>(f.readText())
        }.getOrElse { SentinelPatrolState() }
    }

    @Synchronized
    fun save(context: Context, assistantId: Uuid, state: SentinelPatrolState) {
        runCatching {
            file(context, assistantId).writeText(sentinelJson.encodeToString(state))
        }
    }

    @Synchronized
    fun update(context: Context, assistantId: Uuid, transform: (SentinelPatrolState) -> SentinelPatrolState): SentinelPatrolState {
        val next = transform(load(context, assistantId))
        save(context, assistantId, next)
        return next
    }
}
