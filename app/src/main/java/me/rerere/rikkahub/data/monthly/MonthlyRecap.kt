package me.rerere.rikkahub.data.monthly

import android.content.Context
import kotlin.uuid.Uuid
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.garden.GardenEntry
import me.rerere.rikkahub.data.garden.GardenKind
import me.rerere.rikkahub.data.garden.GardenStore
import me.rerere.rikkahub.data.homestead.Garden
import me.rerere.rikkahub.data.homestead.GardenSlot
import me.rerere.rikkahub.data.homestead.HomesteadStore
import me.rerere.rikkahub.data.letter.Letter
import me.rerere.rikkahub.data.letter.LetterStore
import me.rerere.rikkahub.data.library.BookStore
import me.rerere.rikkahub.data.library.ReadGateStore
import me.rerere.rikkahub.data.library.ReadingAnnotation

/** 月度回忆里「本月大事记」最多列出的条数（花园日记 / 信件 / 批注合在一起）。 */
const val MAX_MONTHLY_EVENTS = 20

/**
 * 一次读盘拿到的原始数据。
 *
 * 页面用 remember 缓存它：往昔的 state.json 很大，只在进入页面时读一次；
 * 切上个月 / 下个月只在本机内存里重算，不再碰磁盘。
 */
data class MonthlyRecapSource(
    val archiveEntries: List<ArchiveEntry>,
    val gardenEntries: List<GardenEntry>,
    val flowerSlots: List<GardenSlot>,
    /** 品种 id -> 从种下到开花的小时数，来自 Garden.all(context) */
    val bloomHours: Map<String, Float>,
    val letters: List<Letter>,
    val annotations: List<ReadingAnnotation>,
    val bookTitles: Map<String, String>,
)

/** 某个月的五项数字 + 大事记。 */
data class MonthlyRecap(
    val month: YearMonth,
    val archiveCount: Int,
    val gardenDiaryCount: Int,
    val flowersPlanted: Int,
    val flowersBloomed: Int,
    val lettersWritten: Int,
    val annotationCount: Int,
    val events: List<RecapEvent>,
) {
    /** 五项数字都是 0 时，页面显示中文空态。 */
    val hasAnyRecord: Boolean
        get() = archiveCount > 0 || gardenDiaryCount > 0 || flowersPlanted > 0 ||
            flowersBloomed > 0 || lettersWritten > 0 || annotationCount > 0
}

enum class RecapEventSource(val label: String) {
    GARDEN_DIARY("花园日记"),
    LETTER("时间锁信件"),
    ANNOTATION("藏书阁批注"),
}

data class RecapEvent(
    val at: Long,
    val day: LocalDate,
    val source: RecapEventSource,
    val title: String,
    val detail: String,
)

/**
 * 只读汇总各 Store 的公开数据。
 *
 * 全部走各 Store 的公开读函数，不解析别人的文件路径。
 * 藏书阁的批注按书存，先由 BookStore.all 拿到书 id，再逐本调 ReadGateStore.annotations；
 * 花圃在 HomesteadStore 里（GardenStore 是后花园，没有花圃字段），用它的公开 load 读取。
 */
fun loadMonthlyRecapSource(context: Context, assistantId: Uuid): MonthlyRecapSource {
    val app = context.applicationContext
    val books = BookStore.all(app)
    val annotations = books.flatMap { book ->
        runCatching { ReadGateStore.annotations(app, book.id) }
            .getOrDefault(emptyList<ReadingAnnotation>())
    }
    return MonthlyRecapSource(
        archiveEntries = ArchiveStore.load(app, assistantId).entries,
        gardenEntries = GardenStore.all(app, assistantId),
        flowerSlots = HomesteadStore.load(app, assistantId).slots,
        bloomHours = Garden.all(app).associate { it.id to it.bloomHours },
        letters = LetterStore.load(app, assistantId).letters,
        annotations = annotations,
        bookTitles = books.associate { it.id to it.title },
    )
}

/**
 * 按自然月（本机时区）汇总。纯计算，不读写磁盘；月份边界用 [from, to) 左闭右开。
 *
 * 花圃没有「摘过」的记录（HomesteadStore 只存当前花位状态，不存谁摘了几朵），
 * 所以只统计本月种下株数和按 plantedAt + bloomHours 推算的本月开花株数。
 */
