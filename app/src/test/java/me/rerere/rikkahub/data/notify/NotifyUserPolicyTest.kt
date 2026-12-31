package me.rerere.rikkahub.data.notify

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：只覆盖不依赖 Android 的模型校验、指纹/槽位规则、限流去重与静默时段逻辑。
 *
 * 不覆盖（需真机/仪器测试，本次未运行）：POST_NOTIFICATIONS 授权、NotificationManagerCompat 实际弹通知、
 * WorkManager 真实调度与重启后恢复、ProcessLifecycleOwner 前台判断、勿扰模式读取、通知点击路由。
 */
class NotifyUserPolicyTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    // ------------------------------------------------------------ 参数校验

    @Test
    fun validate_acceptsNormalAndNormalizesWhitespace() {
        val result = NotifyUserValidator.validate(
            titleRaw = "  该吃药了  ",
            bodyRaw = " 记得喝水\r\n然后休息  ",
            priorityRaw = null,
            delaySeconds = 0,
        )
        assertTrue(result.ok)
        val request = result.request!!
        assertEquals("该吃药了", request.title)
        assertEquals("记得喝水\n然后休息", request.body)
        assertEquals(NotifyUserPriority.NORMAL, request.priority)
        assertEquals(0, request.delaySeconds)
    }

    @Test
    fun validate_acceptsReminderAndDelay() {
        val result = NotifyUserValidator.validate("提醒", "10 分钟后", "reminder", 600)
        assertTrue(result.ok)
        assertEquals(NotifyUserPriority.REMINDER, result.request!!.priority)
        assertEquals(600, result.request!!.delaySeconds)
        assertEquals("notify_user_reminder", result.request!!.priority.channelId)
        assertEquals("notify_user_normal", NotifyUserPriority.NORMAL.channelId)
    }

    @Test
    fun validate_aliasesAndBlankPriorityFallBackToNormal() {
        assertEquals(NotifyUserPriority.NORMAL, NotifyUserPriority.fromWire(null))
        assertEquals(NotifyUserPriority.NORMAL, NotifyUserPriority.fromWire("  "))
        assertEquals(NotifyUserPriority.REMINDER, NotifyUserPriority.fromWire("提醒"))
        assertNull(NotifyUserPriority.fromWire("urgent"))
        assertFalse(NotifyUserValidator.validate("a", "b", "urgent", 0).ok)
    }

    @Test
    fun validate_rejectsEmptyTitleAndBody() {
        assertFalse(NotifyUserValidator.validate("   ", "正文", null, 0).ok)
        assertFalse(NotifyUserValidator.validate("标题", " \n ", null, 0).ok)
    }

    @Test
    fun validate_titleAndBodyLengthBoundaries() {
        assertTrue(NotifyUserValidator.validate("字".repeat(NotifyUserLimits.MAX_TITLE_CHARS), "b", null, 0).ok)
        val tooLongTitle = NotifyUserValidator.validate("字".repeat(NotifyUserLimits.MAX_TITLE_CHARS + 1), "b", null, 0)
        assertFalse(tooLongTitle.ok)
        assertTrue(tooLongTitle.error!!.contains("标题太长"))

        assertTrue(NotifyUserValidator.validate("t", "字".repeat(NotifyUserLimits.MAX_BODY_CHARS), null, 0).ok)
        val tooLongBody = NotifyUserValidator.validate("t", "字".repeat(NotifyUserLimits.MAX_BODY_CHARS + 1), null, 0)
        assertFalse(tooLongBody.ok)
        assertTrue(tooLongBody.error!!.contains("正文太长"))
    }

    @Test
    fun validate_countsCodePointsNotUtf16Units() {
        // 每个 😀 占 2 个 UTF-16 单元，但只算 1 个字符：48 个应通过，49 个应拒绝。
        val fifty = "😀".repeat(NotifyUserLimits.MAX_TITLE_CHARS)
        assertEquals(96, fifty.length)
        assertTrue(NotifyUserValidator.validate(fifty, "b", null, 0).ok)
        assertFalse(NotifyUserValidator.validate("😀".repeat(NotifyUserLimits.MAX_TITLE_CHARS + 1), "b", null, 0).ok)
    }

    @Test
    fun validate_delayBoundaries() {
        assertTrue(NotifyUserValidator.validate("t", "b", null, 0).ok)
        assertTrue(NotifyUserValidator.validate("t", "b", null, NotifyUserLimits.MAX_DELAY_SECONDS).ok)
        assertFalse(NotifyUserValidator.validate("t", "b", null, -1).ok)
        assertFalse(NotifyUserValidator.validate("t", "b", null, NotifyUserLimits.MAX_DELAY_SECONDS + 1).ok)
    }

    // ------------------------------------------------------------ 指纹 / 槽位

    @Test
    fun fingerprint_sameForWhitespaceVariantsAndDiffersByAssistantOrPriority() {
        val a = NotifyUserRequest("标题", "正文  内容", NotifyUserPriority.NORMAL)
        val b = NotifyUserRequest("标题", "正文 内容", NotifyUserPriority.NORMAL)
        assertEquals(NotifyUserFingerprint.of("assistant-1", a), NotifyUserFingerprint.of("assistant-1", b))
        assertNotEquals(NotifyUserFingerprint.of("assistant-1", a), NotifyUserFingerprint.of("assistant-2", a))
        assertNotEquals(
            NotifyUserFingerprint.of("assistant-1", a),
            NotifyUserFingerprint.of("assistant-1", a.copy(priority = NotifyUserPriority.REMINDER)),
        )
        assertEquals(16, NotifyUserFingerprint.of("assistant-1", a).length)
        assertTrue(NotifyUserFingerprint.of("assistant-1", a).all { it in "0123456789abcdef" })
    }

    @Test
    fun slots_sameConversationSharesSlotAndDifferentConversationsDiffer() {
        val key1 = NotifyUserSlots.slotKey("assistant-1", "conv-1")
        val key1Again = NotifyUserSlots.slotKey(" assistant-1 ", "conv-1")
        assertEquals(key1, key1Again)
        // 同槽位：同通知 id、同唯一任务名 → 覆盖旧通知/旧待发。
        assertEquals(
            NotifyUserSlots.notificationId("assistant-1", "conv-1"),
            NotifyUserSlots.notificationId(" assistant-1 ", "conv-1"),
        )
        assertEquals(
            NotifyUserSlots.workName("assistant-1", "conv-1"),
            NotifyUserSlots.workName(" assistant-1 ", "conv-1"),
        )
        // 不同会话：槽位键不同；任务名与 id 仍落在自己的独立范围/命名空间。
        assertNotEquals(key1, NotifyUserSlots.slotKey("assistant-1", "conv-2"))
        assertNotEquals(key1, NotifyUserSlots.slotKey("assistant-2", "conv-1"))
        val workName = NotifyUserSlots.workName("assistant-1", "conv-1")
        assertTrue(Regex("notify_user_[0-9a-f]{8}").matches(workName))
        assertTrue(workName.length <= 40) // WorkManager 唯一任务名上限 40 字符左右，留足余量
    }

    @Test
    fun slots_notificationIdsStayInDedicatedRange() {
        val min = NotifyUserLimits.NOTIFICATION_ID_BASE
        val max = min + NotifyUserLimits.NOTIFICATION_ID_SPAN - 1
        val ids = listOf(
            "assistant-1" to "conv-1",
            "assistant-1" to "conv-2",
            "assistant-2" to "conv-1",
            "" to "",
        ).map { (assistant, conversation) ->
            NotifyUserSlots.notificationId(assistant, conversation).also { assertTrue(it in min..max) }
        }
        // 4 个样例不应全部撞到同一个 id（哈希碰撞理论存在，这里只要求不是常量）。
        assertTrue(ids.toSet().size >= 2)
        // 与现有通知 id 段（1、2002–2006、4101/4102/4111、4200–5199、46046 等）不重叠。
        assertTrue(min > 5199 && max < 46046)
    }

    // ------------------------------------------------------------ 限流 / 去重 / 每日上限

    private fun quota(
        dayKey: String = "2026-12-27",
        lastSentAtMillis: Long = 0L,
        recent: Map<String, Long> = emptyMap(),
        counts: Map<String, Int> = emptyMap(),
    ) = NotifyUserQuota(dayKey = dayKey, countsByAssistant = counts, lastSentAtMillis = lastSentAtMillis, recent = recent)

    @Test
    fun policy_allowsFirstSend() {
        val verdict = NotifyUserPolicy.check(quota(), "a", "fp", 1_000_000L, "2026-12-27", 600)
        assertTrue(verdict.allowed)
        assertEquals(NotifyUserCodes.OK, verdict.code)
    }

    @Test
    fun policy_rateLimitsWithin20SecondsThenAllows() {
        val base = 1_000_000L
        val state = quota(lastSentAtMillis = base)
        val blocked = NotifyUserPolicy.check(state, "a", "fp2", base + 19_999L, "2026-12-27", 600)
        assertFalse(blocked.allowed)
        assertEquals(NotifyUserCodes.RATE_LIMITED, blocked.code)
        assertTrue(blocked.message.contains("20 秒"))
        assertTrue(NotifyUserPolicy.check(state, "a", "fp2", base + 20_000L, "2026-12-27", 600).allowed)
    }

    @Test
    fun policy_dedupesSameFingerprintWithin3MinutesThenAllows() {
        val base = 1_000_000L
        val state = quota(lastSentAtMillis = base, recent = mapOf("fp1" to base))
        val dup = NotifyUserPolicy.check(state, "b", "fp1", base + 60_000L, "2026-12-27", 600)
        assertFalse(dup.allowed)
        assertEquals(NotifyUserCodes.DUPLICATE, dup.code)
        // 超过 20s 但仍在 3 分钟内：是去重而不是限速。
        assertTrue(NotifyUserPolicy.check(state, "b", "fp2", base + 60_000L, "2026-12-27", 600).allowed)
        assertTrue(NotifyUserPolicy.check(state, "b", "fp1", base + 180_000L, "2026-12-27", 600).allowed)
    }

    @Test
    fun policy_rateLimitPrecedesDedupe() {
        val base = 1_000_000L
        val state = quota(lastSentAtMillis = base, recent = mapOf("fp1" to base))
        val verdict = NotifyUserPolicy.check(state, "b", "fp1", base + 5_000L, "2026-12-27", 600)
        assertEquals(NotifyUserCodes.RATE_LIMITED, verdict.code)
    }

    @Test
    fun policy_dailyLimitIsPerAssistantAndResetsOnNewDay() {
        val base = 1_000_000L
        val state = quota(
            dayKey = "2026-12-27",
            lastSentAtMillis = base,
            counts = mapOf("a" to NotifyUserLimits.MAX_PER_ASSISTANT_PER_DAY),
        )
        // 同一助手当天第 11 条被拒（已过限速窗口，指纹不重复）。
        val blocked = NotifyUserPolicy.check(state, "a", "fresh-fp", base + 60_000L, "2026-12-27", 600)
        assertFalse(blocked.allowed)
        assertEquals(NotifyUserCodes.DAILY_LIMIT, blocked.code)
        // 另一个助手不受影响。
        assertTrue(NotifyUserPolicy.check(state, "other", "fresh-fp", base + 60_000L, "2026-12-27", 600).allowed)
        // 跨天后计数清零。
        assertTrue(NotifyUserPolicy.check(state, "a", "fresh-fp", base + 60_000L, "2026-12-28", 600).allowed)
    }

    @Test
    fun policy_dailyLimitBoundary_isNineAllowedTenBlocked() {
        val base = 1_000_000L
        val nine = quota(lastSentAtMillis = base, counts = mapOf("a" to 9))
        assertTrue(NotifyUserPolicy.check(nine, "a", "new-fp", base + 60_000L, "2026-12-27", 600).allowed)
        val ten = quota(lastSentAtMillis = base, counts = mapOf("a" to 10))
        assertEquals(
            NotifyUserCodes.DAILY_LIMIT,
            NotifyUserPolicy.check(ten, "a", "new-fp", base + 60_000L, "2026-12-27", 600).code,
        )
    }

    @Test
    fun policy_recordSentIncrementsCountAndPrunesExpiredFingerprints() {
        val base = 1_000_000L
        val state = NotifyUserQuota(
            dayKey = "2026-12-27",
            countsByAssistant = mapOf("a" to 2),
            lastSentAtMillis = base - 5_000L,
            recent = mapOf("old" to base - 180_000L, "edge" to base - 179_000L),
        )
        val next = NotifyUserPolicy.recordSent(state, "a", "new", base, "2026-12-27")
        assertEquals("2026-12-27", next.dayKey)
        assertEquals(3, next.countsByAssistant["a"])
        assertEquals(base, next.lastSentAtMillis)
        assertNull(next.recent["old"])
        assertEquals(base - 179_000L, next.recent["edge"])
        assertEquals(base, next.recent["new"])
    }

    @Test
    fun policy_recordSentResetsCountsOnNewDayButKeepsRateLimitHistory() {
        val base = 1_000_000L
        val state = NotifyUserQuota(
            dayKey = "2026-12-26",
            countsByAssistant = mapOf("a" to 3),
            lastSentAtMillis = base - 10_000L,
            recent = mapOf("fp" to base - 10_000L),
        )
        val next = NotifyUserPolicy.recordSent(state, "a", "fp2", base, "2026-12-27")
        assertEquals("2026-12-27", next.dayKey)
        assertEquals(1, next.countsByAssistant["a"])
        assertEquals(base, next.lastSentAtMillis)
        // 跨午夜后 20 秒限速仍生效。
        val verdict = NotifyUserPolicy.check(next, "a", "fp3", base + 10_000L, "2026-12-27", 0)
        assertEquals(NotifyUserCodes.RATE_LIMITED, verdict.code)
    }

    // ------------------------------------------------------------ 静默时段

    @Test
    fun quietHours_boundariesSpanMidnight() {
        fun minute(h: Int, m: Int) = h * 60 + m
        assertFalse(NotifyUserPolicy.isQuiet(minute(22, 59)))
        assertTrue(NotifyUserPolicy.isQuiet(minute(23, 0)))
        assertTrue(NotifyUserPolicy.isQuiet(minute(23, 59)))
        assertTrue(NotifyUserPolicy.isQuiet(minute(0, 0)))
        assertTrue(NotifyUserPolicy.isQuiet(minute(6, 59)))
        assertFalse(NotifyUserPolicy.isQuiet(minute(7, 0)))
        assertFalse(NotifyUserPolicy.isQuiet(minute(12, 0)))
    }

    @Test
    fun quietHours_sameStartEndDisablesAndWrapsNegativeMinutes() {
        assertFalse(NotifyUserPolicy.isQuiet(0, startMinute = 60, endMinute = 60))
        assertTrue(NotifyUserPolicy.isQuiet(0, startMinute = 100, endMinute = 60))
        assertFalse(NotifyUserPolicy.isQuiet(0, startMinute = 100, endMinute = 0)) // 终点不含
        assertTrue(NotifyUserPolicy.isQuiet(-60)) // 等价于 23:00
    }

    // ------------------------------------------------------------ 序列化（本地状态持久化的数据形状）

    @Test
    fun serialization_quotaAndRequestRoundTrip() {
        val quota = NotifyUserQuota(
            dayKey = "2026-12-27",
            countsByAssistant = mapOf("a" to 2),
            lastSentAtMillis = 123L,
            recent = mapOf("fp" to 456L),
        )
        assertEquals(quota, json.decodeFromString<NotifyUserQuota>(json.encodeToString(quota)))

        val request = NotifyUserRequest("标题", "正文", NotifyUserPriority.REMINDER, 30)
        assertEquals(request, json.decodeFromString<NotifyUserRequest>(json.encodeToString(request)))
        // 优先级按 wireName 落盘，旧数据/未知字段容错。
        assertEquals("reminder", request.priority.wireName)
        assertNotNull(json.decodeFromString<NotifyUserQuota>("""{"dayKey":"x","future":1}"""))
    }
}
