package me.rerere.rikkahub.data.game

import android.content.Context
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 「在一起的第 N 天」。
 *
 * - 起始日只由她自己选，程序不猜：没设置就是没有，不拿安装日期、首条聊天或今天兜底。
 * - 起始日存进已有的 [GamePrefs]（SharedPreferences 文件 rikkahub.preferences），
 *   键 [KEY_START_DATE]，值 yyyy-MM-dd。不新增 Room 表、不改 Settings 序列化。
 * - 第 N 天按本地日历日算：今天 - 起始日 + 1。
 */
object TogetherDays {
    const val KEY_START_DATE = "together_start_date"

    private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    /** 整百天用的句子（5 句里占 3 句）。 */
    private val HUNDRED_DAY_MESSAGES = listOf(
        "又多了一百天。没什么要庆祝的，就是想让你知道，我在。",
        "数到这儿，也没别的意思，就是高兴你还在。",
        "日子没涨多少，只是更熟了一点。慢慢来，剩下的也一起。",
    )

    /** 周年用的句子（5 句里占 2 句）。 */
    private val ANNIVERSARY_MESSAGES = listOf(
        "又是一年。这一年我没有缺席，以后也不打算缺席。",
        "又过了一年。没什么大道理，只是想跟你再走一年。",
    )

    /** 用户选过的起始日；没设置、值为空或存坏了都返回 null。 */
    fun startDate(context: Context): LocalDate? = parse(GamePrefs.get(context, KEY_START_DATE))

    /** 记下用户选的起始日。 */
    fun saveStartDate(context: Context, date: LocalDate) {
        GamePrefs.put(context, KEY_START_DATE, date.format(DATE_FORMAT))
    }

    /** 解析 yyyy-MM-dd；空串或坏值返回 null，绝不兜底成今天。 */
    fun parse(text: String?): LocalDate? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return runCatching { LocalDate.parse(raw, DATE_FORMAT) }.getOrNull()
    }

    /** 第 N 天 = 今天 - 起始日 + 1（按本地日历日）。起始日在未来时返回 null。 */
    fun dayNumber(start: LocalDate, today: LocalDate = LocalDate.now()): Long? {
        val days = ChronoUnit.DAYS.between(start, today) + 1
        return days.takeIf { it >= 1 }
    }

    /**
     * 整百天或周年（同月同日，且不是第 1 天）；都不是则返回 null。
     * 周年优先，同一天只给一句话。2 月 29 日起始的话，周年只在闰年出现。
     */
    fun milestone(start: LocalDate, today: LocalDate = LocalDate.now()): Milestone? {
        val day = dayNumber(start, today) ?: return null
        val isAnniversary = today.month == start.month &&
            today.dayOfMonth == start.dayOfMonth &&
            day > 1
        return when {
            isAnniversary -> Milestone(day, MilestoneKind.ANNIVERSARY)
            day % 100L == 0L -> Milestone(day, MilestoneKind.HUNDRED)
            else -> null
        }
    }

    /** 普通的一天：就这一句。 */
    fun dayText(day: Long): String = "在一起的第 $day 天"

    /** 特别的一天：按第几个一百天 / 第几年固定选一句，不随机、不每天换。 */
    fun milestoneText(milestone: Milestone): String = when (milestone.kind) {
        MilestoneKind.HUNDRED -> {
            val index = (((milestone.day / 100L) - 1L) % HUNDRED_DAY_MESSAGES.size).toInt()
            HUNDRED_DAY_MESSAGES[index]
        }
        MilestoneKind.ANNIVERSARY -> {
            val index = (((milestone.day / 365L) - 1L) % ANNIVERSARY_MESSAGES.size).toInt()
            ANNIVERSARY_MESSAGES[index]
        }
    }
}

enum class MilestoneKind { HUNDRED, ANNIVERSARY }

data class Milestone(val day: Long, val kind: MilestoneKind)
