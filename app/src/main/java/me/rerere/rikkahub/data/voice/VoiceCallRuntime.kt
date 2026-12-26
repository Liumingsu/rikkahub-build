package me.rerere.rikkahub.data.voice

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.tts.controller.TtsController
import me.rerere.tts.model.PlaybackStatus
import me.rerere.tts.provider.TTSManager
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid

/** 来电发起/已结束的结果回执，同时用于工具返回 JSON 与日志。 */
data class VoiceCallReceipt(
    val ok: Boolean,
    val outcome: String,
    val reasonCode: String? = null,
    val callId: String? = null,
    val maxRingSeconds: Int? = null,
    val ringExpiresAtMs: Long? = null,
    val retryAfterSeconds: Long? = null,
) {
    fun toJson(): String = buildJsonObject {
        put("ok", ok)
        put("outcome", outcome)
        reasonCode?.let { put("reason_code", it) }
        callId?.let { put("call_id", it) }
        maxRingSeconds?.let { put("max_ring_seconds", it) }
        ringExpiresAtMs?.let { put("expires_at_ms", it) }
        retryAfterSeconds?.let { put("retry_after_seconds", it) }
    }.toString()

    companion object {
        fun failed(
            reasonCode: String,
            callId: String? = null,
            retryAfterSeconds: Long? = null,
        ): VoiceCallReceipt = VoiceCallReceipt(
            ok = false,
            outcome = "failed",
            reasonCode = reasonCode,
            callId = callId,
            retryAfterSeconds = retryAfterSeconds,
        )

        fun ringing(callId: String, maxRingSeconds: Int, ringExpiresAtMs: Long): VoiceCallReceipt =
            VoiceCallReceipt(
                ok = true,
                outcome = "ringing",
                callId = callId,
                maxRingSeconds = maxRingSeconds,
                ringExpiresAtMs = ringExpiresAtMs,
            )
    }
}

/** `end_voice_call` 的结果回执；ok=true 对应 ended 或幂等的 already_ended。 */
data class VoiceCallEndReceipt(
    val ok: Boolean,
    val outcome: String,
    val callId: String? = null,
    val reasonCode: String? = null,
) {
    fun toJson(): String = buildJsonObject {
        put("ok", ok)
        put("outcome", outcome)
        callId?.let { put("call_id", it) }
        reasonCode?.let { put("reason_code", it) }
    }.toString()

    companion object {
        fun ended(callId: String): VoiceCallEndReceipt =
            VoiceCallEndReceipt(ok = true, outcome = "ended", callId = callId)

        fun alreadyEnded(callId: String): VoiceCallEndReceipt =
            VoiceCallEndReceipt(ok = true, outcome = "already_ended", callId = callId)

        fun failed(reasonCode: String, callId: String? = null): VoiceCallEndReceipt =
            VoiceCallEndReceipt(ok = false, outcome = "failed", callId = callId, reasonCode = reasonCode)
    }
}

/**
 * 主动语音来电的运行时（#128）：把一次性的「来电提示」升级成可追踪的来电会话。
 *
 * 职责：
 * - 生成 call_id，绑定发起时的助手与会话；只允许一个活动来电（含尚未接听的振铃）。
 * - 已有语音通话/语音模式进行中、同一助手处于「拒接或超时后的冷却期」时明确失败。
 * - 振铃超时（默认 30 秒，可传 5–60 秒）→ 记 TIMEOUT、收起来电界面、发一次未接来电降级通知，
 *   若用户开启了「自动朗读回复」则再朗读一次理由（朗读失败只记录，不虚报成功）。
 * - 未接听/拒接/超时/失败只记录文本理由与时长，不保存任何音频。
 * - 助手主动挂断走 [endFromAssistant]：必须归属同一助手+会话；对已结束的通话幂等返回 already_ended。
 *
 * UI 通过 [callState] 驱动来电悬浮与通话面板；[VoiceCallLedger] 负责落盘。
 */
class VoiceCallRuntime private constructor(private val context: Context) {
    private val ledger = VoiceCallLedger(context)
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var ringJob: Job? = null
    private var recovered = false

    private val _callState = MutableStateFlow<VoiceCallRecord?>(null)

