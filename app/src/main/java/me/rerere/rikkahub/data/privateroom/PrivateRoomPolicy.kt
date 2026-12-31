package me.rerere.rikkahub.data.privateroom

/** 私密室加密契约 / 访问策略版本。持久化状态里记录，读到更高版本时拒绝打开（不降级、不猜）。 */
internal const val PRIVATE_ROOM_SCHEMA_VERSION = 2
internal const val MAX_RECORD_TITLE_CHARS = 80
internal const val MAX_RECORD_BODY_CHARS = 20_000
internal const val MAX_RECORDS_PER_ROOM = 500
internal const val MAX_REQUEST_RECORDS = 20
internal const val ACCESS_TTL_MIN_SECONDS = 60
internal const val ACCESS_TTL_MAX_SECONDS = 900
internal const val ACCESS_TTL_DEFAULT_SECONDS = 300
/** 别名：Repository 默认参数使用该名。 */
internal const val DEFAULT_TTL_SECONDS = ACCESS_TTL_DEFAULT_SECONDS
internal const val MAX_PURPOSE_CHARS = 200
internal const val MAX_AUDIT_EVENTS = 500
internal const val MAX_REQUESTS_STORED = 100

internal enum class PrivateRoomAccessStatus { PENDING, APPROVED, DENIED, REVOKED, EXPIRED }

/** 纯策略层的访问申请视图（与持久化模型字段一致，便于单测不依赖 Android / 序列化）。 */
internal data class PrivateRoomAccessRequestView(
    val id: String,
    val assistantId: String,
    val purpose: String,
    val recordIds: List<String>,
    val ttlSeconds: Int,
    val requestedAt: Long,
    val status: PrivateRoomAccessStatus = PrivateRoomAccessStatus.PENDING,
    val decidedAt: Long? = null,
    val approvedRefs: List<PrivateRoomRecordRef> = emptyList(),
)

/**
 * 授权状态机（纯函数，时钟由调用方传入）：
 *
 *   PENDING ──批准──▶ APPROVED ──到期──▶ EXPIRED
 *      │                 │
 *      ├──拒绝──▶ DENIED  ├──AI 撤销 / 删除记录 / 更新记录 / 锁定──▶ REVOKED
 *      └──到期──▶ EXPIRED
 *
 * 读取必须同时满足：申请属于调用者助手、状态 APPROVED、未到批准后的期限、
 * 记录 id 在“明确批准的子集”内、且磁盘上版本仍等于批准时版本。
 * 批准本身不读正文；AI 工具永远拿不到未批准记录；授权只读，不授予写/删。
 */
internal object PrivateRoomPolicy {
    private const val MS_PER_SECOND = 1000L

    fun ttlMillis(ttlSeconds: Int): Long = ttlSeconds * MS_PER_SECOND

    /** 待批阶段最多等 [PENDING_MAX_SECONDS]；批准后期限从“批准时刻”起算，给足所选 TTL。 */
    fun pendingDeadlineOf(request: PrivateRoomAccessRequestView): Long =
        request.requestedAt + ttlMillis(minOf(request.ttlSeconds, PENDING_MAX_SECONDS))

    fun deadlineOf(request: PrivateRoomAccessRequestView): Long? = when {
        request.status == PrivateRoomAccessStatus.PENDING -> pendingDeadlineOf(request)
        request.decidedAt != null -> request.decidedAt + ttlMillis(request.ttlSeconds)
        else -> null
    }

    fun effectiveStatus(request: PrivateRoomAccessRequestView, now: Long): PrivateRoomAccessStatus {
        if (request.status == PrivateRoomAccessStatus.PENDING || request.status == PrivateRoomAccessStatus.APPROVED) {
            val deadline = deadlineOf(request)
            if (deadline != null && now >= deadline) return PrivateRoomAccessStatus.EXPIRED
        }
        return request.status
    }

    /** 校验发起申请；返回 null 表示合法，否则为错误码。所有权不匹配一律当作 unknown_record，不泄露存在性。 */
    fun validateCreate(
        purpose: String,
        recordIds: List<String>,
        ttlSeconds: Int,
        ownedRecordIds: Set<String>,
    ): String? {
        val trimmedPurpose = purpose.trim()
        if (trimmedPurpose.isEmpty() || trimmedPurpose.length > MAX_PURPOSE_CHARS) return "invalid_purpose"
        if (recordIds.isEmpty()) return "invalid_record_ids"
        if (recordIds.size != recordIds.distinct().size) return "invalid_record_ids"
        if (ttlSeconds !in ACCESS_TTL_MIN_SECONDS..ACCESS_TTL_MAX_SECONDS) return "invalid_ttl"
        if (recordIds.any { it !in ownedRecordIds }) return "unknown_record"
        return null
    }

