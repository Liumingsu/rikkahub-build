package me.rerere.rikkahub.data.homestead

import android.content.Context
import android.util.Log
import java.io.File
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore

/**
 * 一道菜。
 *
 * 字段特意精简：只有名字、食材、步骤和几个筛选用标签，一条约 800 字节，
 * 372 道一共约 300 KB，放在 assets 里随包装走，找菜不需要联网。
 *
 * 步骤是纯文本（不含 markdown），行宽在生成时就压到 80 字以内，手机上不用横向滚。
 */
@Serializable
data class KitchenRecipe(
    /** 稳定 id，由源文件路径算出，跨版本不会变 */
    val id: String = "",
    /** 菜名，如「西红柿炒鸡蛋」 */
    val name: String = "",
    /** 分类，如「荤菜」「素菜」「汤」 */
    val category: String = "",
    /** 筛选标签：分类 + 做法（炒/炖/蒸…）+「快手」 */
    val tags: List<String> = emptyList(),
    /** 大约要做多久，拿不到就是 null */
    val minutes: Int? = null,
    /** 难度星数，1～5，拿不到就是 null */
    val level: Int? = null,
    /** 要准备的食材（不含锅碗瓢盆这类工具） */
    val ingredients: List<String> = emptyList(),
    /** 做法步骤，按顺序 */
    val steps: List<String> = emptyList(),
)

/**
 * 整本食谱库，对应 `assets/kitchen/recipes.json` 的根。
 *
 * [schema] 留给以后改字段用：读到不认识的字段会忽略，读到缺的字段用默认值，
 * 所以旧版本 App 遇到新 JSON 也不会崩。
 */
@Serializable
data class KitchenBook(
    val schema: Int = 1,
    /** 数据来源与版本，显示在食谱库底部，方便追溯 */
    val source: String = "",
    /** 许可证，必须显示出来（HowToCook 是 Unlicense，公共领域） */
    val license: String = "",
    /** 生成时的菜数，只用来对账 */
    val count: Int = 0,
    val recipes: List<KitchenRecipe> = emptyList(),
)

/** 冰箱（食材清单）的存档。刻意只存名字列表：不记谁买的、不记什么时候买的、不记做过几次。 */
@Serializable
private data class PantryFile(
    val items: List<String> = emptyList(),
)

/**
 * 一次「按现有食材能做什么」的匹配结果。
 *
 * [matched] 和 [total] 只数**食材**，调味料（盐、油、酱油…）两边都不算，
 * 否则「有盐有油」就能匹配整本食谱。
 */
data class KitchenHit(
    val recipe: KitchenRecipe,
    val matched: Int,
    val total: Int,
    /** 还差哪几样（已归一到俗称，比如「番茄」会显示成「西红柿」） */
    val missing: List<String>,
) {
    /** 食材齐了 */
    val complete: Boolean get() = missing.isEmpty()
}

/**
 * 小厨房的本地存档与匹配规则：冰箱清单 + 食谱库读取 + 今天做什么。
 *
 * 三条自我约束（家园原则）：
 * 1. 不记账——不记谁做的、不做次数统计，冰箱清单就只有一串名字；
 * 2. 尽量不联网——食谱在 assets 里，匹配纯本地规则，没 key 也能用；
 * 3. 写盘先备份再原子替换，读坏了退回空冰箱，不让存档把页面拖崩。
 *
 * 存档位置：`filesDir/homestead/kitchen.json`，和家园的 `state.json` 同一个目录，
 * 但**分文件**——小厨房写坏不会连累种花养鱼的进度。
 */
object KitchenStore {

    private const val DIR = "homestead"
    private const val FILE = "kitchen.json"
    private const val TAG = "KitchenStore"

    /** 食谱库在 assets 里的位置 */
    const val RECIPE_ASSET = "kitchen/recipes.json"

    /** 冰箱最多放多少样，防止列表无限长 */
    const val MAX_ITEMS = 40