    /** 当前活动来电（RINGING/CONNECTING/CONNECTED）；没有则为 null。 */
    val callState: StateFlow<VoiceCallRecord?> = _callState.asStateFlow()

    suspend fun listRecords(): List<VoiceCallRecord> = ledger.listNewestFirst()

    suspend fun recordFor(callId: String): VoiceCallRecord? = ledger.find(callId)

    /**
     * 助手发起主动来电。任何前置条件不满足都返回 ok=false + 明确 reason_code，不虚报成功。
     * 参数由调用方先做字段类型校验；这里再做业务校验。
     */
    suspend fun request(
        assistantId: String,
        assistantName: String,
        conversationId: String,
        reason: String,
        maxRingSeconds: Int? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): VoiceCallReceipt {
        val cleanReason = reason.trim()
        if (cleanReason.isEmpty()) return VoiceCallReceipt.failed("reason_required")
        if (cleanReason.length > VoiceCallLedger.MAX_REASON_CHARS) return VoiceCallReceipt.failed("reason_too_long")
        if (assistantId.isBlank() || conversationId.isBlank()) return VoiceCallReceipt.failed("call_binding_missing")
        val ringSeconds = maxRingSeconds ?: VoiceCallLedger.DEFAULT_MAX_RING_SECONDS
        if (ringSeconds < VoiceCallLedger.MIN_RING_SECONDS || ringSeconds > VoiceCallLedger.MAX_RING_SECONDS) {
            return VoiceCallReceipt.failed("max_ring_seconds_out_of_range")
        }
        val displayName = assistantName.trim().ifBlank { DEFAULT_CALLER_NAME }

        return mutex.withLock {
            ensureRecoveredLocked(nowMs)
            val existing = _callState.value
            if (existing != null && existing.isActive) {
                return@withLock VoiceCallReceipt.failed("call_in_progress")
            }
            if (VoiceModeRuntime.hasActiveVoiceCall()) {
                return@withLock VoiceCallReceipt.failed("voice_call_in_progress")
            }
            val remaining = ledger.remainingCooldownMs(
                assistantId = assistantId,
                nowMs = nowMs,
                cooldownMs = VoiceCallLedger.COOLDOWN_SECONDS * 1000L,
            )
            if (remaining > 0L) {
                return@withLock VoiceCallReceipt.failed(
                    reasonCode = "cooldown_active",
                    retryAfterSeconds = ((remaining + 999L) / 1000L).coerceAtLeast(1L),
                )
            }
            if (!hasRecordAudioPermission()) {
                return@withLock VoiceCallReceipt.failed("record_audio_permission_missing")
            }
            if (!canPostMissedCallNotifications()) {
                return@withLock VoiceCallReceipt.failed("notifications_unavailable")
            }

            val callId = "vc_${Uuid.random().toString().replace("-", "").take(20)}"
            val expiresAt = nowMs + ringSeconds * 1000L
            val record = VoiceCallRecord(
                callId = callId,
                assistantId = assistantId,
                assistantName = displayName,
                conversationId = conversationId,
                reason = cleanReason,
                maxRingSeconds = ringSeconds,
                createdAtMs = nowMs,
                ringExpiresAtMs = expiresAt,
                outcome = VoiceCallOutcome.RINGING,
            )
            if (!ledger.append(record)) {
                return@withLock VoiceCallReceipt.failed("ledger_write_failed")
            }
            _callState.value = record
            scheduleRingTimeout(record)
            emitIncomingEvent(record)
            Log.i(TAG, "主动来电进入振铃: $callId, maxRingSeconds=$ringSeconds")
            VoiceCallReceipt.ringing(callId, ringSeconds, expiresAt)
        }
    }

    /** 用户点接听：RINGING → CONNECTING，停掉超时任务并记录接听时间。重复调用返回 false。 */
    suspend fun answer(callId: String, nowMs: Long = System.currentTimeMillis()): Boolean = mutex.withLock {
        val current = _callState.value
        if (current == null || current.callId != callId || current.outcome != VoiceCallOutcome.RINGING) {
            return@withLock false
        }
        ringJob?.cancel()
        ringJob = null
        val updated = current.copy(
            outcome = VoiceCallOutcome.CONNECTING,
            answeredAtMs = nowMs,
            ringDurationMs = (nowMs - current.createdAtMs).coerceAtLeast(0L),
        )
        _callState.value = updated
        val mutation = ledger.mutate(callId) {
            it.copy(
                outcome = VoiceCallOutcome.CONNECTING,
                answeredAtMs = nowMs,
                ringDurationMs = updated.ringDurationMs,
            )
        }
        if (mutation?.persisted == false) Log.w(TAG, "接听状态未写盘: $callId")
        true
    }

