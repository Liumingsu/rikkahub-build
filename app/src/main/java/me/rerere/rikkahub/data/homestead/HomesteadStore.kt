package me.rerere.rikkahub.data.homestead

import android.content.Context
import android.util.Log
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore

/**
 * 院子里的状态。
 *
 * 一条硬规矩：只存"状态"，不存"谁做的次数"。
 * 共同的地、共同的火，谁都能添、谁都能种，界面上不出现任何"贡献"。
 */
@Serializable
data class Plant(
    val kind: String = "wisteria",
    /** 0 刚种下，1 抽芽，2 长叶，3 开花 */
    val stage: Int = 0,
)

@Serializable
data class GardenPlot(
    /** 土壤湿度 0~1，越低越干 */
    val soil: Float = 0.6f,
    val plants: List<Plant> = emptyList(),
    /** 留白那块：永远是"可以空着"的，不催 */
    val fallow: Boolean = false,
)

@Serializable
data class FireState(
    /** 生起 / 烧着 / 湿柴 / 将熄 / 熄灭 */
    val stage: String = "out",
    /** 柴量 0~1，不添就掉 */
    val fuel: Float = 0f,
    val lastTended: Long = 0L,
)

@Serializable
data class CatState(
    val id: String = "orange",
    val x: Float = 0.55f,
    val y: Float = 0.7f,
    val pose: String = "lying",
)

@Serializable
data class HomesteadState(
    val version: Int = 1,
    val season: String = "winter",
    val shared: GardenPlot = GardenPlot(),
    val fallowPlot: GardenPlot = GardenPlot(soil = 0.2f, fallow = true),
    /** 六个花位，共用一块地，谁都能种 */
    val slots: List<GardenSlot> = List(9) { GardenSlot() },
    /** 图鉴里已经见过的花（种出来过一次就解锁） */
    val unlocked: List<String> = listOf("wisteria", "hydrangea", "zinnia"),
    /** 手上的种子 */
    val seeds: List<SeedBag> = listOf(
        SeedBag("wisteria", 2),
        SeedBag("hydrangea", 2),
        SeedBag("zinnia", 2),
        SeedBag("river_orchid", 2),
        SeedBag("bay_grass", 2),
        SeedBag("ridge_shell", 2),
        SeedBag("river_bulb", 2),
        SeedBag("dune_shrub", 1),
        SeedBag("meadow_star", 1),
        SeedBag("snow_glass", 1),
        SeedBag("bay_rainbow", 1),
        SeedBag("dune_glow", 1),
        SeedBag("forest_moss", 1),
        SeedBag("snow_fuzz", 1),
    ),
    /** 池塘里钓上来的鱼 */
    val fishCaught: Int = 0,
    val fire: FireState = FireState(),
    val cats: List<CatState> = listOf(
        CatState(id = "orange", x = 0.62f, y = 0.72f),
        CatState(id = "grey", x = 0.72f, y = 0.74f, pose = "sleeping"),
    ),
    /** 最近一次打开的时间，用来算衰减 */
    val lastVisit: Long = 0L,
    /**
     * 花蜜：院子里的零钱，摘花、收籽攒，买种子花。
     *
     * 必须留在字段列表最后、并且带默认值：老存档（state.json）里没有这个字段，
     * 没有默认值就会反序列化失败，把用户的家园进度整个读丢。
     */
    val honey: Int = 20,
)

object HomesteadStore {

    private const val DIR = "homestead"
    private const val FILE = "state.json"
    private const val TAG = "HomesteadStore"
    private const val MAX_CORRUPT_BACKUPS = 2

    /** 一包种子几颗 */
    const val SEED_PACK = 3

    /** 同一种当天最多买几包 */
    const val DAILY_LIMIT_PER_KIND = 2

    /** 普通种一包多少花蜜 */
    const val PRICE_COMMON = 6

    /** 配出来的稀少种一包多少花蜜 */
    const val PRICE_RARE = 12

    /** 摘一朵花攒多少花蜜 */
    private const val HONEY_PER_PICK = 3

    /** 收一次籽攒多少花蜜 */
    private const val HONEY_PER_HARVEST = 2

    /** 每小时柴少了多少：约 12 小时烧完一堆 */
    private const val FUEL_PER_HOUR = 0.085f
    /** 每小时土壤干多少：约 20 小时干透 */
    private const val SOIL_PER_HOUR = 0.05f

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cache: HomesteadState? = null

