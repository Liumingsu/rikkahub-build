package me.rerere.rikkahub.data.homestead

import android.content.Context
import android.util.Log
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.game.GameAccountStore
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore

/**
 * 钓鱼存档：filesDir/homestead/fishing.json。
 *
 * 与 HomesteadStore 的 state.json 分开存：
 * - 不碰老存档，老数据（只有 fishCaught 计数）保持原样；
 * - 互为独立：state.json 读坏了也不会连累钓鱼图鉴；
 * - 仍然在 homestead/ 目录里，BackupManager 的目录级备份会自动带上它。
 *
 * 写入用「同目录 .tmp + rename」原子替换；解码失败时把原文件另存成
 * fishing.json.corrupt-<时间戳>（最多留 2 份），然后退回默认值，不静默丢数据。
 */
object FishingStore {

    const val MAX_BOTTLE_CHARS = 200
    const val MAX_RECENT_CATCHES = 20

    private const val DIR = "homestead"
    private const val FILE = "fishing.json"
    private const val TAG = "FishingStore"
    private const val MAX_CORRUPT_BACKUPS = 2
    private const val MAX_BOTTLES = 60

    /** 两次潜水之间的冷却 */
    const val DIVE_COOLDOWN_MS = 3 * 60_000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cache: FishingState? = null

