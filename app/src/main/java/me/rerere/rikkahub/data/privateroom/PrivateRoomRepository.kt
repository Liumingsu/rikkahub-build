package me.rerere.rikkahub.data.privateroom

import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom

internal class PrivateRoomException(val code: String) : Exception(code)

internal sealed class PrivateRoomUnlockOutcome {
    data class Unlocked(val recoveredFromPrevious: Boolean) : PrivateRoomUnlockOutcome()
    data class Failed(val code: String) : PrivateRoomUnlockOutcome()
}

/**
 * 私密室核心：所有明文只在 `Opened` 存续期间留在内存；锁定时撤销申请、审计、清零数据密钥并丢弃缓存。
 *
 * 文件（全部在 [dir] 下，位于 noBackupFilesDir/privateroom）：
 * - `security.json`：只含开关、图案校验值（v1 旧 SHA-256 / v2 加盐 SHA-256）、自动锁秒数、允许的助手 id、迁移标记。
 * - `keyring.bin`：`ELKR`+版本+设备密钥包裹后的 32 字节数据密钥（Android Keystore AES-GCM）。
 * - `vault.bin`：`ELPR`+版本+nonce+`AES-256-GCM(数据密钥, state.json)`；AAD=`elowen.privateroom.vault.v2`。
 * - `vault.prev.bin`：上一次成功落盘的密文快照（回滚保护；主文件损坏/丢失时只读回退）。
 * - `legacy-v1.enc`：旧版明文 `state.json` 迁移前做的加密备份（迁移回滚/取证用，不自动删除）。
 * 旧明文 `filesDir/privateroom/state.json` 由 [legacyFile] 指向；先备份并校验成功后才加密入库、最后删除。
 *
 * 所有公开方法线程安全（@Synchronized）。AI 工具入口都要求：库已启用 + 人类已为该助手开启开关 + 会话未锁定/未超时。
 */
