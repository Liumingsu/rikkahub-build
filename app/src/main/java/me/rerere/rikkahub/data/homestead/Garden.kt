package me.rerere.rikkahub.data.homestead

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 花谱：品种、花语、生长时间、杂交关系。
 *
 * 时间单位都是小时，跟着真实时间走。
 */
@Serializable
data class Species(
    val id: String,
    val name: String,
    val word: String,
    /** 从种下到开花要多少小时 */
    val bloomHours: Float,
    /** 开花后多久结籽（小时） */
    val seedHours: Float = 36f,
    /** 商店买不到、只能配出来的 */
    val bred: Boolean = false,
    /** 隔一代用的中间花 */
    val bridge: Boolean = false,
    /** 显示用的符号 */
    val glyph: String = "🌿",
    /** 图鉴里的一句话介绍 */
    val intro: String = "",
    /** 形态描述（几片瓣、什么颜色、多高） */
    val form: String = "",
    /** 花瓣数，画花时用 */
    val petals: Int = 5,
    /** 花瓣色 #RRGGBB，空串表示用代码里预设的配色 */
    val petalColor: String = "",
    /** 花心色 #RRGGBB */
    val centerColor: String = "",
    /** 父母品种 id；空表表示基础品种 */
    val parents: List<String> = emptyList(),
    /** 栖息地，图鉴分组用 */
    val habitat: String = "",
)

@Serializable
data class GardenSlot(
    val kind: String = "",
    val plantedAt: Long = 0L,
    /** 结籽之后收走，槽位空出来 */
    val harvested: Boolean = false,
)

@Serializable
data class SeedBag(
    val kind: String,
    val count: Int,
)

object Garden {

    val SPECIES: List<Species> = listOf(
        // 已经种出来过的三种
        Species("wisteria", "紫藤", "为你的到来", 72f, petalColor = "#C2ADDC", centerColor = "#BBA5D8", glyph = "🌸"),
        Species("hydrangea", "绣球", "希望", 60f, petalColor = "#9FA9D7", centerColor = "#A5ADD9", glyph = "💠"),
        Species("zinnia", "百日草", "恒久", 48f, petalColor = "#F69178", centerColor = "#EE8259", glyph = "🌺"),

        // 商店里的基础花
        Species("river_orchid", "河谷兰", "听水声", 66f, petalColor = "#ECF0DB", centerColor = "#DBE5C8", glyph = "🌾"),
        Species("bay_grass", "海湾摇草", "随风", 54f, petalColor = "#D9E4D6", centerColor = "#E3E9D4", glyph = "🌿"),
        Species("ridge_shell", "山脊硬壳", "慢", 96f, petalColor = "#D2B58E", centerColor = "#E5C7A1", glyph = "🌰"),
        Species("river_bulb", "河谷球根", "泡在水里", 40f, petalColor = "#ECDCBC", centerColor = "#F6E6CB", glyph = "🧄"),
        Species("dune_shrub", "沙海刺灌", "耐", 58f, petalColor = "#CE985A", centerColor = "#A16531", glyph = "🌵"),
        Species("meadow_star", "草原星花", "夜里亮", 62f, petalColor = "#F4E3A2", centerColor = "#F3DA88", glyph = "✨"),
        Species("snow_glass", "雪原透明花", "薄", 70f, petalColor = "#EAEEF0", centerColor = "#EDF2F4", glyph = "❄"),
        Species("bay_rainbow", "海湾虹花", "对着光", 64f, petalColor = "#E3E2E0", centerColor = "#E2D9D5", glyph = "🌈"),
        Species("dune_glow", "沙海微光", "夜里亮", 56f, petalColor = "#EBB573", centerColor = "#FDE7A0", glyph = "🌟"),
        Species("forest_moss", "林间苔花", "湿", 44f, petalColor = "#CED2A5", centerColor = "#BFC37F", glyph = "🍀"),
        Species("snow_fuzz", "雪原绒花", "软", 68f, petalColor = "#EAE9E9", centerColor = "#DEDDE0", glyph = "☁"),
        Species("iris", "鸢尾", "替我传话", 78f, petalColor = "#988AC4", centerColor = "#A28FBF", glyph = "🪻"),

        // 隔一代的中间花
        Species("lily_valley", "铃兰", "归来", 52f, petalColor = "#E1DFB8", centerColor = "#CACDA0", bred = true, bridge = true, glyph = "🔔"),
        Species("daisy", "雏菊", "天真", 46f, petalColor = "#FCF8EF", centerColor = "#F3D285", bred = true, bridge = true, glyph = "🌼"),
        Species("hyacinth", "风信子", "重生", 50f, petalColor = "#E9A6BE", centerColor = "#E9A7BD", bred = true, bridge = true, glyph = "🪷"),
        Species("epiphyllum", "昙花", "一现", 42f, petalColor = "#F3F0E7", centerColor = "#F1ECD9", bred = true, bridge = true, glyph = "🌙"),
        Species("waterlily", "睡莲", "静", 48f, petalColor = "#F7BEC8", centerColor = "#FBDD9B", bred = true, bridge = true, glyph = "🪻"),

        // 目标花
        Species("rose", "玫瑰", "热烈的爱", 84f, petalColor = "#B53344", centerColor = "#A92234", bred = true, glyph = "🌹"),
        Species("sunflower", "向日葵", "只看着你", 80f, petalColor = "#F3C14E", centerColor = "#8F5121", bred = true, glyph = "🌻"),
        Species("forget_me_not", "勿忘我", "不要忘记我", 76f, petalColor = "#9EBCE7", centerColor = "#A8BBDA", bred = true, glyph = "💙"),
        Species("evening_primrose", "月见草", "不说出口的爱", 74f, petalColor = "#FBE79A", centerColor = "#FCDF6C", bred = true, glyph = "🌛"),
        Species("gomphrena", "千日红", "不会褪色的爱", 82f, petalColor = "#B63849", centerColor = "#933737", bred = true, glyph = "❤"),
    )

