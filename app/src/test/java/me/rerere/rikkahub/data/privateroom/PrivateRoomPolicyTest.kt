package me.rerere.rikkahub.data.privateroom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 授权状态机纯策略单测：只依赖 JVM + policy，不碰文件与 Android。 */
class PrivateRoomPolicyTest {
    private val t0 = 10_000L
    private val caller = "assistant-a"

    private fun req(
        assistantId: String = caller,
        recordIds: List<String> = listOf("r1", "r2"),
        ttlSeconds: Int = 300,
        requestedAt: Long = t0,
        status: PrivateRoomAccessStatus = PrivateRoomAccessStatus.PENDING,
        decidedAt: Long? = null,
        refs: List<PrivateRoomRecordRef> = emptyList(),
    ) = PrivateRoomAccessRequestView(
        id = "q1",
        assistantId = assistantId,
        purpose = "帮我整理今天的笔记",
        recordIds = recordIds,
        ttlSeconds = ttlSeconds,
        requestedAt = requestedAt,
        status = status,
        decidedAt = decidedAt,
        approvedRefs = refs,
    )

    @Test
    fun validateCreate_rejectsBadInputsWithStableCodes() {
        val owned = setOf("r1", "r2")
        assertEquals("invalid_purpose", PrivateRoomPolicy.validateCreate("   ", listOf("r1"), 300, owned))
        assertEquals("invalid_purpose", PrivateRoomPolicy.validateCreate("x".repeat(201), listOf("r1"), 300, owned))
        assertEquals("invalid_record_ids", PrivateRoomPolicy.validateCreate("p", emptyList(), 300, owned))
        assertEquals("invalid_record_ids", PrivateRoomPolicy.validateCreate("p", listOf("r1", "r1"), 300, owned))
        assertEquals("invalid_ttl", PrivateRoomPolicy.validateCreate("p", listOf("r1"), 59, owned))
        assertEquals("invalid_ttl", PrivateRoomPolicy.validateCreate("p", listOf("r1"), 901, owned))
        assertEquals("unknown_record", PrivateRoomPolicy.validateCreate("p", listOf("r1", "other"), 300, owned))
        assertNull(PrivateRoomPolicy.validateCreate("p", listOf("r1"), 60, owned))
        assertNull(PrivateRoomPolicy.validateCreate("p", listOf("r2", "r1"), 900, owned))
    }

    @Test
    fun pending_expiresAfterMinOfTtlAndPendingCap() {
        assertEquals(t0 + 60_000L, PrivateRoomPolicy.deadlineOf(req(ttlSeconds = 60)))
        assertEquals(t0 + 300_000L, PrivateRoomPolicy.deadlineOf(req(ttlSeconds = 900)))
        assertEquals(PrivateRoomAccessStatus.PENDING, PrivateRoomPolicy.effectiveStatus(req(), t0 + 299_999L))
        assertEquals(PrivateRoomAccessStatus.EXPIRED, PrivateRoomPolicy.effectiveStatus(req(), t0 + 300_000L))
    }

    @Test
    fun approved_lifetimeStartsAtDecisionNotRequest() {
        val approved = req(
            status = PrivateRoomAccessStatus.APPROVED,
            decidedAt = t0 + 200_000L,
            ttlSeconds = 300,
            refs = listOf(PrivateRoomRecordRef("r1", 1)),
        )
        assertEquals(t0 + 500_000L, PrivateRoomPolicy.deadlineOf(approved))
        assertEquals(PrivateRoomAccessStatus.APPROVED, PrivateRoomPolicy.effectiveStatus(approved, t0 + 499_999L))
        assertEquals(PrivateRoomAccessStatus.EXPIRED, PrivateRoomPolicy.effectiveStatus(approved, t0 + 500_000L))
    }

    @Test
    fun terminalStatuses_neverMutateWithTime() {
        for (status in listOf(PrivateRoomAccessStatus.DENIED, PrivateRoomAccessStatus.REVOKED, PrivateRoomAccessStatus.EXPIRED)) {
            val r = req(status = status, decidedAt = t0 + 1_000L)
            assertEquals(status, PrivateRoomPolicy.effectiveStatus(r, t0 + 999_999_999L))
        }
    }

