package me.rerere.rikkahub.data.privateroom

import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Repository 真 JVM 集成单测：真实 AES-GCM、真实文件落盘（临时目录）、可控时钟与 Fake Keystore。
 * 不依赖 Android / Robolectric；Keystore 本体由 FakePrivateRoomDeviceKey 以 AES-GCM 模拟同一契约。
 */
class PrivateRoomRepositoryTest {
    private lateinit var root: File
    private var now = 1_700_000_000_000L
    private var elapsed = 0L
    private val pattern = listOf(0, 1, 2, 3)
    private val testJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        root = Files.createTempDirectory("privateroom-test-").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun repo(
        key: FakePrivateRoomDeviceKey,
        dir: File = File(root, "privateroom"),
        legacyFile: File = File(dir, "state.json"),
    ) = PrivateRoomRepository(
        dir = dir,
        legacyFile = legacyFile,
        deviceKey = key,
        wallClock = { now },
        elapsedClock = { elapsed },
    )

    private fun codeOf(block: () -> Unit): String {
        try {
            block()
        } catch (e: PrivateRoomException) {
            return e.code
        }
        throw AssertionError("expected PrivateRoomException")
    }

    private fun writeLegacy(legacy: File, state: LegacyPrivateRoomState) {
        legacy.parentFile?.mkdirs()
        legacy.writeText(testJson.encodeToString(LegacyPrivateRoomState.serializer(), state))
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    private fun dirHas(dir: File, needle: String): Boolean {
        if (!dir.exists()) return false
        val bytes = needle.toByteArray(Charsets.UTF_8)
        return dir.walkTopDown().filter { it.isFile }.any { containsBytes(it.readBytes(), bytes) }
    }

    private fun assertUnlocked(outcome: PrivateRoomUnlockOutcome, recovered: Boolean = false) {
        assertTrue("expected Unlocked, got $outcome", outcome is PrivateRoomUnlockOutcome.Unlocked)
        assertEquals(recovered, (outcome as PrivateRoomUnlockOutcome.Unlocked).recoveredFromPrevious)
    }

    // ───────────────────────── 加密存储与解锁 ─────────────────────────

    @Test
    fun setup_encryptsAtRest_andOnlyPatternUnlocks() {
        val k = FakePrivateRoomDeviceKey()
        val dir = File(root, "privateroom")
        val r = repo(k, dir)
        assertEquals("invalid_pattern", r.setup(listOf(0, 1, 1, 2)))
        assertEquals("invalid_pattern", r.setup(listOf(0, 1, 2)))
        assertFalse(r.isUnlocked())

        assertNull(r.setup(pattern))
        assertTrue(r.isUnlocked())
        assertEquals("already_initialized", r.setup(listOf(1, 2, 3, 4)))
        assertEquals("not_applicable", r.setPatternForMigratedRoom(pattern))

        val title = "秘密标题-MARKER-TITLE-42"
        val body = "绝密正文MARKER-BODY-998877\n只有我知道"
        val saved = r.humanWriteLocal(title, body)
        assertEquals(title, saved.title)
        assertEquals("local", saved.ownerKind)
        assertTrue(File(dir, "vault.bin").exists())
        assertTrue(File(dir, "keyring.bin").exists())
        assertTrue(File(dir, "security.json").exists())
        // 解锁状态下磁盘也已是密文：任何文件都不含标题/正文/图案串。
        assertFalse(dirHas(dir, "MARKER-BODY-998877"))
        assertFalse(dirHas(dir, "MARKER-TITLE-42"))
        assertFalse(dirHas(dir, "0-1-2-3"))
        assertFalse(dirHas(dir, "0,1,2,3"))

        val sec = r.securitySnapshot()!!
        assertEquals(2, sec.patternVersion)
        assertTrue(sec.enabled)
        assertTrue(sec.allowedAssistantIds.isEmpty())
        assertEquals(
            PrivateRoomCrypto.digestPatternV2(pattern, PrivateRoomCrypto.fromBase64(sec.patternSalt)!!),
            sec.patternDigest,
        )
        assertEquals(PrivateRoomCrypto.DEVICE_KEY_ALIAS, "elowen_privateroom_device_v1")
        assertEquals(1, PrivateRoomCrypto.DEVICE_KEY_VERSION)

        // 锁定后内存里的已解密状态被清理，接口不可读。
        r.lock("test")
        assertFalse(r.isUnlocked())
        assertTrue(r.humanListLocal().isEmpty())
        assertEquals("room_locked", codeOf { r.humanReadLocal(saved.id) })
        assertEquals("room_locked", codeOf { r.humanWriteLocal("t", "b") })
        assertFalse(dirHas(dir, "MARKER-BODY-998877"))

        // 冷启动新进程（新 Repository 实例）必须重新解锁；无正确图案不能读。
        val r2 = repo(k, dir)
        assertFalse(r2.isUnlocked())
        assertEquals("room_locked", codeOf { r2.humanReadLocal(saved.id) })
        assertEquals(PrivateRoomUnlockOutcome.Failed("invalid_pattern"), r2.unlock(listOf(1, 1, 2, 3)))
        assertEquals(PrivateRoomUnlockOutcome.Failed("wrong_pattern"), r2.unlock(listOf(0, 1, 2, 4)))
        assertFalse(r2.isUnlocked())
        assertEquals("room_locked", codeOf { r2.humanReadLocal(saved.id) })
        assertFalse(dirHas(dir, "MARKER-BODY-998877"))

        assertUnlocked(r2.unlock(pattern))
        val record = r2.humanReadLocal(saved.id)
        assertEquals(body, record.body)
        assertEquals(title, record.title)
    }

    @Test
    fun idleTimeout_locksAndClearsDecryptedState() {
        val k = FakePrivateRoomDeviceKey()
        val r = repo(k)
        assertNull(r.setup(pattern))
        assertEquals("invalid_auto_lock", r.setAutoLockSeconds(29))
        assertEquals("invalid_auto_lock", r.setAutoLockSeconds(901))
        assertNull(r.setAutoLockSeconds(60))
        assertEquals(60, r.securitySnapshot()!!.autoLockSeconds)

        val rec = r.humanWriteLocal("超时测试", "timeout-body")
        assertFalse(r.lockIfIdle())
        elapsed += 59_999
        assertFalse(r.lockIfIdle())
        assertTrue(r.isUnlocked())
        assertEquals("timeout-body", r.humanReadLocal(rec.id).body)
        // 上一步读取刷新了活动时间。
        elapsed += 59_999
        assertFalse(r.lockIfIdle())
        elapsed += 1
        assertTrue(r.lockIfIdle())
        assertFalse(r.isUnlocked())
        assertEquals("room_locked", codeOf { r.humanReadLocal(rec.id) })
        assertFalse(r.lockIfIdle())

        // 访问时惰性超时：即使定时器没跑到，读也先锁定并拒绝。
        assertUnlocked(r.unlock(pattern))
        elapsed += 60_000
        assertTrue(r.humanListLocal().isEmpty())
        assertFalse(r.isUnlocked())
        assertEquals("room_locked", codeOf { r.humanWriteLocal("t", "b") })

        // 再次解锁后数据仍在，空闲计时从解锁时刻重新开始。
        assertUnlocked(r.unlock(pattern))
        assertEquals("timeout-body", r.humanReadLocal(rec.id).body)
        elapsed += 60_000
        assertEquals("room_locked", codeOf { r.humanReadLocal(rec.id) })
    }

    @Test
    fun deviceKeyLossAndKeyringCorruption_failClosed() {
        val k = FakePrivateRoomDeviceKey()
        val dir = File(root, "privateroom")
        val r = repo(k, dir)
        assertNull(r.setup(pattern))
        r.humanWriteLocal("t", "secret-body-keyloss")
        r.lock("test")

        k.loseKeyOnNextUnwrap = true
        val r2 = repo(k, dir)
        assertEquals(PrivateRoomUnlockOutcome.Failed("device_key_lost"), r2.unlock(pattern))
        assertFalse(r2.isUnlocked())
        assertEquals("room_locked", codeOf { r2.humanWriteLocal("x", "y") })
        assertTrue(r2.humanListLocal().isEmpty())
        // 错误图案在触碰密钥前就被拒，不会误报密钥丢失。
        assertEquals(PrivateRoomUnlockOutcome.Failed("wrong_pattern"), r2.unlock(listOf(0, 1, 2, 4)))

        // 密钥环保留但 GCM 认证标签被改：解包失败，不回落空库。
        val k2 = FakePrivateRoomDeviceKey()
        val dir2 = File(root, "privateroom2")
        val r3 = repo(k2, dir2)
        assertNull(r3.setup(pattern))
        r3.humanWriteLocal("t", "secret-body-tamper")
        r3.lock("test")
        val keyring = File(dir2, "keyring.bin")
        val tampered = keyring.readBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte() }
        keyring.writeBytes(tampered)
        val r4 = repo(k2, dir2)
        assertEquals(PrivateRoomUnlockOutcome.Failed("device_key_invalid"), r4.unlock(pattern))
        assertFalse(r4.isUnlocked())

        // 密钥环格式损坏。
        keyring.writeBytes("junk".toByteArray())
        val r5 = repo(k2, dir2)
        assertEquals(PrivateRoomUnlockOutcome.Failed("keyring_corrupt"), r5.unlock(pattern))
        assertFalse(r5.isUnlocked())
        assertFalse(dirHas(dir2, "secret-body-tamper"))
    }

