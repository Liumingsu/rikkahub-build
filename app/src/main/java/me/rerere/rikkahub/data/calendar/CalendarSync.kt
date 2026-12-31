package me.rerere.rikkahub.data.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * 一条从系统日历读出来的事件。
 *
 * 读的是 Instances（系统已经按 RRULE 把重复事件展开成每一次发生），
 * 所以重复事件会显示成多条，[rrule] 非空表示它来自一个重复事件。
 * 全天事件的 [startMs]/[endMs] 是 UTC 零点，显示时要按 UTC 取日期（和 CalendarTool 一致）。
 */
data class CalendarEvent(
    val eventId: Long,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val location: String?,
    val calendarName: String?,
    val rrule: String?,
) {
    val recurring: Boolean get() = !rrule.isNullOrBlank()
}

/** 系统日历操作结果；失败带一句给用户看的中文原因，不抛异常。 */
sealed interface CalendarResult<out T> {
    data class Success<T>(val value: T) : CalendarResult<T>
    data class Failure(val message: String) : CalendarResult<Nothing>
}

/**
 * 应用和系统日历之间的桥（Android CalendarContract，不加新依赖）。
 *
 * - 读：Instances 查一个时间窗内的事件，重复事件由系统展开。
 * - 写：往默认的可写日历里插一条事件，支持全天和常用的重复规则。
 * 权限被拒时所有入口都返回 [CalendarResult.Failure]，不崩。
 */
object CalendarSync {
    /** 可写的重复规则：界面上给用户选的就这几档。 */
    enum class Repeat(val label: String, val rrule: String?) {
        NONE("不重复", null),
        DAILY("每天", "FREQ=DAILY"),
        WEEKLY("每周", "FREQ=WEEKLY"),
        MONTHLY("每月", "FREQ=MONTHLY"),
        YEARLY("每年", "FREQ=YEARLY"),
    }

    fun hasReadPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    fun hasWritePermission(context: Context): Boolean = hasReadPermission(context) &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
        PackageManager.PERMISSION_GRANTED

    /**
     * 读 [fromMs, toMs) 之间在系统日历里的发生（重复事件展开后的每一次）。
     * 没权限返回中文原因的 Failure；读取异常也变成 Failure，不崩。
     */
    fun readUpcoming(
        context: Context,
        fromMs: Long,
        toMs: Long,
        limit: Int = 100,
    ): CalendarResult<List<CalendarEvent>> {
        if (!hasReadPermission(context)) {
            return CalendarResult.Failure("还没有日历读取权限。点「允许访问日历」，在弹窗里选允许。")
        }
        if (toMs <= fromMs) {
            return CalendarResult.Failure("结束时间要晚于开始时间。")
        }
        return runCatching {
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, fromMs)
            ContentUris.appendId(builder, toMs)
            val projection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                CalendarContract.Instances.RRULE,
            )
            val events = ArrayList<CalendarEvent>()
            context.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndex(CalendarContract.Instances.END)
                val allDayIdx = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                val locationIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val calendarIdx = cursor.getColumnIndex(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)
                val rruleIdx = cursor.getColumnIndex(CalendarContract.Instances.RRULE)

