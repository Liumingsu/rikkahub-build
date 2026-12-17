package me.rerere.rikkahub.data.game

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 单个小游戏的游玩记录。
 */
@Serializable
data class GameRecord(
    val plays: Int = 0,
    val lastPlayedAt: Long = 0L,
)

/**
 * 防沉迷状态。
 *
 * - 每天最多玩 [GameAccountStore.DAILY_LIMIT_MS]；
 * - 22:00 到次日 08:00 为休息时段，这段时间不开放游戏；
 * - sessionStartedAt 在「进入游戏」时写入，回大厅或离开时清零。
 */
@Serializable
data class AntiAddictionState(
    val dayKey: String = "",
    val playedMsToday: Long = 0L,
    val sessionStartedAt: Long = 0L,
    val lastTickAt: Long = 0L,
)

@Serializable
data class GameAccountState(
    val version: Int = 1,
    val points: Int = 0,
    val totalEarned: Int = 0,
    /** gameId -> 游玩记录 */
    val records: Map<String, GameRecord> = emptyMap(),
    /** achievementId -> 解锁时间 */
    val achievements: Map<String, Long> = emptyMap(),
    /** 计量名 -> 次数（total_plays / total_earned 由 records / totalEarned 实时算，不存这里） */
    val counters: Map<String, Int> = emptyMap(),
    /** 图鉴里已钓到的鱼种 id（去重） */
    val caughtSpecies: List<String> = emptyList(),
    val antiAddiction: AntiAddictionState = AntiAddictionState(),
)

data class AntiAddictionStatus(
    /** 今天还能不能开始新的一局 */
    val allowed: Boolean,
    /** 今日已玩毫秒数 */
    val playedMsToday: Long,
    /** 今日剩余毫秒数（不小于 0） */
    val remainingMsToday: Long,
    val inCurfew: Boolean,
    val message: String,
)

/**
 * 游戏账户 + 成就 + 防沉迷。
 *
 * 存档在 filesDir/game/account.json；旧版本里没有的新字段自动取默认值，
 * 所以升级前的老存档可以直接读。写入 .tmp + rename 原子替换；解码失败先把
 * 原文件另存为 account.json.corrupt-<时间戳>（最多留 2 份），再用默认值。
 *
 * 积分 / 成就奖励通过 [GameProtocol.runOnce] 发放：同一 id 重复调用不会重复加钱。
 */
object GameAccountStore {
    const val DIR = "game"
    const val FILE = "account.json"

    /** 每天最多 60 分钟 */
    const val DAILY_LIMIT_MS = 60 * 60_000L
    /** 休息时段：22:00 – 次日 08:00 */
    const val CURFEW_START_HOUR = 22
    const val CURFEW_END_HOUR = 8
    /** 每次 tick 最多累计 3 分钟，避免应用后台挂起后把长时间算成游玩 */
    const val MAX_TICK_GAP_MS = 3 * 60_000L

    private const val TAG = "GameAccountStore"
    private const val MAX_CORRUPT_BACKUPS = 2

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cache: GameAccountState? = null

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

    private fun readState(context: Context): GameAccountState {
        val f = file(context)
        val path = f.absolutePath
        cache?.takeIf { cachePath == path }?.let { return it }
        val state = if (!f.exists()) {
            GameAccountState()
        } else {
            corruptFallback = false
            runCatching { json.decodeFromString<GameAccountState>(f.readText()) }
                .onFailure { error ->
                    Log.w(TAG, "游戏账户存档解码失败，原文件另存后改用默认值", error)
                    quarantineCorruptFile(f)
                    corruptFallback = true
                }
                .getOrElse { GameAccountState() }
        }
        cache = state
        cachePath = path
        return state
    }

    private fun persist(context: Context, state: GameAccountState) {
        cache = state
        cachePath = file(context).absolutePath
        writeTextAtomic(file(context), json.encodeToString(state))
    }

    // ---------- 读 ----------

    fun load(context: Context): GameAccountState = readState(context)

    fun snapshot(context: Context): GameAccountState = load(context)

    fun points(context: Context): Int = readState(context).points

    fun unlockedAchievements(context: Context): List<AchievementDef> {
        val state = readState(context)
        return Achievements.ALL.filter { state.achievements.containsKey(it.id) }
    }

    // ---------- 防沉迷 ----------