fun buildMonthlyRecap(
    source: MonthlyRecapSource,
    month: YearMonth,
    zone: ZoneId = ZoneId.systemDefault(),
    now: Long = System.currentTimeMillis(),
): MonthlyRecap {
    val from = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val to = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()

    val archiveCount = source.archiveEntries.count { it.at in from until to }

    val diaries = source.gardenEntries.filter {
        it.kind == GardenKind.DIARY &&
            !it.recallExcluded &&
            it.deletedAt == 0L &&
            YearMonth.from(diaryDateOf(it, zone)) == month
    }
    val letters = source.letters.filter { it.createdAt in from until to }
    val annotations = source.annotations.filter { it.createdAt in from until to }

    val planted = source.flowerSlots.count {
        it.kind.isNotBlank() && it.plantedAt > 0L && it.plantedAt in from until to
    }
    val bloomed = source.flowerSlots.count { slot ->
        if (slot.kind.isBlank() || slot.plantedAt <= 0L) {
            false
        } else {
            val hours = source.bloomHours[slot.kind]
            if (hours == null) {
                false
            } else {
                val bloomAt = slot.plantedAt + (hours * 3_600_000f).toLong()
                bloomAt in from until to
            }
        }
    }

    val events = mutableListOf<RecapEvent>()

    diaries.forEach { entry ->
        val locked = entry.isLocked(now)
        val date = diaryDateOf(entry, zone)
        val explicitDate = explicitDiaryDate(entry)
        val eventAt = explicitDate
            ?.atStartOfDay(zone)
            ?.toInstant()
            ?.toEpochMilli()
            ?: entry.createdAt
        events.add(
            RecapEvent(
                at = eventAt,
                day = date,
                source = RecapEventSource.GARDEN_DIARY,
                title = if (locked) {
                    "时间锁日记还没到时间"
                } else {
                    entry.title.ifBlank { preview(entry.body, 20).ifBlank { "日记" } }
                },
                detail = if (locked) {
                    "到 ${dateText(entry.unlockAt, zone)} 才能拆开"
                } else {
                    preview(entry.body, 80)
                },
            ),
        )
    }

    letters.forEach { letter ->
        val unlocked = LetterStore.isUnlocked(letter, now)
        events.add(
            RecapEvent(
                at = letter.createdAt,
                day = dayOf(letter.createdAt, zone),
                source = RecapEventSource.LETTER,
                title = if (unlocked) {
                    letter.title.ifBlank { "给${letter.to}的信" }
                } else {
                    "时间锁信件还没到时间"
                },
                detail = if (unlocked) {
                    preview(letter.content, 80)
                } else {
                    "到 ${dateText(letter.unlockAt, zone)} 才能拆开"
                },
            ),
        )
    }

    annotations.forEach { note ->
        val body = listOf(note.page, note.text.ifBlank { note.quote })
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        events.add(
            RecapEvent(
                at = note.createdAt,
                day = dayOf(note.createdAt, zone),
                source = RecapEventSource.ANNOTATION,
                title = source.bookTitles[note.bookId].orEmpty().ifBlank { "藏书阁" },
                detail = preview(body, 80),
            ),
        )
    }

    return MonthlyRecap(
        month = month,
        archiveCount = archiveCount,
        gardenDiaryCount = diaries.size,
        flowersPlanted = planted,
        flowersBloomed = bloomed,
        lettersWritten = letters.size,
        annotationCount = annotations.size,
        events = events.sortedByDescending { it.at }.take(MAX_MONTHLY_EVENTS),
    )
}

private val recapDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val recapWhitespace: Regex = Regex("\\s+")

private fun dayOf(millis: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

private fun explicitDiaryDate(entry: GardenEntry): LocalDate? =
    entry.diaryDate
        .takeIf { it.isNotBlank() }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun diaryDateOf(entry: GardenEntry, zone: ZoneId): LocalDate =
    explicitDiaryDate(entry) ?: dayOf(entry.createdAt, zone)

private fun dateText(millis: Long, zone: ZoneId): String =
    dayOf(millis, zone).format(recapDateFormatter)

private fun preview(text: String, max: Int): String {
    val flat = text.replace(recapWhitespace, " ").trim()
    return if (flat.length <= max) flat else flat.take(max) + "…"
}