internal class PrivateRoomRepository(
    private val dir: File,
    private val legacyFile: File,
    private val deviceKey: PrivateRoomDeviceKey,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    },
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val elapsedClock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val securityFile = File(dir, SECURITY_FILE)
    private val keyringFile = File(dir, KEYRING_FILE)
    private val vaultFile = File(dir, VAULT_FILE)
    private val vaultPrevFile = File(dir, VAULT_PREV_FILE)
    private val legacyBackupFile = File(dir, LEGACY_BACKUP_FILE)

    private class Opened(
        var state: PrivateRoomVaultState,
        val dataKey: ByteArray,
        var lastActivityAt: Long,
        var idleMillis: Long,
    )

    private var opened: Opened? = null

    // ───────────────────────── 安全元数据（明文，不含笔记） ─────────────────────────

    private fun readSecurity(): PrivateRoomSecurity? {
        val bytes = PrivateRoomFiles.readBounded(securityFile, PrivateRoomFiles.MAX_SECURITY_BYTES) ?: return null
        return try {
            json.decodeFromString(PrivateRoomSecurity.serializer(), String(bytes, Charsets.UTF_8))
        } catch (_: Exception) {
            throw PrivateRoomException("security_corrupt")
        }
    }

    private fun writeSecurity(security: PrivateRoomSecurity) {
        val bytes = json.encodeToString(PrivateRoomSecurity.serializer(), security).toByteArray(Charsets.UTF_8)
        PrivateRoomFiles.atomicWrite(securityFile, bytes)
    }

    /** 给页面用的只读快照（含非敏感开关；不含任何笔记或密钥）。 */
    @Synchronized
    fun securitySnapshot(): PrivateRoomSecurity? = try {
        readSecurity()
    } catch (_: Exception) {
        null
    }

    @Synchronized
    fun isUnlocked(): Boolean = opened != null

    /** 安全元数据是否可读；损坏时返回错误码（解锁/初始化前用来提示，不覆盖原文件）。 */
    @Synchronized
    fun probeSecurityError(): String? = try {
        readSecurity()
        null
    } catch (e: PrivateRoomException) {
        e.code
    } catch (e: PrivateRoomStorageException) {
        e.code
    }

    @Synchronized
    fun isAssistantToolsAllowed(assistantId: String): Boolean {
        val sec = try { readSecurity() } catch (_: Exception) { null } ?: return false
        return sec.enabled && assistantId in sec.allowedAssistantIds
    }

    // ───────────────────────── 旧版明文迁移 ─────────────────────────

    @Synchronized
    fun inspectLegacy(): LegacyInfo {
        if (!legacyFile.exists()) return LegacyInfo()
        val bytes = try {
            PrivateRoomFiles.readBounded(legacyFile, PrivateRoomFiles.MAX_LEGACY_BYTES)
        } catch (_: PrivateRoomStorageException) {
            return LegacyInfo(present = true, corrupt = true)
        } ?: return LegacyInfo()
        return try {
            val state = json.decodeFromString(LegacyPrivateRoomState.serializer(), String(bytes, Charsets.UTF_8))
            val meaningful = state.enabled || !state.patternHash.isNullOrBlank() || state.note.isNotBlank()
            if (!meaningful) {
                LegacyInfo()
            } else {
                LegacyInfo(
                    present = true,
                    corrupt = false,
                    hasPattern = !state.patternHash.isNullOrBlank(),
                    hasNote = state.note.isNotBlank(),
                    noteChars = state.note.length,
                )
            }
        } catch (_: Exception) {
            LegacyInfo(present = true, corrupt = true)
        }
    }

    /** 迁移成功后若旧明文删除失败，可在下次启动重试；仅当安全元数据已标记迁移完成时才允许删。 */
    @Synchronized
    fun cleanupMigratedLegacy(): Boolean {
        val sec = try { readSecurity() } catch (_: Exception) { null } ?: return false
        if (sec.legacyMigratedAt == null) return false
        return try {
            if (legacyFile.exists()) legacyFile.delete()
            !legacyFile.exists()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 迁移旧版明文：备份（加密且解密校验一致）→ 新库加密落盘并读回校验 → 写安全元数据 → 删除旧明文。
     * 任一步失败都不删旧明文；若安全元数据尚未写入，清理本次半成品以免重试被冲突挡住。
     * 返回 null 表示成功，否则为错误码。
     */
    @Synchronized
    fun migrateLegacy(): String? {
        if (!legacyFile.exists()) return "legacy_missing"
        if (vaultFile.exists() || vaultPrevFile.exists() || keyringFile.exists()) return "legacy_conflict"
        val raw = try {
            PrivateRoomFiles.readBounded(legacyFile, PrivateRoomFiles.MAX_LEGACY_BYTES)
        } catch (_: PrivateRoomStorageException) {
            return "legacy_corrupt"
        } ?: return "legacy_missing"
        val legacy = try {
            json.decodeFromString(LegacyPrivateRoomState.serializer(), String(raw, Charsets.UTF_8))
        } catch (_: Exception) {
            return "legacy_corrupt"
        }
        val meaningful = legacy.enabled || !legacy.patternHash.isNullOrBlank() || legacy.note.isNotBlank()
        if (!meaningful) {
            // 旧版空状态（无图案无笔记）：不含秘密，直接清掉旧文件后按全新房间处理。
            return if (runCatching { legacyFile.delete() }.getOrDefault(false) || !legacyFile.exists()) "legacy_empty" else "legacy_delete_failed"
        }
        if (securityFile.exists()) return "legacy_conflict"

        var dataKey: ByteArray? = null
        var securityWritten = false
        try {
            deviceKey.ensureCreated()
            val key = PrivateRoomCrypto.randomBytes(PrivateRoomCrypto.DATA_KEY_BYTES)
            dataKey = key

            // 1) 先备份旧明文（加密），并解密读回逐字节核对。
            val wrapped = deviceKey.wrap(key)
            if (wrapped.size < PrivateRoomCrypto.GCM_NONCE_BYTES + PrivateRoomCrypto.GCM_TAG_BYTES) {
                throw PrivateRoomException("legacy_backup_failed")
            }
            val backupBlob = PrivateRoomCrypto.encodeVaultBlob(
                PrivateRoomCrypto.seal(
                    key = key,
                    plaintext = raw,
                    aad = PrivateRoomCrypto.AAD_LEGACY_BACKUP.toByteArray(Charsets.UTF_8),
                )
            )
            PrivateRoomFiles.atomicWrite(legacyBackupFile, backupBlob)
            val backupRead = PrivateRoomFiles.readBounded(legacyBackupFile, PrivateRoomFiles.MAX_LEGACY_BYTES + 1024)
                ?: throw PrivateRoomException("legacy_backup_failed")
            val backupPlain = PrivateRoomCrypto.open(
                key = key,
                sealed = PrivateRoomCrypto.decodeVaultBlob(backupRead),
                aad = PrivateRoomCrypto.AAD_LEGACY_BACKUP.toByteArray(Charsets.UTF_8),
            )
            val backupOk = try {
                backupPlain.contentEquals(raw)
            } finally {
                PrivateRoomFiles.zeroize(backupPlain)
            }
            if (!backupOk) throw PrivateRoomException("legacy_backup_failed")

            // 2) 写密钥环（先包裹密钥，再原子落盘）。
            PrivateRoomFiles.atomicWrite(
                keyringFile,
                PrivateRoomFiles.encodeKeyring(
                    nonce = wrapped.copyOfRange(0, PrivateRoomCrypto.GCM_NONCE_BYTES),
                    wrapped = wrapped.copyOfRange(PrivateRoomCrypto.GCM_NONCE_BYTES, wrapped.size),
                ),
            )

            // 3) 建新库：旧笔记归“人类本机所有”（local-human），AI 工具永远看不到。
            val now = wallClock()
            val migratedAt = legacy.updatedAt.takeIf { it > 0L && it <= now } ?: now
            val migrated = if (legacy.note.isNotBlank()) {
                listOf(
                    PrivateRoomRecord(
                        id = PrivateRoomCrypto.newId(),
                        ownerAssistantId = LOCAL_OWNER_ID,
                        title = LEGACY_NOTE_TITLE,
                        body = legacy.note,
                        createdAt = migratedAt,
                        updatedAt = migratedAt,
                        version = 1,
                    )
                )
            } else {
                emptyList()
            }
            var state = PrivateRoomVaultState(records = migrated)
            state = audited(state, "vault.migrated", "human", detail = "note=${if (migrated.isNotEmpty()) 1 else 0},backup=legacy-v1.enc")
            persistState(state, key, backupPrevious = false)

            // 4) 用密钥环重新打开并核对记录数与内容，再写安全元数据。
            val unwrapped = unwrapDataKey()
            val reopened = try {
                openVault(unwrapped).state
            } finally {
                PrivateRoomFiles.zeroize(unwrapped)
            }
            if (reopened.records.size != migrated.size || reopened.records.firstOrNull()?.body != migrated.firstOrNull()?.body) {
                throw PrivateRoomException("legacy_verify_failed")
            }

            val oldHash = legacy.patternHash?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            val sec = PrivateRoomSecurity(
                enabled = true,
                // 旧版图案校验是未加盐 SHA-256：首次成功解锁后自动升级为加盐 v2；若旧数据没图案则要求补设。
                patternVersion = if (oldHash != null) 1 else 0,
                patternDigest = oldHash ?: "",
                patternSalt = "",
                autoLockSeconds = PrivateRoomSecurity.DEFAULT_AUTO_LOCK_SECONDS,
                allowedAssistantIds = emptyList(),
                legacyMigratedAt = wallClock(),
                legacyBackupFile = LEGACY_BACKUP_FILE,
            )
            writeSecurity(sec)
            securityWritten = true

            // 5) 最后才删旧明文；删不掉则报告专用错误码，下次启动自动重试，页面也会提示。
            val deleted = runCatching { legacyFile.delete() }.getOrDefault(false) || !legacyFile.exists()
            if (!deleted) {
                opened = Opened(reopened, key, elapsedClock(), sec.autoLockSeconds * 1000L)
                dataKey = null
                return "legacy_delete_failed"
            }
            opened = Opened(reopened, key, elapsedClock(), sec.autoLockSeconds * 1000L)
            dataKey = null
            return null
        } catch (e: PrivateRoomStorageException) {
            return failMigration(e.code, dataKey, securityWritten)
        } catch (e: PrivateRoomException) {
            return failMigration(e.code, dataKey, securityWritten)
        } catch (_: Exception) {
            return failMigration("migration_failed", dataKey, securityWritten)
        }
    }

    private fun failMigration(code: String, dataKey: ByteArray?, securityWritten: Boolean): String {
        PrivateRoomFiles.zeroize(dataKey)
        if (!securityWritten) {
            // 安全元数据未落盘：清掉本次可能写了一半的新库/密钥环/备份，旧明文原样保留以便重试。
            opened = null
            runCatching { vaultFile.delete() }
            runCatching { vaultPrevFile.delete() }
            runCatching { keyringFile.delete() }
            runCatching { legacyBackupFile.delete() }
        }
        return code
    }

    // ───────────────────────── 初始化 / 解锁 / 锁定 ─────────────────────────

    /** 全新房间（无旧明文待迁移时）。返回 null 成功并直接进入解锁态。 */
    @Synchronized
    fun setup(pattern: List<Int>): String? {
        if (!PrivateRoomCrypto.isValidPattern(pattern)) return "invalid_pattern"
        val legacy = inspectLegacy()
        if (legacy.present) return "legacy_pending"
        if (vaultFile.exists() || vaultPrevFile.exists() || keyringFile.exists()) return "already_initialized"
        val existingSecurity = try { readSecurity() } catch (_: Exception) { return "security_corrupt" }
        if (existingSecurity != null && existingSecurity.enabled) return "already_initialized"
        if (existingSecurity != null && existingSecurity.legacyMigratedAt != null) return "already_initialized"

        var dataKey: ByteArray? = null
        try {
            val key = PrivateRoomCrypto.randomBytes(PrivateRoomCrypto.DATA_KEY_BYTES)
            dataKey = key
            try {
                deviceKey.ensureCreated()
            } catch (e: PrivateRoomStorageException) {
                throw PrivateRoomException(e.code)
            }
            val wrapped = try { deviceKey.wrap(key) } catch (e: PrivateRoomStorageException) { throw PrivateRoomException(e.code) }
            PrivateRoomFiles.atomicWrite(
                keyringFile,
                PrivateRoomFiles.encodeKeyring(
                    nonce = wrapped.copyOfRange(0, PrivateRoomCrypto.GCM_NONCE_BYTES),
                    wrapped = wrapped.copyOfRange(PrivateRoomCrypto.GCM_NONCE_BYTES, wrapped.size),
                ),
            )
            var state = PrivateRoomVaultState()
            state = audited(state, "vault.created", "human")
            persistState(state, key, backupPrevious = false)
            val salt = PrivateRoomCrypto.randomBytes(PrivateRoomCrypto.PATTERN_SALT_BYTES)
            val sec = PrivateRoomSecurity(
                enabled = true,
                patternVersion = 2,
                patternDigest = PrivateRoomCrypto.digestPatternV2(pattern, salt),
                patternSalt = PrivateRoomCrypto.toBase64(salt),
            )
            writeSecurity(sec)
            opened = Opened(state, key, elapsedClock(), sec.autoLockSeconds * 1000L)
            dataKey = null
            // 清理无秘密的旧空状态文件（如存在）。
            if (legacyFile.exists() && !legacy.present) runCatching { legacyFile.delete() }
            return null
        } catch (e: PrivateRoomStorageException) {
            return failSetup(e.code, dataKey)
        } catch (e: PrivateRoomException) {
            return failSetup(e.code, dataKey)
        } catch (_: Exception) {
            return failSetup("setup_failed", dataKey)
        }
    }

    /** 初始化失败即回滚本次所有文件（安全元数据若已写入也不会是“成功”路径；如需重置请显式 clearAll）。 */
    private fun failSetup(code: String, dataKey: ByteArray?): String {
        PrivateRoomFiles.zeroize(dataKey)
        opened = null
        runCatching { keyringFile.delete() }
        runCatching { vaultFile.delete() }
        runCatching { vaultPrevFile.delete() }
        return code
    }

    /** 旧版迁移时没有图案校验（patternVersion=0）：补设图案但不重新加密数据（数据密钥由 Keystore 保护，图案只负责解锁）。 */
    @Synchronized
    fun setPatternForMigratedRoom(pattern: List<Int>): String? {
        if (!PrivateRoomCrypto.isValidPattern(pattern)) return "invalid_pattern"
        val sec = try { readSecurity() } catch (e: PrivateRoomException) { return e.code } ?: return "not_configured"
        if (!sec.enabled || sec.legacyMigratedAt == null) return "not_applicable"
        if (sec.patternVersion != 0) return "already_has_pattern"
        if (!vaultFile.exists()) return "vault_missing"
        return try {
            val salt = PrivateRoomCrypto.randomBytes(PrivateRoomCrypto.PATTERN_SALT_BYTES)
            writeSecurity(
                sec.copy(
                    patternVersion = 2,
                    patternDigest = PrivateRoomCrypto.digestPatternV2(pattern, salt),
                    patternSalt = PrivateRoomCrypto.toBase64(salt),
                )
            )
            null
        } catch (e: PrivateRoomStorageException) {
            e.code
        }
    }

    /**
     * 用图案解锁。图案只做解锁校验（v1 旧 SHA-256 或 v2 加盐 SHA-256），不派生数据密钥；
     * 数据密钥由 Keystore 解包，主密文损坏时只读回退 `vault.prev.bin`，两者都失败则报告 `vault_corrupt`（不重建、不清库）。
     */
    @Synchronized
    fun unlock(pattern: List<Int>): PrivateRoomUnlockOutcome {
        if (!PrivateRoomCrypto.isValidPattern(pattern)) return PrivateRoomUnlockOutcome.Failed("invalid_pattern")
        if (opened != null) lockInternal("re_unlock")
        val sec = try { readSecurity() } catch (e: PrivateRoomException) { return PrivateRoomUnlockOutcome.Failed(e.code) }
            ?: return PrivateRoomUnlockOutcome.Failed("not_configured")
        if (!sec.enabled) return PrivateRoomUnlockOutcome.Failed("not_enabled")
        if (sec.patternVersion == 0 || sec.patternDigest.isBlank()) return PrivateRoomUnlockOutcome.Failed("pattern_not_set")
        val digestOk = when (sec.patternVersion) {
            1 -> PrivateRoomCrypto.constantTimeEquals(sec.patternDigest, PrivateRoomCrypto.legacyPatternDigest(pattern))
            2 -> {
                val salt = PrivateRoomCrypto.fromBase64(sec.patternSalt)
                if (salt == null || salt.size < 8) return PrivateRoomUnlockOutcome.Failed("security_corrupt")
                PrivateRoomCrypto.constantTimeEquals(sec.patternDigest, PrivateRoomCrypto.digestPatternV2(pattern, salt))
            }
            else -> return PrivateRoomUnlockOutcome.Failed("security_unsupported")
        }
        if (!digestOk) return PrivateRoomUnlockOutcome.Failed("wrong_pattern")

        val dataKey = try {
            unwrapDataKey()
        } catch (e: PrivateRoomStorageException) {
            return PrivateRoomUnlockOutcome.Failed(e.code)
        }
        return try {
            val outcome = openVault(dataKey)
            var state = outcome.state
            // 1) 用上锁时刻兜底撤销：任何在最近一次锁定之前发起/批准的申请一律失效（防止锁定当次落盘失败后“复活”）。
            val lockedAt = sec.lastLockedAt
            if (lockedAt > 0L) {
                val stale = state.requests.filter { req ->
                    val view = req.toView()
                    val status = PrivateRoomPolicy.effectiveStatus(view, wallClock())
                    val ts = if (status == PrivateRoomAccessStatus.PENDING) req.requestedAt else (req.decidedAt ?: req.requestedAt)
                    (status == PrivateRoomAccessStatus.PENDING || status == PrivateRoomAccessStatus.APPROVED) && ts <= lockedAt
                }.map { it.id }.toSet()
                if (stale.isNotEmpty()) {
                    state = state.copy(
                        requests = state.requests.map { if (it.id in stale) it.copy(status = PrivateRoomAccessStatus.REVOKED.name) else it }
                    )
                    for (id in stale) state = audited(state, "access.revoked", "system", requestId = id, detail = "lock_recovery")
                }
            }
            // 2) 首次解锁旧版迁移来的 v1 校验：成功后再升级为加盐 v2（未解锁不改动元数据）。
            val upgrade = sec.patternVersion == 1
            val salt = if (upgrade) PrivateRoomCrypto.randomBytes(PrivateRoomCrypto.PATTERN_SALT_BYTES) else null
            val newSec = if (upgrade && salt != null) {
                sec.copy(
                    patternVersion = 2,
                    patternDigest = PrivateRoomCrypto.digestPatternV2(pattern, salt),
                    patternSalt = PrivateRoomCrypto.toBase64(salt),
                )
            } else {
                sec
            }
            state = audited(state, "session.unlocked", "human", detail = when {
                outcome.recoveredFromPrevious -> "recovered_prev"
                upgrade -> "pattern_upgraded_v2"
                else -> null
            })
            // 从 vault.prev 恢复时直接重建主密文（不把当前损坏主文件覆盖进 prev）。
            if (outcome.recoveredFromPrevious) {
                repairPrimaryVault(state, dataKey)
            } else {
                persistState(state, dataKey, backupPrevious = true)
            }
            if (newSec != sec) writeSecurity(newSec)
            opened = Opened(state, dataKey, elapsedClock(), newSec.autoLockSeconds * 1000L)
            PrivateRoomUnlockOutcome.Unlocked(outcome.recoveredFromPrevious)
        } catch (e: PrivateRoomStorageException) {
            PrivateRoomFiles.zeroize(dataKey)
            PrivateRoomUnlockOutcome.Failed(e.code)
        } catch (e: PrivateRoomException) {
            PrivateRoomFiles.zeroize(dataKey)
            PrivateRoomUnlockOutcome.Failed(e.code)
        } catch (_: Exception) {
            PrivateRoomFiles.zeroize(dataKey)
            PrivateRoomUnlockOutcome.Failed("unlock_failed")
        }
    }

    @Synchronized
    fun lock(reason: String = "manual") {
        lockInternal(reason)
    }

    /** 超时检查（由 Store 的定时器每秒调用；AI/人类访问前也会检查）。返回 true 表示本次触发了锁定。 */
    @Synchronized
    fun lockIfIdle(): Boolean {
        val current = opened ?: return false
        if (elapsedClock() - current.lastActivityAt < current.idleMillis) return false
        lockInternal("idle")
        return true
    }

    private fun lockInternal(reason: String) {
        val current = opened ?: return
        val now = wallClock()
        var state = current.state
        val toRevoke = state.requests.filter { PrivateRoomPolicy.shouldRevokeOnLock(it.toView()) }.map { it.id }.toSet()
        if (toRevoke.isNotEmpty()) {
            state = state.copy(
                requests = state.requests.map { if (it.id in toRevoke) it.copy(status = PrivateRoomAccessStatus.REVOKED.name) else it }
            )
            for (id in toRevoke) state = audited(state, "access.revoked", "system", requestId = id, detail = "lock:$reason")
        }
        state = audited(state, "session.locked", "human", detail = reason)
        // 先落盘撤销与审计；落盘失败也必须清内存，并用 security.lastLockedAt 做解锁时兜底撤销。
        // 锁定不改写 vault.prev：回滚快照保留为最近一次写入前的状态；即使解锁时回退到含旧许可的快照，
        // 也会由 lastLockedAt 的兜底撤销规则作废 lock 时刻及之前的 PENDING/APPROVED 申请。
        runCatching { persistState(state, current.dataKey, backupPrevious = false) }
        runCatching {
            val sec = readSecurity()
            if (sec != null) writeSecurity(sec.copy(lastLockedAt = maxOf(sec.lastLockedAt, now)))
        }
        opened = null
        PrivateRoomFiles.zeroize(current.dataKey)
        current.state = PrivateRoomVaultState()
    }

    @Synchronized
    fun changePattern(pattern: List<Int>): String? {
        if (!PrivateRoomCrypto.isValidPattern(pattern)) return "invalid_pattern"
        val current = try { activeOrLock() } catch (e: PrivateRoomException) { return e.code }
        return try {
            val sec = readSecurity() ?: return "not_configured"
            val salt = PrivateRoomCrypto.randomBytes(PrivateRoomCrypto.PATTERN_SALT_BYTES)
            val newSec = sec.copy(
                patternVersion = 2,
                patternDigest = PrivateRoomCrypto.digestPatternV2(pattern, salt),
                patternSalt = PrivateRoomCrypto.toBase64(salt),
                enabled = true,
            )
            writeSecurity(newSec)
            val state = audited(current.state, "pattern.changed", "human")
            commit(current, state)
            null
        } catch (e: PrivateRoomStorageException) {
            e.code
        } catch (e: PrivateRoomException) {
            e.code
        }
    }

    @Synchronized
    fun setAutoLockSeconds(seconds: Int): String? {
        if (seconds !in PrivateRoomSecurity.MIN_AUTO_LOCK_SECONDS..PrivateRoomSecurity.MAX_AUTO_LOCK_SECONDS) return "invalid_auto_lock"
        val current = try { activeOrLock() } catch (e: PrivateRoomException) { return e.code }
        return try {
            val sec = readSecurity() ?: return "not_configured"
            writeSecurity(sec.copy(autoLockSeconds = seconds))
            current.idleMillis = seconds * 1000L
            current.lastActivityAt = elapsedClock()
            null
        } catch (e: PrivateRoomStorageException) {
            e.code
        } catch (e: PrivateRoomException) {
            e.code
        }
    }

    /** 人类显式允许/收回某个助手使用私密室工具（默认全部关闭）。需要当前已解锁。 */
    @Synchronized
    fun setAssistantToolsAllowed(assistantId: String, allowed: Boolean): String? {
        if (assistantId.isBlank() || assistantId.length > 64) return "invalid_assistant"
        val current = try { activeOrLock() } catch (e: PrivateRoomException) { return e.code }
        return try {
            val sec = readSecurity() ?: return "not_configured"
            val next = if (allowed) (sec.allowedAssistantIds + assistantId).distinct() else sec.allowedAssistantIds - assistantId
            if (next == sec.allowedAssistantIds) return null
            var state = current.state
            // 收回工具权限时，同时撤销该助手名下所有仍有效的待批/已批申请（含已批准但尚未过期的只读许可）：
            // 否则“收回了助手权限”后旧许可仍可被人类读取，违背最小暴露；重新开启也不会复活旧许可。
            val toRevoke = if (allowed) {
                emptySet()
            } else {
                state.requests.filter {
                    it.assistantId == assistantId && PrivateRoomPolicy.shouldRevokeOnLock(it.toView())
                }.map { it.id }.toSet()
            }
            if (toRevoke.isNotEmpty()) {
                state = state.copy(
                    requests = state.requests.map {
                        if (it.id in toRevoke) it.copy(status = PrivateRoomAccessStatus.REVOKED.name) else it
                    }
                )
                for (id in toRevoke) {
                    state = audited(state, "access.revoked", "human", requestId = id, detail = "assistant_tools_disabled")
                }
            }
            state = audited(
                state,
                if (allowed) "assistant_tools.enabled" else "assistant_tools.disabled",
                "human",
                detail = "assistant=$assistantId",
            )
            commit(current, state)
            writeSecurity(sec.copy(allowedAssistantIds = next))
            null
        } catch (e: PrivateRoomStorageException) {
            e.code
        } catch (e: PrivateRoomException) {
            e.code
        }
    }

    /** 显式销毁：删除全部保险库文件、旧明文、密钥环与 Keystore 别名。不可逆；仅在用户二次确认后调用。 */
    @Synchronized
    fun clearAll() {
        val current = opened
        opened = null
        current?.let {
            PrivateRoomFiles.zeroize(it.dataKey)
            it.state = PrivateRoomVaultState()
        }
        runCatching { dir.deleteRecursively() }
        runCatching { legacyFile.delete() }
        runCatching { legacyFile.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete() }
        runCatching { deviceKey.deleteKey() }
    }

    // ───────────────────────── 人类：本机自有笔记（local-human） ─────────────────────────

    @Synchronized
    fun humanListLocal(): List<PrivateRoomRecordSummary> {
        val current = try { activeOrLock() } catch (_: PrivateRoomException) { return emptyList() }
        return current.state.records.filter { it.ownerAssistantId == LOCAL_OWNER_ID }.sortedByDescending { it.updatedAt }.map { it.toSummary() }
    }

    @Synchronized
    fun humanReadLocal(recordId: String): PrivateRoomRecord {
        val current = activeOrLock()
        val record = current.state.records.firstOrNull { it.id == recordId && it.ownerAssistantId == LOCAL_OWNER_ID }
            ?: throw PrivateRoomException("record_not_found")
        val state = audited(current.state, "human.read_local", "human", recordId = record.id)
        commit(current, state)
        return record
    }

    @Synchronized
    fun humanWriteLocal(title: String, body: String, recordId: String? = null): PrivateRoomRecordSummary {
        val current = activeOrLock()
        val normalizedTitle = validateTitle(title)
        validateBody(body)
        val now = wallClock()
        val state = current.state
        var summaryId: String
        val updated: PrivateRoomVaultState
        if (recordId != null) {
            val existing = state.records.firstOrNull { it.id == recordId && it.ownerAssistantId == LOCAL_OWNER_ID }
                ?: throw PrivateRoomException("record_not_found")
            val record = existing.copy(title = normalizedTitle, body = body, updatedAt = now, version = existing.version + 1)
            summaryId = record.id
            updated = state.copy(records = state.records.map { if (it.id == recordId) record else it })
                .let { audited(it, "human.write_local", "human", recordId = record.id, detail = "version=${record.version}") }
        } else {
            if (state.records.count { it.ownerAssistantId == LOCAL_OWNER_ID } >= MAX_RECORDS_PER_ROOM) throw PrivateRoomException("record_limit")
            val record = PrivateRoomRecord(
                id = PrivateRoomCrypto.newId(),
                ownerAssistantId = LOCAL_OWNER_ID,
                title = normalizedTitle,
                body = body,
                createdAt = now,
                updatedAt = now,
                version = 1,
            )
            summaryId = record.id
            updated = state.copy(records = state.records + record)
                .let { audited(it, "human.write_local", "human", recordId = record.id, detail = "created") }
        }
        commit(current, updated)
        return updated.records.first { it.id == summaryId }.toSummary()
    }

    @Synchronized
    fun humanDeleteLocal(recordId: String) {
        val current = activeOrLock()
        val existing = current.state.records.firstOrNull { it.id == recordId && it.ownerAssistantId == LOCAL_OWNER_ID }
            ?: throw PrivateRoomException("record_not_found")
        var state = current.state.copy(records = current.state.records.filterNot { it.id == existing.id })
        state = audited(state, "human.delete_local", "human", recordId = existing.id)
        commit(current, state)
    }

    // ───────────────────────── 人类：阅读授权申请（对当前房间的助手） ─────────────────────────

    @Synchronized
    fun humanRequestAccess(assistantId: String, purpose: String, ttlSeconds: Int = DEFAULT_TTL_SECONDS): PrivateRoomRequestInfo {
        val current = activeOrLock()
        val sec = readSecurity() ?: throw PrivateRoomException("not_configured")
        if (assistantId !in sec.allowedAssistantIds) throw PrivateRoomException("assistant_tools_disabled")
        val state = current.state
        // 锁定后新建的申请，时间戳必须严格晚于 lastLockedAt：否则解锁时“锁定前发出即作废”的兜底规则可能误伤同一毫秒内的新申请。
        val now = maxOf(wallClock(), sec.lastLockedAt + 1L)
        val ownedIds = state.records.filter { it.ownerAssistantId == assistantId }.map { it.id }
        if (ownedIds.isEmpty()) throw PrivateRoomException("no_records")
        PrivateRoomPolicy.validateCreate(purpose, ownedIds, ttlSeconds, ownedIds.toSet())?.let { err ->
            throw PrivateRoomException(if (err == "invalid_record_ids") "no_records" else err)
        }
        val active = state.requests.filter { it.assistantId == assistantId }
            .map { it.toInfo(now) }
            .filter { it.status == PrivateRoomAccessStatus.PENDING || it.status == PrivateRoomAccessStatus.APPROVED }
        if (active.size >= MAX_ACTIVE_REQUESTS) throw PrivateRoomException("too_many_requests")
        val request = PrivateRoomAccessRequest(
            id = PrivateRoomCrypto.newId(),
            assistantId = assistantId,
            purpose = purpose.trim(),
            recordIds = ownedIds,
            ttlSeconds = ttlSeconds,
            requestedAt = now,
            status = PrivateRoomAccessStatus.PENDING.name,
        )
        var next = state.copy(requests = pruneRequests(state.requests, now) + request)
        next = audited(next, "access.requested", "human", requestId = request.id, detail = "scope=${ownedIds.size},ttl=$ttlSeconds")
        commit(current, next)
        return request.toInfo(now)
    }

    /** 房间申请列表（含历史与撤销记录，不含任何标题/正文；状态按当前时间动态判定过期）。 */
    @Synchronized
    fun humanRequests(assistantId: String): List<PrivateRoomRequestInfo> {
        val current = try { activeOrLock() } catch (_: PrivateRoomException) { return emptyList() }
        val now = wallClock()
        return current.state.requests.filter { it.assistantId == assistantId }.sortedByDescending { it.requestedAt }.map { it.toInfo(now) }
    }

    @Synchronized
    fun humanIsGranted(assistantId: String, requestId: String): Boolean {
        val current = try { activeOrLock() } catch (_: PrivateRoomException) { return false }
        val now = wallClock()
        val req = current.state.requests.firstOrNull { it.id == requestId }?.toView() ?: return false
        if (req.assistantId != assistantId) return false
        if (PrivateRoomPolicy.validateGrant(req, assistantId, now) != null) return false
        return true
    }

    /** 已批准且仍有效时，列出仍与钉住版本一致的记录摘要（标题级元数据，不含正文）。 */
    @Synchronized
    fun humanGrantedRecords(assistantId: String, requestId: String): List<PrivateRoomRecordSummary> {
        val current = activeOrLock()
        val now = wallClock()
        val req = current.state.requests.firstOrNull { it.id == requestId }?.toView()
        PrivateRoomPolicy.validateGrant(req, assistantId, now)?.let { err ->
            throw PrivateRoomException(if (err == "request_not_found") "request_not_found" else err)
        }
        val grant = req!!
        val state = current.state
        val result = buildList {
            for (ref in grant.approvedRefs) {
                val record = state.records.firstOrNull { it.id == ref.id && it.ownerAssistantId == assistantId && it.version == ref.version }
                if (record != null) add(record.toSummary())
            }
        }
        if (result.isEmpty()) throw PrivateRoomException("grant_stale")
        val next = audited(state, "grant.list", "human", requestId = requestId, detail = "count=${result.size}")
        commit(current, next)
        return result
    }

    /**
     * 人类读取助手无偿授予的某条记录：必须有效批准、在显式子集内且版本未被更新。
     * 任何拒绝都先写审计；审计写不进去则失败关闭（不返回正文）。每次成功读取也记审计（不含正文）。
     */
    @Synchronized
    fun humanReadGranted(assistantId: String, requestId: String, recordId: String): PrivateRoomRecord {
        val current = activeOrLock()
        val now = wallClock()
        val state = current.state
        val stored = state.requests.firstOrNull { it.id == requestId && it.assistantId == assistantId }
        val view = stored?.toView()
        val record = state.records.firstOrNull { it.id == recordId && it.ownerAssistantId == assistantId }
        val err = when {
            stored == null -> "request_not_found"
            view == null -> "request_not_found"
            else -> PrivateRoomPolicy.validateRead(
                request = view,
                callerAssistantId = assistantId,
                recordId = recordId,
                currentRef = record?.let { PrivateRoomRecordRef(it.id, it.version) },
                now = now,
            )
        }
        if (err != null) {
            val code = when (err) {
                "no_such_request" -> "request_not_found"
                "not_approved" -> "access_not_approved"
                "record_not_granted" -> "outside_scope"
                "record_missing" -> "record_not_found"
                "grant_expired", "grant_stale" -> err
                else -> err
            }
            val denied = audited(state, "grant.read_denied", "human", requestId = requestId, recordId = recordId, detail = err)
            try {
                commit(current, denied)
            } catch (_: Exception) {
                // 审计落盘失败时保持失败关闭；不返回任何明文。
            }
            throw PrivateRoomException(code)
        }
        val allowed = record ?: throw PrivateRoomException("record_not_found")
        val audited = audited(state, "grant.read", "human", requestId = requestId, recordId = allowed.id, detail = "version=${allowed.version}")
        commit(current, audited)
        return allowed
    }

    @Synchronized
    fun humanRevoke(assistantId: String, requestId: String): PrivateRoomRequestInfo {
        val current = activeOrLock()
        val state = current.state
        val stored = state.requests.firstOrNull { it.id == requestId && it.assistantId == assistantId }
            ?: throw PrivateRoomException("request_not_found")
        val view = stored.toView()
        when (PrivateRoomPolicy.effectiveStatus(view, wallClock())) {
            PrivateRoomAccessStatus.REVOKED -> return stored.toInfo(wallClock())
            PrivateRoomAccessStatus.PENDING, PrivateRoomAccessStatus.APPROVED -> Unit
            else -> throw PrivateRoomException("invalid_state")
        }
        val revoked = stored.copy(status = PrivateRoomAccessStatus.REVOKED.name)
        var next = state.copy(requests = state.requests.map { if (it.id == requestId) revoked else it })
        next = audited(next, "access.revoked", "human", requestId = requestId, detail = "human_revoke")
        commit(current, next)
        return revoked.toInfo(wallClock())
    }

    @Synchronized
    fun auditEvents(): List<PrivateRoomAuditEvent> {
        val current = try { activeOrLock() } catch (_: PrivateRoomException) { return emptyList() }
        return current.state.audit.asReversed()
    }

    // ───────────────────────── AI 工具入口（按助手所有权隔离） ─────────────────────────

    private fun requireAiReady(assistantId: String): Opened {
        if (assistantId.isBlank() || assistantId.length > 64) throw PrivateRoomException("not_found")
        val sec = try { readSecurity() } catch (_: PrivateRoomException) { null } ?: throw PrivateRoomException("not_configured")
        if (!sec.enabled) throw PrivateRoomException("not_configured")
        if (assistantId !in sec.allowedAssistantIds) throw PrivateRoomException("assistant_tools_disabled")
        return activeOrLock()
    }

    @Synchronized
    fun aiList(assistantId: String): List<PrivateRoomRecordSummary> {
        val current = requireAiReady(assistantId)
        val state = audited(current.state, "ai.list", "assistant:$assistantId", detail = "count=${current.state.records.count { it.ownerAssistantId == assistantId }}")
        commit(current, state)
        return current.state.records.filter { it.ownerAssistantId == assistantId }.sortedByDescending { it.updatedAt }.map { it.toSummary() }
    }

    @Synchronized
    fun aiRead(assistantId: String, recordId: String): PrivateRoomRecord {
        val current = requireAiReady(assistantId)
        val record = current.state.records.firstOrNull { it.id == recordId && it.ownerAssistantId == assistantId }
            ?: throw PrivateRoomException("record_not_found")
        val state = audited(current.state, "ai.read", "assistant:$assistantId", recordId = record.id, detail = "version=${record.version}")
        commit(current, state)
        return record
    }

    /** AI 写/更新自己名下记录；更新会撤销所有钉住旧版本的已批许可（待批申请保留，批准时只能钉新版本）。 */
    @Synchronized
    fun aiWrite(assistantId: String, title: String, body: String, recordId: String? = null): PrivateRoomRecordSummary {
        val current = requireAiReady(assistantId)
        val normalizedTitle = validateTitle(title)
        validateBody(body)
        val now = wallClock()
        val state = current.state
        val actor = "assistant:$assistantId"
        var next: PrivateRoomVaultState
        val written: PrivateRoomRecord
        if (recordId != null) {
            val existing = state.records.firstOrNull { it.id == recordId && it.ownerAssistantId == assistantId }
                ?: throw PrivateRoomException("record_not_found")
            written = existing.copy(title = normalizedTitle, body = body, updatedAt = now, version = existing.version + 1)
            val toRevoke = state.requests.filter { PrivateRoomPolicy.shouldRevokeOnRecordUpdate(it.toView(), assistantId, existing.id, written.version) }.map { it.id }.toSet()
            next = state.copy(records = state.records.map { if (it.id == existing.id) written else it })
            if (toRevoke.isNotEmpty()) {
                next = next.copy(requests = next.requests.map { if (it.id in toRevoke) it.copy(status = PrivateRoomAccessStatus.REVOKED.name) else it })
                for (id in toRevoke) next = audited(next, "access.revoked", actor, requestId = id, recordId = existing.id, detail = "record_updated")
            }
            next = audited(next, "record.updated", actor, recordId = existing.id, detail = "version=${written.version}")
        } else {
            if (state.records.count { it.ownerAssistantId == assistantId } >= MAX_RECORDS_PER_ROOM) throw PrivateRoomException("record_limit")
            written = PrivateRoomRecord(
                id = PrivateRoomCrypto.newId(),
                ownerAssistantId = assistantId,
                title = normalizedTitle,
                body = body,
                createdAt = now,
                updatedAt = now,
                version = 1,
            )
            next = audited(state.copy(records = state.records + written), "record.created", actor, recordId = written.id, detail = "version=1")
        }
        commit(current, next)
        return written.toSummary()
    }

    /** AI 删除自己名下记录：同步撤销相关待批/已批申请并逐条留审计；不可恢复。返回被连带撤销的申请 id。 */
    @Synchronized
    fun aiDelete(assistantId: String, recordId: String): List<String> {
        val current = requireAiReady(assistantId)
        val existing = current.state.records.firstOrNull { it.id == recordId && it.ownerAssistantId == assistantId }
            ?: throw PrivateRoomException("record_not_found")
        val actor = "assistant:$assistantId"
        val state = current.state
        val toRevoke = state.requests.filter { PrivateRoomPolicy.shouldRevokeOnRecordDelete(it.toView(), assistantId, existing.id) }.map { it.id }.toSet()
        var next = state.copy(records = state.records.filterNot { it.id == existing.id })
        if (toRevoke.isNotEmpty()) {
            next = next.copy(requests = next.requests.map { if (it.id in toRevoke) it.copy(status = PrivateRoomAccessStatus.REVOKED.name) else it })
            for (id in toRevoke) next = audited(next, "access.revoked", actor, requestId = id, recordId = existing.id, detail = "record_deleted")
        }
        next = audited(next, "record.deleted", actor, recordId = existing.id, detail = "revoked=${toRevoke.size}")
        commit(current, next)
        return toRevoke.toList()
    }

    /** 只返回该助手真实的、仍在等待决定的申请（过期的不返回；不含已批准/已拒绝/已撤销）。 */
    @Synchronized
    fun aiPendingRequests(assistantId: String): List<PrivateRoomRequestInfo> {
        val current = requireAiReady(assistantId)
        val now = wallClock()
        val pending = current.state.requests.filter { it.assistantId == assistantId }.map { it.toInfo(now) }
            .filter { it.status == PrivateRoomAccessStatus.PENDING }
        val state = audited(current.state, "ai.requests", "assistant:$assistantId", detail = "pending=${pending.size}")
        commit(current, state)
        return pending
    }

    /**
     * AI 批准/拒绝一条真实属于本助手的待批申请。
     * 批准必须显式给出非空、去重、在申请范围内且当前存在的记录子集；拒绝不得带任何记录选择。
     */
    @Synchronized
    fun aiDecide(assistantId: String, requestId: String, approved: Boolean, recordIds: List<String>?): PrivateRoomRequestInfo {
        val current = requireAiReady(assistantId)
        val now = wallClock()
        val state = current.state
        val actor = "assistant:$assistantId"
        val stored = state.requests.firstOrNull { it.id == requestId && it.assistantId == assistantId }
            ?: throw PrivateRoomException("request_not_found")
        val view = stored.toView()
        if (approved) {
            if (recordIds == null) throw PrivateRoomException("explicit_scope_required")
            if (recordIds.isEmpty()) throw PrivateRoomException("explicit_scope_required")
        } else {
            if (recordIds != null) throw PrivateRoomException("invalid_scope")
        }
        val ownRefs = state.records.filter { it.ownerAssistantId == assistantId }.associate { it.id to it.version }
        PrivateRoomPolicy.validateDecision(view, assistantId, approved, recordIds, now, ownRefs)?.let { err ->
            throw PrivateRoomException(
                when (err) {
                    "not_found", "no_such_request", "request_not_owned" -> "request_not_found"
                    "invalid_state", "not_pending" -> "request_not_pending"
                    else -> err
                }
            )
        }
        val updated: PrivateRoomAccessRequest
        var next: PrivateRoomVaultState
        if (approved) {
            val chosen = recordIds ?: throw PrivateRoomException("explicit_scope_required")
            val refs = PrivateRoomPolicy.approvedRefsFor(view, chosen, ownRefs)
            updated = stored.copy(status = PrivateRoomAccessStatus.APPROVED.name, decidedAt = now, approvedRefs = refs)
            next = state.copy(requests = state.requests.map { if (it.id == requestId) updated else it })
            next = audited(next, "access.approved", actor, requestId = requestId, detail = "records=${refs.size},ttl=${stored.ttlSeconds}")
        } else {
            updated = stored.copy(status = PrivateRoomAccessStatus.DENIED.name, decidedAt = now, approvedRefs = emptyList())
            next = state.copy(requests = state.requests.map { if (it.id == requestId) updated else it })
            next = audited(next, "access.denied", actor, requestId = requestId)
        }
        commit(current, next)
        return updated.toInfo(now)
    }

    /** AI 撤销自己房间的申请（幂等；只撤销自己名下的，已拒绝/已过期不可再撤销）。 */
    @Synchronized
    fun aiRevoke(assistantId: String, requestId: String): PrivateRoomRequestInfo {
        val current = requireAiReady(assistantId)
        val now = wallClock()
        val state = current.state
        val stored = state.requests.firstOrNull { it.id == requestId && it.assistantId == assistantId }
            ?: throw PrivateRoomException("request_not_found")
        val outcome = PrivateRoomPolicy.revokeOutcome(stored.toView(), assistantId)
        when (outcome) {
            "already_revoked" -> return stored.toInfo(now).copy(status = PrivateRoomAccessStatus.REVOKED)
            "no_such_request" -> throw PrivateRoomException("request_not_found")
            null -> Unit // 可撤销
            else -> throw PrivateRoomException("invalid_state")
        }
        val updated = stored.copy(status = PrivateRoomAccessStatus.REVOKED.name)
        var next = state.copy(requests = state.requests.map { if (it.id == requestId) updated else it })
        next = audited(next, "access.revoked", "assistant:$assistantId", requestId = requestId, detail = "assistant_revoke")
        commit(current, next)
        return updated.toInfo(now)
    }

    // ───────────────────────── 内部：解锁态、加解密、事务 ─────────────────────────

    /** 访问前检查：未解锁或已超时空闲则立刻锁定并抛 room_locked；否则刷新活动时间。 */
    private fun activeOrLock(): Opened {
        val current = opened ?: throw PrivateRoomException("room_locked")
        if (elapsedClock() - current.lastActivityAt >= current.idleMillis) {
            lockInternal("idle")
            throw PrivateRoomException("room_locked")
        }
        current.lastActivityAt = elapsedClock()
        return current
    }

    private fun unwrapDataKey(): ByteArray {
        val blob = PrivateRoomFiles.readBounded(keyringFile, PrivateRoomFiles.MAX_KEYRING_BYTES)
            ?: throw PrivateRoomStorageException("keyring_missing")
        val (nonce, wrapped) = PrivateRoomFiles.decodeKeyring(blob)
        val sealed = nonce + wrapped
        val key = try {
            deviceKey.unwrap(sealed)
        } catch (e: PrivateRoomStorageException) {
            throw e
        } catch (_: Exception) {
            throw PrivateRoomStorageException("device_key_lost")
        }
        if (key.size != PrivateRoomCrypto.DATA_KEY_BYTES) {
            PrivateRoomFiles.zeroize(key)
            throw PrivateRoomStorageException("keyring_corrupt")
        }
        return key
    }

    private class OpenOutcome(val state: PrivateRoomVaultState, val recoveredFromPrevious: Boolean)

    private fun openVault(dataKey: ByteArray): OpenOutcome {
        var primaryCorrupt = false
        if (vaultFile.exists()) {
            val bytes = try {
                PrivateRoomFiles.readBounded(vaultFile, PrivateRoomFiles.MAX_VAULT_BYTES)
            } catch (_: PrivateRoomStorageException) {
                null
            }
            if (bytes != null) {
                val decoded = tryDecodeVault(dataKey, bytes)
                if (decoded != null) return OpenOutcome(decoded, recoveredFromPrevious = false)
            }
            primaryCorrupt = true
        }
        if (vaultPrevFile.exists()) {
            val prevBytes = try {
                PrivateRoomFiles.readBounded(vaultPrevFile, PrivateRoomFiles.MAX_VAULT_BYTES)
            } catch (_: PrivateRoomStorageException) {
                null
            }
            if (prevBytes != null) {
                val decoded = tryDecodeVault(dataKey, prevBytes)
                if (decoded != null) return OpenOutcome(decoded, recoveredFromPrevious = true)
            }
        }
        throw PrivateRoomException(if (primaryCorrupt || vaultFile.exists()) "vault_corrupt" else "vault_missing")
    }

    private fun tryDecodeVault(dataKey: ByteArray, blob: ByteArray): PrivateRoomVaultState? {
        var plain: ByteArray? = null
        return try {
            val sealed = PrivateRoomCrypto.decodeVaultBlob(blob)
            plain = PrivateRoomCrypto.open(dataKey, sealed, PrivateRoomCrypto.AAD_VAULT.toByteArray(Charsets.UTF_8))
            val state = json.decodeFromString(PrivateRoomVaultState.serializer(), String(plain, Charsets.UTF_8))
            if (state.schemaVersion != PRIVATE_ROOM_SCHEMA_VERSION) null else state
        } catch (_: Exception) {
            null
        } finally {
            plain?.let { PrivateRoomFiles.zeroize(it) }
        }
    }

    private fun encodeState(state: PrivateRoomVaultState, dataKey: ByteArray): ByteArray {
        val plain = json.encodeToString(PrivateRoomVaultState.serializer(), state).toByteArray(Charsets.UTF_8)
        return try {
            val sealed = PrivateRoomCrypto.seal(dataKey, plain, PrivateRoomCrypto.AAD_VAULT.toByteArray(Charsets.UTF_8))
            PrivateRoomCrypto.encodeVaultBlob(sealed)
        } finally {
            PrivateRoomFiles.zeroize(plain)
        }
    }

    /** 落盘新状态：若已有主密文，先把旧主密文备份为 `vault.prev.bin`，再原子写 `vault.bin`。 */
    private fun persistState(state: PrivateRoomVaultState, dataKey: ByteArray, backupPrevious: Boolean) {
        val blob = encodeState(state, dataKey)
        try {
            if (backupPrevious && vaultFile.exists()) {
                val old = PrivateRoomFiles.readBounded(vaultFile, PrivateRoomFiles.MAX_VAULT_BYTES)
                if (old != null && old.isNotEmpty()) PrivateRoomFiles.atomicWrite(vaultPrevFile, old)
            }
            PrivateRoomFiles.atomicWrite(vaultFile, blob)
        } catch (e: PrivateRoomStorageException) {
            throw e
        } catch (_: Exception) {
            throw PrivateRoomStorageException("vault_write_failed")
        }
    }

    /** 从 `vault.prev.bin` 恢复后重建主密文，但不再把当前（损坏的）主文件覆盖进 prev。 */
    private fun repairPrimaryVault(state: PrivateRoomVaultState, dataKey: ByteArray) {
        val blob = encodeState(state, dataKey)
        PrivateRoomFiles.atomicWrite(vaultFile, blob)
    }

    private fun commit(current: Opened, next: PrivateRoomVaultState) {
        // 先落盘，成功后才替换内存状态：落盘失败时内存也回到旧状态，避免“界面显示成功但磁盘没有”。
        persistState(next, current.dataKey, backupPrevious = true)
        current.state = next
        current.lastActivityAt = elapsedClock()
    }

    private fun audited(
        state: PrivateRoomVaultState,
        type: String,
        actor: String,
        requestId: String? = null,
        recordId: String? = null,
        detail: String? = null,
    ): PrivateRoomVaultState {
        val event = PrivateRoomAuditEvent(
            seq = state.nextSeq,
            at = wallClock(),
            type = type,
            actor = actor,
            requestId = requestId,
            recordId = recordId,
            detail = detail?.take(120),
        )
        return state.copy(
            nextSeq = state.nextSeq + 1,
            audit = (state.audit + event).takeLast(MAX_AUDIT_EVENTS),
        )
    }

    private fun pruneRequests(requests: List<PrivateRoomAccessRequest>, now: Long): List<PrivateRoomAccessRequest> {
        if (requests.size < MAX_REQUESTS_STORED) return requests
        val activeIds = requests.filter {
            val status = PrivateRoomPolicy.effectiveStatus(it.toView(), now)
            status == PrivateRoomAccessStatus.PENDING || status == PrivateRoomAccessStatus.APPROVED
        }.map { it.id }.toSet()
        val finalized = requests.filterNot { it.id in activeIds }.sortedByDescending { it.requestedAt }
        val keepFinalized = finalized.take((MAX_REQUESTS_STORED - activeIds.size - 1).coerceAtLeast(0)).map { it.id }.toSet()
        return requests.filter { it.id in activeIds || it.id in keepFinalized }
    }

    private fun validateTitle(title: String): String {
        val normalized = title.trim()
        if (normalized.isEmpty()) throw PrivateRoomException("invalid_title")
        if (normalized.length > MAX_RECORD_TITLE_CHARS) throw PrivateRoomException("title_too_long")
        return normalized
    }

    private fun validateBody(body: String) {
        if (body.length > MAX_RECORD_BODY_CHARS) throw PrivateRoomException("body_too_long")
    }

    companion object {
        const val SECURITY_FILE = "security.json"
        const val KEYRING_FILE = "keyring.bin"
        const val VAULT_FILE = "vault.bin"
        const val VAULT_PREV_FILE = "vault.prev.bin"
        const val LEGACY_BACKUP_FILE = "legacy-v1.enc"
        const val LEGACY_NOTE_TITLE = "旧版私密笔记"
    }
}
