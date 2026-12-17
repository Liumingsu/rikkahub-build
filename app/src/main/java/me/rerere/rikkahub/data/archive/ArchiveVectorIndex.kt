package me.rerere.rikkahub.data.archive

import android.content.Context
import android.net.Uri
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.sqrt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 往昔的向量索引。
 *
 * 文件格式（PC 端生成）：
 *   magic  "ELWV1\0\0\0"
 *   int32  dim
 *   int32  count
 *   每条：20B sha1(正文) + float32 scale + float32 norm + dim × int8
 *
 * 查询向量从服务器换（手机不拿 embedding key），换完在本地算余弦。
 */
object ArchiveVectorIndex {

    private const val MAGIC = "ELWV1"

    /** 选过的向量文件在 filesDir 里另存一份，重启后还能自动载入。 */
    private const val PERSIST_DIR = "archive"
    private const val PERSIST_NAME = "archive-vectors.bin"

    private class Entry(
        val scale: Float,
        val norm: Float,
        val vector: ByteArray,
    )

    @Volatile
    private var dim: Int = 0

    @Volatile
    private var index: Map<String, Entry>? = null

    val isReady: Boolean get() = index != null

    val count: Int get() = index?.size ?: 0

    /** 正文指纹，跟 PC 端算法一致：sha1(正文 UTF-8) 的十六进制。 */
    fun hashOf(text: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val d = md.digest(text.trim().toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(d.size * 2)
        d.forEach { b -> sb.append(String.format("%02x", b)) }
        return sb.toString()
    }

    fun clear() {
        index = null
        dim = 0
    }

    /** 从选中的文件读索引（17MB 左右，读一次），并另存到 filesDir 供重启后自动载入。 */
    @Synchronized
    fun load(context: Context, uri: Uri): Int {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return 0
        val n = loadFromBytes(bytes)
        if (n > 0) {
            // 另存失败不影响本次使用，只是重启后不能自动载入
            runCatching { writePersisted(context, bytes) }
        }
        return n
    }

    fun loadFromFile(file: File): Int = loadFromBytes(file.readBytes())

    /**
     * 重启后首次使用时调用：内存里没有索引就从 filesDir 的存档载入。
     * 返回当前可用条数；没有存档或存档损坏时返回 0（不抛异常）。
     */
    @Synchronized
    fun ensureLoaded(context: Context): Int {
        index?.let { return it.size }
        val f = runCatching { persistedFile(context) }.getOrNull() ?: return 0
        if (!f.exists() || f.length() < 16L) return 0
        return runCatching { loadFromFile(f) }.getOrElse {
            clear()
            0
        }
    }

    private fun persistedFile(context: Context): File {
        val dir = File(context.applicationContext.filesDir, PERSIST_DIR).apply { mkdirs() }
        return File(dir, PERSIST_NAME)
    }

    private fun writePersisted(context: Context, bytes: ByteArray) {
        val target = persistedFile(context)
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun loadFromBytes(bytes: ByteArray): Int {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(8)
        buf.get(magic)
        require(String(magic, 0, 5) == MAGIC) { "不是往昔向量文件" }
        val d = buf.int
        val n = buf.int
        require(d in 64..8192 && n >= 0) { "文件头不对" }

        val recSize = 20 + 4 + 4 + d
        require(bytes.size >= 16 + n * recSize) { "文件长度不够" }

        val map = HashMap<String, Entry>(n * 2)
        val hashBytes = ByteArray(20)
        for (i in 0 until n) {
            buf.get(hashBytes)
            val scala = buf.float
            val norm = buf.float
            val vec = ByteArray(d)
            buf.get(vec)
            val sb = StringBuilder(40)
            hashBytes.forEach { b -> sb.append(String.format("%02x", b)) }
            map[sb.toString()] = Entry(scala, norm, vec)
        }
        dim = d
        index = map
        return n
    }

    /** 查询向量取回来之后，返回 [[正文指纹, 相似度], ...] 按相似度降序。 */
    fun search(query: FloatArray, limit: Int = 30): List<Pair<String, Float>> {
        val idx = index ?: return emptyList()
        if (query.size != dim) return emptyList()

        var qNorm = 0.0
        query.forEach { qNorm += it.toDouble() * it }
        qNorm = sqrt(qNorm)
        if (qNorm == 0.0) return emptyList()

        val scored = ArrayList<Pair<String, Float>>(idx.size)
        idx.forEach { (hash, e) ->
            val v = e.vector
            var dot = 0.0
            var i = 0
            while (i < dim) {
                dot += query[i] * (v[i].toInt() * e.scale)
                i++
            }
            val sim = (dot / (qNorm * e.norm)).toFloat()
            scored.add(hash to sim)
        }
        scored.sortByDescending { it.second }
        return scored.take(limit)
    }

    /**
     * 向服务器要查询向量。
     * 地址形如 https://sc-mem.liumingsu.com/rest/embed
     */
    fun embedQuery(baseUrl: String, token: String, text: String): FloatArray? {
        val url = baseUrl.trim().trimEnd('/') + "?q=" + android.net.Uri.encode(text)
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("Authorization", "Bearer $token")
        }
        return try {
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = Json.parseToJsonElement(body).jsonObject["v"]?.jsonArray ?: return null
            FloatArray(arr.size) { i -> arr[i].jsonPrimitive.content.toFloat() }
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
