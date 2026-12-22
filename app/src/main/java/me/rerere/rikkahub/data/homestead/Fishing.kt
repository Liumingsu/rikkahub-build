package me.rerere.rikkahub.data.homestead

import java.util.Calendar
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * 家园钓鱼的数据模型与图鉴。
 *
 * 这里只用 Plan 里的 FishSpecies / FishRecord / FishBottle 三个概念：
 * - 她是她，先生是先生，鱼篓分成两份存在同一个 JSON 里，互不覆盖。
 * - 所有新字段都带默认值，旧存档缺字段也能读出来。
 * - 鱼的数据是原创的（名字、介绍、数值均为本项目新写），没有搬运参考仓库的数据。
 */
@Serializable
enum class FishRarity(val label: String) {
    COMMON("常见"),
    UNCOMMON("少见"),
    RARE("稀有"),
    LEGENDARY("传说"),
}

@Serializable
enum class FishingSeason(val label: String) {
    SPRING("春"),
    SUMMER("夏"),
    AUTUMN("秋"),
    WINTER("冬"),
    ;

    companion object {
        /** month: 1–12（1 月 = 1）。 */
        fun ofMonth(month: Int): FishingSeason = when (month.coerceIn(1, 12)) {
            3, 4, 5 -> SPRING
            6, 7, 8 -> SUMMER
            9, 10, 11 -> AUTUMN
            else -> WINTER
        }

        fun of(now: Long = System.currentTimeMillis()): FishingSeason {
            val cal = Calendar.getInstance()
            cal.timeInMillis = now
            return ofMonth(cal.get(Calendar.MONTH) + 1)
        }
    }
}

/**
 * 鱼饵：面团不限量；花瓣饵 / 萤光饵通过潜水获得，用一次少一个。
 */
@Serializable
enum class FishBait(
    val id: String,
    val label: String,
    val description: String,
    val unlimited: Boolean = false,
) {
    DOUGH(
        id = "dough",
        label = "面团",
        description = "最普通的素饵，什么鱼都可能咬钩，不限量。",
        unlimited = true,
    ),
    PETAL(
        id = "petal",
        label = "花瓣饵",
        description = "带着花香的饵，少见鱼更愿意靠近。",
    ),
    GLOW(
        id = "glow",
        label = "萤光饵",
        description = "夜里会发一点光，稀有和传说鱼更容易上钩。",
    ),
    ;

    companion object {
        val ALL: List<FishBait> = listOf(DOUGH, PETAL, GLOW)
        fun find(id: String): FishBait? = ALL.firstOrNull { it.id == id }
        fun default(): FishBait = DOUGH
    }
}

/**
 * 对某稀有度鱼的吸引力倍率（百分数，100 = 不变）。
 */
fun baitRarityPct(bait: FishBait, rarity: FishRarity): Int = when (bait) {
    FishBait.DOUGH -> 100
    FishBait.PETAL -> when (rarity) {
        FishRarity.UNCOMMON -> 220
        FishRarity.RARE -> 150
        else -> 100
    }
    FishBait.GLOW -> when (rarity) {
        FishRarity.UNCOMMON -> 120
        FishRarity.RARE -> 250
        FishRarity.LEGENDARY -> 300
        else -> 100
    }
}

@Serializable
data class FishSpecies(
    val id: String,
    val name: String,
    val rarity: FishRarity = FishRarity.COMMON,
    val intro: String = "",
    val minCm: Double = 0.0,
    val maxCm: Double = 0.0,
    val minValue: Int = 1,
    val maxValue: Int = 1,
    /** 抽中权重，越大越常见 */
    val weight: Int = 10,
    /** 出没的季节；空集合表示全年都有 */
    val seasons: Set<FishingSeason> = emptySet(),
)

@Serializable
data class FishRecord(
    val speciesId: String,
    val count: Int = 0,
    /** 第一次钓到的时间（毫秒）；0 表示没有记录 */
    val firstCaughtAt: Long = 0L,
    /** 钓到过的最大体长（厘米） */
    val maxCm: Double = 0.0,
    /** 钓到过的最高估值 */
    val bestValue: Int = 0,
)