    private fun dayKey(now: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))

    private fun hourOfDay(now: Long): Int =
        Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)

    private fun isCurfewAt(now: Long): Boolean {
        val hour = hourOfDay(now)
        return hour >= CURFEW_START_HOUR || hour < CURFEW_END_HOUR
    }

    private fun normalizeDay(state: GameAccountState, now: Long): GameAccountState {
        val today = dayKey(now)
        val aa = state.antiAddiction
        if (aa.dayKey == today) return state
        // 跨天了：今日计时清零；跨夜前没结束的 session 直接作废
        return state.copy(
            antiAddiction = AntiAddictionState(
                dayKey = today,
                playedMsToday = 0L,
                sessionStartedAt = 0L,
                lastTickAt = 0L,
            ),
        )
    }

    private fun advanced(state: GameAccountState, now: Long, capGap: Boolean): GameAccountState {
        val normalized = normalizeDay(state, now)
        val aa = normalized.antiAddiction
        if (aa.sessionStartedAt <= 0L) return normalized
        val gap = (now - aa.lastTickAt).coerceAtLeast(0L)
        val delta = if (capGap) gap.coerceAtMost(MAX_TICK_GAP_MS) else gap
        val played = (aa.playedMsToday + delta).coerceAtMost(DAILY_LIMIT_MS)
        return normalized.copy(
            antiAddiction = aa.copy(
                playedMsToday = played,
                lastTickAt = now,
            ),
        )
    }

    /** 只读算一下现在的防沉迷状态，不改存档。 */
    fun antiAddictionStatus(context: Context, now: Long = System.currentTimeMillis()): AntiAddictionStatus {
        val state = advanced(readState(context), now, capGap = true)
        val aa = state.antiAddiction
        val curfew = isCurfewAt(now)
        val remaining = (DAILY_LIMIT_MS - aa.playedMsToday).coerceAtLeast(0L)
        val allowed = !curfew && remaining > 0L
        val message = when {
            curfew -> "现在是休息时间（22:00–08:00），先去休息吧，明天再来玩。"
            remaining <= 0L -> "今天已经玩满 ${DAILY_LIMIT_MS / 60_000} 分钟啦，明天再来吧。"
            else -> "今天还可以玩 ${(remaining + 59_999L) / 60_000L} 分钟。"
        }
        return AntiAddictionStatus(
            allowed = allowed,
            playedMsToday = aa.playedMsToday,
            remainingMsToday = remaining,
            inCurfew = curfew,
            message = message,
        )
    }

    /**
     * 刷新游玩计时。UI 在页面前台时定时调用（建议 15–30 秒一次）。
     * 返回刷新后是否还允许继续玩；不允许时会清掉当前 session。
     */
    @Synchronized
    fun tick(context: Context, now: Long = System.currentTimeMillis()): AntiAddictionStatus {
        var state = advanced(readState(context), now, capGap = true)
        val aa = state.antiAddiction
        val curfew = isCurfewAt(now)
        val remaining = (DAILY_LIMIT_MS - aa.playedMsToday).coerceAtLeast(0L)
        val allowed = !curfew && remaining > 0L
        if (aa.sessionStartedAt > 0L && !allowed) {
            state = state.copy(
                antiAddiction = aa.copy(sessionStartedAt = 0L, lastTickAt = 0L),
            )
        }
        persist(context, state)
        return antiAddictionStatus(context, now)
    }

    /**
     * 进入一个小游戏：先结算上一段时长，再检查防沉迷。
     * 允许则开始 session 并把该游戏的游玩次数 +1；不允许返回 false，不计数。
     */
    @Synchronized
    fun enterGame(
        context: Context,
        gameId: String,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        var state = advanced(readState(context), now, capGap = true)
        val aa = state.antiAddiction
        val curfew = isCurfewAt(now)
        val remaining = (DAILY_LIMIT_MS - aa.playedMsToday).coerceAtLeast(0L)
        if (curfew || remaining <= 0L) {
            if (aa.sessionStartedAt > 0L) {
                state = state.copy(antiAddiction = aa.copy(sessionStartedAt = 0L, lastTickAt = 0L))
            }
            persist(context, state)
            return false
        }
        val record = state.records[gameId] ?: GameRecord()
        state = state.copy(
            records = state.records + (gameId to record.copy(
                plays = record.plays + 1,
                lastPlayedAt = now,
            )),
            antiAddiction = aa.copy(
                sessionStartedAt = now,
                lastTickAt = now,
            ),
        )
        persist(context, state)
        checkAchievements(context, now)
        return true
    }

    /** 结束当前 session（回游戏大厅、离开页面时调用）：把这段时长结算进去。 */
    @Synchronized
    fun endSession(context: Context, now: Long = System.currentTimeMillis()) {
        var state = advanced(readState(context), now, capGap = true)
        val aa = state.antiAddiction
        if (aa.sessionStartedAt > 0L || aa.lastTickAt > 0L) {
            state = state.copy(
                antiAddiction = aa.copy(sessionStartedAt = 0L, lastTickAt = 0L),
            )
            persist(context, state)
        }
    }

    // ---------- 积分 / 计量 ----------

    /**
     * 幂等地加积分。同一个 eventId 重复调用只加一次；返回 true 表示这次真的加了。
     * 走 GameProtocol 的 event → claim → ack：发消息等外部动作失败后可以用同一个 id 重试。
     */
    fun grantPoints(
        context: Context,
        eventId: String,
        amount: Int,
        reason: String,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        if (amount <= 0) return false
        val cleaned = eventId.trim()
        if (cleaned.isEmpty()) return false
        val outcome = GameProtocol.runOnce(
            context = context,
            id = "points:$cleaned",
            kind = GameProtocol.KIND_POINTS,
            source = reason,
            payload = "$amount",
            now = now,
            retryClaimed = false,
        ) {
            val state = load(context)
            persist(
                context,
                state.copy(
                    points = state.points + amount,
                    totalEarned = state.totalEarned + amount,
                ),
            )
        }
        if (outcome == RunOutcome.APPLIED) checkAchievements(context, now)
        return outcome == RunOutcome.APPLIED
    }

    /** 记一条鱼入账（只有用户自己的鱼才计数；由 FishingStore.cast 在 USER 分支调用）。 */
    @Synchronized
    fun recordFishCaught(
        context: Context,
        speciesId: String,
        legendary: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ) {
        val state = load(context)
        val species = if (speciesId in state.caughtSpecies) state.caughtSpecies
        else state.caughtSpecies + speciesId
        val counters = state.counters.toMutableMap()
        counters[Achievements.METRIC_FISH_CATCHES] =
            (counters[Achievements.METRIC_FISH_CATCHES] ?: 0) + 1
        if (legendary) {
            counters[Achievements.METRIC_LEGENDARY_FISH] =
                (counters[Achievements.METRIC_LEGENDARY_FISH] ?: 0) + 1
        }
        persist(
            context,
            state.copy(
                caughtSpecies = species,
                counters = counters,
            ),
        )
        checkAchievements(context, now)
    }

    /** 记一次「把塔罗牌发给先生解读」（由塔罗邀请成功后调用）。 */
    @Synchronized
    fun recordTarotInvite(context: Context, now: Long = System.currentTimeMillis()) {
        val state = load(context)
        val counters = state.counters.toMutableMap()
        counters[Achievements.METRIC_TAROT_INVITES] =
            (counters[Achievements.METRIC_TAROT_INVITES] ?: 0) + 1
        persist(context, state.copy(counters = counters))
        checkAchievements(context, now)
    }

    // ---------- 成就 ----------

    /**
     * 解锁所有达标的成就，每个成就奖励用独立事件 id（achv:<成就id>）发放一次。
     * 返回本次新解锁的成就。达成后 points / totalEarned 变化可能触发新的成就（如累计积分），
     * 所以循环结算，最多 32 轮防止意外死循环。
     */
    @Synchronized
    fun checkAchievements(
        context: Context,
        now: Long = System.currentTimeMillis(),
    ): List<AchievementDef> {
        val unlocked = mutableListOf<AchievementDef>()
        var rounds = 0
        while (rounds++ < 32) {
            val eligible = Achievements.eligible(load(context))
            if (eligible.isEmpty()) break
            var progressed = false
            for (def in eligible) {
                val outcome = GameProtocol.runOnce(
                    context = context,
                    id = "achv:${def.id}",
                    kind = GameProtocol.KIND_GIFT,
                    source = "achievement",
                    payload = "$def.rewardPoints",
                    now = now,
                    retryClaimed = false,
                ) {
                    val state = load(context)
                    if (state.achievements.containsKey(def.id)) return@runOnce
                    persist(
                        context,
                        state.copy(
                            points = state.points + def.rewardPoints,
                            totalEarned = state.totalEarned + def.rewardPoints,
                            achievements = state.achievements + (def.id to now),
                        ),
                    )
                }
                when (outcome) {
                    RunOutcome.APPLIED -> {
                        unlocked += def
                        progressed = true
                    }
                    RunOutcome.ALREADY_ACKED -> {
                        // 已经发过奖励：只补记解锁（正常情况下不会走到）
                        val state = load(context)
                        if (!state.achievements.containsKey(def.id)) {
                            persist(
                                context,
                                state.copy(achievements = state.achievements + (def.id to now)),
                            )
                        }
                        progressed = true
                    }
                    else -> Unit
                }
            }
            if (!progressed) break
        }
        return unlocked
    }

    /** 仅供调试/测试：把当前缓存丢掉，下次从磁盘重读。 */
    @Synchronized
    fun dropCache() {
        cache = null
        cachePath = null
        corruptFallback = false
    }
}
