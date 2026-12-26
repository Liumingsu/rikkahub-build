package me.rerere.rikkahub.data.gallery

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity

/**
 * 相册里「从手机添加」的一张图片（元数据）。
 *
 * 图片本体存在 filesDir/gallery_imported/ 下，元数据统一写在同目录的 index.json；
 * 不进 managed_files 表、不进聊天，也不在 FilesRepository.listImages() 的结果里。
 */
@Serializable
data class ImportedGalleryImage(
    /** gallery_imported/ 里的文件名 */
    val fileName: String,
    /** 展示给她的名字，默认取导入时的文件名 */
    val displayName: String,
    val mimeType: String = "image/jpeg",
    val sizeBytes: Long = 0L,
    val createdAt: Long = 0L,
)

@Serializable
data class GalleryImportIndex(
    val version: Int = 1,
    val images: List<ImportedGalleryImage> = emptyList(),
)

/** 一次导入的结果：新增 / 失败。 */
sealed interface GalleryImportResult {
    data class Added(val image: ImportedGalleryImage) : GalleryImportResult
    data class Failed(val reason: String) : GalleryImportResult
}

/**
 * 相册页的「从手机添加」存储。
 *
 *   filesDir/gallery_imported/index.json —— 导入图列表
 *   filesDir/gallery_imported/<name>     —— 图片本体（重名时自动加 " (1)" 后缀）
 *
 * 所有写盘都是「先写 .tmp 再 rename」，索引损坏时先另存坏档再回退空索引。
 * 与聊天附件（FilesRepository / managed_files）完全分开，避免导入图跑进聊天图片查询。
 */
object GalleryImport {
    const val FOLDER = "gallery_imported"
    private const val INDEX_NAME = "index.json"
    private const val MAX_NAME_LENGTH = 80

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val mutex = Mutex()
    private val _index = MutableStateFlow(GalleryImportIndex())

    @Volatile
    private var loaded = false