    /** 语音会话真正开始工作：CONNECTING → CONNECTED，记录接通时间。 */
    suspend fun markConnected(callId: String, nowMs: Long = System.currentTimeMillis()): Boolean = mutex.withLock {
        val current = _callState.value
        if (current == null || current.callId != callId) return@withLock false
        if (current.outcome == VoiceCallOutcome.CONNECTED) return@withLock true
        if (current.outcome != VoiceCallOutcome.CONNECTING) return@withLock false
        val updated = current.copy(outcome = VoiceCallOutcome.CONNECTED, connectedAtMs = nowMs)
        _callState.value = updated
        val mutation = ledger.mutate(callId) {
            it.copy(outcome = VoiceCallOutcome.CONNECTED, connectedAtMs = nowMs)
        }
        if (mutation?.persisted == false) Log.w(TAG, "接通状态未写盘: $callId")
        true
    }

    /**
     * 语音会话启动失败/运行中止：记 FAILED + failureCode，清空活动态。
     * 已接通的记录保留接通时间，durationMs 从接通时刻算起。
     */
    suspend fun failCall(
        callId: String,
        failureCode: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = mutex.withLock {
        val current = _callState.value
        if (current == null || current.callId != callId || !current.isActive) return@withLock false
        ringJob?.cancel()
        ringJob = null
        val updated = terminalRecord(current, VoiceCallOutcome.FAILED, VoiceCallLedger.ENDED_BY_SYSTEM, nowMs)
            .copy(failureCode = failureCode)
        _callState.value = null
        persistTerminalLocked(updated)
        Log.i(TAG, "来电失败: $callId, code=$failureCode")
        true
    }

    /** 用户拒接（RINGING 时按拒绝或返回键）：记 REJECTED 并触发该助手冷却。 */
    suspend fun reject(callId: String, nowMs: Long = System.currentTimeMillis()): Boolean = mutex.withLock {
        val current = _callState.value
        if (current == null || current.callId != callId || current.outcome != VoiceCallOutcome.RINGING) {
            return@withLock false
        }
        ringJob?.cancel()
        ringJob = null
        val updated = terminalRecord(current, VoiceCallOutcome.REJECTED, VoiceCallLedger.ENDED_BY_USER, nowMs)
        _callState.value = null
        persistTerminalLocked(updated)
        Log.i(TAG, "用户拒接来电: $callId")
        true
    }

    /**
     * 用户挂断：仅当传入 callId（或 callId 为 null 时当前活动来电）仍活动才记 ENDED；重复/过期返回 false。
     * 不触发冷却（正常结束）。
     */
    suspend fun hangUpByUser(callId: String?, nowMs: Long = System.currentTimeMillis()): Boolean = mutex.withLock {
        val current = _callState.value
        if (current == null || !current.isActive) return@withLock false
        if (callId != null && current.callId != callId) return@withLock false
        ringJob?.cancel()
        ringJob = null
        val updated = terminalRecord(current, VoiceCallOutcome.ENDED, VoiceCallLedger.ENDED_BY_USER, nowMs)
        _callState.value = null
        persistTerminalLocked(updated)
        Log.i(TAG, "用户挂断来电: ${current.callId}")
        true
    }

    /**
     * 界面离开（导航切走 / 宿主 ON_STOP）时异步收口仍处于 CONNECTING/CONNECTED 的来电：
     * 作为用户侧挂断记为 ENDED（不触发冷却），并让运行时把状态清空，避免残留活动话单长期挡住后续来电。
     * 已结束或不匹配时是 no-op；使用运行时自己的 scope，不随 Compose 协程取消。
     */
    fun abandonActiveCall(callId: String, nowMs: Long = System.currentTimeMillis()) {
        scope.launch {
            runCatching { hangUpByUser(callId, nowMs) }
                .onFailure { Log.w(TAG, "收口残留来电失败: $callId", it) }
        }
    }

    /**
     * 助手调用 `end_voice_call` 结束来电。
     *
     * - 带 call_id：必须存在（call_not_found）且 assistantId+conversationId 与记录一致（call_not_owned），
     *   否则 failed；属于本会话且仍活动 → ended；已结束 → already_ended（幂等）。
     * - 不带 call_id：仅解析「同一助手 + 同一会话」当前活动来电；没有活动来电时看该绑定最近一条记录，
     *   若存在终态记录 → already_ended；从未有过记录 → failed no_bound_call。不会结束别的会话/助手的来电。
     */
    suspend fun endFromAssistant(
        assistantId: String,
        conversationId: String,
        requestedCallId: String?,
        endReason: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): VoiceCallEndReceipt {
        val cleanRequested = requestedCallId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanEndReason = endReason?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanEndReason != null && cleanEndReason.length > VoiceCallLedger.MAX_END_REASON_CHARS) {
            return VoiceCallEndReceipt.failed("reason_too_long", cleanRequested)
        }
        if (assistantId.isBlank() || conversationId.isBlank()) {
            return VoiceCallEndReceipt.failed("call_binding_missing", cleanRequested)
        }
        return mutex.withLock {
            ensureRecoveredLocked(nowMs)
            val current = _callState.value?.takeIf { it.isActive }

            if (cleanRequested != null) {
                val record = ledger.find(cleanRequested)
                    ?: return@withLock VoiceCallEndReceipt.failed("call_not_found", cleanRequested)
                if (record.assistantId != assistantId || record.conversationId != conversationId) {
                    return@withLock VoiceCallEndReceipt.failed("call_not_owned", cleanRequested)
                }
                if (current != null && current.callId == cleanRequested) {
                    ringJob?.cancel()
                    ringJob = null
                    val updated = terminalRecord(
                        current,
                        VoiceCallOutcome.ENDED,
                        VoiceCallLedger.ENDED_BY_ASSISTANT,
                        nowMs,
                    ).copy(endReason = cleanEndReason)
                    _callState.value = null
                    persistTerminalLocked(updated)
                    Log.i(TAG, "助手挂断来电: $cleanRequested")
                    return@withLock VoiceCallEndReceipt.ended(cleanRequested)
                }
                // 记录存在且归属正确，但已不在活动态：幂等返回 already_ended。
                return@withLock VoiceCallEndReceipt.alreadyEnded(cleanRequested)
            }

            val boundActive = current?.takeIf {
                it.assistantId == assistantId && it.conversationId == conversationId
            }
            if (boundActive != null) {
                ringJob?.cancel()
                ringJob = null
                val updated = terminalRecord(
                    boundActive,
                    VoiceCallOutcome.ENDED,
                    VoiceCallLedger.ENDED_BY_ASSISTANT,
                    nowMs,
                ).copy(endReason = cleanEndReason)
                _callState.value = null
                persistTerminalLocked(updated)
                Log.i(TAG, "助手挂断来电: ${boundActive.callId}")
                return@withLock VoiceCallEndReceipt.ended(boundActive.callId)
            }
            val latest = ledger.latestForBinding(assistantId, conversationId)
                ?: return@withLock VoiceCallEndReceipt.failed("no_bound_call")
            VoiceCallEndReceipt.alreadyEnded(latest.callId)
        }
    }

