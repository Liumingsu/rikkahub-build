package me.rerere.rikkahub.data.story

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import java.io.File

/**
 * 剧本包与资源的本地缓存（云端取一次后落盘）。
 *
 * 目录：filesDir/story/books/<bookId>/book.json 与同目录下的 assets/... 原样缓存。
 */
object StoryCloud {
    fun bookDir(context: Context, bookId: String): File =
        File(File(context.filesDir, "story/books"), bookId)

    fun bookFile(context: Context, bookId: String): File =
        File(bookDir(context, bookId), "book.json")

    /** 读取剧本包：本地有缓存先读本地；没有或解析失败再从云端取并落盘。 */
    suspend fun loadBook(context: Context, bookId: String, force: Boolean = false): StoryBook =
        withContext(Dispatchers.IO) {
            val file = bookFile(context, bookId)
            if (!force && file.isFile && file.length() > 64L) {
                runCatching { StoryBookLoader.loadBookFile(file) }.getOrNull()?.let { return@withContext it }
            }
            val raw = MemoryCloudClient.storyBookRaw(bookId)
            val book = StoryJson.decodeFromString(StoryBook.serializer(), raw)
            file.parentFile?.mkdirs()
            file.writeText(raw, Charsets.UTF_8)
            book
        }

    private fun safeRelPath(path: String): String? {
        val p = path.replace('\\', '/').trim().trimStart('/')
        if (p.isEmpty() || !p.startsWith("assets/") || p.contains("..")) return null
        return p
    }

    private fun localAsset(context: Context, bookId: String, rel: String): File? {
        val safe = safeRelPath(rel) ?: return null
        val base = bookDir(context, bookId).canonicalFile
        val target = File(base, safe).canonicalFile
        return if (target.path.startsWith(base.path + File.separator)) target else null
    }

    /** 取一张资源图（先查本地缓存，没有就从云端取并落盘）；失败返回 null。 */
    suspend fun assetBytes(context: Context, bookId: String, path: String): ByteArray? =
        withContext(Dispatchers.IO) {
            val local = localAsset(context, bookId, path) ?: return@withContext null
            if (local.isFile && local.length() > 0L) {
                return@withContext runCatching { local.readBytes() }.getOrNull()
            }
            runCatching {
                val bytes = MemoryCloudClient.storyAsset(bookId, path)
                local.parentFile?.mkdirs()
                local.writeBytes(bytes)
                bytes
            }.getOrNull()
        }

    /** 解码成位图，按宽度做 2 的幂降采样，避免手册多页图片吃内存。 */
    suspend fun loadBitmap(
        context: Context,
        bookId: String,
        path: String,
        maxWidth: Int = 960,
    ): ImageBitmap? = withContext(Dispatchers.IO) {
        val bytes = assetBytes(context, bookId, path) ?: return@withContext null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth > 0 && bounds.outWidth / sample > maxWidth * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        }.getOrNull()
    }
}
