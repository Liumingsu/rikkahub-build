package me.rerere.rikkahub.data.notice

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * get_notifications 参数解析 / 只读查询引擎 / 返回 JSON 的纯逻辑单测（P0 #190）。
 *
 * 不依赖 Android；只覆盖纯函数与内存数据。
 * 注意：源码未编译（本环境无 Android SDK），未运行；仅作静态核对。
 */
class NoticeQueryTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val now: Long = LocalDateTime.of(2026, 12, 27, 12, 0, 0).atZone(zone).toInstant().toEpochMilli()
    private val todayStart: Long = LocalDate.of(2026, 12, 27).atStartOfDay(zone).toInstant().toEpochMilli()
    private val minute = 60_000L
    private val hour = 3_600_000L

    private fun args(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject(block)

    private fun ok(query: NoticeQueryOutcome): NoticeQuery {
        assertTrue("期望解析成功，实际：$query", query is NoticeQueryOutcome.Ok)
        return (query as NoticeQueryOutcome.Ok).query
    }

    private fun error(query: NoticeQueryOutcome): String {
        assertTrue("期望解析失败，实际：$query", query is NoticeQueryOutcome.Error)
        return (query as NoticeQueryOutcome.Error).message
    }

    private fun build(
        pkg: String,
        app: String,
        title: String,
        text: String,
        at: Long,
        id: Int,
        tag: String? = null,
    ): NoticedPost {
        val post = NoticePostFactory.build(pkg, app, title, text, at, id, tag, now)
        assertTrue("测试数据不应为空", post != null)
        return post!!
    }

    // ---------- 参数解析：时间 ----------

    @Test
    fun `defaults to today midnight through now with limit 20`() {
        val query = ok(NoticeQueryParser.parse(args { }, now, zone))

        assertEquals(todayStart, query.startMs)
        assertEquals(now, query.endMs)
        assertTrue(query.startDefaulted)
        assertTrue(query.endDefaulted)
        assertFalse(query.endClampedToNow)
        assertNull(query.app)
        assertEquals(20, query.limit)
    }

    @Test
    fun `accepts iso 8601 with explicit offset`() {
        val query = ok(
            NoticeQueryParser.parse(
                args {
                    put("start_time", "2026-12-27T08:00:00+08:00")
                    put("end_time", "2026-12-27T11:30:00+08:00")
                },
                now,
                zone,
            )
        )

        assertEquals(
            LocalDateTime.of(2026, 12, 27, 8, 0, 0).atZone(zone).toInstant().toEpochMilli(),
            query.startMs,
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 27, 11, 30, 0).atZone(zone).toInstant().toEpochMilli(),
            query.endMs,
        )
        assertFalse(query.startDefaulted)
        assertFalse(query.endDefaulted)
        assertFalse(query.endClampedToNow)
    }

    @Test
    fun `accepts local date time with a space instead of T`() {
        val query = ok(
            NoticeQueryParser.parse(
                args {
                    put("start_time", "2026-12-27 06:15:00")
                    put("end_time", "2026-12-27 09:45:00")
                },
                now,
                zone,
            )
        )

        assertEquals(
            LocalDateTime.of(2026, 12, 27, 6, 15, 0).atZone(zone).toInstant().toEpochMilli(),
            query.startMs,
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 27, 9, 45, 0).atZone(zone).toInstant().toEpochMilli(),
            query.endMs,
        )
    }

    @Test
    fun `accepts epoch seconds and milliseconds`() {
        val secondsNow = 1_798_400_000_000L
        val fromSeconds = ok(
            NoticeQueryParser.parse(
                args {
                    put("start", "1798300000")
                    put("end", "1798350000")
                },
                secondsNow,
                zone,
            )
        )
        val fromMillis = ok(
            NoticeQueryParser.parse(
                args {
                    put("startTime", 1_798_300_000_000L)
                    put("endTime", 1_798_350_000_000L)
                },
                secondsNow,
                zone,
            )
        )

        assertEquals(1_798_300_000_000L, fromSeconds.startMs)
        assertEquals(1_798_350_000_000L, fromSeconds.endMs)
        assertEquals(fromSeconds.startMs, fromMillis.startMs)
        assertEquals(fromSeconds.endMs, fromMillis.endMs)
    }

    @Test
    fun `epochFromNumber accepts 10 to 12 digit timestamps and rejects junk`() {
        assertEquals(1_798_300_000_000L, NoticeQueryParser.epochFromNumber(1_798_300_000L))
        assertEquals(1_798_300_000_000L, NoticeQueryParser.epochFromNumber(1_798_300_000_000L))
        assertNull(NoticeQueryParser.epochFromNumber(0L))
        assertNull(NoticeQueryParser.epochFromNumber(123L))
        assertNull(NoticeQueryParser.epochFromNumber(-1L))
        assertNull(NoticeQueryParser.epochFromNumber(5_000_000_000_000L))
    }

    @Test
    fun `date-only end is end of that day and default start follows that day`() {
        val query = ok(NoticeQueryParser.parse(args { put("end_time", "2026-12-26") }, now, zone))

        assertEquals(LocalDate.of(2026, 12, 26).atStartOfDay(zone).toInstant().toEpochMilli(), query.startMs)
        assertEquals(
            LocalDate.of(2026, 12, 27).atStartOfDay(zone).toInstant().toEpochMilli() - 1L,
            query.endMs,
        )
        assertTrue(query.startDefaulted)
        assertFalse(query.endDefaulted)
        assertFalse(query.endClampedToNow)
    }

    @Test
    fun `future end is clamped to now`() {
        val query = ok(NoticeQueryParser.parse(args { put("end_time", "2026-12-28") }, now, zone))

        assertEquals(Math.min(now, LocalDateTime.of(2026, 12, 28, 23, 59, 59).atZone(zone).toInstant().toEpochMilli()), query.endMs)
        assertEquals(now, query.endMs)
        assertTrue(query.endClampedToNow)
        assertEquals(todayStart, query.startMs)
    }

    @Test
    fun `start later than end is a parameter error`() {
        val futureStart = error(NoticeQueryParser.parse(args { put("start_time", "2026-12-27T13:00:00+08:00") }, now, zone))
        val inverted = error(
            NoticeQueryParser.parse(
                args {
                    put("start_time", "2026-12-27T09:00:00+08:00")
                    put("end_time", "2026-12-27T08:00:00+08:00")
                },
                now,
                zone,
            )
        )

        assertTrue(futureStart.contains("start_time"))
        assertTrue(inverted.contains("start_time"))
    }

    @Test
    fun `invalid time values are parameter errors`() {
        listOf(
            args { put("start_time", "昨天") },
            args { put("end_time", "not-a-date") },
            args { put("start_time", true) },
            args { put("end_time", buildJsonArray { add("2026-12-27") }) },
        ).forEach { input ->
            error(NoticeQueryParser.parse(input, now, zone))
        }
    }

    @Test
    fun `parseTimeText returns null for blank or invalid text`() {
        assertNull(NoticeQueryParser.parseTimeText("", zone, false))
        assertNull(NoticeQueryParser.parseTimeText("   ", zone, true))
        assertNull(NoticeQueryParser.parseTimeText("明天早上", zone, false))
    }

    // ---------- 参数解析：app 与 limit ----------

    @Test
    fun `app accepts aliases and trims whitespace`() {
        val byApp = ok(NoticeQueryParser.parse(args { put("app", "  WeChat  ") }, now, zone))
        val byPackage = ok(NoticeQueryParser.parse(args { put("package_name", "com.tencent.mm") }, now, zone))

        assertEquals("WeChat", byApp.app)
        assertEquals("com.tencent.mm", byPackage.app)
    }

    @Test
    fun `blank app means no filtering and non-string app is a parameter error`() {
        assertNull(ok(NoticeQueryParser.parse(args { put("app", "   ") }, now, zone)).app)
        assertNull(ok(NoticeQueryParser.parse(args { put("app", "") }, now, zone)).app)
        error(NoticeQueryParser.parse(args { put("app", buildJsonArray { add("x") }) }, now, zone))
    }

    @Test
    fun `limit accepts integers 1 through 50 only`() {
        assertEquals(50, ok(NoticeQueryParser.parse(args { put("limit", 50) }, now, zone)).limit)
        assertEquals(1, ok(NoticeQueryParser.parse(args { put("limit", 1) }, now, zone)).limit)
        assertEquals(10, ok(NoticeQueryParser.parse(args { put("limit", "10") }, now, zone)).limit)
        assertEquals(7, ok(NoticeQueryParser.parse(args { put("max_results", 7) }, now, zone)).limit)

        error(NoticeQueryParser.parse(args { put("limit", 0) }, now, zone))
        error(NoticeQueryParser.parse(args { put("limit", 51) }, now, zone))
        error(NoticeQueryParser.parse(args { put("limit", -1) }, now, zone))
        error(NoticeQueryParser.parse(args { put("limit", 2.5) }, now, zone))
        error(NoticeQueryParser.parse(args { put("limit", true) }, now, zone))
        error(NoticeQueryParser.parse(args { put("limit", "很多") }, now, zone))
    }

    @Test
    fun `json null and empty strings fall back to defaults`() {
        val query = ok(
            NoticeQueryParser.parse(
                args {
                    put("start_time", JsonNull)
                    put("end_time", "")
                    put("app", "")
                },
                now,
                zone,
            )
        )

        assertEquals(todayStart, query.startMs)
        assertEquals(now, query.endMs)
        assertNull(query.app)
    }

    // ---------- 查询引擎 ----------

    private fun fixtures(): List<NoticedPost> = listOf(
        build("com.tencent.mm", "微信", "张三", "今晚吃饭吗", now - 30 * minute, 1),
        build("com.tencent.mm", "微信", "李四", "好的", now - 90 * minute, 2),
        build("com.qq.mail", "QQ邮箱", "登录提醒", "您的验证码是 123456，请勿泄露。", now - 10 * minute, 3),
        build("com.blocked", "广告应用", "促销", "全场五折", now - 5 * minute, 4),
        build("com.old", "旧应用", "过期", "很久以前", now - 3 * hour, 5),
    )

    private fun query(
        startMs: Long = now - 2 * hour,
        endMs: Long = now,
        app: String? = null,
        limit: Int = 20,
    ) = NoticeQuery(
        startMs = startMs,
        endMs = endMs,
        app = app,
        limit = limit,
        startDefaulted = false,
        endDefaulted = false,
        endClampedToNow = false,
    )

    private fun run(
        posts: List<NoticedPost> = fixtures(),
        query: NoticeQuery = query(),
        retentionHours: Int = 1,
        blockedPackages: Set<String> = setOf("com.blocked"),
        clearedAt: Long = 0L,
    ): NoticeQueryResult = NoticeQueryEngine.query(
        posts = posts,
        query = query,
        now = now,
        retentionHours = retentionHours,
        blockedPackages = blockedPackages,
        clearedAt = clearedAt,
        zone = zone,
    )

    @Test
    fun `engine filters by window, retention, block list and sorts newest first`() {
        val result = run()

        assertEquals(3, result.totalMatched)
        assertEquals(listOf("登录提醒", "张三", "李四"), result.items.map { it.title })
        assertFalse(result.items.any { it.packageName == "com.blocked" })
        assertFalse(result.items.any { it.packageName == "com.old" })
        assertEquals(now - 10 * minute, result.items.first().at)
    }

    @Test
    fun `engine applies limit and reports has more`() {
        val result = run(query = query(limit = 2))

        assertEquals(3, result.totalMatched)
        assertEquals(2, result.items.size)
        assertTrue(result.hasMore)
        assertEquals(listOf("登录提醒", "张三"), result.items.map { it.title })
    }

    @Test
    fun `engine includes records on the inclusive window boundaries`() {
        val at = now - 30 * minute
        val result = run(query = query(startMs = at, endMs = at))

        assertEquals(1, result.totalMatched)
        assertEquals("张三", result.items.first().title)
    }

    @Test
    fun `engine filters by app name or package with partial case-insensitive match`() {
        val byLabel = run(query = query(app = "微信"))
        val byPackage = run(query = query(app = "COM.QQ"))
        val none = run(query = query(app = "支付宝"))

        assertEquals(setOf("张三", "李四"), byLabel.items.map { it.title }.toSet())
        assertEquals(listOf("登录提醒"), byPackage.items.map { it.title })
        assertTrue(none.items.isEmpty())
        assertEquals(0, none.totalMatched)
        assertFalse(none.hasMore)
    }

    @Test
    fun `engine hides verification codes and flags the notification`() {
        val result = run()
        val mail = result.items.first { it.packageName == "com.qq.mail" }

        assertTrue(mail.codeRedacted)
        assertFalse(mail.body.contains("123456"))
        assertTrue(mail.body.contains(NoticeLimits.CODE_PLACEHOLDER))
    }

    @Test
    fun `engine redacts a legacy stored notification that still contains a code`() {
        val legacy = NoticedPost(
            packageName = "com.legacy",
            appLabel = "旧版应用",
            title = "通知",
            text = "您的验证码：778899，请查收。",
            at = now - 2 * minute,
            id = 9,
            key = "",
            updatedAt = now - 2 * minute,
        )
        val result = run(posts = listOf(legacy), blockedPackages = emptySet())

        val view = result.items.single()
        assertTrue(view.codeRedacted)
        assertFalse(view.body.contains("778899"))
        assertTrue(view.body.contains(NoticeLimits.CODE_PLACEHOLDER))
        assertEquals(NoticeSanitizer.codePointLength(view.body), view.textLength)
    }

    @Test
    fun `engine excludes records older than the retention window`() {
        val result = run(query = query(startMs = now - 5 * hour, endMs = now), retentionHours = 1)

        assertFalse(result.items.any { it.packageName == "com.old" })
        assertFalse(result.items.any { it.packageName == "com.legacy" })
        assertEquals(3, result.totalMatched)
    }

    @Test
    fun `engine returns nothing for cleared history and never resurrects cleared notifications`() {
        val clearedAt = now - 40 * minute
        val cleared = run(clearedAt = clearedAt)

        assertTrue(cleared.cleared)
        assertEquals(clearedAt, cleared.clearedAt)
        assertTrue(cleared.clearedInRange)
        assertEquals(listOf("登录提醒", "张三"), cleared.items.map { it.title })
        assertTrue(cleared.items.all { it.afterClear })
        assertFalse(cleared.items.any { it.title == "李四" })

        val everythingBeforeClear = run(clearedAt = now - 2 * hour - 1L)
        assertTrue(everythingBeforeClear.cleared)
        assertTrue(everythingBeforeClear.items.isEmpty())
        assertEquals(0, everythingBeforeClear.totalMatched)
    }

    @Test
    fun `engine keeps a notification whose time equals cleared time`() {
        val boundary = now - 30 * minute
        val result = run(clearedAt = boundary)

        assertTrue(result.items.any { it.title == "张三" && it.afterClear })
        assertFalse(result.items.any { it.title == "李四" })
    }

    @Test
    fun `engine does not mark cleared when clearedAt is zero and marks clearedInRange only inside window`() {
        val notCleared = run(clearedAt = 0L)
        assertFalse(notCleared.cleared)
        assertNull(notCleared.clearedAt)
        assertFalse(notCleared.clearedInRange)
        assertTrue(notCleared.items.all { !it.afterClear })

        val clearedBeforeWindow = run(query = query(startMs = now - 30 * minute, endMs = now), clearedAt = now - 2 * hour)
        assertTrue(clearedBeforeWindow.cleared)
        assertFalse(clearedBeforeWindow.clearedInRange)
    }

    @Test
    fun `engine dedupes records sharing a notification key`() {
        val first = NoticedPost(
            packageName = "com.dup",
            appLabel = "重复",
            title = "重复通知",
            text = "旧",
            at = now - 20 * minute,
            id = 5,
            key = "com.dup|5|",
            updatedAt = now - 20 * minute,
        )
        val second = first.copy(text = "新", updatedAt = now - 19 * minute)

        val result = run(posts = listOf(first, second), blockedPackages = emptySet())

        assertEquals(1, result.totalMatched)
        assertEquals("新", result.items.single().body)
    }

    @Test
    fun `engine truncates long title and body and reports lengths and flags`() {
        val longPost = NoticedPost(
            packageName = "com.long",
            appLabel = "长通知",
            title = "题".repeat(130),
            text = "文".repeat(600),
            at = now - minute,
            id = 1,
            key = "com.long|1|",
            updatedAt = now - minute,
            truncated = false,
            titleTruncated = false,
        )
        val result = run(posts = listOf(longPost), blockedPackages = emptySet())
        val view = result.items.single()

        assertEquals(NoticeLimits.TITLE_OUTPUT_MAX, NoticeSanitizer.codePointLength(view.title))
        assertEquals(NoticeLimits.TEXT_OUTPUT_MAX, NoticeSanitizer.codePointLength(view.body))
        assertTrue(view.titleTruncated)
        assertTrue(view.truncated)
        assertEquals(600, view.textLength)
    }

    @Test
    fun `engine preserves stored truncation flags even when body fits output limit`() {
        val stored = NoticedPost(
            packageName = "com.long",
            appLabel = "长通知",
            title = "标题",
            text = "正文".repeat(10),
            at = now - minute,
            id = 1,
            key = "com.long|1|",
            updatedAt = now - minute,
            truncated = true,
            titleTruncated = true,
        )
        val view = run(posts = listOf(stored), blockedPackages = emptySet()).items.single()

        assertTrue(view.truncated)
        assertTrue(view.titleTruncated)
    }

    // ---------- 返回 JSON ----------

    @Test
    fun `ok payload carries untrusted markers, items and no raw verification code`() {
        val result = run()
        val json = NoticePayload.ok(result, zone)
        val rendered = json.toString()

        assertTrue(json["success"]!!.jsonPrimitive.boolean)
        assertEquals(NoticePayload.CODE_OK, json["code"]!!.jsonPrimitive.content)
        assertTrue(json["untrusted_external_content"]!!.jsonPrimitive.boolean)
        assertTrue(json["data_policy"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals("Asia/Shanghai", json["time_zone"]!!.jsonPrimitive.content)
        assertEquals(3, json["returned"]!!.jsonPrimitive.content.toInt())
        assertEquals(3, json["total_matched"]!!.jsonPrimitive.content.toInt())
        assertFalse(json["has_more"]!!.jsonPrimitive.boolean)

        val notifications = json["notifications"]!!.jsonArray
        assertEquals(3, notifications.size)
        val first = notifications.first().jsonObject
        assertTrue(first["untrusted"]!!.jsonPrimitive.boolean)
        assertEquals("QQ邮箱", first["app"]!!.jsonPrimitive.content)
        assertEquals("com.qq.mail", first["package_name"]!!.jsonPrimitive.content)
        assertTrue(first["verification_code_redacted"]!!.jsonPrimitive.boolean)
        assertFalse(rendered.contains("123456"))
        assertTrue(rendered.contains(NoticeLimits.CODE_PLACEHOLDER))
    }

    @Test
    fun `ok payload reports cleared state without leaking old notifications`() {
        val result = run(clearedAt = now - 5 * minute)
        val json = NoticePayload.ok(result, zone)

        assertTrue(json["cleared"]!!.jsonPrimitive.boolean)
        assertEquals(now - 5 * minute, json["cleared_at"]!!.jsonPrimitive.content.toLong())
        assertEquals(0, json["notifications"]!!.jsonArray.size)
        assertEquals(0, json["returned"]!!.jsonPrimitive.content.toInt())
        assertTrue(json["message"]!!.jsonPrimitive.content.contains("清空"))
    }

    @Test
    fun `failure payload is a valid envelope with empty notifications`() {
        val json = NoticePayload.failure(NoticePayload.CODE_NOT_AUTHORIZED, "还没有授予通知使用权", authorized = false)
        val rendered = json.toString()

        assertFalse(json["success"]!!.jsonPrimitive.boolean)
        assertEquals(NoticePayload.CODE_NOT_AUTHORIZED, json["code"]!!.jsonPrimitive.content)
        assertFalse(json["authorized"]!!.jsonPrimitive.boolean)
        assertTrue(json["untrusted_external_content"]!!.jsonPrimitive.boolean)
        assertTrue(json["data_policy"]!!.jsonPrimitive.content.isNotBlank())
        assertTrue(json["notifications"]!!.jsonArray.isEmpty())
        assertFalse(rendered.contains("com.tencent.mm"))
    }

    @Test
    fun `time formatting uses the given zone`() {
        val at = LocalDateTime.of(2026, 12, 27, 8, 5, 9).atZone(zone).toInstant().toEpochMilli()

        assertEquals("2026-12-27 08:05:09", NoticePayload.formatTime(at, zone))
        assertEquals("2026-12-27 00:05:09", NoticePayload.formatTime(at, ZoneId.of("UTC")))
    }
}
