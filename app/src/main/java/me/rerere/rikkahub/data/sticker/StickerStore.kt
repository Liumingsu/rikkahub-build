package me.rerere.rikkahub.data.sticker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * 本地表情库的磁盘部分。本地优先、零模型：
 *
 *   filesDir/stickers/index.json          —— 全部元数据（标签、名字、用量）
 *   filesDir/stickers/originals/<sha>.<ext> —— 原图（按内容 sha256 命名，天然去重）
 *   filesDir/stickers/thumbs/<sha>.thumb.png —— 256px 缩略图（失败则回退原图）
 *
 * 所有写盘都是「先写 .tmp 再 rename」，索引损坏时先另存坏档再回退空索引。
 * 纯文件存储，不往应用数据库加表，卸载/清数据即清空。
 */
object StickerStore {
    private const val MAX_IMPORT_BYTES = 20L * 1024 * 1024
    private const val THUMB_MAX_PX = 256
    private const val MAX_FOLDER_DEPTH = 4

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val mutex = Mutex()
    private val _index = MutableStateFlow(StickerIndex())
    @Volatile
    private var loaded = false

    fun state(): StateFlow<StickerIndex> = _index.asStateFlow()

    private fun root(context: Context): File = File(context.applicationContext.filesDir, "stickers")
    fun originalsDir(context: Context): File = File(root(context), "originals").apply { mkdirs() }
    fun thumbsDir(context: Context): File = File(root(context), "thumbs").apply { mkdirs() }
    private fun indexFile(context: Context): File = File(root(context), "index.json")
    private fun indexTmpFile(context: Context): File = File(root(context), "index.json.tmp")

    fun originalFile(context: Context, sticker: Sticker): File = File(originalsDir(context), sticker.fileName)

    /** 优先缩略图；缩略图不存在时回退原图，保证界面永远能显示。 */
    fun previewFile(context: Context, sticker: Sticker): File {
        val thumb = sticker.thumbFileName
        if (thumb != null) {
            val f = File(thumbsDir(context), thumb)
            if (f.exists()) return f
        }
        return originalFile(context, sticker)
    }

    suspend fun ensureLoaded(context: Context) {
        if (loaded) return
        mutex.withLock {
            if (loaded) return
            val read = withContext(Dispatchers.IO) { readIndex(context) }
            _index.value = read
            loaded = true
        }
    }