@Serializable
data class FishCatch(
    val speciesId: String,
    val lengthCm: Double = 0.0,
    val value: Int = 0,
    val caughtAt: Long = 0L,
)

@Serializable
data class AnglerBook(
    val records: Map<String, FishRecord> = emptyMap(),
    val totalCatches: Int = 0,
    val totalValue: Int = 0,
    val lastCaughtAt: Long = 0L,
    /** 最近几次钓到的鱼，最多保留 MAX_RECENT_CATCHES 条 */
    val recent: List<FishCatch> = emptyList(),
)

@Serializable
data class DriftBottle(
    val id: String = "",
    val text: String = "",
    /** 瓶子上署的名字 */
    val author: String = "她",
    /** true = 先生放的；false = 她放的 */
    val fromAssistant: Boolean = false,
    val createdAt: Long = 0L,
    /** 被捞起来的时间；0 = 还漂着 */
    val caughtAt: Long = 0L,
    /** 是谁捞起来的 */
    val caughtByAssistant: Boolean = false,
    /** 回音（村民/海的离线兜底，或先生写的回复） */
    val reply: String = "",
    val replyAuthor: String = "",
    val repliedAt: Long = 0L,
)

@Serializable
data class FishingState(
    val version: Int = 1,
    val user: AnglerBook = AnglerBook(),
    val assistant: AnglerBook = AnglerBook(),
    val bottles: List<DriftBottle> = emptyList(),
    /** 已解锁的钓点：spotId -> 解锁时间；芦苇池塘默认解锁 */
    val spotsUnlocked: Map<String, Long> = emptyMap(),
    /** 当前选择的钓点 id */
    val activeSpotId: String = FishingSpot.POND.id,
    /** 鱼饵库存：baitId -> 数量；面团不限量，不记录在这里 */
    val baits: Map<String, Int> = emptyMap(),
    /** 当前选择的鱼饵 id */
    val activeBaitId: String = FishBait.DOUGH.id,
    /** 上次潜水的时间；0 = 还没潜过 */
    val lastDiveAt: Long = 0L,
    /** 累计潜水次数（深潭 / 深渊的解锁条件用） */
    val dives: Int = 0,
)

enum class Angler {
    USER,
    ASSISTANT,
}

fun FishingState.bookOf(angler: Angler): AnglerBook = when (angler) {
    Angler.USER -> user
    Angler.ASSISTANT -> assistant
}

fun FishingState.withBook(angler: Angler, book: AnglerBook): FishingState = when (angler) {
    Angler.USER -> copy(user = book)
    Angler.ASSISTANT -> copy(assistant = book)
}

fun formatCm(cm: Double): String = String.format(Locale.US, "%.1f", cm)

/**
 * 钓点：越深 / 越远的地方，稀有鱼占比越高；按累计钓鱼数、鱼种数、潜水次数或传说鱼解锁。
 */
@Serializable
enum class FishingSpot(
    val id: String,
    val label: String,
    val intro: String,
    val minCatches: Int = 0,
    val minSpecies: Int = 0,
    val minDives: Int = 0,
    val requireLegendary: Boolean = false,
    val commonPct: Int = 100,
    val uncommonPct: Int = 100,
    val rarePct: Int = 100,
    val legendaryPct: Int = 100,
) {
    POND(
        id = "pond",
        label = "芦苇池塘",
        intro = "芦苇根下的浅水，最常见的鱼都在这里。",
        commonPct = 300,
        uncommonPct = 100,
        rarePct = 30,
        legendaryPct = 5,
    ),
    LILY(
        id = "lily",
        label = "荷叶湾",
        intro = "荷叶遮出来的阴凉水湾，少见鱼多一些。",
        minCatches = 5,
        commonPct = 90,
        uncommonPct = 170,
        rarePct = 110,
        legendaryPct = 30,
    ),
    DEEP(
        id = "deep",
        label = "深潭",
        intro = "潜过一次水才找得到的深水，稀有鱼明显变多。",
        minCatches = 12,
        minDives = 1,
        commonPct = 30,
        uncommonPct = 100,
        rarePct = 220,
        legendaryPct = 160,
    ),
    CORAL(
        id = "coral",
        label = "珊瑚浅湾",
        intro = "水底有珊瑚的浅湾，稀有鱼最多，传说鱼也有机会。",
        minCatches = 25,
        minSpecies = 8,
        commonPct = 10,
        uncommonPct = 80,
        rarePct = 240,
        legendaryPct = 220,
    ),
    ABYSS(
        id = "abyss",
        label = "潮汐深渊",
        intro = "最深的海沟，几乎没有常见鱼，传说鱼常在这里出没。",
        minCatches = 40,
        minDives = 3,
        commonPct = 0,
        uncommonPct = 40,
        rarePct = 240,
        legendaryPct = 400,
    ),
    ;

    companion object {
        val ALL: List<FishingSpot> = listOf(POND, LILY, DEEP, CORAL, ABYSS)
        fun find(id: String): FishingSpot? = ALL.firstOrNull { it.id == id }
        fun default(): FishingSpot = POND
    }
}

