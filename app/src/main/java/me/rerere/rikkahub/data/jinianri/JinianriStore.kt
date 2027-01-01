package me.rerere.rikkahub.data.jinianri

import android.content.Context
import java.io.File
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.identity.LegacyOwnerStore

/** 一个要记住的日子。date 一律是 yyyy-MM-dd；repeatYearly 为 true 时每年同月同日都算。 */
@Serializable
data class Jinianri(
    val id: String = Uuid.random().toString(),
    val name: String,
    val date: String,
    val repeatYearly: Boolean = false,
)

@Serializable
data class JinianriState(
    val entries: List<Jinianri> = emptyList(),
)

/** 一个日子相对今天的显示：text 直接给界面用，distanceDays 给排序用（正数=未来，负数=过去）。 */
data class JinianriStatus(
    val text: String,
    val isToday: Boolean,
    val distanceDays: Long,
)

internal val jinianriJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 纪念日的本地存档：filesDir/jinianri/state.json。
 *
 * 缺失或损坏都当空的，不崩；损坏的旧文件先另存一份（最多留最近两份）再回落空状态，
 * 不直接覆盖原文件。写入走「同目录 .tmp + rename」原子替换。
 */
object JinianriStore {
    private const val FILE_NAME = "state.json"
    const val MAX_ENTRIES = 300
    const val MAX_NAME_LENGTH = 40

    private val dateRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "jinianri/state.json")

    /** 解析 yyyy-MM-dd；格式不对或日历上没这一天（如 2026-02-30）都返回 null。 */
    fun parseDate(raw: String): LocalDate? {
        val text = raw.trim()
        if (!dateRegex.matches(text)) return null
        return runCatching { LocalDate.parse(text) }.getOrNull()
    }

    @Synchronized
    fun load(context: Context,
        assistantId: Uuid): JinianriState {
        val f = file(context, assistantId)
        if (!f.exists()) return JinianriState()
        return runCatching {
            jinianriJson.decodeFromString<JinianriState>(f.readText())
        }.getOrElse {
            // 坏档先另存一份（最多留最近两份），再回落为空；旧文件不直接盖掉
            runCatching {
                val bad = File(f.parentFile, "state.json.bad-${System.currentTimeMillis()}")
                f.copyTo(bad, overwrite = true)
                f.parentFile?.listFiles { child -> child.name.startsWith("state.json.bad-") }
                    ?.sortedByDescending { it.name }
                    ?.drop(2)
                    ?.forEach { old -> old.delete() }
            }
            JinianriState()
        }
    }

    @Synchronized
    fun save(context: Context,
        assistantId: Uuid, state: JinianriState) {
        runCatching {
            val target = file(context, assistantId)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(jinianriJson.encodeToString(state))
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    /** 加一个日子。名称空或日期不合法返回 null，不写盘。 */
    @Synchronized
    fun add(context: Context,
        assistantId: Uuid, name: String, date: String, repeatYearly: Boolean): Jinianri? {
        val cleanName = name.trim().take(MAX_NAME_LENGTH)
        if (cleanName.isEmpty()) return null
        val parsed = parseDate(date) ?: return null
        val entry = Jinianri(
            name = cleanName,
            date = parsed.toString(),
            repeatYearly = repeatYearly,
        )
        val state = load(context, assistantId)
        save(context, assistantId, state.copy(entries = (state.entries + entry).takeLast(MAX_ENTRIES)))
        return entry
    }

    /** 删掉一个日子。找不到就算了。 */
    @Synchronized
    fun remove(context: Context,
        assistantId: Uuid, id: String) {
        val state = load(context, assistantId)
        val left = state.entries.filterNot { it.id == id }
        if (left.size != state.entries.size) {
            save(context, assistantId, state.copy(entries = left))
        }
    }

    /**
     * 算「今天」的状态：
     * - 每年重复：算下一次（今天之后最近的同月同日），今天是这一天就显示「今天」；
     *   2 月 29 日在平年按 2 月 28 日算。
     * - 不重复：未来显示「还有 N 天」，过去从那天算第 1 天显示「第 N 天」（昨天是第 2 天），
     *   当天显示「今天」。
     */
    fun statusOf(entry: Jinianri, today: LocalDate = LocalDate.now()): JinianriStatus {
        val date = parseDate(entry.date)
            ?: return JinianriStatus("日期记不清了", isToday = false, distanceDays = Long.MAX_VALUE)

        if (entry.repeatYearly) {
            val next = nextOccurrence(date, today)
            val days = ChronoUnit.DAYS.between(today, next)
            return if (days == 0L) {
                JinianriStatus("今天", isToday = true, distanceDays = 0)
            } else {
                JinianriStatus("还有 $days 天", isToday = false, distanceDays = days)
            }
        }

        val days = ChronoUnit.DAYS.between(today, date)
        return when {
            days == 0L -> JinianriStatus("今天", isToday = true, distanceDays = 0)
            days > 0L -> JinianriStatus("还有 $days 天", isToday = false, distanceDays = days)
            else -> JinianriStatus("第 ${-days + 1} 天", isToday = false, distanceDays = days)
        }
    }

    /** 每年重复的下一次：不早于今天、也不早于原始日期；2 月 29 日在平年按 2 月 28 日算。 */
    fun nextOccurrence(date: LocalDate, today: LocalDate): LocalDate {
        var year = maxOf(today.year, date.year)
        var candidate = occurrenceIn(year, date.monthValue, date.dayOfMonth)
        while (candidate.isBefore(today) || candidate.isBefore(date)) {
            year += 1
            candidate = occurrenceIn(year, date.monthValue, date.dayOfMonth)
        }
        return candidate
    }

    private fun occurrenceIn(year: Int, month: Int, day: Int): LocalDate =
        runCatching { LocalDate.of(year, month, day) }.getOrElse {
            // 只有 2 月 29 日会落到这里；平年的 2 月没有 29 号，按 28 号算
            LocalDate.of(year, month, 28)
        }
}
