package me.rerere.rikkahub.data.privateroom

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * JVM 单测替身：模拟 Android Keystore 的“设备密钥包裹/解包数据密钥”。
 * 只存在于 test 源集，不进入安装包；不依赖 Android SDK。
 *
 * 行为契约与 Android 实现一致：wrap 输出 nonce(12) + ciphertext + tag(16)；
 * 别名不存在时要求先 ensureCreated；设备密钥丢失/密文被改/认证标签不匹配时解包失败。
 */
internal class FakePrivateRoomDeviceKey : PrivateRoomDeviceKey {
    var existsFlag: Boolean = false
        private set
    var failNextWrap: Boolean = false
    var loseKeyOnNextUnwrap: Boolean = false
    var wrapCalls: Int = 0
        private set
    var unwrapCalls: Int = 0
        private set

    private var key: ByteArray? = null
    private val random = SecureRandom()
    private val nonces = mutableSetOf<String>()

    override fun exists(): Boolean = existsFlag && key != null

    override fun ensureCreated() {
        if (key == null) {
            key = ByteArray(32).also { random.nextBytes(it) }
            existsFlag = true
        }
    }

    override fun wrap(dataKey: ByteArray): ByteArray {
        wrapCalls++
        if (failNextWrap) {
            failNextWrap = false
            throw PrivateRoomStorageException("device_key_unavailable")
        }
        val k = key ?: throw PrivateRoomStorageException("device_key_missing")
        val nonce = ByteArray(PrivateRoomCrypto.GCM_NONCE_BYTES).also { random.nextBytes(it) }
        // 随机数绝不重复（GCM 的硬性要求）；测试里也强制检查。
        check(nonces.add(nonce.joinToString(",") { it.toString() })) { "nonce reuse" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(PrivateRoomCrypto.GCM_TAG_BITS, nonce))
        cipher.updateAAD(PrivateRoomCrypto.AAD_DEVICE_WRAP.toByteArray(Charsets.UTF_8))
        return nonce + cipher.doFinal(dataKey)
    }

    override fun unwrap(wrapped: ByteArray): ByteArray {
        unwrapCalls++
        if (loseKeyOnNextUnwrap) {
            loseKeyOnNextUnwrap = false
            key = null
            existsFlag = false
        }
        val k = key ?: throw PrivateRoomStorageException("device_key_lost")
        if (wrapped.size < PrivateRoomCrypto.GCM_NONCE_BYTES + PrivateRoomCrypto.GCM_TAG_BYTES) {
            throw PrivateRoomStorageException("device_key_invalid")
        }
        val nonce = wrapped.copyOfRange(0, PrivateRoomCrypto.GCM_NONCE_BYTES)
        val ciphertext = wrapped.copyOfRange(PrivateRoomCrypto.GCM_NONCE_BYTES, wrapped.size)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(PrivateRoomCrypto.GCM_TAG_BITS, nonce))
            cipher.updateAAD(PrivateRoomCrypto.AAD_DEVICE_WRAP.toByteArray(Charsets.UTF_8))
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            throw PrivateRoomStorageException("device_key_invalid")
        }
    }

    override fun deleteKey() {
        key?.let { PrivateRoomFiles.zeroize(it) }
        key = null
        existsFlag = false
    }
}