/** 钓点对某稀有度鱼的倍率（百分数）。 */
fun spotRarityPct(spot: FishingSpot, rarity: FishRarity): Int = when (rarity) {
    FishRarity.COMMON -> spot.commonPct
    FishRarity.UNCOMMON -> spot.uncommonPct
    FishRarity.RARE -> spot.rarePct
    FishRarity.LEGENDARY -> spot.legendaryPct
}

object FishingSpots {
    fun isConditionMet(state: FishingState, spot: FishingSpot): Boolean {
        val book = state.user
        return book.totalCatches >= spot.minCatches &&
            book.records.size >= spot.minSpecies &&
            state.dives >= spot.minDives &&
            (!spot.requireLegendary || book.records.keys.any { id ->
                FishCatalog.find(id)?.rarity == FishRarity.LEGENDARY
            })
    }

    fun isUnlocked(state: FishingState, spot: FishingSpot): Boolean =
        spot == FishingSpot.POND ||
            state.spotsUnlocked.containsKey(spot.id) ||
            isConditionMet(state, spot)

    /** 当前选择的钓点；若存档里的钓点非法或未解锁，退回芦苇池塘。 */
    fun activeSpot(state: FishingState): FishingSpot =
        FishingSpot.find(state.activeSpotId)
            ?.takeIf { isUnlocked(state, it) }
            ?: FishingSpot.POND

    /** 未解锁时的条件说明（带当前进度）。 */
    fun conditionLabel(state: FishingState, spot: FishingSpot): String {
        if (isUnlocked(state, spot)) return ""
        val parts = mutableListOf<String>()
        if (spot.minCatches > 0) {
            parts += "累计钓到 ${spot.minCatches} 条鱼（${state.user.totalCatches.coerceAtMost(spot.minCatches)}/${spot.minCatches}）"
        }
        if (spot.minSpecies > 0) {
            parts += "图鉴收录 ${spot.minSpecies} 种鱼（${state.user.records.size.coerceAtMost(spot.minSpecies)}/${spot.minSpecies}）"
        }
        if (spot.minDives > 0) {
            parts += "累计潜水 ${spot.minDives} 次（${state.dives.coerceAtMost(spot.minDives)}/${spot.minDives}）"
        }
        if (spot.requireLegendary) parts += "钓到一条传说鱼"
        return parts.joinToString("，")
    }

    /**
     * 把条件已满足但还没记进 spotsUnlocked 的钓点补记下来（时间记 now），
     * 返回新解锁列表，供界面提示「解锁新钓点」。
     */
    fun refreshUnlocks(
        state: FishingState,
        now: Long = System.currentTimeMillis(),
    ): Pair<FishingState, List<FishingSpot>> {
        val newly = FishingSpot.ALL.filter { spot ->
            spot != FishingSpot.POND &&
                !state.spotsUnlocked.containsKey(spot.id) &&
                isConditionMet(state, spot)
        }
        if (newly.isEmpty()) return state to emptyList()
        val unlocked = state.spotsUnlocked.toMutableMap()
        newly.forEach { unlocked[it.id] = now }
        return state.copy(spotsUnlocked = unlocked) to newly
    }
}

