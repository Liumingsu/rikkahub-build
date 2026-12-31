package me.rerere.rikkahub.data.followup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

class FollowUpPlannerTest {
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun at(text: String): Long =
        LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun localDate(ms: Long): LocalDate =
        Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    private fun pendingItem(
        id: String,
        due: Long,
        attempts: Int = 0,
    ) = FollowUpItem(
        id = id,
        title = id,
        question = "问问 $id 怎么样了",
        conversationId = "conv-1",
        createdAt = 1L,
        nextDueAt = due,
        attempts = attempts,
    )

    @Test
    fun defaultDueIsTomorrowTenOClock() {
        val now = at("2026-12-28T20:00:00")
        val due = FollowUpPlanner.defaultDueAt(now, zone)
        assertEquals("2026-12-29 10:00", FollowUpPlanner.formatDateTime(due, zone))
        assertEquals(due, FollowUpPlanner.parseDueTime("", now, zone)!!)
        assertEquals(due, FollowUpPlanner.parseDueTime("   ", now, zone)!!)
    }

    @Test
    fun explicitDueAcceptsLocalTimeAndRejectsPast() {
        val now = at("2026-12-28T20:00:00")
        assertEquals(
            at("2026-12-29T15:30:00"),
            FollowUpPlanner.parseDueTime("2026-12-29 15:30", now, zone)!!,
        )
        assertNull(FollowUpPlanner.parseDueTime("2026-12-28 19:59", now, zone))
        assertNull(FollowUpPlanner.parseDueTime("不是时间", now, zone))
        assertNull(FollowUpPlanner.parseDueTime((now + 60_000L).toString(), now, zone))
        val parsed = FollowUpPlanner.parseDueTime((now + 60_001L).toString(), now, zone)
        assertNotNull(parsed)
        assertEquals(now + 60_001L, parsed!!.toLong())
    }

    @Test
    fun randomWindowStaysInsideNineToTwentyTwo() {
        val date = LocalDate.of(2026, 12, 29)
        val start = at("2026-12-29T09:00:00")
        val end = at("2026-12-29T22:00:00")
        val random = Random(7)
        repeat(50) {
            val value = FollowUpPlanner.nextWindowOn(date, zone, random)
            assertTrue(value >= start)
            assertTrue(value < end)
        }
    }

    @Test
    fun nextAutoWindowSkipsToTomorrowAfterTodayStarted() {
        val beforeWindow = at("2026-12-29T02:00:00")
        val todayWindow = FollowUpPlanner.nextAutoWindowAfter(beforeWindow, zone, Random(1))
        assertEquals(LocalDate.of(2026, 12, 29), localDate(todayWindow))
        assertTrue(todayWindow >= at("2026-12-29T09:00:00"))
        assertTrue(todayWindow < at("2026-12-29T22:00:00"))

        val insideWindow = at("2026-12-29T12:00:00")
        val tomorrowWindow = FollowUpPlanner.nextAutoWindowAfter(insideWindow, zone, Random(2))
        assertEquals(LocalDate.of(2026, 12, 30), localDate(tomorrowWindow))
        assertTrue(tomorrowWindow < at("2026-12-30T22:00:00"))

        val lateNight = at("2026-12-29T23:30:00")
        assertEquals(
            LocalDate.of(2026, 12, 30),
            localDate(FollowUpPlanner.nextAutoWindowAfter(lateNight, zone, Random(3))),
        )
    }

    @Test
    fun retriesWaitOneDayThenTwoDays() {
        val now = at("2026-12-29T12:00:00")
        val first = FollowUpPlanner.nextRetryAt(now, attemptsAfter = 1, zone = zone, random = Random(11))
        assertEquals(LocalDate.of(2026, 12, 30), localDate(first))
        val second = FollowUpPlanner.nextRetryAt(now, attemptsAfter = 2, zone = zone, random = Random(11))
        assertEquals(LocalDate.of(2026, 12, 31), localDate(second))
    }

    @Test
    fun deliveredThreeTimesStopsItem() {
        val first = FollowUpPlanner.advanceAfterDelivered(
            pendingItem("a", at("2026-12-29T10:00:00")),
            at("2026-12-29T10:05:00"),
            zone,
            Random(1),
        )
        assertEquals(1, first.attempts)
        assertEquals(FollowUpStatus.PENDING, first.status)
        assertEquals("2026-12-30", FollowUpPlanner.dayKey(first.nextDueAt, zone))
        assertEquals(at("2026-12-29T10:05:00"), first.lastAskedAt)

        val second = FollowUpPlanner.advanceAfterDelivered(first, at("2026-12-30T12:00:00"), zone, Random(2))
        assertEquals(2, second.attempts)
        assertEquals(FollowUpStatus.PENDING, second.status)
        assertEquals("2027-01-01", FollowUpPlanner.dayKey(second.nextDueAt, zone))

        val third = FollowUpPlanner.advanceAfterDelivered(second, at("2027-01-01T12:00:00"), zone, Random(3))
        assertEquals(3, third.attempts)
        assertEquals(FollowUpStatus.STOPPED, third.status)
        assertEquals(0L, third.nextDueAt)
        assertEquals(at("2027-01-01T12:00:00"), third.closedAt)
        assertTrue(third.closeNote.isNotBlank())
    }

