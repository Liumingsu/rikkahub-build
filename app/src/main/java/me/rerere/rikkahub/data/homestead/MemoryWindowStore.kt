package me.rerere.rikkahub.data.homestead

import java.util.Calendar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.data.archive.ArchiveEntry

/**
 * 记忆窗：把往昔放进「房」，再把一栋房按月份切成几扇「窗」。
 *
 * 这里只算两样东西：每条记忆归哪扇窗（纯函数，同一条永远落在同一扇窗），
 * 以及每扇窗留不超过 5 条抽样。全量正文不往外给，页面只拿到统计和抽样。
 *
 * 被想起的时候（archive_search 命中）调 lit 或 litIds，窗会亮十几秒再回落到
 * 原来的亮度。亮的记录只放在内存里：不写盘、不记次数、不记是谁点开的。
 */
data class MemorySample(
    val entryId: String,
    val at: Long,
    val who: String,
    val text: String,
)

/** 一扇窗：同一个主题、同一个月份的回忆聚在这里。 */
data class MemoryWindow(
    val id: String,
    val name: String,
    val count: Int,
    val fromAt: Long,
    val toAt: Long,
    val samples: List<MemorySample>,
)

/** 一栋房：一个主题。 */
data class MemoryHouse(
    val id: String,
    val name: String,
    val count: Int,
    val windows: List<MemoryWindow>,
    val hiddenWindows: Int,
)

/** 整座镇子的统计：页面只要这一份，别把全量条目搬进 Compose。 */
data class MemoryTown(
    val total: Int,
    val houses: List<MemoryHouse>,
    val windowCount: Int,
    val shownWindows: Int,
    val newestAt: Long,
    val oldestAt: Long,
    val builtAt: Long,
) {
    companion object {
        /** 空镇子：往昔还没有记忆时用它，页面据此显示空态。 */
        fun empty(now: Long = System.currentTimeMillis()): MemoryTown = MemoryTown(
            total = 0,
            houses = emptyList(),
            windowCount = 0,
            shownWindows = 0,
            newestAt = 0L,
            oldestAt = 0L,
            builtAt = now,
        )
    }
}

/** 一次「被想起」：记下是哪条记忆、什么时候被想起来的。 */
data class MemoryLitMark(
    val entryId: String,
    val textKey: String,
    val at: Long,
)

/** 主题词表：命中越多、词越长，越算这个主题。 */
data class MemoryTopic(
    val key: String,
    val name: String,
    val words: List<String>,
)

object MemoryWindowStore {
    /** 被想起后亮多久。 */
    const val LIGHT_MS: Long = 12_000L

    /** 每扇窗最多留几条抽样。 */
    const val SAMPLE_PER_WINDOW: Int = 5

    /** 每栋房最多画几扇窗，更早的窗只报个数。 */
    const val MAX_WINDOWS_PER_HOUSE: Int = 6

    /** 亮着的记录最多留几条，只防内存涨。 */
    private const val MAX_MARKS: Int = 24

    /** 超过这个时间的亮记录直接扔掉。 */
    private const val MARK_TTL_MS: Long = 6L * 60L * 1000L

    /** 文本对号用的前缀长度，够区分同一批搜索结果里的不同句子。 */
    private const val TEXT_KEY_LEN: Int = 14

    /** 抽样里一条最多留多少字。 */
    private const val SAMPLE_CHARS: Int = 48

    private const val MISC_KEY: String = "misc"
    private const val MISC_NAME: String = "别处"

    /**
     * 主题词表。只放两字以上的词：单字太容易误伤，宁可落进「别处」。
     */
    private val TOPICS: List<MemoryTopic> = listOf(
        MemoryTopic(
            key = "home",
            name = "家",
            words = listOf(
                "家里", "回家", "妈妈", "爸爸", "奶奶", "姥姥", "爷爷", "老家",
                "厨房", "房间", "客厅", "搬家", "房租",
            ),
        ),
        MemoryTopic(
            key = "sea",
            name = "海",
            words = listOf(
                "海边", "大海", "海浪", "潮水", "沙滩", "游泳", "看海", "海风",
                "码头", "渔船", "贝壳",
            ),
        ),
        MemoryTopic(
            key = "meal",
            name = "吃饭",
            words = listOf(
                "吃饭", "好吃", "做饭", "外卖", "咖啡", "奶茶", "蛋糕", "早饭",
                "晚饭", "中午", "宵夜", "肚子饿",
            ),
        ),
        MemoryTopic(
            key = "work",
            name = "干活",
            words = listOf(
                "工作", "上班", "下班", "加班", "老板", "同事", "项目", "代码",
                "论文", "考试", "面试", "辞职", "开会", "作业",
            ),
        ),
        MemoryTopic(
            key = "ache",
            name = "难受",
            words = listOf(
                "难受", "头疼", "睡不着", "失眠", "焦虑", "害怕", "医院",
                "吃药", "哭了", "很累", "累了", "难过", "委屈",
            ),
        ),
        MemoryTopic(
            key = "joy",
            name = "高兴",
            words = listOf(
                "开心", "高兴", "好笑", "可爱", "喜欢你", "想你", "谢谢你",
                "太好", "幸福", "惊喜", "温柔",
            ),
        ),
        MemoryTopic(
            key = "trip",
            name = "出门",
            words = listOf(
                "出门", "火车", "高铁", "机场", "酒店", "下雨", "下雪", "刮风",
                "路上", "山顶", "旅行", "散步", "地铁",
            ),
        ),
    )

