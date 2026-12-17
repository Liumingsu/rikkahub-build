package me.rerere.rikkahub.data.ai

import android.content.Context
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koin.core.context.GlobalContext

/**
 * 一条自动召回记录，供设置页「自动召回记录」展示。
 *
 * @param time 记录时间（epoch 毫秒）
 * @param mode 触发时的档位：SHADOW / ON
 * @param query 本轮查询文本
 * @param block ON 为实际注入的提示块；SHADOW 为「影子命中 N 条」及预览；失败时为原因说明
 * @param ms 本次自动召回耗时（毫秒）
 */
@Serializable
data class AutoRecallRecord(
    val time: Long,
    val mode: String,
    val query: String,
    val block: String,
    val ms: Long,
    /** 哪个助手的记忆库；旧记录为空 */
    val assistantId: String = "",
    /** 本轮命中的每一条及取舍原因；旧记录为空 */
    val hits: List<AutoRecallHit> = emptyList(),
)

/** 一条召回明细：这轮命中了什么、为什么、有没有真正进提示词。 */
@Serializable
data class AutoRecallHit(
    val source: String = "",
    val date: String = "",
    val content: String = "",
    /** 命中原因（哪路工具、该工具返回的第几条） */
    val reason: String = "",
    val tool: String = "",
    val rank: Int = 0,
    /** 冷却/去重用的稳定键 */
    val key: String = "",
    /** true = 进入本轮注入块（SHADOW 档只是影子，并未真的发给模型） */
    val injected: Boolean = false,
    /** 未注入原因：重复 / 冷却中 / 超出每轮上限 / 超出长度预算 */
    val dropReason: String = "",
)

/**
 * 自动召回记录的进程内缓存 + 落盘。
 *
 * 落盘文件为 `filesDir/auto_recall_log.json`，只保留最近 [MAX_RECORDS] 条。
 * 所有磁盘操作都在 IO 线程、串行执行；任何异常都静默吞掉，不影响聊天主流程。
 */
object AutoRecallLog {
    private const val FILE_NAME = "auto_recall_log.json"
    private const val FILE_TMP = "auto_recall_log.json.tmp"

    /** 最多保留条数。 */
    const val MAX_RECORDS = 50

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val memoryLock = Any()
    private val fileMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var records: List<AutoRecallRecord> = emptyList()

    @Volatile
    private var diskLoaded = false

    /** 内存中最新的记录（时间倒序），不触发读盘。 */
    fun recent(limit: Int = MAX_RECORDS): List<AutoRecallRecord> =
        synchronized(memoryLock) { records.take(limit.coerceAtLeast(0)) }

    /** 从磁盘读一次，与内存里的记录合并后返回最新列表（时间倒序）。 */
    suspend fun load(): List<AutoRecallRecord> = withContext(Dispatchers.IO) {
        runCatching {
            fileMutex.withLock {
                mergeFromDiskLocked()
                synchronized(memoryLock) { records }
            }
        }.getOrElse { emptyList() }
    }

    /** 追加一条并异步写盘；不会抛异常。 */
    fun append(record: AutoRecallRecord) {
        try {
            synchronized(memoryLock) {
                records = merge(records, listOf(record))
            }
            scope.launch {
                runCatching {
                    fileMutex.withLock {
                        mergeFromDiskLocked()
                        val snapshot = synchronized(memoryLock) { records }
                        writeToDisk(snapshot)
                    }
                }
            }
        } catch (_: Throwable) {
            // 记录失败不能影响聊天主流程
        }
    }

    private fun mergeFromDiskLocked() {
        if (diskLoaded) return
        val disk = readFromDisk()
        synchronized(memoryLock) {
            records = merge(disk, records)
        }
        diskLoaded = true
    }

    private fun merge(
        older: List<AutoRecallRecord>,
        newer: List<AutoRecallRecord>,
    ): List<AutoRecallRecord> {
        return buildList {
            addAll(newer)
            addAll(older)
        }
            .distinctBy { listOf(it.time, it.mode, it.query, it.block, it.ms, it.assistantId) }
            .sortedByDescending { it.time }
            .take(MAX_RECORDS)
    }

    private fun logFile(): File? {
        val dir = runCatching {
            GlobalContext.get().get<Context>().filesDir
        }.getOrNull() ?: return null
        return File(dir, FILE_NAME)
    }

    private fun readFromDisk(): List<AutoRecallRecord> {
        return runCatching {
            val file = logFile() ?: return emptyList()
            if (!file.isFile) return emptyList()
            val text = file.readText()
            if (text.isBlank()) return emptyList()
            json.decodeFromString<List<AutoRecallRecord>>(text)
        }.getOrElse { emptyList() }
    }

    private fun writeToDisk(list: List<AutoRecallRecord>) {
        runCatching {
            val file = logFile() ?: return
            val text = json.encodeToString(list)
            val tmp = File(file.parentFile, FILE_TMP)
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }
}
