package me.rerere.rikkahub.data.astro

import java.time.LocalDate

/**
 * 本地确定性运势模板：同一天、同一星座（空串=通用）永远得到同一份结果，
 * 换天自动换一份；不联网、不依赖模型。模型失败时用它兜底。
 */
object AstroFortuneGenerator {
    private val oneLiners = listOf(
        "今天适合把节奏放慢一点，把注意力留给真正重要的人和事。",
        "小小的一步也算前进，今天不必急着证明什么。",
        "好心情会从一件很小的事开始，记得留意它。",
        "有些答案会在安静下来之后自己出现。",
        "今天说出口的温柔话，会比平时更容易被接住。",
        "把想做的事拆小一点，今天就能轻松开始。",
        "今天的运气藏在「先说一声谢谢」里。",
        "别急着把一天排满，留点空白给自己。",
        "今天的你比想象中更有余裕，慢一点也没关系。",
        "适合整理一点点，也适合原谅自己一点点。",
        "想不通的事先放一放，明天再看会简单一些。",
        "今天会遇到一点小确幸，记得把它记下来。",
    )

    private val overall = listOf(
        "整体状态平稳，按自己的节奏来就好。",
        "今天适合做减法，把不重要的先放一边。",
        "精力分布得比较均匀，记得给自己留一点休息。",
        "容易在小事上找到满足感，保持平常心。",
        "适合把拖了很久的一件小事收个尾。",
        "今天人际氛围不错，主动打个招呼会有回应。",
        "可能有些计划外的变化，顺势调整就好。",
        "心里有方向，慢一点走也是在靠近。",
    )

    private val love = listOf(
        "感情里多一点耐心，对方会感受到。",
        "适合说一句平时不好意思说的软话。",
        "别把猜测当成答案，有疑问就直接问。",
        "一个人待着也很好，先把心情照顾舒服。",
        "今天适合分享一件小事，会让距离近一点。",
        "保持真诚就好，不用刻意讨好。",
        "情绪来得快去得也快，先照顾自己再谈其他。",
        "给彼此一点空间，反而更容易靠近。",
    )

    private val work = listOf(
        "先把最重要的一件事做完，后面会顺很多。",
        "适合整理资料、写计划，思路会比较清楚。",
        "遇到卡住的地方，问问身边的人会更快。",
        "今天不适合硬撑，分阶段完成更稳。",
        "小心细节上的疏漏，发出去前再看一遍。",
        "灵感来的时候先记下来，晚点再展开。",
        "多确认一次要求，能省掉后面的返工。",
        "完成比完美重要，先交一版再说。",
    )

    private val money = listOf(
        "今天适合记一笔账，看清楚钱花去了哪里。",
        "小额支出容易不知不觉，买之前先想一想。",
        "不急用的东西先放进愿望清单，过两天再决定。",
        "今天适合检查一下订阅和自动续费。",
        "别人说的「稳赚」别急着信，按自己的节奏来。",
        "适合给自己留一小笔备用金。",
        "花在让自己开心的小事上，可以稍微大方一点。",
        "做决定前多等一晚，会更清楚自己要什么。",
    )

    private val health = listOf(
        "记得多喝几口水，别等渴了才想起。",
        "今天适合早点睡，把手机放远一点。",
        "久坐之后起来走一走，肩颈会舒服很多。",
        "饮食清淡一点，身体会轻松一些。",
        "晒一会儿太阳，心情会跟着亮起来。",
        "别把日程排得太满，给自己留一个喘气的空档。",
        "今天适合做点轻运动，散步也算。",
        "身体的小信号别忽略，累了就歇一歇。",
    )

    private val colors = listOf(
        "珊瑚橙", "雾霾蓝", "抹茶绿", "藕荷紫", "暖沙金", "松石青",
        "樱花粉", "燕麦米", "月光银", "墨蓝", "落日红", "云朵白",
    )

    private val items = listOf(
        "一杯热茶", "便利贴", "耳机", "香薰蜡烛", "小盆栽", "薄荷糖",
        "帆布袋", "旧照片", "手写便签", "围巾", "雨伞", "一本小册子",
    )

    private val dimensionNames = listOf("整体运势", "感情", "事业/学业", "财运", "健康")

    private val pools = listOf(overall, love, work, money, health)

    /**
     * 生成某天、某星座的本地运势。
     * @param zodiacId 生效的星座 id；空串表示通用（还没设置生日/星座）
     */
    fun local(date: LocalDate, zodiacId: String): AstroFortune {
        val rng = DeterministicRng(seedOf("astro|$date|$zodiacId"))
        val dimensions = dimensionNames.mapIndexed { index, name ->
            val pool = pools[index]
            AstroDimension(
                name = name,
                score = 2 + rng.nextInt(4), // 2..5 颗星，避免一上来全是 1 星
                text = pool[rng.nextInt(pool.size)],
            )
        }
        return AstroFortune(
            date = date.toString(),
            zodiacId = zodiacId,
            oneLiner = oneLiners[rng.nextInt(oneLiners.size)],
            dimensions = dimensions,
            luckyColor = colors[rng.nextInt(colors.size)],
            luckyNumber = 1 + rng.nextInt(99),
            luckyItem = items[rng.nextInt(items.size)],
            source = AstroFortune.SOURCE_LOCAL,
            generatedAt = System.currentTimeMillis(),
        )
    }

    /** FNV-1a 64 位散列：纯算术，跨设备结果一致。 */
    private fun seedOf(text: String): Long {
        var hash = -3750763034362895579L // 0xcbf29ce484222325 的有符号形式
        for (ch in text) {
            hash = hash xor ch.code.toLong()
            hash *= 1099511628211L
        }
        return hash
    }
}

/**
 * 固定的 64 位线性同余序列，只用来按种子挑模板，不用于安全用途。
 * 同一个种子在任何设备上都产生同一串数。
 */
private class DeterministicRng(seed: Long) {
    private var state: Long = if (seed == 0L) -7046029254386353131L else seed

    fun nextInt(bound: Int): Int {
        if (bound <= 0) return 0
        state = state * 6364136223846793005L + 1442695040888963407L
        val x = (state ushr 32).toInt() and 0x7fffffff
        return x % bound
    }
}