    private val NOISE: CharArray = charArrayOf(
        '，', '。', '？', '！', '、', '：', '；', '“', '”', '‘', '’',
        '（', '）', '《', '》', '…', '—', '·', ',', '.', '?', '!', ':', ';',
        '"', '\'', '(', ')', '[', ']', '-', '_', '/', '\\', '|', '~', '`',
    )

    private val lock = Any()

    private val _marks = MutableStateFlow<List<MemoryLitMark>>(emptyList())

    /** 最近被想起来的记录，页面 collect 它来点亮窗。 */
    val marks: StateFlow<List<MemoryLitMark>> = _marks.asStateFlow()

    // ------------------------------------------------------------------
    // 归类：纯函数，同一条记忆每次都落在同一扇窗
    // ------------------------------------------------------------------

    /** 一条正文属于哪个主题；一个词都没命中就是「别处」。 */
    fun houseKeyOf(text: String): String {
        if (text.isEmpty()) return MISC_KEY
        var bestKey = MISC_KEY
        var bestScore = 0
        for (topic in TOPICS) {
            var score = 0
            for (word in topic.words) {
                if (word.isNotEmpty() && text.contains(word)) score += word.length
            }
            if (score > bestScore) {
                bestScore = score
                bestKey = topic.key
            }
        }
        return bestKey
    }

    /** 主题 key 变成给人看的房名。 */
    fun houseNameOf(key: String): String {
        for (topic in TOPICS) {
            if (topic.key == key) return topic.name
        }
        return MISC_NAME
    }

    /** 一条记忆的月份桶，比如 2025-08。 */
    fun bucketKeyOf(at: Long): String {
        if (at <= 0L) return "0000-00"
        val cal = Calendar.getInstance()
        cal.timeInMillis = at
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        return "$year-${pad2(month)}"
    }

    /** 窗的名字：今年的只写月份，往年的带上年份。 */
    fun windowNameOf(bucketKey: String, now: Long = System.currentTimeMillis()): String {
        val parts = bucketKey.split('-')
        if (parts.size != 2) return bucketKey
        val year = parts[0].toIntOrNull() ?: return bucketKey
        val month = parts[1].toIntOrNull() ?: return bucketKey
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        return if (year == cal.get(Calendar.YEAR)) "${month}月" else "${year}年${month}月"
    }

    /** 组合键：房 + 月份。 */
    fun windowIdOf(houseKey: String, bucketKey: String): String = "w|$houseKey|$bucketKey"

    /** 一条记忆落在哪扇窗。 */
    fun windowIdOf(entry: ArchiveEntry): String =
        windowIdOf(houseKeyOf(entry.text), bucketKeyOf(entry.at))

