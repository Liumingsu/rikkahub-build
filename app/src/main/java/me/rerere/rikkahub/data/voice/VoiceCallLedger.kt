package me.rerere.rikkahub.data.voice

import android.content.Context
import android.util.Log
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 一通主动来电的本地生命周期结果。只存摘要与结果，不保存任何未接来电音频。 */
@Serializable
enum class VoiceCallOutcome {
    RINGING,
    CONNECTING,
    CONNECTED,
    ENDED,
    REJECTED,
    TIMEOUT,
    FAILED,
}

/**
 * 主动来电的本地日志记录（#128）。
 * 字段都可序列化，便于在重启后继续做冷却判断与事后核对；reason 为模型给出的来电理由文本，
 * 不包含录音、转写或合成音频。终端记录会补齐 ringDurationMs 与（若已接通）durationMs。
 */
@Serializable
data class VoiceCallRecord(
    val callId: String,
    val assistantId: String,
    val assistantName: String = "",
    val conversationId: String = "",
    val reason: String = "",
    val maxRingSeconds: Int = VoiceCallLedger.DEFAULT_MAX_RING_SECONDS,
    val createdAtMs: Long = 0L,
    val ringExpiresAtMs: Long = 0L,
    val answeredAtMs: Long? = null,
    val connectedAtMs: Long? = null,
    val endedAtMs: Long? = null,
    val outcome: VoiceCallOutcome = VoiceCallOutcome.RINGING,
    val endedBy: String? = null,
    val endReason: String? = null,
    /** 接通后的通话时长（毫秒）；从未接通为 null。 */
    val durationMs: Long? = null,
    /** 振铃时长（毫秒）：发起 → 接听；未接听则记到终态。整个会话跨度可由 createdAtMs 与 endedAtMs 还原。 */
    val ringDurationMs: Long? = null,
    val failureCode: String? = null,
    val missedNotificationAttempted: Boolean = false,
    val missedNotificationPosted: Boolean = false,
    val missedNotificationResult: String? = null,
    val fallbackSpeechAttempted: Boolean = false,
    val fallbackSpeechResult: String? = null,
) {
    val isActive: Boolean
        get() = outcome == VoiceCallOutcome.RINGING ||
            outcome == VoiceCallOutcome.CONNECTING ||
            outcome == VoiceCallOutcome.CONNECTED

    val isTerminal: Boolean get() = !isActive
}

/** 一次账本写入的结果：record 为更新后的记录，persisted 表示是否成功落盘。 */
data class VoiceCallMutation(
    val record: VoiceCallRecord,
    val persisted: Boolean,
)

/**
 * 来电日志账本：保存在应用私有 filesDir 下的 JSON 文件，最多保留最近 [MAX_RECORDS] 条。
 * 所有读写都在 [Dispatchers.IO] 上通过同一把锁串行执行；写入先写临时文件再替换。
 */
class VoiceCallLedger(context: Context) {
    private val file = File(context.applicationContext.filesDir, LEDGER_FILE_NAME)
    private val lock = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun find(callId: String): VoiceCallRecord? = withContext(Dispatchers.IO) {
        lock.withLock { readLocked().lastOrNull { it.callId == callId } }
    }

    suspend fun listNewestFirst(): List<VoiceCallRecord> = withContext(Dispatchers.IO) {
        lock.withLock { readLocked().asReversed() }
    }