    @Test
    fun failedThreeTimesAlsoStopsWithoutRetry() {
        val failedOnce = FollowUpPlanner.advanceAfterFailed(
            pendingItem("b", at("2026-12-29T10:00:00")),
            at("2026-12-29T10:05:00"),
            "读取原对话失败：timeout",
            zone,
            Random(1),
        )
        assertEquals(1, failedOnce.attempts)
        assertEquals(FollowUpStatus.PENDING, failedOnce.status)
        assertTrue(failedOnce.lastError.contains("timeout"))
        assertNotNull(failedOnce.nextDueAt.takeIf { it > 0L })

        val twice = FollowUpPlanner.advanceAfterFailed(failedOnce, at("2026-12-30T12:00:00"), "投递失败", zone, Random(2))
        val three = FollowUpPlanner.advanceAfterFailed(twice, at("2027-01-01T12:00:00"), "投递失败", zone, Random(3))
        assertEquals(3, three.attempts)
        assertEquals(FollowUpStatus.STOPPED, three.status)
        assertEquals(0L, three.nextDueAt)
        assertEquals("投递失败", three.lastError)
        assertTrue(three.closeNote.isNotBlank())
    }

    @Test
    fun stopNowEndsPendingItemImmediately() {
        val stopped = FollowUpPlanner.stopNow(
            pendingItem("c", at("2026-12-30T10:00:00")),
            at("2026-12-29T12:00:00"),
            "原对话找不到了，这件事先停在这里",
        )
        assertEquals(FollowUpStatus.STOPPED, stopped.status)
        assertEquals(0L, stopped.nextDueAt)
        assertEquals("原对话找不到了，这件事先停在这里", stopped.closeNote)
    }

    @Test
    fun pickDueChoosesEarliestDueAndIgnoresClosed() {
        val items = listOf(
            pendingItem("later", 2_000L),
            pendingItem("earlier", 1_000L),
            pendingItem("done", 500L).copy(status = FollowUpStatus.DONE),
            pendingItem("cancelled", 300L).copy(status = FollowUpStatus.CANCELLED),
        )
        assertEquals("earlier", FollowUpPlanner.pickDue(items, nowMillis = 1_500L)?.id)
        assertEquals("earlier", FollowUpPlanner.pickAnyPending(items)?.id)
        assertNull(FollowUpPlanner.pickDue(items, nowMillis = 500L))
        assertNull(FollowUpPlanner.pickAnyPending(listOf<FollowUpItem>()))
    }

    @Test
    fun nextAutoRunRespectsDisabledEmptyAndDoneToday() {
        val now = at("2026-12-29T12:00:00")
        val dueToday = pendingItem("today", at("2026-12-29T20:00:00"))
        val enabled = FollowUpState(enabled = true, items = listOf(dueToday))

        assertNull(FollowUpPlanner.nextAutoRunAt(enabled.copy(enabled = false), now, zone, Random(1)))
        assertNull(FollowUpPlanner.nextAutoRunAt(enabled.copy(items = emptyList()), now, zone, Random(1)))
        val firstNext = FollowUpPlanner.nextAutoRunAt(enabled, now, zone, Random(1))
        assertNotNull(firstNext)
        assertEquals(dueToday.nextDueAt, firstNext!!.toLong())

        val doneToday = enabled.copy(lastAutoDay = "2026-12-29")
        val next = FollowUpPlanner.nextAutoRunAt(doneToday, now, zone, Random(1))
        assertNotNull(next)
        val nextTime = next!!
        assertEquals(LocalDate.of(2026, 12, 30), localDate(nextTime))
        assertTrue(nextTime >= at("2026-12-30T09:00:00"))
        assertTrue(nextTime < at("2026-12-30T22:00:00"))
    }

    @Test
    fun nextAutoRunKeepsFutureDueEvenIfDoneToday() {
        val now = at("2026-12-29T12:00:00")
        val future = pendingItem("future", at("2026-12-30T15:00:00"))
        val state = FollowUpState(enabled = true, items = listOf(future), lastAutoDay = "2026-12-29")
        val next = FollowUpPlanner.nextAutoRunAt(state, now, zone, Random(1))
        assertNotNull(next)
        assertEquals(future.nextDueAt, next!!.toLong())
    }

    @Test
    fun titleFallsBackToShortQuestion() {
        assertEquals("面试结果", FollowUpPlanner.normalizeTitle("  面试结果 ", "她今天去面试了"))
        assertEquals("她今天去面试了", FollowUpPlanner.normalizeTitle("", "她今天去面试了"))
        val longQuestion = "她今天要去医院拿复查报告，然后顺路去超市买东西，晚上还要加班写完那份很长的季度总结"
        val title = FollowUpPlanner.normalizeTitle(null, longQuestion)
        assertTrue(title.length <= 29)
        assertTrue(title.endsWith("…"))
        assertEquals("待续的一件事", FollowUpPlanner.normalizeTitle("", "   "))
    }

    @Test
    fun codecRoundTripsAndToleratesOldState() {
        val state = FollowUpState(
            enabled = true,
            items = listOf(
                FollowUpItem(
                    id = "id-1",
                    title = "复查报告",
                    question = "复查报告拿到了吗？",
                    quote = "周四去医院拿报告",
                    conversationId = "conv-1",
                    createdAt = 100L,
                    nextDueAt = 200L,
                    attempts = 1,
                    lastAskedAt = 150L,
                    lastError = "投递失败",
                ),
            ),
            lastAutoDay = "2026-12-29",
            lastRunAt = 150L,
        )
        val decoded = FollowUpCodec.decode(FollowUpCodec.encode(state))
        assertEquals(state, decoded)

        // 旧版本或未来版本缺字段/多字段都应当能读成合理的默认值。
        val legacy = FollowUpCodec.decode("""{"enabled":true,"items":[{"id":"x","question":"旧数据"}],"futureField":1}""")
        assertEquals(true, legacy.enabled)
        assertEquals(1, legacy.items.size)
        assertEquals(FollowUpStatus.PENDING, legacy.items.first().status)
        assertEquals(0, legacy.items.first().attempts)
        assertFalse(legacy.items.first().question.isBlank())
    }
}