    /**
     * 把全量条目聚成镇子。
     *
     * 一次线性扫描，只留每扇窗的计数和最上面 5 条抽样，所以 1.7 万条也只出来
     * 几十扇窗、每扇窗 5 条字。
     */
    fun buildTown(
        entries: List<ArchiveEntry>,
        now: Long = System.currentTimeMillis(),
    ): MemoryTown {
        if (entries.isEmpty()) return MemoryTown.empty(now)

        var newestAt = 0L
        var oldestAt = Long.MAX_VALUE
        val byHouse = HashMap<String, MutableMap<String, WindowAcc>>()

        for (entry in entries) {
            if (entry.at > 0L) {
                if (entry.at > newestAt) newestAt = entry.at
                if (entry.at < oldestAt) oldestAt = entry.at
            }
            val houseKey = houseKeyOf(entry.text)
            val bucketKey = bucketKeyOf(entry.at)
            val buckets = byHouse.getOrPut(houseKey) { HashMap() }
            val acc = buckets.getOrPut(bucketKey) {
                WindowAcc(windowIdOf(houseKey, bucketKey), windowNameOf(bucketKey, now))
            }
            acc.add(sampleOf(entry))
        }

        if (oldestAt == Long.MAX_VALUE) oldestAt = 0L

        val houses = ArrayList<MemoryHouse>(byHouse.size)
        var windowCount = 0
        var shownWindows = 0
        for ((houseKey, buckets) in byHouse) {
            var total = 0
            val all = ArrayList<MemoryWindow>(buckets.size)
            for (acc in buckets.values) {
                total += acc.count
                all.add(acc.toWindow())
            }
            windowCount += all.size
            all.sortByDescending { it.toAt }
            val shown = if (all.size > MAX_WINDOWS_PER_HOUSE) {
                ArrayList(all.subList(0, MAX_WINDOWS_PER_HOUSE))
            } else {
                all
            }
            shownWindows += shown.size
            houses.add(
                MemoryHouse(
                    id = houseKey,
                    name = houseNameOf(houseKey),
                    count = total,
                    windows = shown,
                    hiddenWindows = all.size - shown.size,
                )
            )
        }

        houses.sortWith(
            compareByDescending<MemoryHouse> { it.count }
                .thenBy { if (it.id == MISC_KEY) 1 else 0 }
        )

        return MemoryTown(
            total = entries.size,
            houses = houses,
            windowCount = windowCount,
            shownWindows = shownWindows,
            newestAt = newestAt,
            oldestAt = oldestAt,
            builtAt = now,
        )
    }

    // ------------------------------------------------------------------
    // 被想起：亮一会儿，然后回落
    // ------------------------------------------------------------------