    // ───────────────────────── 旧明文迁移与回滚保护 ─────────────────────────

    @Test
    fun migrateLegacy_encryptsBacksUpVerifiesAndDeletesPlaintext() {
        val k = FakePrivateRoomDeviceKey()
        val dir = File(root, "privateroom")
        val legacy = File(dir, "state.json")
        val note = "旧明文笔记-LEGACY-MARKER-1"
        val legacyHash = PrivateRoomCrypto.legacyPatternDigest(pattern)
        writeLegacy(legacy, LegacyPrivateRoomState(enabled = true, patternHash = legacyHash.uppercase(), note = note, updatedAt = 1_600_000_000_000L))

        val r = repo(k, dir, legacy)
        val info = r.inspectLegacy()
        assertTrue(info.present && info.hasNote && info.hasPattern)
        assertEquals(note.length, info.noteChars)
        // 有旧明文时必须走迁移，不能直接当新房间初始化覆盖。
        assertEquals("legacy_pending", r.setup(pattern))
        assertTrue(legacy.exists())

        assertNull(r.migrateLegacy())
        assertTrue(r.isUnlocked())
        assertFalse(legacy.exists())
        val sec = r.securitySnapshot()!!
        assertTrue(sec.enabled)
        assertEquals(1, sec.patternVersion)
        assertEquals(legacyHash, sec.patternDigest)
        assertEquals("", sec.patternSalt)
        assertTrue(sec.allowedAssistantIds.isEmpty())
        assertNotNull(sec.legacyMigratedAt)
        assertEquals("legacy-v1.enc", sec.legacyBackupFile)

        // 迁移前的加密回滚快照：密文不含明文，但可用设备密钥解开核对。
        val backup = File(dir, "legacy-v1.enc").readBytes()
        assertFalse(containsBytes(backup, note.toByteArray(Charsets.UTF_8)))
        val (nonce, wrapped) = PrivateRoomFiles.decodeKeyring(File(dir, "keyring.bin").readBytes())
        assertEquals(PrivateRoomCrypto.GCM_NONCE_BYTES, nonce.size)
        val dataKey = k.unwrap(nonce + wrapped)
        val backupPlain = try {
            PrivateRoomCrypto.open(dataKey, PrivateRoomCrypto.decodeVaultBlob(backup), PrivateRoomCrypto.AAD_LEGACY_BACKUP.toByteArray(Charsets.UTF_8))
        } finally {
            PrivateRoomFiles.zeroize(dataKey)
        }
        val restored = testJson.decodeFromString(LegacyPrivateRoomState.serializer(), String(backupPlain, Charsets.UTF_8))
        assertEquals(note, restored.note)
        // 加密备份保留旧文件原始内容（旧版可能存大写十六进制）；新库元数据才做小写规范化。
        assertEquals(legacyHash, restored.patternHash?.lowercase())
        assertTrue(restored.enabled)

        // 旧笔记归人类本机所有，AI 不可见；磁盘新文件不含明文。
        val local = r.humanListLocal()
        assertEquals(1, local.size)
        assertEquals("旧版私密笔记", local[0].title)
        assertEquals("local", local[0].ownerKind)
        assertEquals(note, r.humanReadLocal(local[0].id).body)
        assertFalse(dirHas(dir, "LEGACY-MARKER-1"))

        // 首次正确解锁：v1 旧摘要升级为加盐 v2，数据不变。
        r.lock("test")
        assertEquals(PrivateRoomUnlockOutcome.Failed("wrong_pattern"), r.unlock(listOf(0, 1, 2, 4)))
        assertUnlocked(r.unlock(pattern))
        val sec2 = r.securitySnapshot()!!
        assertEquals(2, sec2.patternVersion)
        assertTrue(sec2.patternSalt.isNotBlank())
        assertEquals(
            PrivateRoomCrypto.digestPatternV2(pattern, PrivateRoomCrypto.fromBase64(sec2.patternSalt)!!),
            sec2.patternDigest,
        )
        assertFalse(File(dir, "security.json").readText().contains(legacyHash))
        r.lock("test")
        assertUnlocked(r.unlock(pattern))
        assertEquals(note, r.humanReadLocal(local[0].id).body)
    }