    /** 一样食材最多几个字，太长的多半是一整句话 */
    const val MAX_NAME_CHARS = 12

    /** 已选食材最多显示几条在先生的话里 */
    private const val ADVICE_SHOW = 4

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var bookCache: KitchenBook? = null

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "kitchen/state.json")

    // ---------------- 食谱库（assets，只读，进程内缓存一次） ----------------

    /**
     * 读食谱库。失败（asset 丢了、JSON 坏了）返回空库并打日志，页面自己走空态，
     * 不抛异常——厨房打不开不该把家园一起带崩。
     */
    fun book(context: Context,
        assistantId: Uuid): KitchenBook {
        bookCache?.let { return it }
        val loaded = runCatching {
            context.applicationContext.assets.open(RECIPE_ASSET).bufferedReader(Charsets.UTF_8)
                .use { json.decodeFromString<KitchenBook>(it.readText()) }
        }.onFailure { Log.w(TAG, "食谱库读取失败：$RECIPE_ASSET", it) }
            .getOrDefault(KitchenBook())
        bookCache = loaded
        return loaded
    }

    // ---------------- 冰箱（存档） ----------------

    /** 冰箱里现在有什么，按添加顺序。读坏了就当空冰箱。 */
    fun items(context: Context,
        assistantId: Uuid): List<String> {
        val f = file(context, assistantId)
        if (!f.isFile) return emptyList()
        val parsed = runCatching {
            json.decodeFromString<PantryFile>(f.readText())
        }.onFailure { Log.w(TAG, "冰箱存档读取失败，按空冰箱处理", it) }
            .getOrNull() ?: return emptyList()
        return parsed.items.filter { it.isNotBlank() }.take(MAX_ITEMS)
    }

    /**
     * 添一样食材，返回添加后的清单。
     *
     * 会先去空格、掐长度、按 [canon] 去重（「番茄」和「西红柿」只留先加的那个），
     * 满了 [MAX_ITEMS] 就不再收。
     */
    fun add(context: Context,
        assistantId: Uuid, raw: String): List<String> {
        val name = clean(raw)
        if (name.isEmpty()) return items(context, assistantId)
        val current = items(context, assistantId).toMutableList()
        val key = canon(name)
        if (current.any { canon(it) == key }) return current
        if (current.size >= MAX_ITEMS) return current
        current.add(name)
        save(context, assistantId, current)
        return current
    }

    /** 拿走一样（按 [canon] 比，所以「番茄」也能删掉「西红柿」），返回删除后的清单。 */
    fun remove(context: Context,
        assistantId: Uuid, name: String): List<String> {
        val key = canon(clean(name))
        if (key.isEmpty()) return items(context, assistantId)
        val left = items(context, assistantId).filterNot { canon(it) == key }
        if (left.size == items(context, assistantId).size) return left
        save(context, assistantId, left)
        return left
    }

    /** 清空冰箱（空态要能自己走出来）。 */
    fun clear(context: Context,
        assistantId: Uuid): List<String> {
        save(context, assistantId, emptyList())
        return emptyList()
    }

    private fun save(context: Context,
        assistantId: Uuid, items: List<String>) {
        val f = file(context, assistantId)
        val text = json.encodeToString(PantryFile(items = items.take(MAX_ITEMS)))
        runCatching { writeTextAtomic(f, text) }
            .onFailure { Log.w(TAG, "冰箱存档写入失败：${f.absolutePath}", it) }
    }

    /** 先写 .tmp 再换名，写一半断电也不会留下半截 JSON。 */
    private fun writeTextAtomic(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            // 有些文件系统不允许覆盖式 rename，退回直接写（内容已经完整在内存里）
            runCatching { tmp.delete() }
            target.writeText(text)
        }
    }

    // ---------------- 名称归一：同一个东西的不同叫法 ----------------

    /**
     * 归一表。每组第一个是「正名」，其余是常见叫法。
     *
     * 只用来判断「是不是同一个东西」，**不改用户写的字**：冰箱里写「番茄」就还显示「番茄」，
     * 只是匹配食谱时和「西红柿」算同一样。
     */
    private val GROUPS: List<List<String>> = listOf(
        listOf("西红柿", "番茄"),
        listOf("土豆", "马铃薯", "洋芋"),
        listOf("鸡蛋", "鸡子"),
        listOf("猪肉", "五花肉", "里脊", "肉末"),
        listOf("牛肉", "牛腩", "肥牛"),
        listOf("鸡肉", "鸡胸肉", "鸡腿"),
        listOf("虾", "虾仁", "基围虾"),
        listOf("蟹", "螃蟹", "大闸蟹", "青蟹"),
        listOf("葱", "小葱", "大葱", "香葱", "葱花"),
        listOf("蒜", "大蒜", "蒜瓣"),
        listOf("姜", "生姜", "姜末"),
        listOf("青菜", "油菜", "小白菜", "上海青", "菜心", "生菜"),
        listOf("面条", "挂面", "拉面", "手擀面", "面"),
        listOf("米饭", "大米", "熟米饭", "冷饭", "剩饭", "白饭", "隔夜饭"),
        listOf("豆腐", "嫩豆腐", "老豆腐"),
        listOf("蘑菇", "香菇", "口蘑", "平菇", "金针菇"),
        listOf("辣椒", "青椒", "红椒", "干辣椒", "小米辣"),
        listOf("酱油", "生抽", "老抽"),
        listOf("白糖", "糖", "白砂糖", "冰糖"),
        listOf("生粉", "淀粉", "玉米淀粉"),
        listOf("食用油", "油", "花生油", "玉米油", "菜籽油", "香油"),
        listOf("盐", "食盐"),
    )

    /**
     * 调味料。它们不参与「凑齐几样」的计算，但有也不扣分。
     *
     * 这里的名字是「用户可能写的样子」，判断前会再走一遍 [canon]，
     * 所以写「香葱」也会被认成葱（算调味）。
     */
    private val STAPLES: Set<String> = setOf(
        "盐", "糖", "白糖", "冰糖", "食用油", "油", "酱油", "生抽", "老抽", "醋", "料酒",
        "蚝油", "生粉", "淀粉", "胡椒粉", "胡椒", "花椒", "八角", "桂皮", "香叶", "干辣椒",
        "辣椒面", "辣椒粉", "孜然", "五香粉", "十三香", "鸡精", "味精", "香油", "豆瓣酱",
        "甜面酱", "番茄酱", "黄豆酱", "葱", "姜", "蒜", "香菜", "芝麻", "白芝麻", "清水",
        "开水", "温水", "水", "啤酒", "白酒", "米醋", "陈醋", "蜂蜜", "小苏打", "泡打粉",
    )

    private val STAPLE_CANON: Set<String> = STAPLES.map { canon(it) }.toSet()

    /** 去空格、掐掉空白项、限长。 */
    private fun clean(raw: String): String {
        val t = raw.trim().replace("　", " ").replace(Regex("\\s+"), "")
        if (t.isEmpty()) return ""
        return if (t.length > MAX_NAME_CHARS) t.substring(0, MAX_NAME_CHARS) else t
    }

    /**
     * 把一个名字折算成它那一组的正名；不在任何组里就原样返回。
     *
     * 规则：名字里包含某个别名、或者某个别名包含这个名字，就算同一组。
     * 只比长度 >= 2 的别名，避免「蛋」这种单字把「蛋糕」也拽到鸡蛋那组。
     */
    fun canon(raw: String): String {
        val name = raw.trim()
        if (name.isEmpty()) return ""
        for (group in GROUPS) {
            for (member in group) {
                if (member.length < 2) continue
                if (name.contains(member) || member.contains(name)) return group[0]
            }
        }
        return name
    }

    /** 是不是调味料/水这类「不算一样菜」的东西。 */
    fun isStaple(name: String): Boolean = canon(name) in STAPLE_CANON

    /**
     * 冰箱里有没有这样食材。
     *
     * 先比正名，再允许「长度 >= 2 的互相包含」（「里脊肉」和「里脊」算同一样），
     * 单字不做包含判断，否则「肉」会匹配到「牛肉」。
     */
    fun covers(pantryItem: String, ingredient: String): Boolean {
        val a = canon(pantryItem)
        val b = canon(ingredient)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        return a.length >= 2 && b.length >= 2 && (b.contains(a) || a.contains(b))
    }

    /** 一道菜在现有食材下凑得怎么样。 */
    fun hitOf(recipe: KitchenRecipe, pantry: List<String>): KitchenHit {
        val need = recipe.ingredients
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isStaple(it) }
            .distinctBy { canon(it) }
        if (need.isEmpty()) return KitchenHit(recipe, 0, 0, emptyList())
        val missing = need.filterNot { ing -> pantry.any { covers(it, ing) } }
        return KitchenHit(
            recipe = recipe,
            matched = need.size - missing.size,
            total = need.size,
            missing = missing.map { canon(it) },
        )
    }

    /**
     * 「按现有食材能做什么」：至少凑到 2 样、且最多只差 3 样的菜。
     *
     * 排序：差得少的在前；差得一样多时，凑齐比例高的在前；再按名字，
     * 保证同样的冰箱每次给的是同一个顺序（不跳动）。
     */
    fun hits(book: KitchenBook, pantry: List<String>, limit: Int = 8): List<KitchenHit> {
        if (pantry.isEmpty() || book.recipes.isEmpty()) return emptyList()
        return book.recipes.asSequence()
            .map { hitOf(it, pantry) }
            .filter { it.total > 0 && it.matched >= 2 && it.missing.size <= 3 }
            .sortedWith(
                compareBy(
                    { it.missing.size },
                    { -(it.matched.toDouble() / it.total.toDouble()) },
                    { it.recipe.name },
                ),
            )
            .take(limit)
            .toList()
    }

    /**
     * 今天做什么：从能做的菜里按日期挑一道，同一天反复进来是同一道。
     *
     * 带上冰箱内容一起算，所以改了冰箱会换菜；没有菜可做返回 null。
     */
    fun today(book: KitchenBook, pantry: List<String>, date: LocalDate = LocalDate.now()): KitchenHit? {
        val list = hits(book, pantry, limit = 8)
        if (list.isEmpty()) return null
        val seed = date.toEpochDay() + pantry.joinToString(",").hashCode().toLong()
        val index = Math.floorMod(seed, list.size.toLong()).toInt()
        return list[index]
    }

    /**
     * 先生说的话。
     *
     * 全部是本地拼的句子，不调模型——没网、没 key 也能有回应。
     * 想接模型的话，只要替换这一个函数（入参已经有冰箱、结果和日期），页面不用动。
     */
    fun advice(pantry: List<String>, hit: KitchenHit?): String {
        if (pantry.isEmpty()) {
            return "冰箱还空着。先随便添几样东西吧，有食材我才能帮你搭。"
        }
        val have = pantry.take(ADVICE_SHOW).joinToString("、")
        val more = if (pantry.size > ADVICE_SHOW) " 这些" else ""
        if (hit == null) {
            return "冰箱里有$have$more。我翻了翻食谱，暂时没找到能凑齐的，要不去食谱里翻翻？"
        }
        val ready = if (hit.complete) {
            "食材都齐了，"
        } else {
            "还差${hit.missing.joinToString("、")}，"
        }
        val time = hit.recipe.minutes?.let { "大概 $it 分钟就能吃上。" } ?: "做起来不麻烦。"
        return "冰箱里有$have$more。今天做「${hit.recipe.name}」吧——$ready$time"
    }
}