    private suspend fun ensureRecoveredLocked(nowMs: Long) {
        if (recovered) return
        recovered = true
        val stale = ledger.recoverInterrupted(nowMs)
        if (stale.isNotEmpty()) {
            Log.i(TAG, "重启后收口 ${stale.size} 条中断的来电记录（记为 FAILED/interrupted_by_restart）")
        }
    }

    private fun terminalRecord(
        current: VoiceCallRecord,
        outcome: VoiceCallOutcome,
        endedBy: String,
        nowMs: Long,
    ): VoiceCallRecord = current.copy(
        outcome = outcome,
        endedAtMs = nowMs,
        endedBy = endedBy,
        connectedAtMs = current.connectedAtMs,
        durationMs = current.connectedAtMs?.let { (nowMs - it).coerceAtLeast(0L) },
        // 接听时 answer() 已记下「发起 → 接听」的振铃时长；只有未接听就终态时才补记到终态。
        ringDurationMs = current.ringDurationMs ?: (nowMs - current.createdAtMs).coerceAtLeast(0L),
    )

    private suspend fun persistTerminalLocked(record: VoiceCallRecord) {
        val mutation = ledger.mutate(record.callId) { record }
        if (mutation == null) {
            Log.w(TAG, "终端记录在账本中不存在: ${record.callId}")
        } else if (!mutation.persisted) {
            Log.w(TAG, "终端记录写盘失败: ${record.callId} ${record.outcome}")
        }
    }