    @Test
    fun validateDecision_approvalNeedsExplicitOwnedSubset() {
        val r = req()
        val refs = mapOf("r1" to 1, "r2" to 2)
        assertEquals("not_found", PrivateRoomPolicy.validateDecision(r, "assistant-b", true, listOf("r1"), t0 + 1, refs))
        assertEquals("request_expired", PrivateRoomPolicy.validateDecision(req(ttlSeconds = 60), caller, true, listOf("r1"), t0 + 60_000L, refs))
        assertEquals(
            "invalid_state",
            PrivateRoomPolicy.validateDecision(req(status = PrivateRoomAccessStatus.APPROVED, refs = listOf(PrivateRoomRecordRef("r1", 1))), caller, true, listOf("r1"), t0 + 1, refs),
        )
        assertEquals("explicit_scope_required", PrivateRoomPolicy.validateDecision(r, caller, true, null, t0 + 1, refs))
        assertEquals("empty_subset", PrivateRoomPolicy.validateDecision(r, caller, true, emptyList(), t0 + 1, refs))
        assertEquals("invalid_subset", PrivateRoomPolicy.validateDecision(r, caller, true, listOf("r1", "r1"), t0 + 1, refs))
        assertEquals("invalid_subset", PrivateRoomPolicy.validateDecision(r, caller, true, listOf("r2", "r3"), t0 + 1, refs))
        assertEquals("request_stale", PrivateRoomPolicy.validateDecision(r, caller, true, listOf("r2"), t0 + 1, mapOf("r1" to 1)))
        assertNull(PrivateRoomPolicy.validateDecision(r, caller, true, listOf("r2"), t0 + 1, refs))
        assertNull(PrivateRoomPolicy.validateDecision(r, caller, false, null, t0 + 1, refs))
        // 拒绝也不能越过过期/已处理检查。
        assertEquals("request_expired", PrivateRoomPolicy.validateDecision(req(ttlSeconds = 60), caller, false, null, t0 + 60_000L, refs))
    }

    @Test
    fun approvedRefs_pinVersionAtApprovalTime() {
        val pinned = PrivateRoomPolicy.approvedRefsFor(req(), listOf("r2", "r1"), mapOf("r1" to 3, "r2" to 1))
        assertEquals(listOf(PrivateRoomRecordRef("r2", 1), PrivateRoomRecordRef("r1", 3)), pinned)
    }

    @Test
    fun validateGrant_requiresApprovedUnexpiredRequestWithRefs() {
        val good = req(status = PrivateRoomAccessStatus.APPROVED, decidedAt = t0 + 1, refs = listOf(PrivateRoomRecordRef("r1", 1)))
        assertNull(PrivateRoomPolicy.validateGrant(good, caller, t0 + 2))
        assertEquals("request_not_found", PrivateRoomPolicy.validateGrant(null, caller, t0 + 2))
        assertEquals("request_not_found", PrivateRoomPolicy.validateGrant(good, "assistant-b", t0 + 2))
        assertEquals("access_not_approved", PrivateRoomPolicy.validateGrant(req(), caller, t0 + 2))
        assertEquals("access_not_approved", PrivateRoomPolicy.validateGrant(good, caller, t0 + 1 + 301_000L))
        assertEquals("grant_stale", PrivateRoomPolicy.validateGrant(good.copy(approvedRefs = emptyList()), caller, t0 + 2))
    }

    @Test
    fun validateRead_isScopedToCallerSubsetVersionAndTime() {
        val good = req(status = PrivateRoomAccessStatus.APPROVED, decidedAt = t0 + 1, refs = listOf(PrivateRoomRecordRef("r1", 2)))
        val r1 = PrivateRoomRecordRef("r1", 2)
        assertNull(PrivateRoomPolicy.validateRead(good, caller, "r1", r1, t0 + 2))
        assertEquals("no_such_request", PrivateRoomPolicy.validateRead(null, caller, "r1", r1, t0 + 2))
        assertEquals("no_such_request", PrivateRoomPolicy.validateRead(good, "assistant-b", "r1", r1, t0 + 2))
        assertEquals("grant_expired", PrivateRoomPolicy.validateRead(good, caller, "r1", r1, t0 + 1 + 300_000L))
        assertEquals("not_approved", PrivateRoomPolicy.validateRead(req(), caller, "r1", r1, t0 + 2))
        assertEquals("record_not_granted", PrivateRoomPolicy.validateRead(good, caller, "r2", PrivateRoomRecordRef("r2", 1), t0 + 2))
        assertEquals("record_missing", PrivateRoomPolicy.validateRead(good, caller, "r1", null, t0 + 2))
        assertEquals("grant_stale", PrivateRoomPolicy.validateRead(good, caller, "r1", PrivateRoomRecordRef("r1", 3), t0 + 2))
        // 授权只读：任何写入入口都不消费 approvedRefs（由 Repository 的 aiWrite 强制所有权单独处理）。
        assertEquals(1, good.approvedRefs.size)
    }

