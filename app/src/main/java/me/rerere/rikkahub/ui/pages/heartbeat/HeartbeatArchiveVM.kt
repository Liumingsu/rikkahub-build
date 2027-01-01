package me.rerere.rikkahub.ui.pages.heartbeat

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.heartbeat.HeartbeatArchiveParser
import me.rerere.rikkahub.data.heartbeat.HeartbeatArchiveStore
import me.rerere.rikkahub.data.heartbeat.HeartbeatRecord
import kotlin.uuid.Uuid

/**
 * 心跳册的页面状态：读本机已存的记录、导入 Continuity 导出的 JSON、切换详情。
 * 所有文件读写都在 IO 线程上；文件写完成功后才替换界面里的列表。
 */
class HeartbeatArchiveVM(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val assistantId: Uuid,
) {
    var records by mutableStateOf<List<HeartbeatRecord>>(emptyList())
        private set

    var loading by mutableStateOf(true)
        private set

    var importing by mutableStateOf(false)
        private set

    var notice by mutableStateOf<String?>(null)
        private set

    var detail by mutableStateOf<HeartbeatRecord?>(null)
        private set

    init {
        scope.launch {
            try {
                records = withContext(Dispatchers.IO) {
                    HeartbeatArchiveStore.load(appContext, assistantId)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                notice = "心跳记录没有读出来，请重新打开页面试试。"
            } finally {
                loading = false
            }
        }
    }

    fun importFromUri(uri: Uri) {
        if (importing) return
        importing = true
        scope.launch {
            try {
                val (result, updated) = withContext(Dispatchers.IO) {
                    val raw = appContext.contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    } ?: throw IllegalArgumentException("打不开这个文件，请再选一次。")
                    val parsed = HeartbeatArchiveParser.parse(raw)
                    val outcome = HeartbeatArchiveStore.import(appContext, assistantId, parsed)
                    outcome to HeartbeatArchiveStore.load(appContext, assistantId)
                }
                records = updated
                notice = when {
                    result.added == 0 -> "这 ${result.skipped} 条心跳这里已经有了，没有重复收。"
                    result.skipped == 0 -> "收好了 ${result.added} 条心跳。"
                    else -> "新收好 ${result.added} 条心跳，跳过 ${result.skipped} 条已有的。"
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notice = when (error) {
                    is IllegalArgumentException -> error.message?.takeIf { it.isNotBlank() }
                        ?: "这份文件不太对，请确认是 Continuity 导出的心跳 JSON。"
                    else -> "导入没有成功，请确认文件是 Continuity 导出的心跳 JSON，再试一次。"
                }
            } finally {
                importing = false
            }
        }
    }

    fun reload() {
        scope.launch {
            loading = true
            try {
                records = withContext(Dispatchers.IO) {
                    HeartbeatArchiveStore.load(appContext, assistantId)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                notice = "心跳记录没有读出来，请重新打开页面试试。"
            } finally {
                loading = false
            }
        }
    }

    fun clearNotice() {
        notice = null
    }

    fun openDetail(record: HeartbeatRecord) {
        detail = record
    }

    fun closeDetail() {
        detail = null
    }
}
