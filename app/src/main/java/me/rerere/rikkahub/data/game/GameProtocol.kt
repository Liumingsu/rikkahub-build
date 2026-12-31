package me.rerere.rikkahub.data.game

import android.content.Context
import android.util.Log
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 一次共玩事件：礼物、积分或状态变化。
 *
 * 生命周期固定三步，每一步都可以安全重放：
 * - emit：先记下事件（同一个 id 只记一条，重复事件不会重复记账）；
 * - claim：领取事件（同一条事件只会被领取一次，拿不同的 token 来领会被拒绝）；
 * - ack：确认完成（只有领取过的事件才能确认，重复确认不会重复执行处理器）。
 *
 * 真正发积分/加计数的地方用 [GameProtocol.runOnce]：
 * 已经 ack 过的事件直接返回 ALREADY_ACKED，处理器不会再跑第二遍。
 */
@Serializable
data class GameEvent(
    /** 幂等键：同一件事永远用同一个 id */
    val id: String,
    /** points / gift / state */
    val kind: String,
    /** 来源游戏，如 tarot / fishing */
    val source: String = "",
    /** 附加内容（文本即可，不参与去重） */
    val payload: String = "",
    val createdAt: Long = 0L,
    /** 0 表示还没被领取 */
    val claimedAt: Long = 0L,
    val claimToken: String = "",
    /** 0 表示还没确认 */
    val ackedAt: Long = 0L,
    val ackNote: String = "",
)

@Serializable
data class GameProtocolState(
    val version: Int = 1,
    val events: List<GameEvent> = emptyList(),
)

enum class ClaimOutcome {
    CLAIMED,
    ALREADY_CLAIMED,
    ALREADY_ACKED,
    CONFLICT,
    NOT_FOUND,
}

enum class AckOutcome {
    ACKED,
    ALREADY_ACKED,
    NOT_CLAIMED,
    CONFLICT,
    NOT_FOUND,
}

enum class RunOutcome {
    /** 这次真正执行并确认了 */
    APPLIED,
    /** 之前已经确认过，没有重复执行 */
    ALREADY_ACKED,
    /** 之前已经领取但还没确认（可能是上次失败留下的），默认不重复执行 */
    ALREADY_CLAIMED,
    /** 同一条事件被另一个 token 领取 */
    CLAIM_CONFLICT,
    /** 事件 id 为空或处理器抛错 */
    FAILED,
}

data class EmitResult(val event: GameEvent, val created: Boolean)
data class ClaimResult(val outcome: ClaimOutcome, val event: GameEvent?)
data class AckResult(val outcome: AckOutcome, val event: GameEvent?)

/**
 * event → claim → ack 幂等协议，存档在 filesDir/game/protocol.json。
 *
 * 写入用「同目录 .tmp + rename」原子替换；解码失败时把原文件另存成
 * protocol.json.corrupt-<时间戳>（最多留 2 份），然后退回默认值。
 */
object GameProtocol {
    const val DIR = "game"
    const val FILE = "protocol.json"

    const val KIND_POINTS = "points"
    const val KIND_GIFT = "gift"
    const val KIND_STATE = "state"

    private const val TAG = "GameProtocol"
    private const val MAX_EVENTS = 500
    private const val MAX_CORRUPT_BACKUPS = 2

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cache: GameProtocolState? = null

    @Volatile
    private var cachePath: String? = null