    private fun readIndex(context: Context): StickerIndex {
        val file = indexFile(context)
        if (!file.exists()) return StickerIndex()
        return try {
            json.decodeFromString(StickerIndex.serializer(), file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            // 索引损坏：先留一份坏档，再回退空索引，避免静默丢线索
            try {
                val bad = File(root(context), "index.corrupt-${System.currentTimeMillis()}.json")
                file.copyTo(bad, overwrite = true)
            } catch (_: Exception) {
            }
            StickerIndex()
        }
    }

    private fun writeIndex(context: Context, index: StickerIndex) {
        val dir = root(context)
        dir.mkdirs()
        val text = json.encodeToString(StickerIndex.serializer(), index)
        val tmp = indexTmpFile(context)
        tmp.writeText(text, Charsets.UTF_8)
        val target = indexFile(context)
        if (!tmp.renameTo(target)) {
            // rename 失败（极少数文件系统）才退回覆盖写，仍然先确保 tmp 完整
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
        if (!target.exists()) throw IOException("写入表情索引失败")
    }

    private suspend fun mutate(context: Context, block: (StickerIndex) -> StickerIndex): StickerIndex {
        ensureLoaded(context)
        return mutex.withLock {
            val next = block(_index.value)
            withContext(Dispatchers.IO) { writeIndex(context, next) }
            _index.value = next
            next
        }
    }

    // ---------- 导入 ----------

    suspend fun importUri(
        context: Context,
        uri: Uri,
        fallbackName: String? = null,
        tags: List<String> = emptyList(),
    ): StickerImportResult {
        ensureLoaded(context)
        val ctx = context.applicationContext
        val loaded = loadImage(ctx, uri)
            ?: return StickerImportResult.Failed("读不到这张图片（可能没有读取权限或不是图片）")
        if (loaded.bytes.isEmpty()) return StickerImportResult.Failed("图片是空的")
        val bounds = withContext(Dispatchers.IO) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(loaded.bytes, 0, loaded.bytes.size, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
        } ?: return StickerImportResult.Failed("这不是能识别的图片格式")
        val sha = sha256(loaded.bytes)
        return mutex.withLock {
            val current = _index.value
            current.stickers.firstOrNull { it.sha256 == sha }?.let {
                return@withLock StickerImportResult.Duplicate(it)
            }
            val fileName = "$sha.${extensionFor(loaded.mime)}"
            val hasThumb = withContext(Dispatchers.IO) {
                writeOriginal(ctx, fileName, loaded.bytes)
                writeThumb(ctx, sha, loaded.bytes)
            }
            val displayName = (fallbackName ?: loaded.displayName)
                .substringBeforeLast('.', fallbackName ?: loaded.displayName)
                .trim()
                .take(40)
                .ifEmpty { "表情" }
            val sticker = Sticker(
                id = sha,
                sha256 = sha,
                fileName = fileName,
                thumbFileName = if (hasThumb) "$sha.thumb.png" else null,
                name = displayName,
                tags = normalizeStickerTags(tags),
                width = bounds.first,
                height = bounds.second,
                mime = loaded.mime,
                sizeBytes = loaded.bytes.size.toLong(),
                createdAt = System.currentTimeMillis(),
            )
            val next = current.copy(stickers = current.stickers + sticker)
            withContext(Dispatchers.IO) { writeIndex(ctx, next) }
            _index.value = next
            StickerImportResult.Added(sticker)
        }
    }

    /** 一次选多张图：逐张导入，去重规则一致。 */
    suspend fun importUris(
        context: Context,
        uris: List<Uri>,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): List<StickerImportResult> {
        ensureLoaded(context)
        val results = mutableListOf<StickerImportResult>()
        uris.forEachIndexed { i, uri ->
            results.add(importUri(context, uri))
            onProgress?.invoke(i + 1, uris.size)
        }
        return results
    }

    /**
     * 导入整个文件夹（用系统文件夹选择器选的 Tree Uri 即可）。
     * 会递归最多 4 层，图片都收下；每张表情自动打上「所在文件夹名」作为标签。
     */
    suspend fun importFolder(
        context: Context,
        treeUri: Uri,
        onProgress: ((Int) -> Unit)? = null,
    ): List<StickerImportResult> {
        ensureLoaded(context)
        val ctx = context.applicationContext
        val resolver = ctx.contentResolver
        val results = mutableListOf<StickerImportResult>()
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Exception) {
            return listOf(StickerImportResult.Failed("选中的不是文件夹"))
        }

        suspend fun walk(docId: String, depth: Int, folderTag: String?) {
            if (depth > MAX_FOLDER_DEPTH) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val rows = withContext(Dispatchers.IO) {
                val list = mutableListOf<Triple<String, String, String>>()
                resolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    ),
                    null,
                    null,
                    null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val mime = c.getString(1) ?: ""
                        val name = c.getString(2) ?: ""
                        if (id != null) list.add(Triple(id, mime, name))
                    }
                }
                list
            }
            for ((id, mime, name) in rows) {
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walk(id, depth + 1, name.ifBlank { folderTag })
                } else if (mime.startsWith("image/")) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    results.add(importUri(ctx, docUri, fallbackName = name, tags = listOfNotNull(folderTag)))
                    onProgress?.invoke(results.size)
                }
            }
        }

        walk(rootDocId, 0, null)
        return results
    }

    // ---------- 管理 ----------

    suspend fun update(context: Context, updated: Sticker) {
        mutate(context) { idx ->
            idx.copy(stickers = idx.stickers.map { if (it.id == updated.id) updated else it })
        }
    }

    suspend fun delete(context: Context, ids: Set<String>) {
        if (ids.isEmpty()) return
        ensureLoaded(context)
        val ctx = context.applicationContext
        mutex.withLock {
            val current = _index.value
            val doomed = current.stickers.filter { it.id in ids }
            val remaining = current.stickers.filterNot { it.id in ids }
            withContext(Dispatchers.IO) {
                doomed.forEach { s ->
                    runCatching { originalFile(ctx, s).delete() }
                    s.thumbFileName?.let { runCatching { File(thumbsDir(ctx), it).delete() } }
                }
                writeIndex(ctx, current.copy(stickers = remaining))
            }
            _index.value = current.copy(stickers = remaining)
        }
    }

    suspend fun recordUse(context: Context, id: String) {
        mutate(context) { idx ->
            val now = System.currentTimeMillis()
            idx.copy(
                stickers = idx.stickers.map {
                    if (it.id == id) it.copy(useCount = it.useCount + 1, lastUsedAt = now) else it
                },
            )
        }
    }

    suspend fun readBytes(context: Context, sticker: Sticker): ByteArray? = withContext(Dispatchers.IO) {
        val f = originalFile(context, sticker)
        if (!f.exists()) null else runCatching { f.readBytes() }.getOrNull()
    }

    // ---------- 给发图工具挑图 ----------

    /**
     * 按关键词（匹配名字/标签/文件名）和标签挑一张表情。
     * 优先级：标签完全相等 > 名字完全相等 > 名字包含 > 标签包含；同一优先级里用得少的优先，
     * 再在并列里随机，避免每次都推同一张。
     */
    suspend fun pickSticker(
        context: Context,
        query: String?,
        tag: String?,
        excludeId: String? = null,
    ): Sticker? {
        ensureLoaded(context)
        val q = query?.trim().orEmpty()
        val t = tag?.trim().orEmpty()
        val candidates = _index.value.stickers.filter { s ->
            s.id != excludeId &&
                (t.isEmpty() || s.tags.any { it.equals(t, ignoreCase = true) }) &&
                (q.isEmpty() || s.matchesQuery(q))
        }
        if (candidates.isEmpty()) return null
        val ql = q.lowercase()
        val scored = candidates.map { s ->
            val score = when {
                q.isNotEmpty() && s.tags.any { it.equals(q, ignoreCase = true) } -> 0
                q.isNotEmpty() && s.name.equals(q, ignoreCase = true) -> 1
                q.isNotEmpty() && s.name.lowercase().contains(ql) -> 2
                q.isNotEmpty() && s.tags.any { it.lowercase().contains(ql) } -> 3
                else -> 4
            }
            s to score
        }
        val best = scored.minOf { it.second }
        val pool = scored.filter { it.second == best }.map { it.first }
        val minUse = pool.minOf { it.useCount }
        return pool.filter { it.useCount == minUse }.random()
    }

    // ---------- 内部 ----------

    private data class LoadedImage(val bytes: ByteArray, val mime: String, val displayName: String)

    private suspend fun loadImage(context: Context, uri: Uri): LoadedImage? = withContext(Dispatchers.IO) {
        try {
            val mime = context.contentResolver.getType(uri)?.takeIf { it.isNotBlank() }
                ?: guessMimeFromName(uri.lastPathSegment)
            if (!mime.startsWith("image/")) return@withContext null
            val bytes = context.contentResolver.openInputStream(uri)?.use { readLimited(it) }
                ?: return@withContext null
            val name = queryDisplayName(context, uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: "表情"
            LoadedImage(bytes, mime, name)
        } catch (e: Exception) {
            null
        }
    }

    private fun readLimited(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_IMPORT_BYTES) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) c.getString(idx) else null
                    } else {
                        null
                    }
                }
        } catch (e: Exception) {
            null
        }
    }

    private fun writeOriginal(context: Context, fileName: String, bytes: ByteArray) {
        val dir = originalsDir(context)
        val target = File(dir, fileName)
        if (target.exists() && target.length() == bytes.size.toLong()) return
        val tmp = File(dir, "$fileName.tmp")
        tmp.outputStream().use { it.write(bytes) }
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun writeThumb(context: Context, sha: String, bytes: ByteArray): Boolean {
        val bitmap = try {
            makeThumb(bytes, THUMB_MAX_PX)
        } catch (e: Exception) {
            null
        } ?: return false
        val dir = thumbsDir(context)
        val name = "$sha.thumb.png"
        val out = File(dir, "$name.tmp")
        return try {
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val target = File(dir, name)
            if (!out.renameTo(target)) {
                target.delete()
                if (!out.renameTo(target)) {
                    out.copyTo(target, overwrite = true)
                    out.delete()
                }
            }
            target.exists()
        } catch (e: Exception) {
            false
        } finally {
            bitmap.recycle()
        }
    }

    private fun makeThumb(bytes: ByteArray, maxPx: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > maxPx * 2 || opts.outHeight / sample > maxPx * 2) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= maxPx) return decoded
        val scale = maxPx.toFloat() / longest.toFloat()
        val w = (decoded.width * scale).toInt().coerceAtLeast(1)
        val h = (decoded.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, w, h, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun guessMimeFromName(name: String?): String {
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return when (ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            else -> "application/octet-stream"
        }
    }

    private fun extensionFor(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/bmp" -> "bmp"
        else -> "img"
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