    fun state(): StateFlow<GalleryImportIndex> = _index.asStateFlow()

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, FOLDER).apply { mkdirs() }

    private fun indexFile(context: Context): File = File(dir(context), INDEX_NAME)

    fun fileFor(context: Context, image: ImportedGalleryImage): File =
        File(dir(context), image.fileName)

    suspend fun ensureLoaded(context: Context) {
        if (loaded) return
        mutex.withLock {
            if (loaded) return
            val read = withContext(Dispatchers.IO) { readIndex(context) }
            _index.value = read
            loaded = true
        }
    }

    /**
     * 把导入索引转成相册页能用的条目（和聊天图片同一个类型，方便列表合并）。
     * id 用负数，和数据库自增的聊天图片 id 天然不冲突；文件已不在的条目会被跳过。
     */
    fun asGalleryEntities(
        context: Context,
        index: GalleryImportIndex = _index.value,
    ): List<ManagedFileEntity> {
        val folderDir = dir(context)
        return index.images.mapIndexedNotNull { position, image ->
            val file = File(folderDir, image.fileName)
            if (!file.isFile) return@mapIndexedNotNull null
            ManagedFileEntity(
                id = -(position.toLong() + 1L),
                folder = FOLDER,
                relativePath = "$FOLDER/${image.fileName}",
                displayName = image.displayName,
                mimeType = image.mimeType,
                sizeBytes = image.sizeBytes,
                createdAt = image.createdAt,
                updatedAt = image.createdAt,
            )
        }
    }

    private fun readIndex(context: Context): GalleryImportIndex {
        val file = indexFile(context)
        if (!file.exists()) return GalleryImportIndex()
        return try {
            json.decodeFromString(GalleryImportIndex.serializer(), file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            // 索引损坏：先留一份坏档，再回退空索引，避免静默丢线索
            try {
                val bad = File(dir(context), "index.corrupt-${System.currentTimeMillis()}.json")
                file.copyTo(bad, overwrite = true)
            } catch (_: Exception) {
            }
            GalleryImportIndex()
        }
    }

    private fun writeIndex(context: Context, index: GalleryImportIndex) {
        val root = dir(context)
        root.mkdirs()
        val text = json.encodeToString(GalleryImportIndex.serializer(), index)
        val tmp = File(root, "$INDEX_NAME.tmp")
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
        if (!target.exists()) throw IOException("写入相册索引失败")
    }

    /**
     * 把系统选图器返回的 Uri 复制到 gallery_imported/ 并登记到索引。
     * 文件名重名时自动加 " (1)"、" (2)"…，不会覆盖已存在的图。
     */
    suspend fun importUri(context: Context, uri: Uri): GalleryImportResult {
        ensureLoaded(context)
        val ctx = context.applicationContext
        val rawName = queryDisplayName(ctx, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "图片.jpg"
        val mime = ctx.contentResolver.getType(uri)?.takeIf { it.isNotBlank() }
            ?: guessMimeFromName(rawName)
        if (!mime.lowercase().startsWith("image/")) {
            return GalleryImportResult.Failed("只能从手机选图片")
        }
        return mutex.withLock {
            val targetDir = dir(ctx)
            val safeName = sanitizeName(rawName, mime)
            val fileName = uniqueFileName(targetDir, safeName)
            val target = File(targetDir, fileName)
            val tmp = File(targetDir, "$fileName.tmp")
            val sizeBytes = withContext(Dispatchers.IO) {
                runCatching {
                    val input = ctx.contentResolver.openInputStream(uri)
                        ?: error("读不到这张图片（可能没有读取权限）")
                    input.use { source ->
                        tmp.outputStream().use { out -> source.copyTo(out) }
                    }
                    val bytes = tmp.length()
                    if (bytes <= 0L) error("图片是空的")
                    if (!tmp.renameTo(target)) {
                        target.delete()
                        if (!tmp.renameTo(target)) {
                            tmp.copyTo(target, overwrite = true)
                            tmp.delete()
                        }
                    }
                    if (!target.isFile) error("保存图片失败")
                    bytes
                }
            }.getOrElse { e ->
                runCatching { tmp.delete() }
                return@withLock GalleryImportResult.Failed(e.message ?: "读取图片失败")
            }
            val now = System.currentTimeMillis()
            val image = ImportedGalleryImage(
                fileName = fileName,
                displayName = rawName.take(120).ifBlank { fileName },
                mimeType = mime,
                sizeBytes = sizeBytes,
                createdAt = now,
            )
            val next = _index.value.copy(images = _index.value.images + image)
            try {
                withContext(Dispatchers.IO) { writeIndex(ctx, next) }
            } catch (e: Exception) {
                runCatching { target.delete() }
                return@withLock GalleryImportResult.Failed("保存索引失败：${e.message ?: "未知错误"}")
            }
            _index.value = next
            GalleryImportResult.Added(image)
        }
    }

    // ---------- 内部 ----------

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) cursor.getString(index) else null
                    } else {
                        null
                    }
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeName(displayName: String, mime: String): String {
        val raw = displayName.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = buildString {
            raw.forEach { ch ->
                if (!ch.isISOControl() && ch !in "<>:\"|?*") append(ch)
            }
        }.trim().trimStart('.')
        val extFromMime = extensionFor(mime)
        if (cleaned.isEmpty()) return "图片.$extFromMime"
        val ext = cleaned.substringAfterLast('.', "")
        val hasExt = ext.isNotBlank() && cleaned.contains('.')
        val name = if (hasExt) cleaned else "$cleaned.$extFromMime"
        val stem = name.substringBeforeLast('.')
        val finalExt = name.substringAfterLast('.', "")
        if (finalExt.isEmpty()) return "${name.take(MAX_NAME_LENGTH)}"
        val maxStem = (MAX_NAME_LENGTH - finalExt.length - 1).coerceAtLeast(1)
        return "${stem.take(maxStem).ifEmpty { "图片" }}.$finalExt"
    }

    private fun uniqueFileName(dir: File, name: String): String {
        if (!File(dir, name).exists()) return name
        val ext = name.substringAfterLast('.', "")
        val stem = if (ext.isNotEmpty()) name.substringBeforeLast('.') else name
        val suffix = if (ext.isNotEmpty()) ".$ext" else ""
        var i = 1
        while (true) {
            val candidate = "$stem ($i)$suffix"
            if (!File(dir, candidate).exists()) return candidate
            i += 1
        }
    }

    private fun guessMimeFromName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "heic" -> "image/heic"
            "avif" -> "image/avif"
            else -> "application/octet-stream"
        }
    }

    private fun extensionFor(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/bmp" -> "bmp"
        "image/heic" -> "heic"
        "image/avif" -> "avif"
        else -> "jpg"
    }
}