    @Test
    fun revokeOutcome_allowsOnlyOwnPendingOrApprovedAndIsIdempotentForRevoked() {
        assertEquals("not_found", PrivateRoomPolicy.revokeOutcome(req(), "assistant-b"))
        assertNull(PrivateRoomPolicy.revokeOutcome(req(), caller))
        assertNull(PrivateRoomPolicy.revokeOutcome(req(status = PrivateRoomAccessStatus.APPROVED), caller))
        assertEquals("already_revoked", PrivateRoomPolicy.revokeOutcome(req(status = PrivateRoomAccessStatus.REVOKED), caller))
        assertEquals("invalid_state", PrivateRoomPolicy.revokeOutcome(req(status = PrivateRoomAccessStatus.DENIED), caller))
        assertEquals("invalid_state", PrivateRoomPolicy.revokeOutcome(req(status = PrivateRoomAccessStatus.EXPIRED), caller))
    }

    @Test
    fun deleteRecord_revokesPendingAndApprovedRequestsThatMentionIt_otherRoomUntouched() {
        val approved = req(
            status = PrivateRoomAccessStatus.APPROVED,
            refs = listOf(PrivateRoomRecordRef("r1", 1)),
        )
        assertTrue(PrivateRoomPolicy.shouldRevokeOnRecordDelete(req(), caller, "r1"))
        assertTrue(PrivateRoomPolicy.shouldRevokeOnRecordDelete(approved, caller, "r1"))
        assertFalse(PrivateRoomPolicy.shouldRevokeOnRecordDelete(approved, caller, "r2"))
        assertFalse(PrivateRoomPolicy.shouldRevokeOnRecordDelete(req(assistantId = "assistant-b"), caller, "r1"))
        assertFalse(PrivateRoomPolicy.shouldRevokeOnRecordDelete(req(status = PrivateRoomAccessStatus.DENIED), caller, "r1"))
        assertFalse(PrivateRoomPolicy.shouldRevokeOnRecordDelete(req(status = PrivateRoomAccessStatus.REVOKED), caller, "r1"))
    }

    @Test
    fun updateRecord_revokesOnlyApprovedGrantsPinnedToOldVersion() {
        val approved = req(status = PrivateRoomAccessStatus.APPROVED, refs = listOf(PrivateRoomRecordRef("r1", 1)))
        assertTrue(PrivateRoomPolicy.shouldRevokeOnRecordUpdate(approved, caller, "r1", newVersion = 2))
        assertFalse(PrivateRoomPolicy.shouldRevokeOnRecordUpdate(approved, caller, "r2", newVersion = 2))
        assertFalse(PrivateRoomPolicy.shouldRevokeOnRecordUpdate(approved, caller, "r1", newVersion = 1))
        assertFalse(PrivateRoomPolicy.shouldRevokeOnRecordUpdate(req(), caller, "r1", newVersion = 2))
        assertFalse(PrivateRoomPolicy.shouldRevokeOnRecordUpdate(approved, "assistant-b", "r1", newVersion = 2))
    }

    @Test
    fun lock_revokesEveryPendingOrApprovedGrant() {
        for (status in listOf(PrivateRoomAccessStatus.PENDING, PrivateRoomAccessStatus.APPROVED)) {
            assertTrue(PrivateRoomPolicy.shouldRevokeOnLock(req(status = status)))
        }
        for (status in listOf(PrivateRoomAccessStatus.DENIED, PrivateRoomAccessStatus.REVOKED, PrivateRoomAccessStatus.EXPIRED)) {
            assertFalse(PrivateRoomPolicy.shouldRevokeOnLock(req(status = status)))
        }
    }
}