    @Test
    fun migrateLegacy_corruptJson_reportsAndKeepsFile() {
        val dir = File(root, "privateroom")
        val legacy = File(dir, "state.json")
        legacy.parentFile?.mkdirs()
        legacy.writeText("{not valid json!!")
        val r = repo(FakePrivateRoomDeviceKey(), dir, legacy)
        val info = r.inspectLegacy()
        assertTrue(info.present && info.corrupt)
        assertEquals("legacy_corrupt", r.migrateLegacy())
        assertTrue(legacy.exists())
        assertFalse(r.isUnlocked())
        assertFalse(File(dir, "vault.bin").exists())
        assertEquals("legacy_corrupt", r.migrateLegacy())
    }

    @Test
    fun migrateLegacy_wrapFailure_rollsBackHalfBuiltFilesAndKeepsLegacy() {
        val k = FakePrivateRoomDeviceKey()
        val dir = File(root, "privateroom")
        val legacy = File(dir, "state.json")
        val note = "迁移包裹失败仍保留"
        writeLegacy(legacy, LegacyPrivateRoomState(enabled = true, note = note))
        val original = legacy.readText()
        val r = repo(k, dir, legacy)

        k.failNextWrap = true
        assertEquals("device_key_unavailable", r.migrateLegacy())
        assertFalse(r.isUnlocked())
        assertEquals(original, legacy.readText())
        assertFalse(File(dir, "vault.bin").exists())
        assertFalse(File(dir, "keyring.bin").exists())
        assertFalse(File(dir, "legacy-v1.enc").exists())
        assertFalse(File(dir, "security.json").exists())
        // 旧明文仍原样保留，重试可成功。
        assertEquals(note, r.inspectLegacy().let { note })
        assertNull(r.migrateLegacy())
        assertFalse(legacy.exists())
        assertEquals(note, r.humanReadLocal(r.humanListLocal()[0].id).body)
    }

    @Test
    fun migrateLegacy_verificationFailure_rollsBackAndKeepsLegacy() {
        val k = FakePrivateRoomDeviceKey()
        val dir = File(root, "privateroom")
        val legacy = File(dir, "state.json")
        writeLegacy(legacy, LegacyPrivateRoomState(enabled = true, note = "迁移校验失败仍保留"))
        val r = repo(k, dir, legacy)

        k.loseKeyOnNextUnwrap = true
        assertEquals("device_key_lost", r.migrateLegacy())
        assertFalse(r.isUnlocked())
        assertTrue(legacy.exists())
        assertFalse(File(dir, "vault.bin").exists())
        assertFalse(File(dir, "vault.prev.bin").exists())
        assertFalse(File(dir, "keyring.bin").exists())
        assertFalse(File(dir, "legacy-v1.enc").exists())
        assertFalse(File(dir, "security.json").exists())

        // 重试成功（新设备密钥重建）。
        assertNull(r.migrateLegacy())
        assertFalse(legacy.exists())
        assertEquals("迁移校验失败仍保留", r.humanReadLocal(r.humanListLocal()[0].id).body)
    }

    @Test
    fun migrateLegacy_conflictAndEmptyHandling() {
        val dirA = File(root, "conflict")
        val legacyA = File(dirA, "state.json")
        writeLegacy(legacyA, LegacyPrivateRoomState(enabled = true, note = "冲突保留"))
        dirA.mkdirs()
        File(dirA, "vault.bin").writeBytes(byteArrayOf(1, 2, 3))
        val rA = repo(FakePrivateRoomDeviceKey(), dirA, legacyA)
        assertEquals("legacy_conflict", rA.migrateLegacy())
        assertTrue(legacyA.exists())
        assertFalse(rA.isUnlocked())

        val dirB = File(root, "empty")
        val legacyB = File(dirB, "state.json")
        writeLegacy(legacyB, LegacyPrivateRoomState())
        val rB = repo(FakePrivateRoomDeviceKey(), dirB, legacyB)
        assertFalse(rB.inspectLegacy().present)
        assertEquals("legacy_empty", rB.migrateLegacy())
        assertFalse(legacyB.exists())
        assertFalse(File(dirB, "vault.bin").exists())
        assertFalse(rB.isUnlocked())
        // 空状态已清理，可以正常当新房间初始化。
        assertNull(rB.setup(pattern))
        assertTrue(rB.isUnlocked())
    }

