package me.rerere.rikkahub.data.privateroom

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal class PrivateRoomStorageException(val code: String) : Exception(code)

/** 文件级原语（纯 JVM，可单测）：原子替换、限长读取、密钥环格式。不接触 Android API。 */
internal object PrivateRoomFiles {
    const val KEYRING_MAGIC = "ELKR"
    const val KEYRING_FORMAT_VERSION = 1
    const val MAX_KEYRING_BYTES = 4 * 1024
    const val MAX_VAULT_BYTES = 32 * 1024 * 1024
    const val MAX_SECURITY_BYTES = 64 * 1024
    const val MAX_LEGACY_BYTES = 8 * 1024 * 1024

    private const val HEADER = 4 + 4 // magic + int version

    /**
     * 先写同目录 `.tmp` 并 fsync，再原子替换目标。
     * 目标已存在且原子移动失败时退化为 REPLACE_EXISTING（仍是整文件替换，不出现半截 JSON）。
     */
    fun atomicWrite(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw PrivateRoomStorageException("no_parent_dir")
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) throw PrivateRoomStorageException("mkdir_failed")
        val tmp = File(parent, target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            val src = tmp.toPath()
            val dst = target.toPath()
            try {
                Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: IOException) {
            runCatching { tmp.delete() }
            throw PrivateRoomStorageException("write_failed")
        }
        if (!target.exists() || target.length() != bytes.size.toLong()) {
            runCatching { tmp.delete() }
            throw PrivateRoomStorageException("write_verify_failed")
        }
    }

    /** 不存在返回 null；超限或 IO 失败抛 [PrivateRoomStorageException]。 */
    fun readBounded(file: File, maxBytes: Int): ByteArray? {
        if (!file.exists()) return null
        if (!file.isFile) throw PrivateRoomStorageException("not_a_file")
        if (file.length() > maxBytes.toLong()) throw PrivateRoomStorageException("blob_too_large")
        val bytes = try {
            file.readBytes()
        } catch (_: IOException) {
            throw PrivateRoomStorageException("read_failed")
        }
        if (bytes.size > maxBytes) throw PrivateRoomStorageException("blob_too_large")
        return bytes
    }

    fun sha256Hex(bytes: ByteArray): String = PrivateRoomCrypto.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** `"ELKR" + version(4B BE) + nonce(12B) + wrapped(ct||tag)`（设备密钥包裹的 32 字节数据密钥）。 */
    fun encodeKeyring(nonce: ByteArray, wrapped: ByteArray): ByteArray {
        require(nonce.size == PrivateRoomCrypto.GCM_NONCE_BYTES) { "bad nonce" }
        require(wrapped.size >= PrivateRoomCrypto.GCM_TAG_BYTES) { "bad wrapped key" }
        val out = ByteArray(HEADER + nonce.size + wrapped.size)
        KEYRING_MAGIC.toByteArray(Charsets.UTF_8).copyInto(out, 0)
        out[4] = (KEYRING_FORMAT_VERSION ushr 24).toByte()
        out[5] = (KEYRING_FORMAT_VERSION ushr 16).toByte()
        out[6] = (KEYRING_FORMAT_VERSION ushr 8).toByte()
        out[7] = KEYRING_FORMAT_VERSION.toByte()
        nonce.copyInto(out, HEADER)
        wrapped.copyInto(out, HEADER + nonce.size)
        return out
    }

    /** 返回 `nonce to wrapped`；格式不对抛 [PrivateRoomStorageException]。 */
    fun decodeKeyring(blob: ByteArray): Pair<ByteArray, ByteArray> {
        if (blob.size < HEADER + PrivateRoomCrypto.GCM_NONCE_BYTES + PrivateRoomCrypto.GCM_TAG_BYTES) {
            throw PrivateRoomStorageException("keyring_corrupt")
        }
        val magic = String(blob, 0, 4, Charsets.UTF_8)
        if (magic != KEYRING_MAGIC) throw PrivateRoomStorageException("keyring_corrupt")
        val version = ((blob[4].toInt() and 0xFF) shl 24) or ((blob[5].toInt() and 0xFF) shl 16) or
            ((blob[6].toInt() and 0xFF) shl 8) or (blob[7].toInt() and 0xFF)
        if (version != KEYRING_FORMAT_VERSION) throw PrivateRoomStorageException("keyring_version_unsupported")
        val nonce = blob.copyOfRange(HEADER, HEADER + PrivateRoomCrypto.GCM_NONCE_BYTES)
        val wrapped = blob.copyOfRange(HEADER + PrivateRoomCrypto.GCM_NONCE_BYTES, blob.size)
        return nonce to wrapped
    }

    fun zeroize(vararg arrays: ByteArray?) {
        for (array in arrays) {
            array?.fill(0)
        }
    }

    /**
     * 旧版明文存档在 `filesDir/privateroom/state.json`，而普通备份导出与 Android 自动备份会包含
     * `filesDir`；首次触碰私密室时把它搬进 `noBackupFilesDir/privateroom/legacy-state.json`。
     * - [adopted] 已存在：以它为准（说明此前已搬过），不再碰原路径；
     * - 先尝试同卷 rename（原子）；失败则按字节复制 + fsync + 长度核对，确认新副本落稳后才删除旧明文；
     * - 任一步失败都保留/回退到原路径，避免丢数据。
     * @return 仓库应读取的旧明文路径（搬移成功为 [adopted]，否则为 [original]）。
     */
    fun adoptLegacy(
        original: File,
        adopted: File,
        move: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
    ): File {
        if (adopted.isFile) return adopted
        if (!original.exists()) return original
        val parent = adopted.parentFile ?: return original
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) return original
        var moved = runCatching { move(original, adopted) }.getOrDefault(false) && adopted.exists()
        if (moved && original.exists()) {
            moved = runCatching { original.delete() }.getOrDefault(false) || !original.exists()
        }
        if (!moved) {
            val copied = runCatching {
                original.inputStream().use { input ->
                    FileOutputStream(adopted).use { out ->
                        input.copyTo(out)
                        out.flush()
                        out.fd.sync()
                    }
                }
                adopted.length() == original.length() && original.delete()
            }.getOrDefault(false)
            if (!copied) {
                runCatching { adopted.delete() }
                return original
            }
        }
        runCatching { original.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete() }
        return adopted
    }
}