    /** 最近一次从磁盘读存档时是否发生「解码失败 → 另存原文件 → 用默认值」的回退。 */
    @Volatile
    var corruptFallback: Boolean = false
        private set

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "fishing/state.json")

    // ---------------- 存档自保：损坏另存 + 原子写 ----------------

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

    /** 读盘；缺字段由 Kotlin 默认值补齐，老数据兼容。 */
    fun load(context: Context,
        assistantId: Uuid): FishingState {
        cache?.let { return it }
        val f = file(context, assistantId)
        val state = if (!f.exists()) {
            FishingState()
        } else {
            corruptFallback = false
            runCatching { json.decodeFromString<FishingState>(f.readText()) }
                .onFailure { error ->
                    Log.w(TAG, "钓鱼存档解码失败，原文件另存后改用默认值", error)
                    quarantineCorruptFile(f)
                    corruptFallback = true
                }
                .getOrElse { FishingState() }
        }
        cache = state
        return state
    }

    @Synchronized
    fun save(context: Context,
        assistantId: Uuid, state: FishingState) {
        cache = state
        writeTextAtomic(file(context, assistantId), json.encodeToString(state))
    }

    // ---------------- 钓鱼 ----------------

    /** 重新检查钓点解锁情况并保存（进入钓鱼页时调用，老存档也能自然解锁）。 */
    @Synchronized
    fun refresh(context: Context,
        assistantId: Uuid, now: Long = System.currentTimeMillis()): FishingState {
        val state = load(context, assistantId)
        val (refreshed, _) = FishingSpots.refreshUnlocks(state, now)
        val active = FishingSpots.activeSpot(refreshed)
        val bait = activeBait(refreshed)
        val normalized = refreshed.copy(activeSpotId = active.id, activeBaitId = bait.id)
        if (normalized != state) save(context, assistantId, normalized)
        return normalized
    }

    /** 切换当前钓点 / 鱼饵；未解锁的钓点和库存为 0 的鱼饵会被忽略。 */
    @Synchronized
    fun configure(
        context: Context,
        assistantId: Uuid,
        spotId: String? = null,
        baitId: String? = null,
    ): FishingState {
        val state = load(context, assistantId)
        var next = state
        if (spotId != null) {
            val spot = FishingSpot.find(spotId)
            if (spot != null && FishingSpots.isUnlocked(next, spot)) {
                next = next.copy(activeSpotId = spot.id)
            }
        }
        if (baitId != null) {
            val bait = FishBait.find(baitId)
            if (bait != null && (bait.unlimited || (next.baits[bait.id] ?: 0) > 0)) {
                next = next.copy(activeBaitId = bait.id)
            }
        }
        if (next != state) save(context, assistantId, next)
        return next
    }

    /** 潜水冷却还剩多少毫秒（0 = 可以潜）。 */
    fun diveCooldownRemaining(context: Context,
        assistantId: Uuid, now: Long = System.currentTimeMillis()): Long {
        val last = load(context, assistantId).lastDiveAt
        if (last <= 0L) return 0L
        return (DIVE_COOLDOWN_MS - (now - last)).coerceAtLeast(0L)
    }

    /**
     * 下一竿并立刻结算：抽鱼种、随机体长、按体长算估值，写进对应一方的鱼篓。
     *
     * 用户和先生各自一份 records / 总数，绝不合并。
     *
     * 新增参数都带默认值：旧调用 `cast(context, assistantId, Angler.ASSISTANT)` 不用改。
     * 钓点、季节、鱼饵影响抽到的鱼种；她钓到的鱼同时记入游戏账户（成就/积分，走幂等协议）。
     */
    @Synchronized
    fun cast(
        context: Context,
        assistantId: Uuid,
        angler: Angler = Angler.USER,
        random: Random = Random.Default,
        spotId: String = "",
        baitId: String = "",
        now: Long = System.currentTimeMillis(),
    ): CatchResult {
        var state = load(context, assistantId)
        val (refreshed, unlockedBefore) = FishingSpots.refreshUnlocks(state, now)
        state = refreshed
        val spot = FishingSpot.find(spotId)
            ?.takeIf { FishingSpots.isUnlocked(state, it) }
            ?: FishingSpots.activeSpot(state)
        val requested = FishBait.find(baitId) ?: activeBait(state)
        val bait = if (requested.unlimited || (state.baits[requested.id] ?: 0) > 0) {
            requested
        } else {
            FishBait.default()
        }
        val season = FishingSeason.of(now)
        val species = pickSpecies(random, spot, season, bait, deepDive = false)
        val cm = rollLength(species, random)
        val value = rollValue(species, cm)
        val catch = FishCatch(
            speciesId = species.id,
            lengthCm = cm,
            value = value,
            caughtAt = now,
        )

        val book = state.bookOf(angler)
        val old = book.records[species.id]
        val record = FishRecord(
            speciesId = species.id,
            count = (old?.count ?: 0) + 1,
            firstCaughtAt = old?.firstCaughtAt?.takeIf { it > 0L } ?: now,
            maxCm = maxOf(old?.maxCm ?: 0.0, cm),
            bestValue = maxOf(old?.bestValue ?: 0, value),
        )
        val newBook = book.copy(
            records = book.records + (species.id to record),
            totalCatches = book.totalCatches + 1,
            totalValue = book.totalValue + value,
            lastCaughtAt = now,
            recent = (listOf(catch) + book.recent).take(MAX_RECENT_CATCHES),
        )
        // 只有她钓鱼会消耗鱼饵；先生那一篓不受影响
        val consumeBait = angler == Angler.USER && !bait.unlimited
        val baits = if (consumeBait) {
            val left = ((state.baits[bait.id] ?: 0) - 1).coerceAtLeast(0)
            if (left > 0) state.baits + (bait.id to left) else state.baits - bait.id
        } else {
            state.baits
        }
        val activeBaitAfter = if (
            consumeBait &&
            (baits[bait.id] ?: 0) <= 0 &&
            state.activeBaitId == bait.id
        ) {
            FishBait.DOUGH.id
        } else {
            state.activeBaitId
        }
        val next = state.copy(
            activeSpotId = spot.id,
            activeBaitId = activeBaitAfter,
            baits = baits,
        ).withBook(angler, newBook)
        val (finalState, unlockedAfter) = FishingSpots.refreshUnlocks(next, now)
        save(context, assistantId, finalState)

        val unlocked = unlockedBefore + unlockedAfter
        var pointsEarned = 0
        if (angler == Angler.USER) {
            GameAccountStore.recordFishCaught(
                context = context,
                speciesId = species.id,
                legendary = species.rarity == FishRarity.LEGENDARY,
                now = now,
            )
            val granted = GameAccountStore.grantPoints(
                context = context,
                eventId = "fish:${now}:${species.id}:${book.totalCatches + 1}",
                amount = value,
                reason = "fishing:${spot.id}:${season.name}",
                now = now,
            )
            if (granted) pointsEarned = value
        }

        return CatchResult(
            angler = angler,
            species = species,
            catch = catch,
            isNewSpecies = old == null,
            record = record,
            book = newBook,
            spot = spot,
            season = season,
            baitUsed = bait,
            unlockedSpots = unlocked,
            pointsEarned = pointsEarned,
        )
    }

    /**
     * 潜水：不受「鱼饵」限制、不用等浮漂，直接摸到一条鱼，还会捞到一份鱼饵（花瓣饵/萤光饵）。
     * 潜水时稀有鱼、传说鱼权重翻倍；有 3 分钟冷却，累计潜水次数用于解锁更深的钓点。
     */
    @Synchronized
    fun dive(
        context: Context,
        assistantId: Uuid,
        random: Random = Random.Default,
        now: Long = System.currentTimeMillis(),
    ): DiveResult {
        var state = load(context, assistantId)
        val (refreshed, unlockedBefore) = FishingSpots.refreshUnlocks(state, now)
        state = refreshed
        val remaining = if (state.lastDiveAt <= 0L) {
            0L
        } else {
            (DIVE_COOLDOWN_MS - (now - state.lastDiveAt)).coerceAtLeast(0L)
        }
        if (remaining > 0L) {
            return DiveResult(
                success = false,
                message = "水还很浑，等 ${(remaining + 999L) / 1000L} 秒再潜。",
            )
        }
        val spot = FishingSpots.activeSpot(state)
        val season = FishingSeason.of(now)
        val species = pickSpecies(random, spot, season, FishBait.DOUGH, deepDive = true)
        val cm = rollLength(species, random)
        val value = rollValue(species, cm)
        val catch = FishCatch(
            speciesId = species.id,
            lengthCm = cm,
            value = value,
            caughtAt = now,
        )
        val book = state.user
        val old = book.records[species.id]
        val record = FishRecord(
            speciesId = species.id,
            count = (old?.count ?: 0) + 1,
            firstCaughtAt = old?.firstCaughtAt?.takeIf { it > 0L } ?: now,
            maxCm = maxOf(old?.maxCm ?: 0.0, cm),
            bestValue = maxOf(old?.bestValue ?: 0, value),
        )
        val newBook = book.copy(
            records = book.records + (species.id to record),
            totalCatches = book.totalCatches + 1,
            totalValue = book.totalValue + value,
            lastCaughtAt = now,
            recent = (listOf(catch) + book.recent).take(MAX_RECENT_CATCHES),
        )
        val baitGained = if (random.nextBoolean()) FishBait.GLOW else FishBait.PETAL
        val baits = state.baits + (baitGained.id to ((state.baits[baitGained.id] ?: 0) + 1))
        val next = state.copy(
            user = newBook,
            baits = baits,
            dives = state.dives + 1,
            lastDiveAt = now,
        )
        val (finalState, unlockedAfter) = FishingSpots.refreshUnlocks(next, now)
        save(context, assistantId, finalState)

        val unlocked = unlockedBefore + unlockedAfter
        GameAccountStore.recordFishCaught(
            context = context,
            speciesId = species.id,
            legendary = species.rarity == FishRarity.LEGENDARY,
            now = now,
        )
        val granted = GameAccountStore.grantPoints(
            context = context,
            eventId = "dive:${now}:${species.id}:${state.dives + 1}",
            amount = value,
            reason = "diving:${spot.id}",
            now = now,
        )
        val result = CatchResult(
            angler = Angler.USER,
            species = species,
            catch = catch,
            isNewSpecies = old == null,
            record = record,
            book = newBook,
            spot = spot,
            season = season,
            baitUsed = FishBait.DOUGH,
            unlockedSpots = unlocked,
            pointsEarned = if (granted) value else 0,
        )
        val message = buildString {
            append("潜到水底，摸到了「${species.name}」 ${formatCm(cm)}cm，值 $value 花蜜")
            if (old == null) append(" · 新图鉴")
            append("；顺手捞到一份${baitGained.label}。")
            if (unlocked.isNotEmpty()) {
                append("解锁钓点：${unlocked.joinToString("、") { it.label }}。")
            }
        }
        return DiveResult(
            success = true,
            message = message,
            result = result,
            baitGained = baitGained,
            unlockedSpots = unlocked,
        )
    }

    /**
     * 按权重抽鱼种：
     * - 非当季的季节鱼权重为 0（钓不到），当季的季节鱼权重 ×3；
     * - 钓点按稀有度给不同的倍率（越深传说鱼越多）；
     * - 鱼饵按稀有度给不同的吸引力；
     * - deepDive 时稀有 / 传说权重再 ×2。
     */
    private fun pickSpecies(
        random: Random,
        spot: FishingSpot = FishingSpot.POND,
        season: FishingSeason = FishingSeason.of(),
        bait: FishBait = FishBait.default(),
        deepDive: Boolean = false,
    ): FishSpecies {
        fun weightOf(species: FishSpecies): Int {
            if (species.seasons.isNotEmpty() && season !in species.seasons) return 0
            val seasonPct = if (species.seasons.isNotEmpty()) 300 else 100
            val spotPct = spotRarityPct(spot, species.rarity)
            if (spotPct <= 0) return 0
            val baitPct = baitRarityPct(bait, species.rarity)
            val deepPct = if (deepDive) {
                when (species.rarity) {
                    FishRarity.RARE, FishRarity.LEGENDARY -> 200
                    else -> 100
                }
            } else {
                100
            }
            val raw = species.weight.toLong() * seasonPct * spotPct * baitPct * deepPct / 100_000_000L
            return raw.coerceAtLeast(1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

        val candidates = FishCatalog.ALL.map { it to weightOf(it) }.filter { it.second > 0 }
        val pool = if (candidates.isEmpty()) {
            FishCatalog.ALL.map { it to it.weight.coerceAtLeast(1) }
        } else {
            candidates
        }
        val total = pool.sumOf { it.second }.coerceAtLeast(1)
        var roll = random.nextInt(total)
        for ((species, weight) in pool) {
            if (roll < weight) return species
            roll -= weight
        }
        return pool.last().first
    }

    private fun rollLength(species: FishSpecies, random: Random): Double {
        val span = (species.maxCm - species.minCm).coerceAtLeast(0.0)
        val raw = species.minCm + random.nextDouble() * span
        return (raw * 10.0).roundToInt() / 10.0
    }

    private fun rollValue(species: FishSpecies, cm: Double): Int {
        val span = species.maxCm - species.minCm
        val ratio = if (span <= 0.0) 0.0 else ((cm - species.minCm) / span).coerceIn(0.0, 1.0)
        val raw = species.minValue + (species.maxValue - species.minValue) * ratio
        return raw.roundToInt().coerceAtLeast(1)
    }

    // ---------------- 漂流瓶 ----------------

    /** 把一句话放进瓶子。空白内容不保存，返回 null。 */
    @Synchronized
    fun releaseBottle(
        context: Context,
        assistantId: Uuid,
        text: String,
        author: String = "她",
        fromAssistant: Boolean = false,
    ): DriftBottle? {
        val clean = text.trim().take(MAX_BOTTLE_CHARS)
        if (clean.isEmpty()) return null
        val bottle = DriftBottle(
            id = UUID.randomUUID().toString(),
            text = clean,
            author = author.ifBlank { if (fromAssistant) "先生" else "她" },
            fromAssistant = fromAssistant,
            createdAt = System.currentTimeMillis(),
        )
        val state = load(context, assistantId)
        save(context, assistantId, state.copy(bottles = pruneBottles(state.bottles + bottle)))
        return bottle
    }

    /**
     * 捞一个还漂着的瓶子。
     *
     * 优先捞对方放的（先生捞她的、她捞先生的）；没有的话就捞任意一个，
     * 这样离线只有自己写过瓶子时也能完成「放出去 → 捞回来」的闭环。
     * 没有指定 reply 时用 [BottleReplies] 的本地回音兜底，保证不联网也有回复。
     */
    @Synchronized
    fun catchBottle(
        context: Context,
        assistantId: Uuid,
        byAssistant: Boolean,
        reply: String? = null,
        replyAuthor: String = "",
    ): DriftBottle? {
        val state = load(context, assistantId)
        val floating = state.bottles.filter { it.caughtAt <= 0L }
        if (floating.isEmpty()) return null
        val target = floating.firstOrNull { it.fromAssistant != byAssistant } ?: floating.first()
        val now = System.currentTimeMillis()

        val cleanReply = reply?.trim().orEmpty().take(MAX_BOTTLE_CHARS)
        val finalReply = cleanReply.ifBlank {
            target.reply.ifBlank { BottleReplies.replyTo(target.text) }
        }
        val finalReplyAuthor = when {
            cleanReply.isNotBlank() -> replyAuthor.trim().ifBlank { "海风" }
            target.reply.isNotBlank() -> target.replyAuthor
            else -> "海风"
        }
        val caught = target.copy(
            caughtAt = now,
            caughtByAssistant = byAssistant,
            reply = finalReply,
            replyAuthor = finalReplyAuthor,
            repliedAt = if (cleanReply.isNotBlank() || target.repliedAt <= 0L) now else target.repliedAt,
        )
        val bottles = state.bottles.map { if (it.id == target.id) caught else it }
        save(context, assistantId, state.copy(bottles = pruneBottles(bottles)))
        return caught
    }

    /** 给某个已存在的瓶子补/改一句回音；还没被捞起的瓶子会视为被先生捞起。 */
    @Synchronized
    fun replyBottle(
        context: Context,
        assistantId: Uuid,
        id: String,
        reply: String,
        author: String = "先生",
    ): DriftBottle? {
        val clean = reply.trim().take(MAX_BOTTLE_CHARS)
        if (clean.isEmpty()) return null
        val state = load(context, assistantId)
        val target = state.bottles.firstOrNull { it.id == id } ?: return null
        val now = System.currentTimeMillis()
        val wasFloating = target.caughtAt <= 0L
        val updated = target.copy(
            caughtAt = if (wasFloating) now else target.caughtAt,
            caughtByAssistant = if (wasFloating) true else target.caughtByAssistant,
            reply = clean,
            replyAuthor = author.ifBlank { "海风" },
            repliedAt = now,
        )
        val bottles = state.bottles.map { if (it.id == id) updated else it }
        save(context, assistantId, state.copy(bottles = pruneBottles(bottles)))
        return updated
    }

    /** 最老的先被冲走；漂着的瓶子永远保留。 */
    private fun pruneBottles(all: List<DriftBottle>): List<DriftBottle> {
        if (all.size <= MAX_BOTTLES) return all
        val floating = all.filter { it.caughtAt <= 0L }
        val caught = all.filter { it.caughtAt > 0L }.sortedByDescending { it.caughtAt }
        val room = (MAX_BOTTLES - floating.size).coerceAtLeast(0)
        return (floating + caught.take(room)).sortedBy { it.createdAt }
    }
}

data class CatchResult(
    val angler: Angler,
    val species: FishSpecies,
    val catch: FishCatch,
    val isNewSpecies: Boolean,
    val record: FishRecord,
    val book: AnglerBook,
    val spot: FishingSpot = FishingSpot.POND,
    val season: FishingSeason = FishingSeason.SPRING,
    val baitUsed: FishBait = FishBait.DOUGH,
    val unlockedSpots: List<FishingSpot> = emptyList(),
    val pointsEarned: Int = 0,
)

data class DiveResult(
    val success: Boolean,
    val message: String,
    val result: CatchResult? = null,
    val baitGained: FishBait? = null,
    val unlockedSpots: List<FishingSpot> = emptyList(),
)