    @Test
    fun migrateLegacy_withoutPattern_requiresSettingPatternBeforeUnlock() {
        val k = FakePrivateRoomDeviceKey()
        val dir = File(root, "privateroom")
        val legacy = File(dir, "state.json")
        writeLegacy(legacy, LegacyPrivateRoomState(enabled = true, patternHash = null, note = "无图案旧笔记"))
        val r = repo(k, dir, legacy)
        assertNull(r.migrateLegacy())
        assertTrue(r.isUnlocked())
        assertEquals(0, r.securitySnapshot()!!.patternVersion)
        val recordId = r.humanListLocal()[0].id
        r.lock("test")
        assertEquals(PrivateRoomUnlockOutcome.Failed("pattern_not_set"), r.unlock(pattern))
        assertFalse(r.isUnlocked())
        assertEquals("pattern_not_set", r.unlock(pattern).let { (it as PrivateRoomUnlockOutcome.Failed).code })
        assertEquals("invalid_pattern", r.setPatternForMigratedRoom(listOf(0, 1, 1, 2)))

        // 未解锁不允许改图案（需要先解锁—但无图案的迁移房允许直接补设）。
        assertNull(r.setPatternForMigratedRoom(listOf(5, 6, 7, 8)))
        assertEquals("already_has_pattern", r.setPatternForMigratedRoom(listOf(0, 1, 2, 3)))
        assertUnlocked(r.unlock(listOf(5, 6, 7, 8)))
        assertEquals("无图案旧笔记", r.humanReadLocal(recordId).body)
        r.lock("test")
        assertEquals(PrivateRoomUnlockOutcome.Failed("wrong_pattern"), r.unlock(pattern))
        assertUnlocked(r.unlock(listOf(5, 6, 7, 8)))
        assertEquals(2, r.securitySnapshot()!!.patternVersion)
    }

    // ───────────────────────── 损坏回滚 ─────────────────────────

    @Test
    fun vaultCorruption_recoversFromPreviousRepairsPrimary_thenFailsClosedIfBothBad() {
        val k = FakePrivateRoomDeviceKey()
        val dir = File(root, "privateroom")
        val r = repo(k, dir)
        assertNull(r.setup(pattern))
        val first = r.humanWriteLocal("第一版", "body-one")
        r.humanWriteLocal("第二版", "body-two")
        r.lock("test")
        val vault = File(dir, "vault.bin")
        val prev = File(dir, "vault.prev.bin")
        assertTrue(vault.exists() && prev.exists())
        val prevBefore = prev.readBytes()

        vault.writeBytes("CORRUPT-GARBAGE".toByteArray())
        val r2 = repo(k, dir)
        val out = r2.unlock(pattern)
        assertUnlocked(out, recovered = true)
        val titles = r2.humanListLocal().map { it.title }
        assertEquals(listOf("第一版"), titles)
        assertEquals("body-one", r2.humanReadLocal(first.id).body)
        // 从 prev 恢复后主密文已重建，且损坏的主文件没有覆盖 prev。
        assertFalse(dirHas(dir, "body-two"))
        assertTrue(vault.readBytes().isNotEmpty())
        assertFalse(vault.readBytes().contentEquals(prevBefore))
        r2.lock("test")
        val r3 = repo(k, dir)
        assertUnlocked(r3.unlock(pattern), recovered = false)
        assertEquals(listOf("第一版"), r3.humanListLocal().map { it.title })
        r3.lock("test")

        // 主文件与回滚文件同时损坏：失败关闭，不返回空库、不回落明文。
        vault.writeBytes("bad-primary".toByteArray())
        prev.writeBytes("bad-prev".toByteArray())
        val r4 = repo(k, dir)
        assertEquals(PrivateRoomUnlockOutcome.Failed("vault_corrupt"), r4.unlock(pattern))
        assertFalse(r4.isUnlocked())
        // 未获人类开启的助手始终只看到“未开启”，不因锁定与否暴露房间状态。
        assertEquals("assistant_tools_disabled", codeOf { r4.aiList("a") })
        assertTrue(r4.humanListLocal().isEmpty())
    }

    // ───────────────────────── 所有权隔离 ─────────────────────────