/** 当前选择且库存足够的鱼饵；库存不够时退回面团。 */
fun activeBait(state: FishingState): FishBait {
    val bait = FishBait.find(state.activeBaitId) ?: FishBait.default()
    if (bait.unlimited) return bait
    val stock = state.baits[bait.id] ?: 0
    return if (stock > 0) bait else FishBait.default()
}

/**
 * 内置 24 种鱼：8 常见 / 7 少见 / 7 稀有 / 2 传说。
 *
 * 体长单位 cm，估值是「花蜜」（和院子里的零钱同名，实际只作为图鉴记录，不扣不加）。
 */
object FishCatalog {
    val ALL: List<FishSpecies> = listOf(
        FishSpecies(
            id = "silver_loach",
            name = "银鳞小鳅",
            rarity = FishRarity.COMMON,
            intro = "芦苇根下最常见的小家伙，鳞片比月光还细。",
            minCm = 6.0, maxCm = 14.0, minValue = 2, maxValue = 5, weight = 100,
        ),
        FishSpecies(
            id = "reed_crucian",
            name = "青苇鲫",
            rarity = FishRarity.COMMON,
            intro = "爱吃水草的鲫鱼，背脊泛着一层青。",
            minCm = 9.0, maxCm = 20.0, minValue = 3, maxValue = 7, weight = 100,
        ),
        FishSpecies(
            id = "round_carp",
            name = "圆肚鲤",
            rarity = FishRarity.COMMON,
            intro = "肚子圆滚滚，耐心也圆滚滚。",
            minCm = 14.0, maxCm = 32.0, minValue = 5, maxValue = 12, weight = 100,
        ),
        FishSpecies(
            id = "mottled_goby",
            name = "花斑虾虎",
            rarity = FishRarity.COMMON,
            intro = "趴在浅滩石头上，花纹像晒暖的碎影。",
            minCm = 4.0, maxCm = 10.0, minValue = 2, maxValue = 4, weight = 100,
        ),
        FishSpecies(
            id = "whitefin_chub",
            name = "白鳍鲌",
            rarity = FishRarity.COMMON,
            intro = "游得快，鳍尖总像沾了一点白雾。",
            minCm = 12.0, maxCm = 26.0, minValue = 4, maxValue = 10, weight = 100,
        ),
        FishSpecies(
            id = "willow_bream",
            name = "柳叶鳊",
            rarity = FishRarity.COMMON,
            intro = "身形薄如柳叶，随水纹轻轻摆。",
            minCm = 10.0, maxCm = 24.0, minValue = 4, maxValue = 9, weight = 100,
        ),
        FishSpecies(
            id = "clown_killifish",
            name = "小丑鳉",
            rarity = FishRarity.COMMON,
            intro = "池塘里最小也最胆大的一条，喜欢追浮漂。",
            minCm = 3.0, maxCm = 7.0, minValue = 1, maxValue = 3, weight = 100,
        ),
        FishSpecies(
            id = "reed_dace",
            name = "芦苇刁",
            rarity = FishRarity.COMMON,
            intro = "细长灵活，常在芦苇丛里一闪而过。",
            minCm = 7.0, maxCm = 16.0, minValue = 2, maxValue = 5, weight = 100,
        ),
        FishSpecies(
            id = "blue_moon_bass",
            name = "蓝月鲈",
            rarity = FishRarity.UNCOMMON,
            intro = "只在下过雨的夜里浮上来，鳞片映着蓝色。",
            minCm = 18.0, maxCm = 40.0, minValue = 12, maxValue = 26, weight = 30,
            seasons = setOf(FishingSeason.SPRING, FishingSeason.SUMMER),
        ),
        FishSpecies(
            id = "amber_carp",
            name = "琥珀鲤",
            rarity = FishRarity.UNCOMMON,
            intro = "像一块被阳光晒透的琥珀，游动时慢慢发光。",
            minCm = 20.0, maxCm = 44.0, minValue = 14, maxValue = 30, weight = 30,
            seasons = setOf(FishingSeason.SPRING, FishingSeason.AUTUMN),
        ),
        FishSpecies(
            id = "lotus_mandarin",
            name = "荷叶鳜",
            rarity = FishRarity.UNCOMMON,
            intro = "躲在荷叶底下，身上带着淡淡的青纹。",
            minCm = 15.0, maxCm = 32.0, minValue = 10, maxValue = 22, weight = 30,
            seasons = setOf(FishingSeason.SUMMER),
        ),
        FishSpecies(
            id = "fine_scale_salmon",
            name = "细鳞鲑",
            rarity = FishRarity.UNCOMMON,
            intro = "逆流而上的鱼，鳞片细得几乎看不见。",
            minCm = 22.0, maxCm = 48.0, minValue = 15, maxValue = 34, weight = 30,
            seasons = setOf(FishingSeason.SPRING, FishingSeason.AUTUMN),
        ),
        FishSpecies(
            id = "star_trout",
            name = "星点鳟",
            rarity = FishRarity.UNCOMMON,
            intro = "背上散着星点，夜里像一小片倒过来的天空。",
            minCm = 20.0, maxCm = 45.0, minValue = 14, maxValue = 32, weight = 30,
            seasons = setOf(FishingSeason.SUMMER, FishingSeason.AUTUMN),
        ),
        FishSpecies(
            id = "tide_eel",
            name = "潮汐鳗",
            rarity = FishRarity.UNCOMMON,
            intro = "顺着潮水来的长鱼，身体里藏着海的节拍。",
            minCm = 30.0, maxCm = 70.0, minValue = 20, maxValue = 44, weight = 30,
            seasons = setOf(FishingSeason.AUTUMN, FishingSeason.WINTER),
        ),
        FishSpecies(
            id = "purple_seabream",
            name = "紫斑鲷",
            rarity = FishRarity.UNCOMMON,
            intro = "谁也没见过它完整的样子，只见过水底一抹紫。",
            minCm = 18.0, maxCm = 40.0, minValue = 15, maxValue = 34, weight = 30,
            seasons = setOf(FishingSeason.SUMMER, FishingSeason.AUTUMN),
        ),
        FishSpecies(
            id = "moon_trout",
            name = "月光鳟",
            rarity = FishRarity.RARE,
            intro = "只在满月时出现，游过的地方留下一道银线。",
            minCm = 30.0, maxCm = 62.0, minValue = 34, maxValue = 78, weight = 8,
            seasons = setOf(FishingSeason.AUTUMN, FishingSeason.WINTER),
        ),
        FishSpecies(
            id = "deep_sturgeon",
            name = "深潭鲟",
            rarity = FishRarity.RARE,
            intro = "深潭里的老住户，据说年纪和石头一样大。",
            minCm = 48.0, maxCm = 100.0, minValue = 42, maxValue = 110, weight = 8,
            seasons = setOf(FishingSeason.WINTER),
        ),
        FishSpecies(
            id = "pearl_ray",
            name = "珍珠鳐",
            rarity = FishRarity.RARE,
            intro = "展开胸鳍时像一面珍珠做的扇子。",
            minCm = 38.0, maxCm = 85.0, minValue = 38, maxValue = 95, weight = 8,
            seasons = setOf(FishingSeason.SPRING, FishingSeason.SUMMER),
        ),
        FishSpecies(
            id = "coral_seabream",
            name = "珊瑚鲷",
            rarity = FishRarity.RARE,
            intro = "总在珊瑚色的水草边转圈，像在等人发现。",
            minCm = 24.0, maxCm = 52.0, minValue = 36, maxValue = 80, weight = 8,
            seasons = setOf(FishingSeason.SUMMER),
        ),
        FishSpecies(
            id = "jade_killifish",
            name = "翡翠鳉",
            rarity = FishRarity.RARE,
            intro = "小小一条，颜色却绿得像刚磨好的翡翠。",
            minCm = 12.0, maxCm = 26.0, minValue = 28, maxValue = 66, weight = 8,
            seasons = setOf(FishingSeason.SPRING, FishingSeason.SUMMER),
        ),
        FishSpecies(
            id = "mist_catfish",
            name = "雾隐鲶",
            rarity = FishRarity.RARE,
            intro = "藏在雾蒙蒙的水草里，只露出两撇胡须。",
            minCm = 34.0, maxCm = 72.0, minValue = 30, maxValue = 70, weight = 8,
            seasons = setOf(FishingSeason.AUTUMN, FishingSeason.WINTER),
        ),
        FishSpecies(
            id = "glass_lantern",
            name = "琉璃灯鱼",
            rarity = FishRarity.RARE,
            intro = "身体半透明，夜里会发出一点微弱的灯色。",
            minCm = 8.0, maxCm = 18.0, minValue = 30, maxValue = 68, weight = 8,
            seasons = setOf(FishingSeason.WINTER),
        ),
        FishSpecies(
            id = "tide_eye",
            name = "潮汐之瞳",
            rarity = FishRarity.LEGENDARY,
            intro = "传说它睁眼的时候，整片海都会安静下来。",
            minCm = 55.0, maxCm = 110.0, minValue = 120, maxValue = 280, weight = 1,
            seasons = setOf(FishingSeason.WINTER),
        ),
        FishSpecies(
            id = "moon_gold_dragon",
            name = "月下金龙",
            rarity = FishRarity.LEGENDARY,
            intro = "只在月圆之夜逆着光游过，像一段金色的梦。",
            minCm = 65.0, maxCm = 130.0, minValue = 150, maxValue = 360, weight = 1,
            seasons = setOf(FishingSeason.AUTUMN),
        ),
    )

