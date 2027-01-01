package me.rerere.rikkahub.ui.pages.heartbeat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.heartbeat.HeartbeatTimelineEntry
import me.rerere.rikkahub.data.heartbeat.HeartbeatTimelineStore
import kotlin.uuid.Uuid

/**
 * 心跳时间线页面状态：进页、回前台、写入版本信号变化时在主线程重读快照。
 * 读取在 IO 线程执行，遵循 HeartbeatStoreCoordinator 的「先取外部输入、再进 Timeline 锁」顺序。
 */
class HeartbeatTimelineVM(
    private val context: Context,
    private val scope: CoroutineScope,
    private val assistantId: Uuid,
) {
    var loading by mutableStateOf(true)
        private set
    var entries by mutableStateOf<List<HeartbeatTimelineEntry>>(emptyList())
        private set
    var partialCorrupt by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set

    private var lastVersion = -1L
    private var reloading = false
    private var reloadRequested = false

    init {
        scope.launch {
            HeartbeatTimelineStore.version.collect { version ->
                if (version != lastVersion) {
                    lastVersion = version
                    reload()
                }
            }
        }
    }

    fun reload() {
        if (reloading) {
            reloadRequested = true
            return
        }
        reloading = true
        scope.launch {
            try {
                loading = entries.isEmpty()
                val snapshot = withContext(Dispatchers.IO) {
                    HeartbeatTimelineStore.snapshot(context, assistantId)
                }
                entries = snapshot.entries
                partialCorrupt = snapshot.partialCorrupt
                loadError = null
                lastVersion = HeartbeatTimelineStore.version.value
            } catch (error: Exception) {
                loadError = error.message?.takeIf { it.isNotBlank() } ?: "心跳时间线读取失败"
            } finally {
                loading = false
                reloading = false
                if (reloadRequested) {
                    reloadRequested = false
                    reload()
                }
            }
        }
    }
}