    private fun scheduleRingTimeout(record: VoiceCallRecord) {
        ringJob?.cancel()
        ringJob = scope.launch {
            val remaining = (record.ringExpiresAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
            if (remaining > 0L) delay(remaining)
            onRingTimeout(record.callId)
        }
    }

    private suspend fun onRingTimeout(callId: String) {
        var timedOut: VoiceCallRecord? = null
        mutex.withLock {
            val current = _callState.value
            if (current == null || current.callId != callId || current.outcome != VoiceCallOutcome.RINGING) {
                return
            }
            ringJob = null
            val now = System.currentTimeMillis()
            val updated = terminalRecord(
                current,
                VoiceCallOutcome.TIMEOUT,
                VoiceCallLedger.ENDED_BY_TIMEOUT,
                now,
            )
            _callState.value = null
            persistTerminalLocked(updated)
            timedOut = updated
            Log.i(TAG, "来电振铃超时未接听: $callId")
        }
        val record = timedOut ?: return
        deliverMissedCallFallback(record)
    }

    /**
     * 未接来电降级：先按账本抢占「通知只尝试一次」，再发系统通知；若用户开启自动朗读回复，
     * 另抢占一次朗读标记并念一遍理由。通知/朗读失败只写回结果字段，不影响已经记录的超时结果。
     */
    @android.annotation.SuppressLint("MissingPermission") // 已在下方用 canPostMissedCallNotifications() 检查
    private suspend fun deliverMissedCallFallback(record: VoiceCallRecord) {
        val notificationClaim = ledger.updateIf(
            callId = record.callId,
            predicate = { !it.missedNotificationAttempted },
            transform = { it.copy(missedNotificationAttempted = true) },
        )
        if (notificationClaim != null) {
            val posted: Boolean
            val result: String
            try {
                if (!canPostMissedCallNotifications()) {
                    posted = false
                    result = "skipped_notifications_unavailable"
                } else {
                    val manager = NotificationManagerCompat.from(context)
                    manager.notify(
                        MISSED_CALL_NOTIFICATION_TAG,
                        record.callId.hashCode(),
                        buildMissedCallNotification(record),
                    )
                    posted = true
                    result = "posted"
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "未接来电通知被系统拒绝", e)
                posted = false
                result = "failed_permission:${e.javaClass.simpleName}"
            } catch (e: Exception) {
                Log.w(TAG, "未接来电通知发送失败", e)
                posted = false
                result = "failed:${e.javaClass.simpleName}"
            }
            ledger.mutate(record.callId) {
                it.copy(missedNotificationPosted = posted, missedNotificationResult = result)
            }
        }

        val settings = runCatching { GlobalContext.get().get<SettingsStore>().settingsFlow.value }.getOrNull()
        if (settings == null) {
            ledger.mutate(record.callId) { it.copy(fallbackSpeechResult = "skipped_settings_unavailable") }
            return
        }
        if (!settings.displaySetting.autoPlayTTSAfterGeneration) {
            ledger.mutate(record.callId) { it.copy(fallbackSpeechResult = "skipped_setting_disabled") }
            return
        }
        val speechClaim = ledger.updateIf(
            callId = record.callId,
            predicate = { !it.fallbackSpeechAttempted },
            transform = { it.copy(fallbackSpeechAttempted = true) },
        ) ?: return
        val ttsManager = runCatching { GlobalContext.get().get<TTSManager>() }.getOrNull()
        if (ttsManager == null) {
            ledger.mutate(record.callId) { it.copy(fallbackSpeechResult = "skipped_tts_unavailable") }
            return
        }
        val provider = runCatching { settings.getSelectedTTSProvider() }.getOrNull()
        if (provider == null) {
            ledger.mutate(record.callId) { it.copy(fallbackSpeechResult = "skipped_no_tts_provider") }
            return
        }
        val speech = "刚才给你打了个电话，没接到。${speechClaim.reason}".trim()
        val result = speakMissedCallFallback(ttsManager, provider, speech)
        ledger.mutate(record.callId) { it.copy(fallbackSpeechResult = result) }
    }

    private suspend fun speakMissedCallFallback(
        ttsManager: TTSManager,
        provider: me.rerere.tts.provider.TTSProviderSetting,
        speech: String,
    ): String {
        // TtsController 内部会创建 ExoPlayer（要求带 Looper 的线程，通常为主线程），
        // 而本方法运行在 Default 协程里，所以创建/朗读/停止都要切回主线程。
        // 合成与播放状态仍由 TtsController 自己的 Main 作用域驱动，等待逻辑可留在当前线程。
        var controller: TtsController? = null
        var result = "unknown"
        try {
            val created = withContext(Dispatchers.Main.immediate) {
                TtsController(context, ttsManager).also {
                    it.setProvider(provider)
                    it.speak(speech, flush = true)
                }
            }
            controller = created
            if (created.error.value != null) return "failed:${created.error.value}"
            val budgetMs = (10_000L + speech.length * 220L).coerceAtMost(45_000L)
            val finished = withTimeoutOrNull(budgetMs) {
                combine(
                    created.isSpeaking,
                    created.playbackState,
                    created.error,
                ) { speaking, playback, error ->
                    error != null || (!speaking && playback.status != PlaybackStatus.Buffering)
                }.first { it }
            }
            result = when {
                finished == null -> "timeout"
                created.error.value != null -> "failed:${created.error.value}"
                else -> "spoken"
            }
        } catch (e: CancellationException) {
            result = "cancelled"
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "未接来电理由朗读失败", e)
            result = "failed:${e.javaClass.simpleName}"
        } finally {
            controller?.let { c ->
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    runCatching { c.stop() }
                    runCatching { c.dispose() }
                }
            }
        }
        return result
    }

    private fun buildMissedCallNotification(record: VoiceCallRecord): android.app.Notification {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                context,
                record.callId.hashCode(),
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val caller = record.assistantName.ifBlank { DEFAULT_CALLER_NAME }
        val body = record.reason.trim().take(120).ifBlank { "刚刚给你打了个电话，当时没能接到。" }
        val publicVersion = NotificationCompat.Builder(context, MISSED_CALL_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("未接来电")
            .build()
        return NotificationCompat.Builder(context, MISSED_CALL_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("未接来电 · $caller")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .apply { if (pendingIntent != null) setContentIntent(pendingIntent) }
            .build()
    }

    private fun hasRecordAudioPermission(): Boolean = runCatching {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun canPostMissedCallNotifications(): Boolean = runCatching {
        ensureMissedCallChannel()
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }.getOrDefault(false)

    private fun ensureMissedCallChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(MISSED_CALL_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            MISSED_CALL_CHANNEL_ID,
            MISSED_CALL_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "助手主动来电未接听时的提醒；只包含来电人、理由与时间，不含录音"
        }
        manager.createNotificationChannel(channel)
    }

    private fun emitIncomingEvent(record: VoiceCallRecord) {
        val eventBus = runCatching { GlobalContext.get().get<AppEventBus>() }.getOrNull() ?: return
        runCatching {
            eventBus.tryEmit(
                AppEvent.IncomingCall(
                    callerName = record.assistantName,
                    reason = record.reason,
                    callId = record.callId,
                    assistantId = record.assistantId,
                    conversationId = record.conversationId,
                ),
            )
        }
    }

    companion object {
        private const val TAG = "VoiceCallRuntime"
        private const val DEFAULT_CALLER_NAME = "先生"
        private const val MISSED_CALL_NOTIFICATION_TAG = "elowen_missed_call"
        private const val MISSED_CALL_CHANNEL_ID = "elowen_missed_calls_v1"
        private const val MISSED_CALL_CHANNEL_NAME = "未接来电"

        @Volatile
        private var instance: VoiceCallRuntime? = null

        fun get(context: Context): VoiceCallRuntime {
            return instance ?: synchronized(this) {
                instance ?: VoiceCallRuntime(context.applicationContext).also { instance = it }
            }
        }
    }
}
