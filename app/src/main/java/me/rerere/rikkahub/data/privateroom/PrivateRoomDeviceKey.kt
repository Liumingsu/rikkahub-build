package me.rerere.rikkahub.data.privateroom

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 设备密钥提供者：把 32 字节数据密钥用 Android Keystore 里不可导出的 AES-256-GCM 密钥包裹。
 * 别名带版本号（[PrivateRoomCrypto.DEVICE_KEY_ALIAS]）；旧别名不自动删除，便于未来轮换时读旧密钥环。
 */
internal interface PrivateRoomDeviceKey {
    fun exists(): Boolean
    fun ensureCreated()
    /** 返回 `iv(12B) || ciphertext || tag(16B)`；不得把数据密钥写到 Keystore 之外的可导出位置。 */
    fun wrap(dataKey: ByteArray): ByteArray
    fun unwrap(wrapped: ByteArray): ByteArray
    fun deleteKey()
}

internal class AndroidKeystoreDeviceKey(
    context: Context,
    private val alias: String = PrivateRoomCrypto.DEVICE_KEY_ALIAS,
) : PrivateRoomDeviceKey {
    private val appContext = context.applicationContext

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun secretKey(): SecretKey? = try {
        keyStore().getKey(alias, null) as? SecretKey
    } catch (_: Exception) {
        null
    }

    override fun exists(): Boolean = try {
        keyStore().containsAlias(alias)
    } catch (_: Exception) {
        false
    }

    override fun ensureCreated() {
        if (exists()) return
        try {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            generator.init(spec)
            generator.generateKey()
        } catch (_: Exception) {
            throw PrivateRoomStorageException("device_key_create_failed")
        }
    }

    override fun wrap(dataKey: ByteArray): ByteArray {
        val key = secretKey() ?: throw PrivateRoomStorageException("device_key_lost")
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(PrivateRoomCrypto.AAD_DEVICE_WRAP.toByteArray(Charsets.UTF_8))
            val iv = cipher.iv
            if (iv == null || iv.size != PrivateRoomCrypto.GCM_NONCE_BYTES) throw PrivateRoomStorageException("device_wrap_failed")
            val wrapped = cipher.doFinal(dataKey)
            return iv + wrapped
        } catch (e: PrivateRoomStorageException) {
            throw e
        } catch (_: Exception) {
            throw PrivateRoomStorageException("device_wrap_failed")
        }
    }

    override fun unwrap(wrapped: ByteArray): ByteArray {
        val key = secretKey() ?: throw PrivateRoomStorageException("device_key_lost")
        if (wrapped.size < PrivateRoomCrypto.GCM_NONCE_BYTES + PrivateRoomCrypto.GCM_TAG_BYTES) {
            throw PrivateRoomStorageException("keyring_corrupt")
        }
        try {
            val iv = wrapped.copyOfRange(0, PrivateRoomCrypto.GCM_NONCE_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(PrivateRoomCrypto.GCM_TAG_BITS, iv))
            cipher.updateAAD(PrivateRoomCrypto.AAD_DEVICE_WRAP.toByteArray(Charsets.UTF_8))
            return cipher.doFinal(wrapped, PrivateRoomCrypto.GCM_NONCE_BYTES, wrapped.size - PrivateRoomCrypto.GCM_NONCE_BYTES)
        } catch (_: Exception) {
            // 区分“设备密钥丢了”与“密钥环被改坏”：只有 KeyStore 有别名但解开失败时才算损坏。
            throw PrivateRoomStorageException(if (exists()) "keyring_corrupt" else "device_key_lost")
        }
    }

    override fun deleteKey() {
        runCatching {
            val store = keyStore()
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
