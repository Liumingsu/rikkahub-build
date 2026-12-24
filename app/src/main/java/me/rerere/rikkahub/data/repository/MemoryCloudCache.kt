package me.rerere.rikkahub.data.repository

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 云端记忆库的本地缓存快照：保存时间 + 云端统计 + 一页记忆列表。
 * 只存这些公开数据，不存云端地址、口令或任何密钥。
 */
@Serializable
data class CloudMemoryCacheSnapshot(
    val savedAt: Long,
    val stats: CloudMemoryStats?,
    val items: List<CloudMemory>,
)

/**
 * 云端记忆库的本地缓存（`filesDir/memory_cloud_cache.json`）。
 *
 * - 供记忆库页面冷启动 / 断网时先展示上次看到的内容，联网后再用 [MemoryCloudClient] 刷新。
 * - 只保留前 [MAX_ITEMS] 条，避免文件过大。
 * - 写盘先写同目录 `.tmp` 再原子替换；IO 在 [Dispatchers.IO] 上执行；同一对象内的读写用 [Mutex] 串行。
 * - 读取时文件不存在、为空、字段缺失或内容损坏都返回 null，不崩溃；保存/清理由缓存自身尽力而为，不把异常抛给页面。
 */
object MemoryCloudCache {
    private const val FILE_NAME = "memory_cloud_cache.json"
    private const val TMP_FILE_NAME = "$FILE_NAME.tmp"
    private const val MAX_ITEMS = 120

    private val mutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        // 所有字段（含默认值 / null）都写出来：本文件是自产的缓存，写全便于以后增删字段时仍能读回
        encodeDefaults = true
    }

    private fun cacheFile(context: Context): File {
        val appContext = context.applicationContext ?: context
        return File(appContext.filesDir, FILE_NAME)
    }

    /** 读取缓存；文件不存在、为空、字段缺失或解析失败时返回 null。 */
    suspend fun load(context: Context): CloudMemoryCacheSnapshot? = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val file = cacheFile(context)
                if (!file.isFile) return@runCatching null
                val text = file.readText()
                if (text.isBlank()) return@runCatching null
                json.decodeFromString<CloudMemoryCacheSnapshot>(text)
            }.getOrNull()
        }
    }

    /**
     * 保存缓存：只保留前 120 条记忆，[savedAt] 取当前时间。
     * 先写临时文件再原子替换；失败时清理临时文件且不抛出（缓存写不进去不应影响页面使用）。
     */
    suspend fun save(context: Context, stats: CloudMemoryStats?, items: List<CloudMemory>) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    val snapshot = CloudMemoryCacheSnapshot(
                        savedAt = System.currentTimeMillis(),
                        stats = stats,
                        items = items.take(MAX_ITEMS),
                    )
                    val target = cacheFile(context)
                    target.parentFile?.mkdirs()
                    val tmp = File(target.parentFile, TMP_FILE_NAME)
                    tmp.writeText(json.encodeToString(snapshot))
                    if (!replaceAtomically(tmp, target)) {
                        runCatching { tmp.delete() }
                    }
                }
            }
        }
    }

    /** 删除缓存文件（连同可能残留的临时文件）；文件不存在也算成功。 */
    suspend fun clear(context: Context) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    val target = cacheFile(context)
                    if (target.exists()) target.delete()
                    val tmp = File(target.parentFile, TMP_FILE_NAME)
                    if (tmp.exists()) tmp.delete()
                }
            }
        }
    }

    /**
     * 用临时文件替换目标文件：优先 [Files.move] 的原子移动（带 REPLACE_EXISTING），
     * 不可用时退回 `renameTo`（必要时先删旧文件再重命名）。
     */
    private fun replaceAtomically(tmp: File, target: File): Boolean {
        val moved = runCatching {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.isSuccess
        if (moved) return true
        if (tmp.renameTo(target)) return true
        if (target.exists()) target.delete()
        return tmp.renameTo(target)
    }
}