    /** 校验 AI 对真实申请的决定；AI 只能处理自己名下、仍为 PENDING、未过期的申请。 */
    fun validateDecision(
        request: PrivateRoomAccessRequestView,
        callerAssistantId: String,
        approve: Boolean,
        requestedSubset: List<String>?,
        now: Long,
        currentRefs: Map<String, Int>,
    ): String? {
        if (request.assistantId != callerAssistantId) return "not_found"
        val status = effectiveStatus(request, now)
        if (status == PrivateRoomAccessStatus.EXPIRED) return "request_expired"
        if (status != PrivateRoomAccessStatus.PENDING) return "invalid_state"
        if (!approve) return null
        // 批准必须显式给出记录子集：null 不表示“全选”，而是调用方没有做明确选择。
        val chosen = requestedSubset ?: return "explicit_scope_required"
        if (chosen.isEmpty()) return "empty_subset"
        if (chosen.size > MAX_REQUEST_RECORDS) return "too_many_records"
        if (chosen.size != chosen.distinct().size) return "invalid_subset"
        if (chosen.any { it !in request.recordIds }) return "invalid_subset"
        // 申请后记录被删或所有权变化：不能批准已经不存在的目标。
        if (chosen.any { it !in currentRefs.keys }) return "request_stale"
        return null
    }

    /** 批准时把子集钉到当前记录版本；之后记录更新，版本不等即拒读。子集必须非空且已通过 [validateDecision]。 */
    fun approvedRefsFor(request: PrivateRoomAccessRequestView, subset: List<String>, currentRefs: Map<String, Int>): List<PrivateRoomRecordRef> =
        subset.map { id -> PrivateRoomRecordRef(id, currentRefs.getValue(id)) }

    /** 授权列表/读取的前置校验：必须是该房间的、当前确实处于 APPROVED 且未过期的申请。 */
    fun validateGrant(request: PrivateRoomAccessRequestView?, roomAssistantId: String, now: Long): String? {
        if (request == null || request.assistantId != roomAssistantId) return "request_not_found"
        if (effectiveStatus(request, now) != PrivateRoomAccessStatus.APPROVED) return "access_not_approved"
        if (request.approvedRefs.isEmpty()) return "grant_stale"
        return null
    }

    /** 读取前校验；返回 null 表示允许，否则为拒绝原因码（写入审计，不含正文）。 */
    fun validateRead(
        request: PrivateRoomAccessRequestView?,
        callerAssistantId: String,
        recordId: String,
        currentRef: PrivateRoomRecordRef?,
        now: Long,
    ): String? {
        if (request == null || request.assistantId != callerAssistantId) return "no_such_request"
        if (effectiveStatus(request, now) == PrivateRoomAccessStatus.EXPIRED) return "grant_expired"
        if (request.status != PrivateRoomAccessStatus.APPROVED) return "not_approved"
        val pinned = request.approvedRefs.firstOrNull { it.id == recordId } ?: return "record_not_granted"
        if (currentRef == null || currentRef.id != recordId) return "record_missing"
        if (currentRef.version != pinned.version) return "grant_stale"
        return null
    }

    /** AI 可撤销自己名下的 APPROVED/PENDING 申请；已 REVOKED 视为幂等成功，其余非法。 */
    fun revokeOutcome(request: PrivateRoomAccessRequestView, callerAssistantId: String): String? {
        if (request.assistantId != callerAssistantId) return "not_found"
        return when (request.status) {
            PrivateRoomAccessStatus.APPROVED, PrivateRoomAccessStatus.PENDING -> null
            PrivateRoomAccessStatus.REVOKED -> "already_revoked"
            else -> "invalid_state"
        }
    }

    /** 删除记录：同步撤销所有（该记录所属助手名下）提到该记录的申请，包括尚未批准的。 */
    fun shouldRevokeOnRecordDelete(request: PrivateRoomAccessRequestView, ownerAssistantId: String, recordId: String): Boolean {
        if (request.assistantId != ownerAssistantId) return false
        return when (request.status) {
            // 待批：只看申请时快照的范围；批准：只看实际钉住版本的子集（范围快照里但未被批准的记录不构成授权）。
            PrivateRoomAccessStatus.PENDING -> recordId in request.recordIds
            PrivateRoomAccessStatus.APPROVED -> request.approvedRefs.any { it.id == recordId }
            else -> false
        }
    }

    /** 更新记录：仅撤销已批准且钉在旧版本的授权；待批申请在批准时会重新钉到最新版本。 */
    fun shouldRevokeOnRecordUpdate(request: PrivateRoomAccessRequestView, ownerAssistantId: String, recordId: String, newVersion: Int): Boolean =
        request.assistantId == ownerAssistantId &&
            request.status == PrivateRoomAccessStatus.APPROVED &&
            request.approvedRefs.any { it.id == recordId && it.version != newVersion }

    /** 锁定 / 退出解锁态：撤销全部可撤销授权（AI 之前的批准不能跨锁定继续有效）。 */
    fun shouldRevokeOnLock(request: PrivateRoomAccessRequestView): Boolean =
        request.status == PrivateRoomAccessStatus.PENDING || request.status == PrivateRoomAccessStatus.APPROVED

    /** 申请列表里对 AI 的“预览”：只给元信息，不含任何记录标题/正文。 */
    fun describeRequest(request: PrivateRoomAccessRequestView, now: Long): String {
        val status = effectiveStatus(request, now)
        val deadline = deadlineOf(request)
        val refs = if (status == PrivateRoomAccessStatus.APPROVED) {
            request.approvedRefs.joinToString(",") { "${it.id}@v${it.version}" }
        } else {
            request.recordIds.joinToString(",")
        }
        return "request=${request.id} status=$status purpose=${request.purpose} ttl=${request.ttlSeconds}s " +
            "deadline=${deadline ?: "-"} requestedRecords=$refs"
    }
}
