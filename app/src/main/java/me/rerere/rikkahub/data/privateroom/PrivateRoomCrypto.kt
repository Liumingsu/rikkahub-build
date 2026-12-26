package me.rerere.rikkahub.data.privateroom

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 私密室加密契约（版本 2）。
 *
 * 磁盘布局（全部位于 `noBackupFilesDir/privateroom/`，不参与自动备份 / 云记忆 / 普通导出）：
 *  - `keyring.bin`：设备密钥（AndroidKeyStore，别名 [DEVICE_KEY_ALIAS]，不可导出）包裹的 32 字节数据密钥。
 *  - `vault.bin`：`"ELPR" + version(4B BE) + nonce(12B) + AES-256-GCM(ciphertext||tag)`。
 *  - `vault.prev.bin`：上一次成功写入的加密整库（只保留密文，用于损坏时回滚）。
 *  - `legacy-v1.enc`：旧明文 `state.json` 迁移前先加密留存的只读回滚快照（密文）。
 *
 * 图案只负责“解锁界面/人机会话”：图案只存加盐 SHA-256，**不参与数据密钥派生**，
 * 换图案不重加密，忘图案也不能靠图案恢复数据（数据密钥在设备 Keystore 里）。
 * 所有条目装在同一个 AEAD 信封里，AAD 固定绑定格式版本；GCM 认证失败 = 损坏或被篡改，绝不回落为空库。
 */
internal object PrivateRoomCrypto {
    const val VAULT_MAGIC = "ELPR"
    const val VAULT_FORMAT_VERSION = 2
    const val KEYRING_FORMAT_VERSION = 1
    const val DEVICE_KEY_ALIAS = "elowen_privateroom_device_v1"
    const val DEVICE_KEY_VERSION = 1

    const val VAULT_KEY_BYTES = 32
    /** 别名：AES-256 数据密钥长度（Repository 使用该名）。 */
    const val DATA_KEY_BYTES = VAULT_KEY_BYTES
    const val GCM_NONCE_BYTES = 12
    const val GCM_TAG_BITS = 128
    const val GCM_TAG_BYTES = GCM_TAG_BITS / 8

    const val AAD_DEVICE_WRAP = "elowen.privateroom/v1/device-wrap"
    const val AAD_VAULT = "elowen.privateroom/v2/vault"
    const val AAD_LEGACY_BACKUP = "elowen.privateroom/v2/legacy-state-backup"

    const val PATTERN_DOMAIN_V2 = "elowen.privateroom/pattern-v2"
    const val PATTERN_SALT_BYTES = 16
    const val PATTERN_VERSION_LEGACY = 1
    const val PATTERN_VERSION_SALTED = 2

    private val secureRandom = SecureRandom()

    fun randomBytes(size: Int): ByteArray {
        require(size > 0) { "size must be positive" }
        return ByteArray(size).also { secureRandom.nextBytes(it) }
    }

    fun newId(): String = java.util.UUID.randomUUID().toString()

    /** AES-256-GCM；返回 `nonce || ciphertext || tag`。 */
    fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == VAULT_KEY_BYTES) { "AES-256 key required" }
        val nonce = randomBytes(GCM_NONCE_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return nonce + ciphertext
    }

    /** 打开 [seal] 的输出；认证失败抛 [javax.crypto.AEADBadTagException] 等。 */
    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == VAULT_KEY_BYTES) { "AES-256 key required" }
        require(sealed.size >= GCM_NONCE_BYTES + GCM_TAG_BYTES) { "sealed blob too short" }
        val nonce = sealed.copyOfRange(0, GCM_NONCE_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(sealed, GCM_NONCE_BYTES, sealed.size - GCM_NONCE_BYTES)
    }

    /** 库文件外层信封。头部不参与密钥派生，但认证标签覆盖密文；头部被改只会得到格式错误。 */
    fun encodeVaultBlob(sealed: ByteArray): ByteArray {
        val header = VAULT_MAGIC.toByteArray(Charsets.UTF_8)
        val out = ByteArray(header.size + 4 + sealed.size)
        header.copyInto(out, 0)
        writeIntBe(out, header.size, VAULT_FORMAT_VERSION)
        sealed.copyInto(out, header.size + 4)
        return out
    }

    fun decodeVaultBlob(blob: ByteArray): ByteArray {
        val headerSize = VAULT_MAGIC.length + 4
        if (blob.size < headerSize + GCM_NONCE_BYTES + GCM_TAG_BYTES) throw PrivateRoomCryptoFormatException()
        val magic = String(blob, 0, VAULT_MAGIC.length, Charsets.UTF_8)
        if (magic != VAULT_MAGIC) throw PrivateRoomCryptoFormatException()
        val version = readIntBe(blob, VAULT_MAGIC.length)
        if (version != VAULT_FORMAT_VERSION) throw PrivateRoomCryptoFormatException()
        return blob.copyOfRange(headerSize, blob.size)
    }

    /** 加盐图案摘要（v2）。图案只用于本地解锁校验，不是数据加密密钥。 */
    fun digestPatternV2(pattern: List<Int>, salt: ByteArray): String {
        require(isValidPattern(pattern)) { "invalid pattern" }
        require(salt.size == PATTERN_SALT_BYTES) { "invalid salt" }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(PATTERN_DOMAIN_V2.toByteArray(Charsets.UTF_8))
        md.update(0.toByte())
        md.update(salt)
        md.update(pattern.size.toByte())
        for (point in pattern) md.update(point.toByte())
        return hex(md.digest())
    }

    /** 旧版 `state.json` 里的图案校验：SHA-256(pattern.joinToString("-"))；迁移后首次解锁成功即升级为 v2。 */
    fun legacyPatternDigest(pattern: List<Int>): String {
        require(isValidPattern(pattern)) { "invalid pattern" }
        return sha256Hex(pattern.joinToString("-"))
    }

    fun isValidPattern(pattern: List<Int>): Boolean =
        pattern.size in 4..9 && pattern.distinct().size == pattern.size && pattern.all { it in 0..8 }

    fun sha256Hex(text: String): String = hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    fun constantTimeEquals(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))

    fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return out.toString()
    }

    fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    /** 别名：与 Repository 中的命名保持一致。 */
    fun toBase64(bytes: ByteArray): String = b64(bytes)

    fun fromB64(text: String): ByteArray? = try {
        Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    /** 别名：与 Repository 中的命名保持一致。 */
    fun fromBase64(text: String): ByteArray? = fromB64(text)

    private fun writeIntBe(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = value.toByte()
    }

    private fun readIntBe(source: ByteArray, offset: Int): Int =
        ((source[offset].toInt() and 0xFF) shl 24) or
            ((source[offset + 1].toInt() and 0xFF) shl 16) or
            ((source[offset + 2].toInt() and 0xFF) shl 8) or
            (source[offset + 3].toInt() and 0xFF)

    private const val HEX = "0123456789abcdef"
}

/** 信封/密文结构不合法（区别于认证失败）。不携带任何明文或路径。 */
internal class PrivateRoomCryptoFormatException : Exception("vault format invalid")