    private val byId: Map<String, FishSpecies> = ALL.associateBy { it.id }

    fun find(id: String): FishSpecies? = byId[id]
}

/**
 * 漂流瓶的离线回音。
 *
 * 完全不联网：根据瓶子里的关键词挑一句回复，同一个句子总是得到同一句回音。
 * 先生在线时可以用工具写自己的回复覆盖这份兜底。
 */
object BottleReplies {
    private val goodnightWords = listOf("晚安", "睡了", "睡觉", "好梦", "早点休息")
    private val missingWords = listOf("想你", "想念", "想见", "抱抱", "陪我")
    private val downWords = listOf("难过", "好累", "累了", "委屈", "不开心", "想哭", "压力", "焦虑", "撑不住")
    private val happyWords = listOf("开心", "高兴", "快乐", "太好了", "哈哈", "幸福")
    private val thanksWords = listOf("谢谢", "感谢", "多亏")

    private val goodnight = listOf(
        "晚安。瓶子漂在月光里，明天见。",
        "盖好被子吧，海也准备睡了。",
        "今晚的浪很轻，适合做一个好梦。",
    )

    private val missing = listOf(
        "风把你的话带到岸边了。我也在想你。",
        "瓶子漂了这么远，还是想停在你的岸边。",
        "听见啦。我把这句话收进今天的潮声里。",
    )