    /** 最近一次从磁盘读存档时是否发生「解码失败 → 另存原文件 → 用默认值」的回退。 */
    @Volatile
    var corruptFallback: Boolean = false
        private set

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "homestead/state.json")

    // ---------------- 存档自保：损坏另存 + 原子写 ----------------

    /** 解码失败时把原文件另存为 <名字>.corrupt-<时间戳>，只保留最近 [MAX_CORRUPT_BACKUPS] 份。 */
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

    /** 先写同目录的 .tmp，再 rename 替换原文件；rename 失败就退回直接写，并记一条日志。 */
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

    /** 花位从 6 个扩到 9 个，老存档要补齐，不然新地种不了 */
    private fun padSlots(state: HomesteadState): HomesteadState =
        if (state.slots.size >= 9) state
        else state.copy(slots = state.slots + List(9 - state.slots.size) { GardenSlot() })

    fun load(context: Context,
        assistantId: Uuid): HomesteadState {
        cache?.let { return decay(padSlots(it)) }
        val f = file(context, assistantId)
        val state = if (!f.exists()) {
            HomesteadState()
        } else {
            corruptFallback = false
            runCatching { json.decodeFromString<HomesteadState>(f.readText()) }
                .onFailure { error ->
                    Log.w(TAG, "家园存档解码失败，原文件另存后改用默认值", error)
                    quarantineCorruptFile(f)
                    corruptFallback = true
                }
                .getOrElse { HomesteadState() }
        }
        cache = state
        return decay(padSlots(state))
    }

    fun save(context: Context,
        assistantId: Uuid, state: HomesteadState) {
        val stamped = state.copy(lastVisit = System.currentTimeMillis())
        cache = stamped
        writeTextAtomic(file(context, assistantId), json.encodeToString(stamped))
    }

    fun update(context: Context,
        assistantId: Uuid, block: (HomesteadState) -> HomesteadState) {
        save(context, assistantId, block(load(context, assistantId)))
    }

    /** 钓上来一条。不记谁钓的，只记有几条。 */
    fun addFish(context: Context,
        assistantId: Uuid) {
        update(context, assistantId) { st -> st.copy(fishCaught = st.fishCaught + 1) }
    }

    /** 添一把柴：谁添都一样，这里不记人。 */
    fun addFuel(context: Context,
        assistantId: Uuid) {
        update(context, assistantId) { s ->
            val fuel = (s.fire.fuel + 0.45f).coerceIn(0f, 1f)
            s.copy(
                fire = s.fire.copy(
                    fuel = fuel,
                    stage = if (fuel < 0.25f) "dying" else "burning",
                    lastTended = System.currentTimeMillis(),
                )
            )
        }
    }

    /** 种一株。种子 -1，占用第一个空槽。 */
    fun plant(context: Context,
        assistantId: Uuid, kind: String) {
        var planted = false
        update(context, assistantId) { st ->
            val bag = st.seeds.firstOrNull { it.kind == kind && it.count > 0 } ?: return@update st
            val idx = st.slots.indexOfFirst { it.kind.isBlank() }
            if (idx < 0) return@update st
            val seeds = st.seeds.map {
                if (it.kind == kind) it.copy(count = it.count - 1) else it
            }.filter { it.count > 0 }
            val slots = st.slots.toMutableList()
            slots[idx] = GardenSlot(kind = kind, plantedAt = System.currentTimeMillis())
            planted = true
            st.copy(slots = slots, seeds = seeds)
        }
        // 已经认识的花又种了一次：藏品从「初见」走到「熟悉」；写藏品失败不影响种花
        if (planted && kind in load(context, assistantId).unlocked) {
            runCatching { CollectionStore.advance(context, assistantId, kind, CollectionStage.FAMILIAR) }
        }
    }

    /** 摘花：花拿走，这株就没有种子了。未开花不能摘。 */
    fun pick(context: Context,
        assistantId: Uuid, index: Int) {
        var picked: String? = null
        update(context, assistantId) { st ->
            val slot = st.slots.getOrNull(index) ?: return@update st
            if (Garden.stageOf(slot, System.currentTimeMillis()) !is Garden.Stage.Blooming) {
                return@update st
            }
            val slots = st.slots.toMutableList()
            slots[index] = GardenSlot()
            val seeds = st.seeds.toMutableList()
            val bag = seeds.indexOfFirst { it.kind == slot.kind }
            if (bag >= 0) {
                seeds[bag] = seeds[bag].copy(count = seeds[bag].count + 1)
            } else {
                seeds.add(SeedBag(slot.kind, 1))
            }
            picked = slot.kind
            st.copy(slots = slots, seeds = seeds, honey = st.honey + HONEY_PER_PICK)
        }
        // 亲手摘过一朵：藏品走到「珍视」
        picked?.takeIf { it.isNotBlank() }?.let { kind ->
            runCatching { CollectionStore.advance(context, assistantId, kind, CollectionStage.CHERISHED) }
        }
    }

    /** 收籽：花谢后收种子；同时开着别的花，就可能配出新品种。 */
    fun harvest(context: Context,
        assistantId: Uuid, index: Int) {
        var harvested: String? = null
        var legend = false
        update(context, assistantId) { st ->
            val now = System.currentTimeMillis()
            val slot = st.slots.getOrNull(index) ?: return@update st
            if (Garden.stageOf(slot, now) !is Garden.Stage.Seeded) return@update st

            val blooming = st.slots.mapNotNull { s ->
                if (Garden.stageOf(s, now) is Garden.Stage.Blooming) s.kind else null
            }
            val crossed = Garden.pollinate(blooming)

            val seeds = st.seeds.toMutableList()
            fun addSeed(kind: String, n: Int) {
                val i = seeds.indexOfFirst { it.kind == kind }
                if (i >= 0) seeds[i] = seeds[i].copy(count = seeds[i].count + n)
                else seeds.add(SeedBag(kind, n))
            }
            addSeed(slot.kind, 1)
            crossed.forEach { addSeed(it, 1) }

            val slots = st.slots.toMutableList()
            slots[index] = GardenSlot()
            val sp = Garden.species(slot.kind)
            harvested = slot.kind
            // 配出来的目标花（不是过桥花）收下种子才算传奇；其余收籽只到珍视
            legend = sp != null && sp.bred && !sp.bridge
            st.copy(slots = slots, seeds = seeds, honey = st.honey + HONEY_PER_HARVEST)
        }
        harvested?.takeIf { it.isNotBlank() }?.let { kind ->
            val stage = if (legend) CollectionStage.LEGEND else CollectionStage.CHERISHED
            runCatching { CollectionStore.advance(context, assistantId, kind, stage) }
        }
    }

    /**
     * 补种子（调试用）。
     * 花谱里有 112 种带贴图的品种，手上默认只有内置品种的种子，
     * 所以给一份「花谱种子」：挑商店能买的前 12 种，各给 3 颗。
     */
    fun refillSeeds(context: Context,
        assistantId: Uuid) {
        val catalog = FlowerCatalog.cached(context)
            .filter { !it.bred && !it.bridge }
            .take(12)
        if (catalog.isEmpty()) return
        update(context, assistantId) { st ->
            val merged = st.seeds.toMutableList()
            catalog.forEach { def ->
                val idx = merged.indexOfFirst { it.kind == def.id }
                if (idx >= 0) {
                    merged[idx] = merged[idx].copy(count = merged[idx].count + 3)
                } else {
                    merged.add(SeedBag(def.id, 3))
                }
            }
            st.copy(seeds = merged)
        }
    }

    // ---------------------------------------------------------------- 种子商店

    /** 一包种子的价钱：配出来的稀少种 12，其余 6。 */
    fun seedPrice(sp: Species): Int =
        if (sp.bred) PRICE_RARE else PRICE_COMMON

    /**
     * 买一包种子：扣花蜜、加 [SEED_PACK] 颗。
     *
     * 花蜜不够、或者今天这一种已经买满 [DAILY_LIMIT_PER_KIND] 包，就什么都不动、返回 false。
     * [perDayBought] 是商店页记的「今天这一种已经买了几包」，不落盘（页面刷新归零可以接受），
     * 但花蜜的加减只发生在这里，不进界面。
     *
     * 保留两个参数的调用方式（旧调用点不用改）：不传 [perDayBought] 就当今天还没买过。
     */
    fun buySeed(context: Context,
        assistantId: Uuid, kind: String, perDayBought: Int = 0): Boolean {
        if (kind.isBlank()) return false
        var ok = false
        update(context, assistantId) { st ->
            if (perDayBought >= DAILY_LIMIT_PER_KIND) return@update st
            val price = Garden.species(kind)?.let { seedPrice(it) } ?: PRICE_COMMON
            if (st.honey < price) return@update st

            val merged = st.seeds.toMutableList()
            val idx = merged.indexOfFirst { it.kind == kind }
            if (idx >= 0) merged[idx] = merged[idx].copy(count = merged[idx].count + SEED_PACK)
            else merged.add(SeedBag(kind, SEED_PACK))

            ok = true
            st.copy(honey = st.honey - price, seeds = merged)
        }
        return ok
    }

    /**
     * 当天的货架：六种，同一天刷新都一样，换一天就往前挪。
     *
     * 只用 [dayOfYear] 算，不存文件、不联网；[all] 传 `Garden.all(context)` 合并后的花谱。
     */
    fun dailyStock(all: List<Species>, dayOfYear: Int): List<Species> {
        val pool = all.filter { it.id.isNotBlank() }.distinctBy { it.id }
        if (pool.isEmpty()) return emptyList()
        val n = pool.size
        // 走一个与 n 互质的步长，保证能把整架走一遍、不重复
        var step = 7
        while (step < n && gcd(step, n) != 1) step++
        if (step >= n || gcd(step, n) != 1) step = 1
        var idx = ((dayOfYear.toLong() * 37L) % n).toInt()
        if (idx < 0) idx += n
        val out = ArrayList<Species>(minOf(6, n))
        for (i in 0 until n) {
            if (out.size >= 6) break
            out.add(pool[idx])
            idx = (idx + step) % n
        }
        return out
    }

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    /** 调试：把所有已种的花直接催熟到开花。 */
    fun ripenAll(context: Context,
        assistantId: Uuid) {
        update(context, assistantId) { st ->
            st.copy(
                slots = st.slots.map { slot ->
                    if (slot.kind.isBlank()) slot
                    else slot.copy(plantedAt = System.currentTimeMillis() - 100L * 3_600_000L)
                },
                lastVisit = System.currentTimeMillis(),
            )
        }
    }


    /** 浇水：两个人都能浇，不记次数；已经认识的在种花会走到「熟悉」。 */
    fun water(context: Context,
        assistantId: Uuid) {
        update(context, assistantId) { s ->
            s.copy(shared = s.shared.copy(soil = 1f))
        }
        val st = load(context, assistantId)
        val met = st.slots
            .map { it.kind }
            .filter { it.isNotBlank() && it in st.unlocked }
        if (met.isNotEmpty()) {
            runCatching { CollectionStore.advanceAll(context, assistantId, met, CollectionStage.FAMILIAR) }
        }
    }

    /**
     * 调试用：把花的时间往前推。
     * 只动花，不动火（火按 lastVisit 算，这里顺手把 lastVisit 归位，免得推完火灭了）。
     */
    fun fastForward(context: Context,
        assistantId: Uuid, hours: Float) {
        val delta = (hours * 3_600_000L).toLong()
        update(context, assistantId) { st ->
            st.copy(
                slots = st.slots.map { slot ->
                    if (slot.kind.isBlank() || slot.plantedAt <= 0L) slot
                    else slot.copy(plantedAt = slot.plantedAt - delta)
                },
                lastVisit = System.currentTimeMillis(),
            )
        }
    }

    // ------------------------------------------------------------------

    /** 离开多久了，火和土自己会变。 */
    private fun decay(state: HomesteadState): HomesteadState {
        val now = System.currentTimeMillis()
        val last = if (state.lastVisit > 0) state.lastVisit else now
        val hours = ((now - last).coerceAtLeast(0L) / 3_600_000.0).toFloat()
        if (hours < 0.05f) return state

        val fuel = (state.fire.fuel - FUEL_PER_HOUR * hours).coerceAtLeast(0f)
        val soil = (state.shared.soil - SOIL_PER_HOUR * hours).coerceAtLeast(0f)

        val stage = when {
            fuel <= 0f -> "out"
            fuel < 0.12f -> "embers"
            fuel < 0.3f -> "dying"
            else -> state.fire.stage.let { if (it == "out" || it == "embers") "burning" else it }
        }

        val nowBlooming = state.slots.mapNotNull { slot ->
            val sp = Garden.species(slot.kind) ?: return@mapNotNull null
            if (slot.plantedAt <= 0L) return@mapNotNull null
            val hours = (now - slot.plantedAt) / 3_600_000f
            if (hours >= sp.bloomHours) sp.id else null
        }
        val unlocked = (state.unlocked + nowBlooming).distinct()

        return state.copy(
            fire = state.fire.copy(fuel = fuel, stage = stage),
            shared = state.shared.copy(soil = soil),
            unlocked = unlocked,
            lastVisit = now,
        )
    }
}