                val take = limit.coerceAtLeast(1)
                while (cursor.moveToNext() && events.size < take) {
                    val start = if (beginIdx >= 0) cursor.getLong(beginIdx) else 0L
                    val end = if (endIdx >= 0) cursor.getLong(endIdx) else start
                    events.add(
                        CalendarEvent(
                            eventId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L,
                            title = if (titleIdx >= 0) {
                                cursor.getString(titleIdx).orEmpty().ifBlank { "（无标题）" }
                            } else {
                                "（无标题）"
                            },
                            startMs = start,
                            endMs = end,
                            allDay = allDayIdx >= 0 && cursor.getInt(allDayIdx) != 0,
                            location = if (locationIdx >= 0) {
                                cursor.getString(locationIdx)?.takeIf { it.isNotBlank() }
                            } else {
                                null
                            },
                            calendarName = if (calendarIdx >= 0) {
                                cursor.getString(calendarIdx)?.takeIf { it.isNotBlank() }
                            } else {
                                null
                            },
                            rrule = if (rruleIdx >= 0) {
                                cursor.getString(rruleIdx)?.takeIf { it.isNotBlank() }
                            } else {
                                null
                            },
                        )
                    )
                }
            }
            CalendarResult.Success(events)
        }.getOrElse { e ->
            CalendarResult.Failure("读取系统日历失败：${e.message ?: "未知错误"}")
        }
    }

    /**
     * 往系统日历写一条事件，返回到事件的系统 id。
     *
     * 时间说明：
     * - 非全天：直接按传入的毫秒时间戳写，时区记系统当前时区。
     * - 全天：[startMs]/[endMs] 只取它们在系统时区里对应的日期，内部转成 UTC 零点写
     *   （CalendarContract 的全天事件约定：DTSTART/DTEND 为 UTC 零点，DTEND 不含当天）。
     *   例：12 月 17 日一整天 → 传 12-17 本地零点 和 12-18 本地零点。
     * - 重复：传 CalendarContract 的 RRULE（如 "FREQ=WEEKLY"）；[Repeat] 里是常用几档。
     */
    fun addEvent(
        context: Context,
        title: String,
        startMs: Long,
        endMs: Long,
        allDay: Boolean = false,
        location: String = "",
        description: String = "",
        rrule: String? = null,
    ): CalendarResult<Long> {
        if (!hasWritePermission(context)) {
            return CalendarResult.Failure("还没有日历写入权限。点「允许访问日历」，在弹窗里把日历权限都允许。")
        }
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            return CalendarResult.Failure("标题不能为空。")
        }
        val cleanRrule = rrule?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanRrule != null && !cleanRrule.startsWith("FREQ=")) {
            return CalendarResult.Failure("重复规则格式不对（应以 FREQ= 开头）。")
        }
        if (allDay) {
            // 全天事件按「本地日期」取日期，再转 UTC 零点
            val zone = ZoneId.systemDefault()
            val startDate = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
            val endDate = Instant.ofEpochMilli(endMs).atZone(zone).toLocalDate()
            if (!startDate.isBefore(endDate)) {
                return CalendarResult.Failure("全天日程的结束日期要晚于开始日期。")
            }
        } else if (endMs <= startMs) {
            return CalendarResult.Failure("结束时间要晚于开始时间。")
        }

        return runCatching {
            val calendarId = findWritableCalendarId(context)
                ?: return CalendarResult.Failure("手机里没有可写入的系统日历账号，请先在系统日历里添加一个账号。")

            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, cleanTitle)
                if (description.isNotBlank()) {
                    put(CalendarContract.Events.DESCRIPTION, description.trim())
                }
                if (location.isNotBlank()) {
                    put(CalendarContract.Events.EVENT_LOCATION, location.trim())
                }
                if (allDay) {
                    val zone = ZoneId.systemDefault()
                    val startDate = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
                    val endDate = Instant.ofEpochMilli(endMs).atZone(zone).toLocalDate()
                    put(
                        CalendarContract.Events.DTSTART,
                        startDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                    )
                    put(
                        CalendarContract.Events.DTEND,
                        endDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                    )
                    put(CalendarContract.Events.ALL_DAY, 1)
                    put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
                    if (cleanRrule != null) {
                        val days = java.time.temporal.ChronoUnit.DAYS.between(startDate, endDate)
                        put(CalendarContract.Events.DURATION, "P${days.coerceAtLeast(1)}D")
                    }
                } else {
                    put(CalendarContract.Events.DTSTART, startMs)
                    put(CalendarContract.Events.DTEND, endMs)
                    put(CalendarContract.Events.ALL_DAY, 0)
                    put(CalendarContract.Events.EVENT_TIMEZONE, ZoneId.systemDefault().id)
                    if (cleanRrule != null) {
                        val seconds = ((endMs - startMs) / 1000L).coerceAtLeast(60L)
                        put(CalendarContract.Events.DURATION, "PT${seconds}S")
                    }
                }
                if (cleanRrule != null) {
                    put(CalendarContract.Events.RRULE, cleanRrule)
                }
            }
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                ?: return CalendarResult.Failure("写入系统日历失败：系统没返回新事件的地址。")
            CalendarResult.Success(ContentUris.parseId(uri))
        }.getOrElse { e ->
            CalendarResult.Failure("写入系统日历失败：${e.message ?: "未知错误"}")
        }
    }

    /** 默认的可写日历：优先主日历，其次可见的；和 CalendarTool 的选法一致。 */
    private fun findWritableCalendarId(context: Context): Long? {
        val projection = arrayOf(CalendarContract.Calendars._ID)
        val writableSelection =
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${CalendarContract.Calendars.SYNC_EVENTS} = 1"
        val writableArgs = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            "$writableSelection AND ${CalendarContract.Calendars.IS_PRIMARY} = 1",
            writableArgs,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            writableSelection,
            writableArgs,
            "${CalendarContract.Calendars.VISIBLE} DESC",
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        return null
    }
}