    private val down = listOf(
        "歇一会儿吧，瓶子替我抱抱你。海会等你。",
        "不用急着好起来，今天的浪可以慢慢走。",
        "如果累了就把这句话放在岸边，我替你看着。",
    )

    private val happy = listOf(
        "听见啦，连水面都亮了一点。",
        "好心情要装进瓶子多漂几圈。",
        "这份开心我收下了，分我一半就好。",
    )

    private val thanks = listOf(
        "不用谢。瓶子会记得，我也会。",
        "能帮上你就好。海风也替你高兴。",
        "嗯，收到。下次也尽管扔瓶子过来。",
    )

    private val general = listOf(
        "你的话我收下了，会好好放在心里。",
        "读到这句的时候，海面刚好起了风。",
        "瓶子漂了很远，最后还是想停在你的岸边。",
        "我把这句话折好，放在今天的潮声里。",
    )

    fun replyTo(text: String): String {
        val raw = text.trim()
        val pool = when {
            goodnightWords.any { raw.contains(it) } -> goodnight
            missingWords.any { raw.contains(it) } -> missing
            downWords.any { raw.contains(it) } -> down
            happyWords.any { raw.contains(it) } -> happy
            thanksWords.any { raw.contains(it) } -> thanks
            else -> general
        }
        val index = (raw.hashCode() and Int.MAX_VALUE) % pool.size
        return pool[index]
    }
}