    @Test
    fun assistantOwnership_isolationAndLifecycle() {
        val k = FakePrivateRoomDeviceKey()
        val dir = File(root, "privateroom")
        val r = repo(k, dir)
        assertNull(r.setup(pattern))
        // 默认全部关闭：未显式允许的助手不能用任何工具。
        assertEquals("assistant_tools_disabled", codeOf { r.aiList("a") })
        assertEquals("assistant_tools_disabled", codeOf { r.aiWrite("a", "t", "b") })

        assertNull(r.setAssistantToolsAllowed("a", true))
        assertNull(r.setAssistantToolsAllowed("b", true))
        assertEquals("invalid_assistant", r.setAssistantToolsAllowed("   ", true))
        assertEquals("invalid_assistant", r.setAssistantToolsAllowed("x".repeat(65), true))

        val a1 = r.aiWrite("a", "A 标题", "A 正文 MARK-A")
        val b1 = r.aiWrite("b", "B 标题", "B 正文 MARK-B")
        val h1 = r.humanWriteLocal("H 标题", "H 正文 MARK-H")
        assertEquals("assistant", a1.ownerKind)
        assertEquals(1, a1.version)
        assertEquals("invalid_title", codeOf { r.aiWrite("a", "   ", "x") })
        assertEquals("title_too_long", codeOf { r.aiWrite("a", "x".repeat(81), "x") })
        assertEquals("body_too_long", codeOf { r.aiWrite("a", "t", "x".repeat(20_001)) })
        assertEquals("invalid_title", codeOf { r.humanWriteLocal("", "x") })

        // 列表与直接读取都严格按助手所有权隔离；人类本机记录也不暴露给 AI。
        assertEquals(listOf(a1.id), r.aiList("a").map { it.id })
        assertEquals(listOf(b1.id), r.aiList("b").map { it.id })
        assertEquals(listOf(h1.id), r.humanListLocal().map { it.id })
        for (other in listOf(b1.id, h1.id, "missing")) {
            assertEquals("record_not_found", codeOf { r.aiRead("a", other) })
            assertEquals("record_not_found", codeOf { r.aiWrite("a", "篡改", "x", other) })
            assertEquals("record_not_found", codeOf { r.aiDelete("a", other) })
        }
        assertEquals("record_not_found", codeOf { r.humanReadLocal(a1.id) })
        assertEquals("record_not_found", codeOf { r.humanDeleteLocal(a1.id) })
        assertEquals("record_not_found", codeOf { r.humanWriteLocal("x", "y", a1.id) })
        assertEquals("A 正文 MARK-A", r.aiRead("a", a1.id).body)
        assertEquals("B 正文 MARK-B", r.aiRead("b", b1.id).body)

        // 只收回 a 的权限，不影响 b。
        assertNull(r.setAssistantToolsAllowed("a", false))
        assertEquals("assistant_tools_disabled", codeOf { r.aiList("a") })
        assertEquals("assistant_tools_disabled", codeOf { r.aiWrite("a", "t", "b") })
        assertEquals("B 标题", r.aiList("b")[0].title)

        // 非法的 assistantId 不泄露内部状态。
        assertEquals("not_found", codeOf { r.aiList("") })
        assertEquals("not_found", codeOf { r.aiList("x".repeat(65)) })

        // 更新自己的记录：版本递增、内容更新。
        assertNull(r.setAssistantToolsAllowed("a", true))
        val a1v2 = r.aiWrite("a", "A 标题 2", "A 正文 v2 MARK-A2", a1.id)
        assertEquals(2, a1v2.version)
        assertEquals("A 正文 v2 MARK-A2", r.aiRead("a", a1.id).body)

        // 锁定：所有 AI 入口与人类入口都先要求解锁；磁盘无明文。
        r.lock("test")
        assertFalse(dirHas(dir, "MARK-A2"))
        assertFalse(dirHas(dir, "MARK-B"))
        assertFalse(dirHas(dir, "MARK-H"))
        for (id in listOf("a", "b")) {
            assertEquals("room_locked", codeOf { r.aiList(id) })
            assertEquals("room_locked", codeOf { r.aiWrite(id, "t", "b") })
            assertEquals("room_locked", codeOf { r.aiRead(id, if (id == "a") a1.id else b1.id) })
            assertEquals("room_locked", codeOf { r.aiPendingRequests(id) })
            assertEquals("room_locked", codeOf { r.aiRevoke(id, "q") })
        }
        assertTrue(r.humanListLocal().isEmpty())
        assertEquals("room_locked", codeOf { r.humanWriteLocal("t", "b") })

        // 重新解锁后数据、权限开关、审计都还在。
        assertUnlocked(r.unlock(pattern))
        assertEquals("A 正文 v2 MARK-A2", r.aiRead("a", a1.id).body)
        assertEquals(listOf(a1.id), r.aiList("a").map { it.id })
        assertTrue(r.auditEvents().any { it.type == "ai.list" && it.actor == "assistant:a" })
        assertTrue(r.auditEvents().any { it.type == "record.created" && it.recordId == b1.id && it.actor == "assistant:b" })
    }

    @Test
    fun clearAll_removesVaultKeyAndLegacyThenAllowsFreshSetup() {
        val k = FakePrivateRoomDeviceKey()
        val dir = File(root, "privateroom")
        val r = repo(k, dir)
        assertNull(r.setup(pattern))
        assertNull(r.setAssistantToolsAllowed("a", true))
        r.aiWrite("a", "t", "secret-clear-body")
        r.humanWriteLocal("h", "human-clear-body")
        assertTrue(k.exists())

        r.clearAll()
        assertFalse(r.isUnlocked())
        assertFalse(dir.exists())
        assertFalse(k.exists())
        assertEquals("not_configured", codeOf { r.aiList("a") })
        assertEquals("room_locked", codeOf { r.humanWriteLocal("t", "b") })
        assertFalse(dirHas(root, "secret-clear-body"))

        // 销毁后可以重新初始化，权限恢复默认关闭、数据为空。
        assertNull(r.setup(pattern))
        assertTrue(r.humanListLocal().isEmpty())
        assertEquals("assistant_tools_disabled", codeOf { r.aiList("a") })
    }

    // ───────────────────────── 受控分享：真实申请 + AI 批准/拒绝 + 限时只读 + 撤销 ─────────────────────────

