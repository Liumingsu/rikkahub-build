package me.rerere.rikkahub.data.schedule

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.uuid.Uuid

/**
 * #074 主动约定的纯逻辑单测源码（JVM 侧不依赖 Android）：
 *  - 下次触发计算（每天固定本地时刻 / 固定间隔网格 / 结束日期含当天）
 *  - 到期与恢复判定、总开关/静默/暂停/每日上限定闸
 *  - Notice.metadata 里的工具白名单 marker 解析与失败收紧
 *  - 当前轮白名单归属（不泄漏到之后的普通对话）、多 marker 取交集、工具过滤不改行为
 *  - 「每 N 小时」输入换算
 *
 * 注意：本文件为静态编写的测试源码，交付环境未执行 Gradle 编译/测试（见 handoff）。
 */
class AgreementLogicTest {
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun daily(
        start: String = "2026-12-01",
        timeMinutes: Int = 9 * 60,
        end: String? = null,
        max: Int? = null,
        quietStart: String = "",
        quietEnd: String = "",
    ) = AgreementRule(
        repeat = AgreementRepeat.DAILY,
        startDate = start,
        timeOfDayMinutes = timeMinutes,
        endDate = end,
        maxExecutions = max,
        quietStart = quietStart,
        quietEnd = quietEnd,
    )

    private fun interval(
        start: String = "2026-12-27",
        timeMinutes: Int,
        everyMinutes: Int,
        end: String? = null,
        max: Int? = null,
    ) = AgreementRule(
        repeat = AgreementRepeat.INTERVAL,
        startDate = start,
        timeOfDayMinutes = timeMinutes,
        intervalMinutes = everyMinutes,
        endDate = end,
        maxExecutions = max,
    )

    // ---------- 下次触发：每天固定本地时刻 ----------