    /** 同一助手、同一会话最近一次主动来电（可能是已结束的）。 */
    suspend fun latestForBinding(assistantId: String, conversationId: String): VoiceCallRecord? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                readLocked().lastOrNull { it.assistantId == assistantId && it.conversationId == conversationId }
            }
        }

    suspend fun append(record: VoiceCallRecord): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val records = readLocked()
            writeLocked(records + record)
        }
    }

    /** 无条件覆盖同 callId 的记录；不存在返回 null。 */
    suspend fun mutate(callId: String, transform: (VoiceCallRecord) -> VoiceCallRecord): VoiceCallMutation? =
        withContext(Dispatchers.IO) {
            lock.withLock { mutateLocked(callId, transform) }
        }

    /**
     * 仅当 predicate 为真时原子地更新并落盘；返回更新后的记录，条件不满足返回 null。
     * 用于“降级通知/朗读只尝试一次”的抢占标记。
     */
    suspend fun updateIf(
        callId: String,
        predicate: (VoiceCallRecord) -> Boolean,
        transform: (VoiceCallRecord) -> VoiceCallRecord,
    ): VoiceCallRecord? = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = readLocked().lastOrNull { it.callId == callId } ?: return@withLock null
            if (!predicate(current)) return@withLock null
            mutateLocked(callId, transform)?.record
        }
    }

    /**
     * 助手维度冷却：最近一次「用户拒接」或「振铃超时」结束后的剩余冷却毫秒数。
     * 冷却只针对同一助手，避免一个助手被拒后另一个助手也打不进来。
     */
    suspend fun remainingCooldownMs(assistantId: String, nowMs: Long, cooldownMs: Long): Long =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (cooldownMs <= 0L) return@withLock 0L
                val latestEndedAt = readLocked()
                    .asSequence()
                    .filter {
                        it.assistantId == assistantId &&
                            (it.outcome == VoiceCallOutcome.REJECTED || it.outcome == VoiceCallOutcome.TIMEOUT)
                    }
                    .mapNotNull { it.endedAtMs }
                    .maxOrNull() ?: return@withLock 0L
                (latestEndedAt + cooldownMs - nowMs).coerceAtLeast(0L)
            }
        }

    /**
     * 进程重启后的收口：内存中已不存在活动通话，遗留的 RINGING/CONNECTING/CONNECTED 一律记为
     * FAILED + interrupted_by_restart（不发降级通知，也不占用活动通话状态）。返回被收口的记录。
     */
    suspend fun recoverInterrupted(nowMs: Long): List<VoiceCallRecord> = withContext(Dispatchers.IO) {
        lock.withLock {
            val records = readLocked()
            val recovered = mutableListOf<VoiceCallRecord>()
            val next = records.map { record ->
                if (!record.isActive) return@map record
                val fixed = record.copy(
                    outcome = VoiceCallOutcome.FAILED,
                    endedAtMs = nowMs,
                    endedBy = VoiceCallLedger.ENDED_BY_SYSTEM,
                    failureCode = FAILURE_INTERRUPTED_BY_RESTART,
                    durationMs = record.connectedAtMs?.let { (nowMs - it).coerceAtLeast(0L) },
                    ringDurationMs = (nowMs - record.createdAtMs).coerceAtLeast(0L),
                )
                recovered += fixed
                fixed
            }
            if (recovered.isNotEmpty()) {
                writeLocked(next)
            }
            recovered
        }
    }

    private fun mutateLocked(
        callId: String,
        transform: (VoiceCallRecord) -> VoiceCallRecord,
    ): VoiceCallMutation? {
        val records = readLocked()
        val index = records.indexOfLast { it.callId == callId }
        if (index < 0) return null
        val updated = transform(records[index])
        val next = records.toMutableList().also { it[index] = updated }
        return VoiceCallMutation(record = updated, persisted = writeLocked(next))
    }

    private fun readLocked(): List<VoiceCallRecord> {
        return runCatching {
            if (!file.exists() || file.length() == 0L) {
                emptyList()
            } else {
                json.decodeFromString<List<VoiceCallRecord>>(file.readText())
            }
        }.getOrElse { error ->
            Log.w(TAG, "读取来电日志失败，按空记录继续", error)
            emptyList()
        }
    }

    private fun writeLocked(records: List<VoiceCallRecord>): Boolean {
        return runCatching {
            val trimmed = records.takeLast(MAX_RECORDS)
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "$LEDGER_FILE_NAME.tmp")
            temp.writeText(json.encodeToString(trimmed))
            if (file.exists() && !file.delete()) {
                // 删不掉旧文件就直接覆盖，至少保证内容是最新的
                file.writeText(json.encodeToString(trimmed))
                temp.delete()
                return@runCatching true
            }
            if (!temp.renameTo(file)) {
                file.writeText(json.encodeToString(trimmed))
                temp.delete()
            }
            true
        }.getOrElse { error ->
            Log.w(TAG, "写来电日志失败", error)
            false
        }
    }

    companion object {
        private const val TAG = "VoiceCallLedger"
        private const val LEDGER_FILE_NAME = "voice_call_ledger.json"
        private const val MAX_RECORDS = 200

        const val DEFAULT_MAX_RING_SECONDS = 30
        const val MIN_RING_SECONDS = 5
        const val MAX_RING_SECONDS = 60
        /** 拒接或超时后的助手维度冷却时间（秒），沿用 Orbis 默认 15 分钟。 */
        const val COOLDOWN_SECONDS = 15 * 60L
        const val MAX_REASON_CHARS = 2000
        const val MAX_END_REASON_CHARS = 500

        const val ENDED_BY_USER = "user"
        const val ENDED_BY_ASSISTANT = "assistant"
        const val ENDED_BY_TIMEOUT = "timeout"
        const val ENDED_BY_SYSTEM = "system"

        const val FAILURE_INTERRUPTED_BY_RESTART = "interrupted_by_restart"
    }
}
