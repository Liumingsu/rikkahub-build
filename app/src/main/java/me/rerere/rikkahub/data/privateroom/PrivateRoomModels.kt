package me.rerere.rikkahub.data.privateroom

import kotlinx.serialization.Serializable

/** 本机人类直接持有的记录（旧版明文笔记迁移后也归到这里）；AI 工具永远看不到这个 owner 的记录。 */
internal const val LOCAL_OWNER_ID = "local-human"

/** 待批申请的最长等待时间：超过后未批准即视为过期（批准后的期限从批准时刻起算，见 [PrivateRoomPolicy]）。 */
internal const val PENDING_MAX_SECONDS = 300
internal const val MAX_ACTIVE_REQUESTS = 8

@Serializable
internal data class PrivateRoomRecordRef(val id: String, val version: Int)

@Serializable
internal data class PrivateRoomRecord(
    val id: String,
    val ownerAssistantId: String,
    val title: String,
    val body: String,
    val createdAt: Long,
    val updatedAt: Long,
    val version: Int = 1,
)

@Serializable
internal data class PrivateRoomRecordSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val version: Int,
    val ownerKind: String,
)

/**
 * 一次阅读授权申请。`assistantId` 是房间归属（记录所有者），只会由该助手的工具批准/拒绝/撤销。
 * 批准时 `approvedRefs` 必须是由 AI 显式选出的非空子集，并钉住每条的版本；未批准时为空。
 */
@Serializable
internal data class PrivateRoomAccessRequest(
    val id: String,
    val assistantId: String,
    val purpose: String,
    val recordIds: List<String>,
    val ttlSeconds: Int,
    val requestedAt: Long,
    val status: String = PrivateRoomAccessStatus.PENDING.name,
    val decidedAt: Long? = null,
    val approvedRefs: List<PrivateRoomRecordRef> = emptyList(),
) {
    fun toView(): PrivateRoomAccessRequestView = PrivateRoomAccessRequestView(
        id = id,
        assistantId = assistantId,
        purpose = purpose,
        recordIds = recordIds,
        ttlSeconds = ttlSeconds,
        requestedAt = requestedAt,
        status = runCatching { PrivateRoomAccessStatus.valueOf(status) }.getOrDefault(PrivateRoomAccessStatus.EXPIRED),
        decidedAt = decidedAt,
        approvedRefs = approvedRefs,
    )
}

/** 审计只记动作、主体、id 与原因码；绝不写标题、正文、图案、目的文本或密钥。 */
@Serializable
internal data class PrivateRoomAuditEvent(
    val seq: Long,
    val at: Long,
    val type: String,
    val actor: String,
    val requestId: String? = null,
    val recordId: String? = null,
    val detail: String? = null,
)

/** 整库加密后写入 `vault.bin`；`schemaVersion` 大于当前版本时拒绝打开，不降级不猜。 */
@Serializable
internal data class PrivateRoomVaultState(
    val schemaVersion: Int = PRIVATE_ROOM_SCHEMA_VERSION,
    val records: List<PrivateRoomRecord> = emptyList(),
    val requests: List<PrivateRoomAccessRequest> = emptyList(),
    val audit: List<PrivateRoomAuditEvent> = emptyList(),
    val nextSeq: Long = 1,
)

/**
 * 安全元数据（明文存 `noBackupFilesDir/privateroom/security.json`，只含图案不可逆校验与开关，不含笔记）。
 * - [patternVersion] 0=未设置图案；1=旧版 SHA-256（迁移而来，首次解锁成功后升级为 2）；2=加盐 SHA-256。
 * - [patternDigest] / [patternSalt] 只用于解锁校验；图案不参与数据密钥派生。
 * - [allowedAssistantIds] 人类显式允许使用私密室工具的助手；默认空（全部关闭）。
 * - [legacyMigratedAt] 非空表示旧明文已迁移；[legacyBackupFile] 保留迁移前的加密回滚快照。
 */
@Serializable
internal data class PrivateRoomSecurity(
    val enabled: Boolean = false,
    val patternVersion: Int = 0,
    val patternDigest: String = "",
    val patternSalt: String = "",
    val autoLockSeconds: Int = DEFAULT_AUTO_LOCK_SECONDS,
    val allowedAssistantIds: List<String> = emptyList(),
    val legacyMigratedAt: Long? = null,
    val legacyBackupFile: String? = null,
    /** 最近一次锁定时刻；解锁时用它兜底撤销锁定前发出的全部待批/已批申请（即使锁定当次保险库落盘失败）。 */
    val lastLockedAt: Long = 0L,
) {
    companion object {
        const val DEFAULT_AUTO_LOCK_SECONDS = 120
        const val MIN_AUTO_LOCK_SECONDS = 30
        const val MAX_AUTO_LOCK_SECONDS = 900
        val AUTO_LOCK_CHOICES = listOf(60, 120, 300, 600)
    }
}

/** 旧版 `filesDir/privateroom/state.json` 的只读映射（仅迁移时读取，绝不写回）。 */
@Serializable
internal data class LegacyPrivateRoomState(
    val enabled: Boolean = false,
    val patternHash: String? = null,
    val note: String = "",
    val updatedAt: Long = 0L,
)

/** UI 只知道“有没有旧版明文要迁移”，不需要明文内容。 */
internal data class LegacyInfo(
    val present: Boolean = false,
    val corrupt: Boolean = false,
    val hasPattern: Boolean = false,
    val hasNote: Boolean = false,
    val noteChars: Int = 0,
)

/** 页面展示用的申请元信息（不含任何记录标题/正文）。 */
internal data class PrivateRoomRequestInfo(
    val id: String,
    val assistantId: String,
    val purpose: String,
    val recordIds: List<String>,
    val approvedRefs: List<PrivateRoomRecordRef>,
    val ttlSeconds: Int,
    val requestedAt: Long,
    val decidedAt: Long?,
    val status: PrivateRoomAccessStatus,
) {
    fun toView(): PrivateRoomAccessRequestView = PrivateRoomAccessRequestView(
        id = id,
        assistantId = assistantId,
        purpose = purpose,
        recordIds = recordIds,
        ttlSeconds = ttlSeconds,
        requestedAt = requestedAt,
        status = status,
        decidedAt = decidedAt,
        approvedRefs = approvedRefs,
    )
}

internal fun PrivateRoomAccessRequest.toInfo(now: Long): PrivateRoomRequestInfo {
    val view = toView()
    return PrivateRoomRequestInfo(
        id = id,
        assistantId = assistantId,
        purpose = purpose,
        recordIds = recordIds,
        approvedRefs = approvedRefs,
        ttlSeconds = ttlSeconds,
        requestedAt = requestedAt,
        decidedAt = decidedAt,
        status = PrivateRoomPolicy.effectiveStatus(view, now),
    )
}

internal fun PrivateRoomRecord.toSummary(): PrivateRoomRecordSummary = PrivateRoomRecordSummary(
    id = id,
    title = title,
    updatedAt = updatedAt,
    version = version,
    ownerKind = if (ownerAssistantId == LOCAL_OWNER_ID) "local" else "assistant",
)