    /** 栖息地：先按 id 前缀猜，猜不到就归到「别处」 */
    private fun habitatOf(id: String): String = when {
        id.startsWith("marsh") || id.startsWith("river") || id.contains("orchid") -> "河谷"
        id.startsWith("beach") || id.startsWith("bay") -> "海湾"
        id.startsWith("desert") || id.startsWith("dune") -> "沙海"
        id.startsWith("snow") || id.startsWith("alpine") -> "雪原"
        id.startsWith("forest") || id.contains("moss") -> "林间"
        id.startsWith("ridge") -> "山脊"
        id.startsWith("meadow") -> "草原"
        else -> "别处"
    }

    /**
     * 内置品种 + assets 里读到的花谱。
     * 同 id 以内置为准（内置带着配种关系），花谱里的新 id 追加在后面。
     */
    fun all(context: android.content.Context): List<Species> {
        val builtIn = SPECIES
        val known = builtIn.map { it.id }.toSet()
        val extra = FlowerCatalog.cached(context)
            .filter { it.id.isNotBlank() && it.id !in known }
            .map { d ->
                Species(
                    id = d.id,
                    name = d.name.ifBlank { d.id },
                    word = d.word,
                    bloomHours = d.bloomHours.toFloat(),
                    seedHours = d.seedHours.toFloat(),
                    bred = d.bred,
                    bridge = d.bridge,
                    glyph = d.glyph,
                    intro = d.intro,
                    form = d.form,
                    petals = d.petals,
                    petalColor = d.petalColor,
                    centerColor = d.centerColor,
                    parents = d.parents,
                    habitat = habitatOf(d.id),
                )
            }
        extraCache = extra.associateBy { it.id }
        return builtIn + extra
    }

    /** all(context) 加载过的花谱品种，供 [species] 在没有 Context 的地方也能查到 */
    @Volatile
    private var extraCache: Map<String, Species> = emptyMap()

    fun species(id: String): Species? =
        SPECIES.firstOrNull { it.id == id } ?: extraCache[id]

    /** 一起开着就会配出来的组合（顺序无关）。 */
    private val CROSSES: List<Triple<String, String, String>> = listOf(
        // 鸢尾：紫藤 + 河谷兰（或海湾摇草）
        Triple("wisteria", "river_orchid", "iris"),
        Triple("wisteria", "bay_grass", "iris"),
        // 第一步 → 中间花
        Triple("ridge_shell", "river_bulb", "lily_valley"),
        Triple("dune_shrub", "meadow_star", "daisy"),
        Triple("snow_glass", "bay_rainbow", "hyacinth"),
        Triple("dune_glow", "forest_moss", "epiphyllum"),
        Triple("snow_fuzz", "river_orchid", "waterlily"),
        // 隔一代 → 目标花
        Triple("lily_valley", "rose_bud", "rose"),
        Triple("daisy", "sun_seed", "sunflower"),
        Triple("hyacinth", "memory_drop", "forget_me_not"),
        Triple("epiphyllum", "night_dew", "evening_primrose"),
        Triple("waterlily", "crimson_root", "gomphrena"),
    )

    /** 配花时用到的"引子"，商店能买到 */
    val EXTRA_SEEDS: List<SeedBag> = listOf(
        SeedBag("rose_bud", 1),
        SeedBag("sun_seed", 1),
        SeedBag("memory_drop", 1),
        SeedBag("night_dew", 1),
        SeedBag("crimson_root", 1),
    )

    fun crossResult(a: String, b: String): String? = CROSSES.firstOrNull {
        (it.first == a && it.second == b) || (it.first == b && it.second == a)
    }?.third

    /** 某株现在长到哪一步。 */
    fun stageOf(slot: GardenSlot, now: Long): Stage {
        val sp = species(slot.kind) ?: return Stage.Empty
        if (slot.plantedAt <= 0L) return Stage.Empty
        val hours = (now - slot.plantedAt) / 3_600_000f
        return when {
            // 前两小时算「种子」：土面一颗种子，还没冒芽
            hours < 2f -> Stage.Seed(hours, sp)
            hours < sp.bloomHours * 0.35f -> Stage.Sprout(hours, sp)
            hours < sp.bloomHours -> Stage.Growing(hours, sp)
            hours < sp.bloomHours + sp.seedHours -> Stage.Blooming(hours, sp)
            else -> Stage.Seeded(hours, sp)
        }
    }

    sealed interface Stage {
        data object Empty : Stage
        /** 刚种下，还没破土：显示种子图 */
        data class Seed(val hours: Float, val sp: Species) : Stage
        data class Sprout(val hours: Float, val sp: Species) : Stage
        data class Growing(val hours: Float, val sp: Species) : Stage
        data class Blooming(val hours: Float, val sp: Species) : Stage
        data class Seeded(val hours: Float, val sp: Species) : Stage
    }

    /** 配花：同院同时开着的两种，会不会出新的。 */
    fun pollinate(blooming: List<String>): List<String> {
        val out = mutableListOf<String>()
        val distinct = blooming.distinct()
        for (i in distinct.indices) {
            for (j in i + 1 until distinct.size) {
                crossResult(distinct[i], distinct[j])?.let { out.add(it) }
            }
        }
        return out
    }
}
