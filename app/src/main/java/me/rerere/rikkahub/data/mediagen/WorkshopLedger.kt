package me.rerere.rikkahub.data.mediagen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
internal data class WorkshopLedgerSnapshot(
    val version: Int = 1,
    val tasks: List<WorkshopTask> = emptyList(),
)

/**
 * 工坊任务账本：全部任务落盘到 `<filesDir>/media_workshop/ledger.json`，内存里用 [StateFlow] 给界面观察。
 *
 * - 所有写操作都在 [Mutex] 内完成「改内存 → 原子落盘」，保证串行；Worker 与界面共用同一个账本实例。
 * - [update] 只在 [WorkshopLedger] 的锁内做变换，避免 Worker 回写覆盖用户刚点的「取消」。
 * - 纯 JVM 可测（只依赖 kotlinx.coroutines / kotlinx.serialization / java.io），不依赖 Android SDK。
 */
class WorkshopLedger(
    private val rootDir: File,
    private val json: Json = defaultJson(),
    private val maxFinishedTasks: Int = 100,
) {
    private val file = File(rootDir, FILE_NAME)
    private val mutex = Mutex()
    private val _tasks = MutableStateFlow<List<WorkshopTask>>(emptyList())
    val tasks: StateFlow<List<WorkshopTask>> = _tasks.asStateFlow()

    private var loaded = false

    /** 读取账本（首次会从磁盘恢复）；文件损坏时备份后从空账本开始，不抛异常阻塞启动。 */
    suspend fun load(): List<WorkshopTask> = mutex.withLock {
        ensureLoadedLocked()
        _tasks.value
    }

    suspend fun get(id: String): WorkshopTask? {
        load()
        return _tasks.value.firstOrNull { it.id == id }
    }

    suspend fun findByRequestId(requestId: String): WorkshopTask? {
        load()
        return _tasks.value.firstOrNull { it.requestId == requestId }
    }

    /** 新建任务；同 id 已存在时返回 null（幂等）。 */
    suspend fun create(task: WorkshopTask): WorkshopTask? = mutex.withLock<WorkshopTask?> {
        ensureLoadedLocked()
        if (_tasks.value.any { it.id == task.id }) return@withLock null
        val next = (listOf(task) + _tasks.value).let(::pruneLocked)
        persistLocked(next)
        _tasks.value.firstOrNull { it.id == task.id }
    }

    /**
     * 在锁内原子地更新任务。[transform] 返回的任务若已是终态，会自动补 finishedAt（若为空）。
     * 返回更新后的任务；任务不存在返回 null。
     */
    suspend fun update(
        id: String,
        now: Long,
        transform: (WorkshopTask) -> WorkshopTask,
    ): WorkshopTask? = mutex.withLock {
        ensureLoadedLocked()
        val current = _tasks.value.firstOrNull { it.id == id } ?: return@withLock null
        val changed = transform(current)
        val normalized = if (changed.state.isTerminal && changed.finishedAt == null) {
            changed.copy(finishedAt = now)
        } else {
            changed
        }
        val updated = normalized.copy(updatedAt = now)
        val next = _tasks.value.map { if (it.id == id) updated else it }.let(::pruneLocked)
        persistLocked(next)
        _tasks.value.firstOrNull { it.id == id }
    }

    /** 只从账本移除记录，不删产出文件（已回传会话的图片仍被消息引用）。 */
    suspend fun remove(id: String): Boolean = mutex.withLock {
        ensureLoadedLocked()
        if (_tasks.value.none { it.id == id }) return@withLock false
        val next = _tasks.value.filterNot { it.id == id }
        persistLocked(next)
        true
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val restored = runCatching {
            if (!file.isFile) emptyList() else json.decodeFromString<WorkshopLedgerSnapshot>(file.readText()).tasks
        }.getOrElse {
            // 不覆盖坏文件：留档后再从空账本开始
            runCatching { file.copyTo(File(rootDir, "$FILE_NAME.corrupt-${System.currentTimeMillis()}"), overwrite = false) }
            emptyList()
        }
        _tasks.value = restored.sortedByDescending { it.createdAt }.let(::pruneLocked)
    }

    private fun persistLocked(tasks: List<WorkshopTask>) {
        rootDir.mkdirs()
        val text = json.encodeToString(WorkshopLedgerSnapshot.serializer(), WorkshopLedgerSnapshot(tasks = tasks))
        val tmp = File(rootDir, "$FILE_NAME.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            // Windows/部分文件系统不支持原子覆盖：先删再改名（最坏情况留下 .tmp，下次启动仍可读旧账本）
            file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
        _tasks.value = tasks
    }

    /** 只裁剪已结束的老任务，活动任务与待确认草稿永远保留；产出文件不随记录删除。 */
    private fun pruneLocked(tasks: List<WorkshopTask>): List<WorkshopTask> {
        if (tasks.size <= maxFinishedTasks) return tasks
        var budget = maxFinishedTasks
        val kept = ArrayList<WorkshopTask>(maxFinishedTasks)
        for (task in tasks) {
            if (task.state.isTerminal) {
                if (budget > 0) {
                    kept += task
                    budget--
                }
            } else {
                kept += task
            }
        }
        return kept
    }

    companion object {
        const val FILE_NAME = "ledger.json"

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            isLenient = false
        }
    }
}