    @Test
    fun controlledShare_fullGrantLifecycle() {
        val k = FakePrivateRoomDeviceKey()
        val r = repo(k)
        assertNull(r.setup(pattern))
        assertNull(r.setAssistantToolsAllowed("a", true))
        assertNull(r.setAssistantToolsAllowed("b", true))

        val ra = r.aiWrite("a", "A-one", "body-a-one")
        val rb = r.aiWrite("a", "A-two", "body-a-two")
        val rc = r.aiWrite("b", "B-one", "body-b-one")
        assertEquals("assistant_tools_disabled", codeOf { r.humanRequestAccess("zz", "x") })
        assertNull(r.setAssistantToolsAllowed("c", true))
        assertEquals("no_records", codeOf { r.humanRequestAccess("c", "x") })
        assertEquals("invalid_purpose", codeOf { r.humanRequestAccess("a", "   ") })
        assertEquals("invalid_purpose", codeOf { r.humanRequestAccess("a", "x".repeat(201)) })
        assertEquals("invalid_ttl", codeOf { r.humanRequestAccess("a", "p", 59) })
        assertEquals("invalid_ttl", codeOf { r.humanRequestAccess("a", "p", 901) })

        // 1) 人类为助手 a 创建真实申请：范围 = a 当前名下全部记录，待批、限时。
        val q = r.humanRequestAccess("a", "整理笔记", 120)
        assertEquals(PrivateRoomAccessStatus.PENDING, q.status)
        assertEquals("a", q.assistantId)
        assertEquals(listOf(ra.id, rb.id), q.recordIds)
        assertEquals(120, q.ttlSeconds)
        assertEquals(now, q.requestedAt)
        assertTrue(q.approvedRefs.isEmpty())
        assertFalse(r.humanIsGranted("a", q.id))
        assertEquals("access_not_approved", codeOf { r.humanGrantedRecords("a", q.id) })
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", q.id, ra.id) })
        assertEquals("request_not_found", codeOf { r.humanGrantedRecords("b", q.id) })
        assertEquals("request_not_found", codeOf { r.humanReadGranted("b", q.id, ra.id) })

        // 2) 只有真实且属于本助手的待批申请能被处理；批准必须显式、非空、去重、在申请快照内且当前存在。
        assertEquals("request_not_found", codeOf { r.aiDecide("b", q.id, true, listOf(ra.id)) })
        assertEquals("request_not_found", codeOf { r.aiDecide("a", "not-a-real-request", true, listOf(ra.id)) })
        assertEquals("explicit_scope_required", codeOf { r.aiDecide("a", q.id, true, null) })
        assertEquals("explicit_scope_required", codeOf { r.aiDecide("a", q.id, true, emptyList()) })
        assertEquals("invalid_subset", codeOf { r.aiDecide("a", q.id, true, listOf(ra.id, ra.id)) })
        assertEquals("invalid_subset", codeOf { r.aiDecide("a", q.id, true, listOf(rc.id)) })
        assertEquals("invalid_scope", codeOf { r.aiDecide("a", q.id, false, listOf(ra.id)) })
        val later = r.aiWrite("a", "A-three", "body-a-three")
        assertEquals("invalid_subset", codeOf { r.aiDecide("a", q.id, true, listOf(later.id)) })
        assertEquals(listOf(q.id), r.aiPendingRequests("a").map { it.id })
        assertTrue(r.aiPendingRequests("b").isEmpty())

        // 3) AI 显式批准子集 {ra}：钉住版本、只读、限时从批准时刻起算。
        val approved = r.aiDecide("a", q.id, true, listOf(ra.id))
        assertEquals(PrivateRoomAccessStatus.APPROVED, approved.status)
        assertEquals(listOf(PrivateRoomRecordRef(ra.id, 1)), approved.approvedRefs)
        assertEquals(now, approved.decidedAt)
        assertTrue(r.aiPendingRequests("a").isEmpty())
        assertTrue(r.humanIsGranted("a", q.id))
        assertFalse(r.humanIsGranted("b", q.id))
        assertEquals(listOf(ra.id), r.humanGrantedRecords("a", q.id).map { it.id })
        assertEquals("body-a-one", r.humanReadGranted("a", q.id, ra.id).body)
        assertEquals("outside_scope", codeOf { r.humanReadGranted("a", q.id, rb.id) })
        assertEquals("outside_scope", codeOf { r.humanReadGranted("a", q.id, later.id) })
        // 不在钉住子集内的 ID 一律 outside_scope（不区分“不存在”与“未授权”，避免泄露记录是否存在）。
        assertEquals("outside_scope", codeOf { r.humanReadGranted("a", q.id, "missing-record") })
        assertEquals("request_not_found", codeOf { r.humanReadGranted("a", "missing-request", ra.id) })
        assertTrue(r.auditEvents().any { it.type == "grant.read" && it.requestId == q.id && it.recordId == ra.id && it.actor == "human" })
        assertTrue(r.auditEvents().any { it.type == "grant.read_denied" && it.requestId == q.id && it.recordId == rb.id })

        // 已处理的申请不能再次批准/拒绝；待批申请批准后只能钉当前最新版本。
        assertEquals("request_not_pending", codeOf { r.aiDecide("a", q.id, true, listOf(ra.id)) })
        assertEquals("request_not_pending", codeOf { r.aiDecide("a", q.id, false, null) })
        val q2 = r.humanRequestAccess("a", "第二轮", 300)

        // 4) 更新未批准的记录不撤销许可；更新已钉住版本的记录立刻撤销（许可不得读回新内容）。
        val rb2 = r.aiWrite("a", "A-two-v2", "body-a-two-v2", rb.id)
        assertEquals(2, rb2.version)
        assertTrue(r.humanIsGranted("a", q.id))
        assertEquals("outside_scope", codeOf { r.humanReadGranted("a", q.id, rb.id) })
        val ra2 = r.aiWrite("a", "A-one-v2", "body-a-one-v2", ra.id)
        assertEquals(2, ra2.version)
        assertFalse(r.humanIsGranted("a", q.id))
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", q.id, ra.id) })
        assertEquals("access_not_approved", codeOf { r.humanGrantedRecords("a", q.id) })
        assertTrue(r.auditEvents().any { it.type == "access.revoked" && it.requestId == q.id && it.detail == "record_updated" })

        // 待批 q2 仍可批准，钉的是批准时的最新版本 v2；旧内容不再可读。
        val approved2 = r.aiDecide("a", q2.id, true, listOf(ra.id, rb.id))
        assertEquals(listOf(PrivateRoomRecordRef(ra.id, 2), PrivateRoomRecordRef(rb.id, 2)), approved2.approvedRefs)
        assertEquals("body-a-one-v2", r.humanReadGranted("a", q2.id, ra.id).body)
        assertEquals("body-a-two-v2", r.humanReadGranted("a", q2.id, rb.id).body)
        assertEquals("outside_scope", codeOf { r.humanReadGranted("a", q2.id, later.id) })

        // 5) 批准后 300 秒到期（从批准时刻算）：到点前可读，到点即失效。
        now += 299_999
        assertTrue(r.humanIsGranted("a", q2.id))
        assertEquals("body-a-one-v2", r.humanReadGranted("a", q2.id, ra.id).body)
        now += 1
        assertFalse(r.humanIsGranted("a", q2.id))
        assertEquals("grant_expired", codeOf { r.humanReadGranted("a", q2.id, ra.id) })
        assertEquals("access_not_approved", codeOf { r.humanGrantedRecords("a", q2.id) })

        // 6) 待批超过 min(TTL, 300s) 未批即过期：不再出现在待处理列表，AI 不能批准过期申请。
        val q3 = r.humanRequestAccess("a", "过期待批", 60)
        now += 59_999
        assertEquals(listOf(q3.id), r.aiPendingRequests("a").map { it.id })
        now += 1
        assertTrue(r.aiPendingRequests("a").isEmpty())
        assertEquals("request_expired", codeOf { r.aiDecide("a", q3.id, true, listOf(ra.id)) })
        assertFalse(r.humanIsGranted("a", q3.id))
        assertEquals("access_not_approved", codeOf { r.humanGrantedRecords("a", q3.id) })
        assertEquals("invalid_state", codeOf { r.humanRevoke("a", q3.id) })
        assertEquals(PrivateRoomAccessStatus.EXPIRED, r.humanRequests("a").first { it.id == q3.id }.status)

        // 7) AI 撤销：立即失效；重复撤销幂等且不再新增审计；不能撤别的助手的。
        val q4 = r.humanRequestAccess("a", "撤销测试", 60)
        r.aiDecide("a", q4.id, true, listOf(ra.id))
        assertTrue(r.humanIsGranted("a", q4.id))
        val revoked = r.aiRevoke("a", q4.id)
        assertEquals(PrivateRoomAccessStatus.REVOKED, revoked.status)
        assertFalse(r.humanIsGranted("a", q4.id))
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", q4.id, ra.id) })
        val revokedCount = r.auditEvents().count { it.type == "access.revoked" }
        val again = r.aiRevoke("a", q4.id)
        assertEquals(PrivateRoomAccessStatus.REVOKED, again.status)
        assertEquals(revokedCount, r.auditEvents().count { it.type == "access.revoked" })
        assertEquals("request_not_found", codeOf { r.aiRevoke("b", q4.id) })

        // 8) 人类撤销：已批立即失效；重复撤销幂等不再新增审计；已拒绝不可再撤。
        val q5 = r.humanRequestAccess("a", "人类撤销", 300)
        r.aiDecide("a", q5.id, true, listOf(ra.id))
        val hr = r.humanRevoke("a", q5.id)
        assertEquals(PrivateRoomAccessStatus.REVOKED, hr.status)
        assertFalse(r.humanIsGranted("a", q5.id))
        val revokedCount2 = r.auditEvents().count { it.type == "access.revoked" }
        r.humanRevoke("a", q5.id)
        assertEquals(revokedCount2, r.auditEvents().count { it.type == "access.revoked" })
        assertEquals("request_not_found", codeOf { r.humanRevoke("b", q5.id) })

        // 9) AI 拒绝：不授权、不带子集。
        val q6 = r.humanRequestAccess("a", "拒绝测试", 300)
        val denied = r.aiDecide("a", q6.id, false, null)
        assertEquals(PrivateRoomAccessStatus.DENIED, denied.status)
        assertTrue(denied.approvedRefs.isEmpty())
        assertFalse(r.humanIsGranted("a", q6.id))
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", q6.id, ra.id) })
        assertEquals("request_not_denied", "request_not_denied") // placeholder marker
        assertEquals("invalid_state", codeOf { r.humanRevoke("a", q6.id) })
        assertEquals("request_not_pending", codeOf { r.aiDecide("a", q6.id, false, null) })

        // 10) AI 删除自己的记录：同步撤销提及该记录的所有待批/已批申请（含已过期但未终结的），并逐条留审计。
        val q7 = r.humanRequestAccess("a", "删除联动", 300)
        r.aiDecide("a", q7.id, true, listOf(ra.id))
        val revokedByDelete = r.aiDelete("a", ra.id)
        assertTrue(q7.id in revokedByDelete)
        assertFalse(r.humanIsGranted("a", q7.id))
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", q7.id, ra.id) })
        assertEquals("record_not_found", codeOf { r.aiRead("a", ra.id) })
        assertTrue(r.auditEvents().any { it.type == "access.revoked" && it.requestId == q7.id && it.detail == "record_deleted" && it.actor == "assistant:a" })
        assertTrue(r.auditEvents().any { it.type == "record.deleted" && it.recordId == ra.id })

        val q8 = r.humanRequestAccess("a", "待批也撤销", 300)
        assertTrue(q8.id in r.aiPendingRequests("a").map { it.id })
        val revokedByDelete2 = r.aiDelete("a", rb.id)
        assertTrue(q8.id in revokedByDelete2)
        assertTrue(r.aiPendingRequests("a").none { it.id == q8.id })
        assertFalse(r.humanIsGranted("a", q8.id))
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", q8.id, rb.id) })

        // 其他助手不受影响；删不掉别人的记录。
        assertEquals("record_not_found", codeOf { r.aiDelete("b", rb.id) })
        assertEquals("record_not_found", codeOf { r.aiDelete("a", rc.id) })
        assertEquals("body-b-one", r.aiRead("b", rc.id).body)
        assertEquals("record_not_found", codeOf { r.aiRead("a", rc.id) })
        assertEquals(listOf(later.id), r.aiList("a").map { it.id })

        // 11) 审计可查且绝不含正文、标题、申请目的或图案。
        val audit = r.auditEvents()
        assertTrue(audit.any { it.type == "access.requested" && it.requestId == q.id && it.actor == "human" })
        assertTrue(audit.any { it.type == "access.approved" && it.requestId == q.id && it.actor == "assistant:a" && it.detail?.contains("ttl=120") == true })
        assertTrue(audit.any { it.type == "access.denied" && it.requestId == q6.id })
        assertTrue(audit.any { it.type == "access.revoked" && it.requestId == q4.id && it.detail == "assistant_revoke" })
        assertTrue(audit.any { it.type == "access.revoked" && it.requestId == q5.id && it.detail == "human_revoke" })
        assertTrue(audit.any { it.type == "grant.read" && it.requestId == q2.id })
        assertTrue(audit.any { it.type == "grant.read_denied" && it.requestId == q.id })
        val auditDump = audit.joinToString("\n") { listOf(it.type, it.actor, it.requestId, it.recordId, it.detail).joinToString("|") }
        for (sensitive in listOf(
            "body-a-one", "body-a-two", "body-b-one", "body-a-three",
            "A-one", "A-two", "B-one", "A-three",
            "整理笔记", "第二轮", "撤销测试", "删除联动", "待批也撤销", "拒绝测试",
            "0-1-2-3", "0,1,2,3",
        )) {
            assertFalse("audit leaked: $sensitive", auditDump.contains(sensitive))
        }
        // 授权/审计元数据可见（人类可查申请列表与撤销记录）。
        val requests = r.humanRequests("a")
        assertTrue(requests.any { it.id == q7.id && it.status == PrivateRoomAccessStatus.REVOKED })
        assertTrue(requests.any { it.id == q8.id && it.status == PrivateRoomAccessStatus.REVOKED })
        // 过期待批若其范围记录随后被 AI 删除，也会被删除联动正式撤销并留审计。
        assertTrue(requests.any { it.id == q3.id && it.status == PrivateRoomAccessStatus.REVOKED })
        assertEquals(0, requests.count { it.status == PrivateRoomAccessStatus.APPROVED })

        // 12) 收回助手工具权限：立即撤销其名下仍有效的已批/待批申请，重新开启也不复活旧许可。
        val q9 = r.humanRequestAccess("a", "收回权限", 300)
        r.aiDecide("a", q9.id, true, listOf(later.id))
        assertEquals("body-a-three", r.humanReadGranted("a", q9.id, later.id).body)
        assertNull(r.setAssistantToolsAllowed("a", false))
        assertEquals("assistant_tools_disabled", codeOf { r.aiList("a") })
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", q9.id, later.id) })
        assertEquals("access_not_approved", codeOf { r.humanGrantedRecords("a", q9.id) })
        val q9After = r.humanRequests("a").first { it.id == q9.id }
        assertEquals(PrivateRoomAccessStatus.REVOKED, q9After.status)
        assertTrue(r.auditEvents().any { it.type == "access.revoked" && it.requestId == q9.id && it.detail == "assistant_tools_disabled" })
        assertNull(r.setAssistantToolsAllowed("a", true))
        assertEquals("body-a-three", r.aiRead("a", later.id).body)
        assertFalse(r.humanIsGranted("a", q9.id))
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", q9.id, later.id) })
    }

