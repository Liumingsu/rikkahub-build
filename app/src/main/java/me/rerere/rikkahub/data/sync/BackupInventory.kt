package me.rerere.rikkahub.data.sync

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 一份备份 zip 的目录清单。
 *
 * 恢复之前先给用户看「里面到底有什么」，避免恢复完才发现东西没回来。
 * 只读 zip 的中央目录（[ZipFile]），不解压整包；两个大 JSON 最多只读前 2MB 数 `"id"`，
 * 所以条数一律是「约」，不是精确值。
 */
data class BackupInventory(
    val hasDatabase: Boolean = false,
    val databaseSize: Long = 0L,
    val hasArchive: Boolean = false,
    val archiveSize: Long = 0L,
    val archiveCountApprox: Int = 0,
    val hasGarden: Boolean = false,
    val gardenSize: Long = 0L,
    val gardenCountApprox: Int = 0,
    val hasHomestead: Boolean = false,
    val hasSettings: Boolean = false,
    /** 不认识的条目：附件、脚本、字体等，只报个数和总大小 */
    val otherFileCount: Int = 0,
    val otherBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val fileCount: Int = 0,
    /** 读不出来时非空（例如根本不是 zip）：界面据此提示「可能不是备份」 */
    val error: String? = null,
)

/** 条目名与 [BackupManager] 写出来的完全一致；那边是 private，这里只能写字面量。 */
private const val ENTRY_DATABASE = "rikka_hub.db"
private const val ENTRY_DATABASE_WAL = "rikka_hub-wal"
private const val ENTRY_DATABASE_SHM = "rikka_hub-shm"
private const val ENTRY_ARCHIVE = "archive/state.json"
private const val ENTRY_GARDEN = "garden/entries.json"
private const val ENTRY_HOMESTEAD = "homestead/state.json"
private const val ENTRY_SETTINGS = "settings.json"

/** 数条数时最多读这么多字节：够看开头，又不会为了一个数字把大文件读进内存。 */
private const val MAX_COUNT_BYTES = 2L * 1024 * 1024

/**
 * 读一份备份的清单。
 *
 * 任何异常都不往外抛：zip 打不开、条目坏了都返回 [BackupInventory.error] 非空的实例，
 * 让界面能说「这个文件读不出来，可能不是备份」，而不是闪退。
 */
fun readBackupInventory(file: File): BackupInventory = try {
    ZipFile(file).use { zip ->
        var hasDatabase = false
        var databaseSize = 0L
        var hasArchive = false
        var archiveSize = 0L
        var archiveCountApprox = 0
        var hasGarden = false
        var gardenSize = 0L
        var gardenCountApprox = 0
        var hasHomestead = false
        var hasSettings = false
        var otherFileCount = 0
        var otherBytes = 0L
        var totalBytes = 0L
        var fileCount = 0

        for (entry in zip.entries()) {
            if (entry.isDirectory) continue
            // 中央目录里一般都有 size；个别写入器写 -1，就用压缩后大小兜底
            val size = entry.size.takeIf { it >= 0L } ?: entry.compressedSize.coerceAtLeast(0L)
            fileCount++
            totalBytes += size
            when (entry.name) {
                ENTRY_DATABASE -> {
                    hasDatabase = true
                    databaseSize += size
                }

                // 数据库的两个伴生文件也算在数据库里，别让「其他文件」多出两个看不懂的东西
                ENTRY_DATABASE_WAL, ENTRY_DATABASE_SHM -> databaseSize += size

                ENTRY_ARCHIVE -> {
                    hasArchive = true
                    archiveSize = size
                    archiveCountApprox = countQuotedIds(zip, entry)
                }

                ENTRY_GARDEN -> {
                    hasGarden = true
                    gardenSize = size
                    gardenCountApprox = countQuotedIds(zip, entry)
                }

                ENTRY_HOMESTEAD -> hasHomestead = true
                ENTRY_SETTINGS -> hasSettings = true
                else -> {
                    otherFileCount++
                    otherBytes += size
                }
            }
        }

        BackupInventory(
            hasDatabase = hasDatabase,
            databaseSize = databaseSize,
            hasArchive = hasArchive,
            archiveSize = archiveSize,
            archiveCountApprox = archiveCountApprox,
            hasGarden = hasGarden,
            gardenSize = gardenSize,
            gardenCountApprox = gardenCountApprox,
            hasHomestead = hasHomestead,
            hasSettings = hasSettings,
            otherFileCount = otherFileCount,
            otherBytes = otherBytes,
            totalBytes = totalBytes,
            fileCount = fileCount,
        )
    }
} catch (t: Throwable) {
    BackupInventory(error = t.message ?: t.javaClass.simpleName)
}

/** 数一个 JSON 条目里 `"id"` 出现的次数；只读开头 [MAX_COUNT_BYTES]，读不出来按 0。 */
private fun countQuotedIds(zip: ZipFile, entry: ZipEntry): Int {
    val text = readPrefix(zip, entry) ?: return 0
    var count = 0
    var index = 0
    while (true) {
        val found = text.indexOf("\"id\"", index)
        if (found < 0) break
        count++
        index = found + 4
    }
    return count
}

/** 只读条目开头的文本；截断在多字节字符中间也没关系，只数 ASCII 引号。 */
private fun readPrefix(zip: ZipFile, entry: ZipEntry): String? = try {
    val out = ByteArrayOutputStream()
    zip.getInputStream(entry).use { input ->
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (total < MAX_COUNT_BYTES) {
            val want = minOf(buffer.size.toLong(), MAX_COUNT_BYTES - total).toInt()
            val read = input.read(buffer, 0, want)
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
    }
    out.toByteArray().toString(Charsets.UTF_8)
} catch (e: Exception) {
    null
}
