package me.rerere.rikkahub.data.mediagen

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** 从相册/文件选择器读进来的一张参考图（最多 20MB）。 */
class PickedImage(
    val bytes: ByteArray,
    val extension: String,
)

data class ReferenceSlot(
    val name: String,
    /** 文件名（不含目录），按名称排序即生成时参考图的顺序。 */
    val files: List<String>,
    val updatedAt: Long,
    val totalBytes: Long,
) {
    val isEmpty: Boolean get() = files.isEmpty()
}

/**
 * 参考图槽位存储：**只存应用私有目录** `<filesDir>/reference_images/<槽位名>/`。
 *
 * 安全约束（纯 JVM 可测）：
 * - 槽位名只允许 1–24 个中英文/数字/下划线/连字符/空格，拒绝 `/`、`\`、`..`、控制字符等；
 * - 任何按名字拼出的目录都必须落在 canonical 的 reference_images 根目录内；
 * - 读取任务快照时，相对路径必须落在 canonical 的 filesDir 内，拒绝 `..` 与绝对路径越界；
 * - 单张 ≤ 20MB，单槽位 ≤ 8 张，最多 24 个槽位；只接受真实图片字节（PNG/JPEG/WebP/GIF）。
 */
class ReferenceSlotStore(
    private val filesDir: File,
    private val root: File = File(filesDir, ROOT_DIR),
) {
    private val mutex = Mutex()

    val rootDir: File get() = root

    fun validateSlotName(name: String): String? {
        if (name.isBlank()) return "槽位名不能为空"
        if (name != name.trim()) return "槽位名首尾不能有空格"
        if (name.length > MAX_NAME_LENGTH) return "槽位名最长 $MAX_NAME_LENGTH 个字符"
        if (!SLOT_NAME_REGEX.matches(name)) {
            return "槽位名「$name」不合法：只能包含中文、字母、数字、下划线、连字符和中间的空格（1–$MAX_NAME_LENGTH 个字符）"
        }
        if (name == "." || name == "..") return "槽位名不能是 . 或 .."
        return null
    }

    /** 槽位目录；名字不合法或解析后不在根目录内时抛 [IllegalArgumentException]。 */
    fun slotDir(name: String): File {
        validateSlotName(name)?.let { throw IllegalArgumentException(it) }
        val rootCanonical = root.canonicalFile
        val dir = File(rootCanonical, name)
        val canonical = dir.canonicalFile
        require(isInside(rootCanonical, canonical)) { "槽位路径越界：$name" }
        return canonical
    }

    suspend fun list(): List<ReferenceSlot> = mutex.withLock { listLocked() }

    suspend fun get(name: String): ReferenceSlot? = mutex.withLock {
        validateSlotName(name) ?: return@withLock null
        listLocked().firstOrNull { it.name == name }
    }

    /**
     * 写入槽位。[append] 为 false（默认）时覆盖整个槽位；为 true 时追加（仍受单槽位张数上限约束）。
     * 写入前逐张校验图片字节与大小；任何一张不合法则整批拒绝、不落盘。
     */
    suspend fun set(name: String, images: List<PickedImage>, append: Boolean = false): ReferenceSlot = mutex.withLock {
        validateSlotName(name)?.let { throw IllegalArgumentException(it) }
        require(images.isNotEmpty()) { "请至少提供 1 张图片" }
        images.forEachIndexed { index, image ->
            require(image.bytes.isNotEmpty()) { "第 ${index + 1} 张图片是空文件" }
            require(image.bytes.size <= MAX_FILE_BYTES) {
                "第 ${index + 1} 张图片超过 ${MAX_FILE_BYTES / 1024 / 1024}MB 上限"
            }
            require(detectImageExtension(image.bytes) != null) { "第 ${index + 1} 个文件不是可识别的图片（仅支持 PNG/JPEG/WebP/GIF）" }
        }
        val existing = listLocked()
        val dir = slotDir(name)
        val existingFiles = if (append && dir.isDirectory) dir.listFiles()?.filter { it.isFile && it.name.startsWith(FILE_PREFIX) }?.sortedBy { it.name }.orEmpty() else emptyList()
        require(existingFiles.size + images.size <= MAX_FILES_PER_SLOT) {
            "槽位「$name」最多放 $MAX_FILES_PER_SLOT 张图片（现在有 ${existingFiles.size} 张，又要加 ${images.size} 张）"
        }
        require(append || existing.any { it.name == name } || existing.size < MAX_SLOTS) {
            "槽位数量已达上限（$MAX_SLOTS 个），请先清空不用的槽位"
        }
        root.mkdirs()
        if (!append && dir.exists()) dir.listFiles()?.forEach { it.delete() }
        dir.mkdirs()
        val base = System.currentTimeMillis()
        var order = existingFiles.size
        val written = ArrayList<File>(images.size)
        try {
            images.forEach { image ->
                val ext = detectImageExtension(image.bytes) ?: "png"
                order += 1
                val target = File(dir, "$FILE_PREFIX%03d-%d.%s".format(order, base, ext))
                require(isInside(dir.canonicalFile, target.canonicalFile)) { "参考图写入路径越界" }
                target.writeBytes(image.bytes)
                written += target
            }
        } catch (e: Exception) {
            // 半途失败时只回滚本次写入的文件：追加模式保留原有图片，覆盖模式回到空槽位
            written.forEach { it.delete() }
            if (!append && dir.exists()) dir.listFiles()?.forEach { it.delete() }
            throw e
        }
        listLocked().firstOrNull { it.name == name }
            ?: ReferenceSlot(name = name, files = emptyList(), updatedAt = base, totalBytes = 0)
    }

    /** 清空一个槽位并删除目录；返回删除的图片数。 */
    suspend fun clear(name: String): Int = mutex.withLock {
        validateSlotName(name)?.let { throw IllegalArgumentException(it) }
        val dir = slotDir(name)
        val files = dir.listFiles()?.filter { it.isFile }.orEmpty()
        val count = files.count { it.name.startsWith(FILE_PREFIX) }
        dir.deleteRecursively()
        count
    }

    /** 清空全部槽位；返回删除的图片数。 */
    suspend fun clearAll(): Int = mutex.withLock {
        val dirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        val count = dirs.sumOf { dir -> dir.listFiles()?.count { it.isFile && it.name.startsWith(FILE_PREFIX) } ?: 0 }
        dirs.forEach { it.deleteRecursively() }
        count
    }

    /** 解析槽位里的图片为绝对文件（按文件名排序）；槽位不存在/为空返回空列表。 */
    suspend fun resolve(name: String): List<File> = mutex.withLock {
        validateSlotName(name) ?: return@withLock emptyList()
        val dir = slotDir(name)
        if (!dir.isDirectory) return@withLock emptyList()
        dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(FILE_PREFIX) }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    /**
     * 把槽位名解析并快照成任务素材（相对 filesDir 的路径）。
     * 任何槽位不存在/为空都会返回明确错误；首帧/尾帧槽位必须恰好 1 张图。
     */
    suspend fun snapshot(references: List<String>, firstFrame: String?, lastFrame: String?): SlotSnapshotResult {
        val assets = ArrayList<WorkshopAsset>()
        val distinctRefs = references.map(String::trim).filter(String::isNotEmpty).distinct()
        for (name in distinctRefs) {
            validateSlotName(name)?.let { return SlotSnapshotResult.Rejected(E_CODE_BAD_SLOT, "参考图槽位名不合法：$it") }
            val resolved = resolve(name)
            if (resolved.isEmpty()) {
                return SlotSnapshotResult.Rejected(
                    E_CODE_SLOT_EMPTY,
                    "参考图槽位「$name」不存在或为空。请先在「图像创作工坊 → 参考图槽位」里设置它，或去掉这个槽位。",
                )
            }
            resolved.forEach { file -> assets += WorkshopAsset(path = toRelative(file), role = me.rerere.mediagen.model.ImageRole.REFERENCE) }
        }
        for ((slot, role, label) in listOf(Triple(firstFrame, me.rerere.mediagen.model.ImageRole.FIRST_FRAME, "首帧"), Triple(lastFrame, me.rerere.mediagen.model.ImageRole.LAST_FRAME, "尾帧"))) {
            val name = slot?.trim()?.takeIf(String::isNotEmpty) ?: continue
            validateSlotName(name)?.let { return SlotSnapshotResult.Rejected(E_CODE_BAD_SLOT, "参考图槽位名不合法：$it") }
            val resolved = resolve(name)
            if (resolved.isEmpty()) {
                return SlotSnapshotResult.Rejected(
                    E_CODE_SLOT_EMPTY,
                    "$label 槽位「$name」不存在或为空。请先在「图像创作工坊 → 参考图槽位」里设置它，或去掉这个槽位。",
                )
            }
            if (resolved.size != 1) {
                return SlotSnapshotResult.Rejected(
                    E_CODE_SLOT_AMBIGUOUS,
                    "$label 槽位「$name」必须恰好放 1 张图片（现在有 ${resolved.size} 张），请清空后只放 1 张。",
                )
            }
            assets += WorkshopAsset(path = toRelative(resolved.first()), role = role)
        }
        if (assets.size > MAX_TOTAL_ASSETS) {
            return SlotSnapshotResult.Rejected(
                E_CODE_TOO_MANY,
                "一次请求最多带 $MAX_TOTAL_ASSETS 张参考图（现在 ${assets.size} 张），请减少参考图槽位或图片数量。",
            )
        }
        return SlotSnapshotResult.Ok(assets)
    }

    /** 校验并返回 filesDir 内的真实文件；越界（`..`、绝对路径、符号链接逃逸）抛 [IllegalArgumentException]。 */
    fun resolvePrivateFile(relativePath: String): File {
        val rootCanonical = filesDir.canonicalFile
        val raw = relativePath.trim()
        require(raw.isNotEmpty()) { "文件路径不能为空" }
        require(!File(raw).isAbsolute) { "只能使用应用私有目录内的相对路径" }
        require(!raw.contains("..")) { "文件路径不允许包含 .." }
        val file = File(rootCanonical, raw).canonicalFile
        require(isInside(rootCanonical, file)) { "文件路径越界：$raw" }
        return file
    }

    fun toRelative(file: File): String {
        val rootCanonical = filesDir.canonicalFile
        val canonical = file.canonicalFile
        require(isInside(rootCanonical, canonical)) { "文件不在应用私有目录内：$file" }
        return canonical.relativeTo(rootCanonical).path.replace('\\', '/')
    }

    private fun listLocked(): List<ReferenceSlot> {
        val rootCanonical = root.canonicalFile
        if (!rootCanonical.isDirectory) return emptyList()
        return rootCanonical.listFiles().orEmpty()
            .filter { it.isDirectory && validateSlotName(it.name) == null && isInside(rootCanonical, it.canonicalFile) }
            .map { dir ->
                val files = dir.listFiles()?.filter { it.isFile && it.name.startsWith(FILE_PREFIX) }?.sortedBy { it.name }.orEmpty()
                ReferenceSlot(
                    name = dir.name,
                    files = files.map { it.name },
                    updatedAt = files.maxOfOrNull { it.lastModified() } ?: dir.lastModified(),
                    totalBytes = files.sumOf { it.length() },
                )
            }
            .sortedBy { it.name.lowercase() }
    }

    sealed interface SlotSnapshotResult {
        data class Ok(val assets: List<WorkshopAsset>) : SlotSnapshotResult
        data class Rejected(val code: String, val message: String) : SlotSnapshotResult
    }

    companion object {
        const val ROOT_DIR = "reference_images"
        const val FILE_PREFIX = "ref-"
        const val MAX_SLOTS = 24
        const val MAX_FILES_PER_SLOT = 8
        const val MAX_TOTAL_ASSETS = 8
        const val MAX_FILE_BYTES = 20L * 1024 * 1024
        const val MAX_NAME_LENGTH = 24

        const val E_CODE_BAD_SLOT = "slot_name_invalid"
        const val E_CODE_SLOT_EMPTY = "reference_not_found"
        const val E_CODE_SLOT_AMBIGUOUS = "reference_ambiguous"
        const val E_CODE_TOO_MANY = "references_too_many"

        val SLOT_NAME_REGEX = Regex("^[\\p{L}\\p{N}_\\- ]{1,$MAX_NAME_LENGTH}$")

        fun isInside(root: File, target: File): Boolean {
            val rootPath = root.canonicalPath.trimEnd(File.separatorChar)
            val targetPath = target.canonicalPath
            return targetPath == rootPath || targetPath.startsWith(rootPath + File.separator)
        }

        /** 只认真实图片字节，扩展名由字节决定（不信任调用方声明）。 */
        fun detectImageExtension(bytes: ByteArray): String? {
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
                bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() && bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
            ) return "png"
            if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return "jpg"
            if (bytes.size >= 6) {
                val head = String(bytes, 0, 6, Charsets.ISO_8859_1)
                if (head == "GIF87a" || head == "GIF89a") return "gif"
            }
            if (bytes.size >= 12 &&
                String(bytes, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
                String(bytes, 8, 4, Charsets.ISO_8859_1) == "WEBP"
            ) return "webp"
            return null
        }

        fun mimeTypeOfExtension(extension: String): String = when (extension.lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "application/octet-stream"
        }
    }
}