    /** 最近一次读盘是否发生过「解码失败 → 另存原文件 → 用默认值」的回退。 */
    @Volatile
    var corruptFallback: Boolean = false
        private set

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "$DIR/$FILE").apply { parentFile?.mkdirs() }

    private fun quarantineCorruptFile(file: File): File? {
        val parent = file.parentFile ?: return null
        return try {
            val stamp = System.currentTimeMillis()
            var backup = File(parent, "${file.name}.corrupt-$stamp")
            var seq = 1
            while (backup.exists()) {
                backup = File(parent, "${file.name}.corrupt-$stamp-$seq")
                seq++
            }
            val saved = file.renameTo(backup) ||
                runCatching { file.copyTo(backup, overwrite = false); true }.getOrDefault(false)
            if (!saved) {
                Log.w(TAG, "损坏存档另存失败：${file.name}")
                return null
            }
            val prefix = "${file.name}.corrupt-"
            parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_CORRUPT_BACKUPS)
                ?.forEach { old ->
                    if (!old.delete()) Log.w(TAG, "旧损坏存档删除失败：${old.name}")
                }
            backup
        } catch (t: Throwable) {
            Log.w(TAG, "损坏存档另存失败：${file.name}", t)
            null
        }
    }

    private fun writeTextAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text)
            if (tmp.renameTo(file)) return
            Log.w(TAG, "原子替换失败，退回直接写入：${file.name}")
            file.writeText(text)
            runCatching { tmp.delete() }
        } catch (t: Throwable) {
            Log.w(TAG, "原子写入失败，退回直接写入：${file.name}", t)
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
                .onFailure { Log.e(TAG, "直接写入也失败：${file.name}", it) }
        }
    }

    private fun readState(context: Context): GameProtocolState {
        val f = file(context)
        val path = f.absolutePath
        cache?.takeIf { cachePath == path }?.let { return it }
        val state = if (!f.exists()) {
            GameProtocolState()
        } else {
            corruptFallback = false
            runCatching { json.decodeFromString<GameProtocolState>(f.readText()) }
                .onFailure { error ->
                    Log.w(TAG, "共玩协议存档解码失败，原文件另存后改用默认值", error)
                    quarantineCorruptFile(f)
                    corruptFallback = true
                }
                .getOrElse { GameProtocolState() }
        }
        cache = state
        cachePath = path
        return state
    }

    private fun persist(context: Context, state: GameProtocolState) {
        cache = state
        cachePath = file(context).absolutePath
        writeTextAtomic(file(context), json.encodeToString(state))
    }

    /** 事件太多了就丢掉最老的已确认事件，未领取 / 未确认的一条都不丢。 */
    private fun prune(events: List<GameEvent>): List<GameEvent> {
        if (events.size <= MAX_EVENTS) return events
        val pending = events.filter { it.ackedAt <= 0L }
        val acked = events.filter { it.ackedAt > 0L }.sortedByDescending { it.ackedAt }
        val room = (MAX_EVENTS - pending.size).coerceAtLeast(0)
        return (pending + acked.take(room)).sortedBy { it.createdAt }
    }

    /** 读出全部事件（只读快照，改它不会写盘）。 */
    fun events(context: Context): List<GameEvent> = readState(context).events

    fun find(context: Context, id: String): GameEvent? =
        readState(context).events.firstOrNull { it.id == id }

    /** 还没被领取的事件。 */
    fun pendingClaims(context: Context): List<GameEvent> =
        readState(context).events.filter { it.claimedAt <= 0L }

    /** 已领取、还没确认的事件（可以按需重放）。 */
    fun pendingAcks(context: Context): List<GameEvent> =
        readState(context).events.filter { it.claimedAt > 0L && it.ackedAt <= 0L }

    /** 记下一条事件。同一个 id 重复调用只返回已有事件，不会再记一条。 */
    @Synchronized
    fun emit(
        context: Context,
        id: String,
        kind: String,
        source: String = "",
        payload: String = "",
        now: Long = System.currentTimeMillis(),
    ): EmitResult {
        val cleanId = id.trim()
        require(cleanId.isNotEmpty()) { "事件 id 不能为空" }
        val state = readState(context)
        val existing = state.events.firstOrNull { it.id == cleanId }
        if (existing != null) return EmitResult(existing, created = false)
        val event = GameEvent(
            id = cleanId,
            kind = kind.trim().ifEmpty { KIND_STATE },
            source = source,
            payload = payload,
            createdAt = now,
        )
        persist(context, state.copy(events = prune(state.events + event)))
        return EmitResult(event, created = true)
    }

    /**
     * 领取一条事件。token 用来区分「谁领的」：同一条事件被另一个 token 再领会被拒绝。
     * 同 token 重复领取返回 ALREADY_CLAIMED，不会再次触发发放。
     */
    @Synchronized
    fun claim(
        context: Context,
        id: String,
        token: String = "",
        now: Long = System.currentTimeMillis(),
    ): ClaimResult {
        val state = readState(context)
        val event = state.events.firstOrNull { it.id == id }
            ?: return ClaimResult(ClaimOutcome.NOT_FOUND, null)
        val effectiveToken = token.ifBlank { id }
        return when {
            event.ackedAt > 0L -> ClaimResult(ClaimOutcome.ALREADY_ACKED, event)
            event.claimedAt > 0L && event.claimToken == effectiveToken ->
                ClaimResult(ClaimOutcome.ALREADY_CLAIMED, event)
            event.claimedAt > 0L -> ClaimResult(ClaimOutcome.CONFLICT, event)
            else -> {
                val claimed = event.copy(claimedAt = now, claimToken = effectiveToken)
                persist(
                    context,
                    state.copy(events = state.events.map { if (it.id == id) claimed else it }),
                )
                ClaimResult(ClaimOutcome.CLAIMED, claimed)
            }
        }
    }

    /** 确认一条已领取的事件；重复确认返回 ALREADY_ACKED。 */
    @Synchronized
    fun ack(
        context: Context,
        id: String,
        token: String = "",
        note: String = "",
        now: Long = System.currentTimeMillis(),
    ): AckResult {
        val state = readState(context)
        val event = state.events.firstOrNull { it.id == id }
            ?: return AckResult(AckOutcome.NOT_FOUND, null)
        val effectiveToken = token.ifBlank { id }
        return when {
            event.ackedAt > 0L -> AckResult(AckOutcome.ALREADY_ACKED, event)
            event.claimedAt <= 0L -> AckResult(AckOutcome.NOT_CLAIMED, event)
            event.claimToken != effectiveToken -> AckResult(AckOutcome.CONFLICT, event)
            else -> {
                val acked = event.copy(ackedAt = now, ackNote = note)
                persist(
                    context,
                    state.copy(events = state.events.map { if (it.id == id) acked else it }),
                )
                AckResult(AckOutcome.ACKED, acked)
            }
        }
    }

    /**
     * 一条龙：emit → claim → 执行 action → ack。
     *
     * - 已经 ack 过：返回 ALREADY_ACKED，action 不会执行第二遍；
     * - 已被领取但没确认：默认返回 ALREADY_CLAIMED（防重入）；传 retryClaimed = true
     *   可以把上次没做完的事件重放一遍（例如发消息失败后用户再点一次）；
     * - action 抛错：保留 claim，不 ack，之后可以 retryClaimed 重放。
     *
     * 注意：action 自身最好也做成幂等的，这样重放更安全。
     */
    fun runOnce(
        context: Context,
        id: String,
        kind: String,
        source: String = "",
        payload: String = "",
        token: String = "",
        now: Long = System.currentTimeMillis(),
        retryClaimed: Boolean = false,
        action: () -> Unit,
    ): RunOutcome {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return RunOutcome.FAILED
        val effectiveToken = token.ifBlank { cleanId }
        find(context, cleanId)?.takeIf { it.ackedAt > 0L }?.let { return RunOutcome.ALREADY_ACKED }
        if (find(context, cleanId) == null) {
            emit(context, cleanId, kind, source, payload, now)
        }
        val claimResult = claim(context, cleanId, effectiveToken, now)
        when (claimResult.outcome) {
            ClaimOutcome.ALREADY_ACKED -> return RunOutcome.ALREADY_ACKED
            ClaimOutcome.CONFLICT -> return RunOutcome.CLAIM_CONFLICT
            ClaimOutcome.ALREADY_CLAIMED -> if (!retryClaimed) return RunOutcome.ALREADY_CLAIMED
            ClaimOutcome.NOT_FOUND -> return RunOutcome.FAILED
            ClaimOutcome.CLAIMED -> Unit
        }
        return try {
            action()
            when (ack(context, cleanId, effectiveToken, now = now).outcome) {
                AckOutcome.ACKED, AckOutcome.ALREADY_ACKED -> RunOutcome.APPLIED
                else -> RunOutcome.FAILED
            }
        } catch (t: Throwable) {
            Log.w(TAG, "事件处理失败，保留 claim 以便之后重放：$cleanId", t)
            RunOutcome.FAILED
        }
    }
}