    @Test
    fun daily_firesAtLocalClock_strictlyAfterNow() {
        val rule = daily()
        assertEquals(ms(2026, 12, 27, 9, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 8, 59), zone))
        // 恰好等于触发点时不原地重发，顺延到次日
        assertEquals(ms(2026, 12, 28, 9, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 9, 0), zone))
        assertEquals(ms(2026, 12, 28, 9, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 9, 1), zone))
        assertEquals(ms(2026, 12, 28, 9, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 23, 59), zone))
    }

    @Test
    fun daily_futureStartDate_waitsForStart() {
        val rule = daily(start = "2026-12-30")
        assertEquals(ms(2026, 12, 30, 9, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 10, 0), zone))
        assertEquals(ms(2026, 12, 31, 9, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 30, 9, 0), zone))
    }

    @Test
    fun daily_endDateIsInclusive() {
        val rule = daily(end = "2026-12-28")
        assertEquals(ms(2026, 12, 28, 9, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 10, 0), zone))
        assertEquals(ms(2026, 12, 28, 9, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 28, 8, 59), zone))
        // 结束日当天 09:00 触发过之后不再有下一个点
        assertNull(AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 28, 9, 0), zone))
        assertNull(AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 29, 0, 0), zone))
    }

    // ---------- 下次触发：每 N 分钟固定网格 ----------

    @Test
    fun interval_gridStartsAtAnchor_andSkipsMissedPoints() {
        val rule = interval(timeMinutes = 9 * 60 + 30, everyMinutes = 90)
        assertEquals(ms(2026, 12, 27, 9, 30), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 9, 29), zone))
        assertEquals(ms(2026, 12, 27, 11, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 9, 30), zone))
        // 09:31 已错过 09:30，不补发，直接算 11:00
        assertEquals(ms(2026, 12, 27, 11, 0), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 9, 31), zone))
        assertEquals(ms(2026, 12, 27, 12, 30), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 11, 0), zone))
    }

    @Test
    fun interval_crossesMidnight_andSupportsMultiDayIntervals() {
        val overnight = interval(timeMinutes = 23 * 60, everyMinutes = 120)
        assertEquals(ms(2026, 12, 28, 1, 0), AgreementSchedule.nextTriggerAfter(overnight, ms(2026, 12, 27, 23, 30), zone))
        assertEquals(ms(2026, 12, 28, 3, 0), AgreementSchedule.nextTriggerAfter(overnight, ms(2026, 12, 28, 1, 0), zone))

        val weekly = interval(start = "2026-12-01", timeMinutes = 10 * 60, everyMinutes = 7 * 24 * 60)
        assertEquals(ms(2026, 12, 15, 10, 0), AgreementSchedule.nextTriggerAfter(weekly, ms(2026, 12, 10, 0, 0), zone))
        assertEquals(ms(2026, 12, 15, 10, 0), AgreementSchedule.nextTriggerAfter(weekly, ms(2026, 12, 8, 10, 0), zone))
        assertEquals(ms(2026, 12, 1, 10, 0), AgreementSchedule.nextTriggerAfter(weekly, ms(2026, 11, 30, 0, 0), zone))
    }

    @Test
    fun interval_endDateIsInclusive() {
        val rule = interval(timeMinutes = 22 * 60, everyMinutes = 90, end = "2026-12-27")
        // 22:00 -> 23:30（结束日当天仍可触发）
        assertEquals(ms(2026, 12, 27, 23, 30), AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 22, 0), zone))
        // 下一个网格点 12-28 01:00 已越过结束日，不再触发
        assertNull(AgreementSchedule.nextTriggerAfter(rule, ms(2026, 12, 27, 23, 30), zone))
    }

    @Test
    fun invalidTimeOfDayYieldsNoTrigger() {
        val bad = daily(timeMinutes = 24 * 60)
        assertNull(AgreementSchedule.firstTriggerAfter(bad, ms(2026, 12, 27, 0, 0), zone))
        assertNull(AgreementSchedule.nextTriggerAfter(bad, ms(2026, 12, 27, 0, 0), zone))
    }

    // ---------- 到期、恢复 ----------

    @Test
    fun expiredByDate_onlyAfterEndDate() {
        val rule = daily(end = "2026-12-28")
        assertFalse(AgreementSchedule.isExpiredByDate(rule, ms(2026, 12, 28, 23, 59), zone))
        assertTrue(AgreementSchedule.isExpiredByDate(rule, ms(2026, 12, 29, 0, 0), zone))
        assertFalse(AgreementSchedule.isExpiredByDate(daily(end = null), ms(2030, 1, 1, 0, 0), zone))
    }

    @Test
    fun canResume_respectsEndDateAndMaxExecutions() {
        val rule = daily(end = "2026-12-31", max = 3)
        assertTrue(AgreementSchedule.canResume(rule, executions = 2, nowMs = ms(2026, 12, 27, 10, 0), zone = zone))
        assertFalse(AgreementSchedule.canResume(rule, executions = 3, nowMs = ms(2026, 12, 27, 10, 0), zone = zone))
        // 次数够但已过结束日：不能恢复
        assertFalse(AgreementSchedule.canResume(rule, executions = 0, nowMs = ms(2027, 1, 1, 0, 0), zone = zone))
        // 无次数上限、未过期：一直可恢复
        assertTrue(AgreementSchedule.canResume(daily(), executions = 999, nowMs = ms(2027, 1, 1, 0, 0), zone = zone))
    }

    // ---------- 到点闸门 ----------

    private fun gate(
        rule: AgreementRule = daily(),
        nowMs: Long = ms(2026, 12, 27, 10, 0),
        globalEnabled: Boolean = true,
        globalQuietStart: String = "",
        globalQuietEnd: String = "",
        globalPausedUntilMs: Long = 0,
        dailyLimit: Int = 0,
        sentToday: Int = 0,
    ): AgreementGate.Decision = AgreementGate.check(
        globalEnabled = globalEnabled,
        globalQuietStart = globalQuietStart,
        globalQuietEnd = globalQuietEnd,
        globalPausedUntilMs = globalPausedUntilMs,
        dailyLimit = dailyLimit,
        sentToday = sentToday,
        rule = rule,
        nowMs = nowMs,
        zone = zone,
    )

    @Test
    fun gate_allowsWhenEverythingClear() {
        val decision = gate()
        assertTrue(decision.allowed)
        assertEquals(AgreementReasons.OK, decision.reason)
    }

    @Test
    fun gate_globalSwitchClosed_blocks() {
        val decision = gate(globalEnabled = false)
        assertFalse(decision.allowed)
        assertEquals(AgreementReasons.GLOBAL_DISABLED, decision.reason)
    }

    @Test
    fun gate_globalQuietHours_handlesCrossMidnightAndEndBoundary() {
        val start = "22:00"
        val end = "07:00"
        assertFalse(gate(nowMs = ms(2026, 12, 27, 22, 0), globalQuietStart = start, globalQuietEnd = end).allowed)
        assertFalse(gate(nowMs = ms(2026, 12, 27, 23, 30), globalQuietStart = start, globalQuietEnd = end).allowed)
        assertFalse(gate(nowMs = ms(2026, 12, 28, 0, 0), globalQuietStart = start, globalQuietEnd = end).allowed)
        assertFalse(gate(nowMs = ms(2026, 12, 28, 6, 59), globalQuietStart = start, globalQuietEnd = end).allowed)
        // 结束时刻为开区间：07:00 已可触发
        assertTrue(gate(nowMs = ms(2026, 12, 28, 7, 0), globalQuietStart = start, globalQuietEnd = end).allowed)
        assertTrue(gate(nowMs = ms(2026, 12, 27, 21, 59), globalQuietStart = start, globalQuietEnd = end).allowed)
    }

    @Test
    fun gate_ruleQuietHours_blocksOnlyForThatAgreement() {
        val rule = daily(quietStart = "12:00", quietEnd = "13:00")
        val blocked = gate(rule = rule, nowMs = ms(2026, 12, 27, 12, 30))
        assertFalse(blocked.allowed)
        assertEquals(AgreementReasons.QUIET_HOURS, blocked.reason)
        assertTrue(gate(rule = rule, nowMs = ms(2026, 12, 27, 13, 0)).allowed)
        assertTrue(gate(rule = daily(), nowMs = ms(2026, 12, 27, 12, 30)).allowed)
    }

    @Test
    fun gate_globalPausedUntil_blocksStrictlyBeforeResumeTime() {
        val now = ms(2026, 12, 27, 10, 0)
        val blocked = gate(nowMs = now, globalPausedUntilMs = now + 1)
        assertFalse(blocked.allowed)
        assertEquals(AgreementReasons.AUTO_PAUSED, blocked.reason)
        // 恰好到暂停截止时刻即可触发
        assertTrue(gate(nowMs = now, globalPausedUntilMs = now).allowed)
    }

    @Test
    fun gate_dailyLimit_zeroMeansUnlimited_otherwiseCaps() {
        assertTrue(gate(dailyLimit = 0, sentToday = 999).allowed)
        assertTrue(gate(dailyLimit = 3, sentToday = 2).allowed)
        val blocked = gate(dailyLimit = 3, sentToday = 3)
        assertFalse(blocked.allowed)
        assertEquals(AgreementReasons.DAILY_LIMIT, blocked.reason)
    }

    // ---------- Notice.metadata 白名单 marker ----------

    private fun notice(allowedTools: List<String>?, id: String = "agr-1", key: String = "agreement:agr-1:100"): UIMessage =
        UIMessage(
            role = MessageRole.USER,
            parts = listOf(
                UIMessagePart.Notice(
                    title = "约定",
                    text = "约定的正文",
                    metadata = AgreementToolPolicy.noticeMetadata(id, key, allowedTools),
                )
            ),
        )

    private fun assistant(text: String = "好的"): UIMessage =
        UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text(text)))

    private fun user(text: String): UIMessage =
        UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text(text)))

    private fun conversation(vararg messages: UIMessage): Conversation =
        Conversation.ofId(id = Uuid.random(), messages = messages.map { MessageNode.of(it) })

    @Test
    fun parseMarker_roundTripsRestrictedWhitelist() {
        val metadata = AgreementToolPolicy.noticeMetadata("agr-1", "agreement:agr-1:100", listOf("search", "calendar"))
        assertEquals(
            AgreementToolPolicy.Marker("agr-1", "agreement:agr-1:100", listOf("search", "calendar")),
            AgreementToolPolicy.parseMarker(metadata),
        )
        assertNotNull(AgreementToolPolicy.parseMarker(metadata))
    }

    @Test
    fun parseMarker_nullOrMissingWhitelistMeansUnrestricted() {
        val omitted = AgreementToolPolicy.noticeMetadata("agr-1", "key", null)
        val parsed = AgreementToolPolicy.parseMarker(omitted)
        assertEquals(AgreementToolPolicy.Marker("agr-1", "key", null), parsed)
        val inner = omitted[AgreementToolPolicy.META_KEY]!!.jsonObject
        assertFalse("null 白名单应省略字段", inner.containsKey("allowedTools"))

        val explicitNull = buildJsonObject {
            put(AgreementToolPolicy.META_KEY, buildJsonObject {
                put("v", AgreementToolPolicy.META_VERSION)
                put("agreementId", "agr-1")
                put("triggerKey", "key")
                put("allowedTools", JsonNull)
            })
        }
        assertNull(AgreementToolPolicy.parseMarker(explicitNull)?.allowedTools)
    }

    @Test
    fun parseMarker_emptyArrayMeansNoTools() {
        val metadata = AgreementToolPolicy.noticeMetadata("agr-1", "key", emptyList())
        assertEquals(emptyList<String>(), AgreementToolPolicy.parseMarker(metadata)?.allowedTools)
        assertNotNull(AgreementToolPolicy.parseMarker(metadata))
    }

    @Test
    fun parseMarker_malformedWhitelistFailsClosedToNoTools() {
        val malformed = buildJsonObject {
            put(AgreementToolPolicy.META_KEY, buildJsonObject {
                put("v", AgreementToolPolicy.META_VERSION)
                put("agreementId", "agr-1")
                put("triggerKey", "key")
                put("allowedTools", "search") // 不是数组
            })
        }
        val parsed = AgreementToolPolicy.parseMarker(malformed)
        assertNotNull(parsed)
        assertEquals(emptyList<String>(), parsed?.allowedTools)
    }

    @Test
    fun parseMarker_missingVersionKeyOrForeignMetadataReturnsNull() {
        assertNull(AgreementToolPolicy.parseMarker(null))
        assertNull(AgreementToolPolicy.parseMarker(buildJsonObject { put("other", "x") }))
        val future = buildJsonObject {
            put(AgreementToolPolicy.META_KEY, buildJsonObject {
                put("v", AgreementToolPolicy.META_VERSION + 1)
                put("agreementId", "agr-1")
                put("triggerKey", "key")
            })
        }
        assertNull(AgreementToolPolicy.parseMarker(future))
        val noId = buildJsonObject {
            put(AgreementToolPolicy.META_KEY, buildJsonObject {
                put("v", AgreementToolPolicy.META_VERSION)
                put("triggerKey", "key")
            })
        }
        assertNull(AgreementToolPolicy.parseMarker(noId))
        val noKey = buildJsonObject {
            put(AgreementToolPolicy.META_KEY, buildJsonObject {
                put("v", AgreementToolPolicy.META_VERSION)
                put("agreementId", "agr-1")
            })
        }
        assertNull(AgreementToolPolicy.parseMarker(noKey))
    }

    // ---------- 当前轮白名单归属 ----------

    @Test
    fun resolve_agreementNoticeTurn_appliesWhitelist() {
        val policy = AgreementToolPolicy.resolve(conversation(notice(listOf("search", "calendar")), assistant()))
        assertNotNull(policy)
        assertEquals(setOf("search", "calendar"), policy!!.allowedTools)
    }

    @Test
    fun resolve_contextFromLastUserMessage_toToolContinuationStillApplies() {
        // 约定轮 -> 助手发起工具调用（同一助手节点/新助手节点）后不再有用户消息
        val conv = conversation(notice(listOf("search")), assistant("正在查"), assistant("查到了"))
        assertEquals(setOf("search"), AgreementToolPolicy.resolve(conv)?.allowedTools)
    }

    @Test
    fun resolve_multipleNoticesInSameTurn_intersectWhitelists() {
        val conv = conversation(
            notice(listOf("a", "b"), id = "agr-1"),
            notice(listOf("b", "c"), id = "agr-2", key = "agreement:agr-2:100"),
            assistant(),
        )
        assertEquals(setOf("b"), AgreementToolPolicy.resolve(conv)?.allowedTools)
    }

    @Test
    fun resolve_unrestrictedNoticeDoesNotBroadenRestrictedOne() {
        val conv = conversation(notice(null, id = "agr-1"), notice(listOf("a", "b")), assistant())
        assertEquals(setOf("a", "b"), AgreementToolPolicy.resolve(conv)?.allowedTools)
    }

    @Test
    fun resolve_allUnrestrictedNoticesMeansNoRestriction() {
        val conv = conversation(notice(null), assistant())
        assertNull(AgreementToolPolicy.resolve(conv))
    }

    @Test
    fun resolve_emptyWhitelistMeansPolicyWithNoTools() {
        val conv = conversation(notice(emptyList()), assistant())
        val policy = AgreementToolPolicy.resolve(conv)
        assertNotNull(policy)
        assertEquals(emptySet<String>(), policy!!.allowedTools)
        assertFalse(policy.permits("search"))
    }

    @Test
    fun resolve_doesNotLeakIntoLaterOrdinaryTurn() {
        val conv = conversation(
            notice(listOf("search")),
            assistant("上次约定执行完了"),
            user("那再帮我写段代码"),
            assistant(),
        )
        assertNull(AgreementToolPolicy.resolve(conv))
    }

    @Test
    fun resolve_noticeQueuedRightBeforeUserTextInSameTurn_keepsWhitelist() {
        val conv = conversation(
            notice(listOf("search")),
            user("顺便把刚才的结果整理一下"),
            assistant(),
        )
        assertEquals(setOf("search"), AgreementToolPolicy.resolve(conv)?.allowedTools)
    }

    @Test
    fun resolve_plainConversation_returnsNull() {
        assertNull(AgreementToolPolicy.resolve(conversation(user("你好"), assistant())))
        assertNull(AgreementToolPolicy.resolve(null))
    }

    // ---------- 工具过滤 ----------

    private fun tool(name: String, needsApproval: Boolean = false): Tool = Tool(
        name = name,
        description = name,
        needsApproval = { needsApproval },
        execute = { emptyList() },
    )

    @Test
    fun filterTools_keepsOnlyWhitelistedNames_inOriginalOrder_andPreservesToolIdentity() {
        val search = tool("search")
        val calendar = tool("calendar")
        val send = tool("send_message", needsApproval = true)
        val tools = listOf(search, calendar, send)

        val conv = conversation(notice(listOf("send_message", "search")), assistant())
        val policy = AgreementToolPolicy.resolve(conv)
        val kept = AgreementToolPolicy.filterTools(policy, tools)

        assertEquals(listOf("search", "send_message"), kept.map { it.name })
        assertSame(search, kept[0])
        assertSame(send, kept[1])
        // 写操作原有的审批要求原样保留
        assertTrue(kept[1].needsApproval(JsonNull))
        assertFalse(kept[0].needsApproval(JsonNull))
    }

    @Test
    fun filterTools_emptyWhitelistActuallyRemovesEverything() {
        val tools = listOf(tool("search"), tool("calendar"))
        val policy = AgreementToolPolicy.resolve(conversation(notice(emptyList()), assistant()))
        assertTrue(AgreementToolPolicy.filterTools(policy, tools).isEmpty())
    }

    @Test
    fun filterTools_noPolicyLeavesToolsUntouched() {
        val tools = listOf(tool("search"), tool("calendar"))
        assertEquals(tools, AgreementToolPolicy.filterTools(null, tools))
    }

    @Test
    fun filterTools_unknownWhitelistNamesSimplyMatchNothing() {
        val tools = listOf(tool("search"))
        val policy = AgreementToolPolicy.resolve(conversation(notice(listOf("not_a_tool")), assistant()))
        assertTrue(AgreementToolPolicy.filterTools(policy, tools).isEmpty())
    }

    // ---------- 「每 N 小时」输入换算 ----------

    @Test
    fun hoursToMinutes_validValues() {
        assertEquals(120, FutureInstructionStore.hoursToMinutes("2"))
        assertEquals(90, FutureInstructionStore.hoursToMinutes("1.5"))
        assertEquals(90, FutureInstructionStore.hoursToMinutes(" 1.5 "))
        assertEquals(6, FutureInstructionStore.hoursToMinutes("0.1"))
        assertEquals(7 * 24 * 60, FutureInstructionStore.hoursToMinutes("168"))
    }

    @Test
    fun hoursToMinutes_invalidValuesReturnNull() {
        assertNull(FutureInstructionStore.hoursToMinutes(""))
        assertNull(FutureInstructionStore.hoursToMinutes("abc"))
        assertNull(FutureInstructionStore.hoursToMinutes("0"))
        assertNull(FutureInstructionStore.hoursToMinutes("-1"))
        assertNull(FutureInstructionStore.hoursToMinutes("0.001")) // 四舍五入后 0 分钟，越界
        assertNull(FutureInstructionStore.hoursToMinutes("200")) // 超过 168 小时
        assertNull(FutureInstructionStore.hoursToMinutes("NaN"))
        assertNull(FutureInstructionStore.hoursToMinutes("Infinity"))
    }

    @Test
    fun minutesToHoursText_formatsWithoutTrailingZeros() {
        assertEquals("2", FutureInstructionStore.minutesToHoursText(120))
        assertEquals("1.5", FutureInstructionStore.minutesToHoursText(90))
        assertEquals("0.5", FutureInstructionStore.minutesToHoursText(30))
        assertEquals("0.75", FutureInstructionStore.minutesToHoursText(45))
    }
}