    /**
     * 记一次「被想起」。传进来的是记忆正文（或整段 archive_search 输出）。
     *
     * 整段输出会按行拆开，只认以「- 」开头、带 [她] 或 [先生] 的那种行；
     * 不是工具输出的话，就当一句正文用一个前缀去对号。
     *
     * @return 这次记下了几条
     */
    fun lit(text: String): Int {
        if (text.isBlank()) return 0
        val now = System.currentTimeMillis()
        val marks = ArrayList<MemoryLitMark>()
        for (raw in text.split('\n')) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val body = bodyOfToolLine(line) ?: continue
            val key = textKey(body)
            if (key.isNotEmpty()) marks.add(MemoryLitMark("", key, now))
        }
        if (marks.isEmpty()) {
            val key = textKey(text)
            if (key.isNotEmpty()) marks.add(MemoryLitMark("", key, now))
        }
        push(marks)
        return marks.size
    }

    /**
     * 记一次「被想起」，这次带的是记忆 id（归档条目自己带 id 时用这条，
     * 比正文对号准）。
     *
     * @return 这次记下了几条
     */
    fun litIds(ids: Collection<String>): Int {
        val now = System.currentTimeMillis()
        val marks = ArrayList<MemoryLitMark>(ids.size)
        for (id in ids) {
            if (id.isNotBlank()) marks.add(MemoryLitMark(id, "", now))
        }
        push(marks)
        return marks.size
    }

    /** 把亮着的记录清掉（只影响内存里的亮度，不动往昔）。 */
    fun clear() {
        synchronized(lock) { _marks.value = emptyList() }
    }

    /**
     * 把还亮着的记忆落到具体几扇窗上。
     *
     * 返回「窗 id 到 已经亮了多久」，页面按这个算亮度：越接近 LIGHT_MS 越暗。
     * 只扫一遍条目，命中的条目才去归窗，1.7 万条也就几毫秒。
     */
    fun resolveLitWindows(
        town: MemoryTown,
        entries: List<ArchiveEntry>,
        now: Long = System.currentTimeMillis(),
    ): Map<String, Long> {
        if (town.total == 0 || entries.isEmpty()) return emptyMap()

        val byId = HashMap<String, Long>()
        val byText = ArrayList<Pair<String, Long>>()
        for (mark in _marks.value) {
            val age = now - mark.at
            if (age < 0L || age > LIGHT_MS) continue
            if (mark.entryId.isNotEmpty()) {
                val old = byId[mark.entryId]
                if (old == null || age < old) byId[mark.entryId] = age
            } else if (mark.textKey.isNotEmpty()) {
                byText.add(mark.textKey to age)
            }
        }
        if (byId.isEmpty() && byText.isEmpty()) return emptyMap()

        val out = HashMap<String, Long>()
        for (entry in entries) {
            var age: Long? = null
            if (entry.id.isNotEmpty()) age = byId[entry.id]
            if (age == null && byText.isNotEmpty()) {
                val key = textKey(entry.text)
                if (key.isNotEmpty()) {
                    for (pair in byText) {
                        val current = age
                        if (current == null || pair.second < current) age = pair.second
                    }
                }
            }
            val hit = age ?: continue
            val windowId = windowIdOf(entry)
            val old = out[windowId]
            if (old == null || hit < old) out[windowId] = hit
        }
        return out
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private fun push(fresh: List<MemoryLitMark>) {
        if (fresh.isEmpty()) return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val merged = ArrayList<MemoryLitMark>(fresh.size + _marks.value.size)
            merged.addAll(fresh)
            for (mark in _marks.value) {
                if (now - mark.at <= MARK_TTL_MS) merged.add(mark)
            }
            val seen = HashSet<String>(merged.size * 2)
            val dedup = ArrayList<MemoryLitMark>(MAX_MARKS)
            for (mark in merged) {
                val key = if (mark.entryId.isNotEmpty()) "i:${mark.entryId}" else "t:${mark.textKey}"
                if (!seen.add(key)) continue
                dedup.add(mark)
                if (dedup.size >= MAX_MARKS) break
            }
            _marks.value = dedup
        }
    }

    /** 工具输出的一行：「- 08-14 21:03 [她] 正文」，取出正文。 */
    private fun bodyOfToolLine(line: String): String? {
        if (!line.startsWith("- ")) return null
        val close = line.indexOf(']')
        if (close <= 0) return null
        if (!line.substring(0, close).contains('[')) return null
        val body = line.substring(close + 1).trim()
        return if (body.isEmpty()) null else body
    }

    /** 对号用的前缀：去掉空白和标点，取前十几个字。 */
    private fun textKey(text: String): String {
        if (text.isEmpty()) return ""
        val sb = StringBuilder(TEXT_KEY_LEN)
        for (ch in text) {
            if (ch.isWhitespace()) continue
            var noisy = false
            for (noise in NOISE) {
                if (noise == ch) {
                    noisy = true
                    break
                }
            }
            if (noisy) continue
            sb.append(ch)
            if (sb.length >= TEXT_KEY_LEN) break
        }
        return sb.toString()
    }

    private fun sampleOf(entry: ArchiveEntry): MemorySample {
        val body = when {
            entry.text.isNotBlank() -> entry.text
            entry.tool.isNotBlank() -> "调用工具：${entry.tool}"
            else -> "只留下一个时间"
        }
        val flat = body.replace('\n', ' ').replace('\r', ' ').trim()
        val clipped = if (flat.length > SAMPLE_CHARS) {
            flat.substring(0, SAMPLE_CHARS) + "…"
        } else {
            flat
        }
        return MemorySample(
            entryId = entry.id,
            at = entry.at,
            who = if (entry.isMine) "你" else "他",
            text = clipped,
        )
    }
}

/** 一扇窗在攒数的时候用的小账本。 */
private class WindowAcc(val id: String, val name: String) {
    var count: Int = 0
        private set

    private var fromAt: Long = Long.MAX_VALUE
    private var toAt: Long = Long.MIN_VALUE
    private val samples: MutableList<MemorySample> =
        ArrayList(MemoryWindowStore.SAMPLE_PER_WINDOW + 1)

    fun add(sample: MemorySample) {
        count += 1
        if (sample.at < fromAt) fromAt = sample.at
        if (sample.at > toAt) toAt = sample.at
        if (samples.size < MemoryWindowStore.SAMPLE_PER_WINDOW) {
            samples.add(sample)
            return
        }
        var oldestIndex = 0
        for (i in samples.indices) {
            if (samples[i].at < samples[oldestIndex].at) oldestIndex = i
        }
        if (sample.at > samples[oldestIndex].at) samples[oldestIndex] = sample
    }

    fun toWindow(): MemoryWindow = MemoryWindow(
        id = id,
        name = name,
        count = count,
        fromAt = if (fromAt == Long.MAX_VALUE) 0L else fromAt,
        toAt = if (toAt == Long.MIN_VALUE) 0L else toAt,
        samples = samples.sortedByDescending { it.at },
    )
}

private fun pad2(value: Int): String = if (value < 10) "0$value" else "$value"