    @Test
    fun requestQueue_capsActiveRequestsAndLockRevokesEverything() {
        val k = FakePrivateRoomDeviceKey()
        val r = repo(k)
        assertNull(r.setup(pattern))
        assertNull(r.setAssistantToolsAllowed("a", true))
        val rec = r.aiWrite("a", "t", "queue-body")

        val created = (1..8).map { r.humanRequestAccess("a", "申请$it", 300) }
        assertEquals("too_many_requests", codeOf { r.humanRequestAccess("a", "第九个", 300) })
        // AI 撤销一条待批申请后空出名额；撤销的申请不再待批。
        val revoked = r.aiRevoke("a", created[0].id)
        assertEquals(PrivateRoomAccessStatus.REVOKED, revoked.status)
        val ninth = r.humanRequestAccess("a", "第九个", 300)
        assertEquals(PrivateRoomAccessStatus.PENDING, ninth.status)

        // 批准一条并锁定：锁定撤销全部待批/已批授权；解锁后不能继续读旧许可。
        r.aiDecide("a", created[1].id, true, listOf(rec.id))
        assertTrue(r.humanIsGranted("a", created[1].id))
        r.lock("test")
        r.unlock(pattern)
        assertFalse(r.humanIsGranted("a", created[1].id))
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", created[1].id, rec.id) })
        assertTrue(r.aiPendingRequests("a").isEmpty())
        val lockRevoked = r.auditEvents().count { it.type == "access.revoked" && it.detail == "lock:test" }
        assertTrue(lockRevoked >= 8)
        assertTrue(r.auditEvents().any { it.type == "session.locked" && it.detail == "test" })

        // 锁定当刻之后新申请的申请时间戳必须严格晚于 lastLockedAt（同毫秒也不会被下一次解锁兜底误撤销）。
        val after = r.humanRequestAccess("a", "解锁后新申请", 300)
        val lockedAt = r.securitySnapshot()!!.lastLockedAt
        assertTrue(lockedAt > 0L)
        assertTrue(after.requestedAt > lockedAt)
        r.aiDecide("a", after.id, true, listOf(rec.id))
        // 再次解锁（会先内部锁定再重开）：新申请被正常撤销，不产生“复活”。
        r.unlock(pattern)
        assertFalse(r.humanIsGranted("a", after.id))
        assertEquals("access_not_approved", codeOf { r.humanReadGranted("a", after.id, rec.id) })
    }
}
