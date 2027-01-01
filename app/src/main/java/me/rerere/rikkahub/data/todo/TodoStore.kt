package me.rerere.rikkahub.data.todo

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 待办和提醒。ELO-002：按助手 UUID 隔离，两个助手不共用同一份清单。 */
object TodoStore {
    private const val FILE = "items.json"

    private val _items = ConcurrentHashMap<Uuid, MutableStateFlow<List<TodoItem>>>()
    fun items(assistantId: Uuid): StateFlow<List<TodoItem>> =
        _items.getOrPut(assistantId) { MutableStateFlow(emptyList()) }.asStateFlow()

    private fun stateFor(assistantId: Uuid): MutableStateFlow<List<TodoItem>> =
        _items.getOrPut(assistantId) { MutableStateFlow(emptyList()) }

    private fun file(context: Context, assistantId: Uuid): File =
        me.rerere.rikkahub.data.identity.LegacyOwnerStore.scopedFile(context, assistantId, "todo/$FILE")

    @Synchronized
    fun load(context: Context, assistantId: Uuid) {
        val f = file(context, assistantId)
        if (!f.exists()) return
        runCatching { stateFor(assistantId).value = todoJson.decodeFromString<List<TodoItem>>(f.readText()) }
    }

    @Synchronized
    private fun persist(context: Context, assistantId: Uuid) {
        runCatching {
            file(context, assistantId).writeText(todoJson.encodeToString(stateFor(assistantId).value))
        }
    }

    fun add(
        context: Context,
        assistantId: Uuid,
        title: String,
        note: String = "",
        dueAt: Long? = null,
        createdBy: String = "her",
    ): TodoItem {
        val item = TodoItem(
            id = Uuid.random().toString(),
            title = title.trim(),
            note = note.trim(),
            dueAt = dueAt,
            createdBy = createdBy,
        )
        val flow = stateFor(assistantId)
        flow.value = (flow.value + item).sortedBy { it.dueAt ?: Long.MAX_VALUE }
        persist(context, assistantId)
        ReminderScheduler.ensureScheduled(context)
        // 有具体时间的，另外挂一个精确闹钟
        if (dueAt != null) TodoAlarm.schedule(context, assistantId, item)
        return item
    }

    fun toggleDone(context: Context, assistantId: Uuid, id: String) {
        val flow = stateFor(assistantId)
        var now: TodoItem? = null
        flow.value = flow.value.map {
            if (it.id == id) {
                it.copy(done = !it.done, doneAt = if (it.done) null else System.currentTimeMillis())
                    .also { updated -> now = updated }
            } else it
        }
        persist(context, assistantId)
        val item = now ?: return
        if (item.done) {
            TodoAlarm.cancel(context, id, assistantId)
        } else {
            TodoAlarm.schedule(context, assistantId, item)
        }
    }

    fun setMuted(context: Context, assistantId: Uuid, id: String, muted: Boolean) {
        val flow = stateFor(assistantId)
        var now: TodoItem? = null
        flow.value = flow.value.map {
            if (it.id == id) it.copy(muted = muted).also { updated -> now = updated } else it
        }
        persist(context, assistantId)
        val item = now ?: return
        if (muted) TodoAlarm.cancel(context, id, assistantId) else TodoAlarm.schedule(context, assistantId, item)
    }

    fun remove(context: Context, assistantId: Uuid, id: String) {
        val flow = stateFor(assistantId)
        flow.value = flow.value.filterNot { it.id == id }
        persist(context, assistantId)
        TodoAlarm.cancel(context, id, assistantId)
    }

    fun markNotified(context: Context, assistantId: Uuid, id: String, at: Long) {
        val flow = stateFor(assistantId)
        flow.value = flow.value.map { if (it.id == id) it.copy(notifiedAt = at) else it }
        persist(context, assistantId)
    }

    /** 现在该响的：到点了、没做完、没静音、还没响过。 */
    fun due(context: Context, assistantId: Uuid, now: Long = System.currentTimeMillis()): List<TodoItem> =
        stateFor(assistantId).value.filter { item ->
            val due = item.dueAt
            due != null && !item.done && !item.muted && item.notifiedAt == null && due <= now
        }
}

/** 让提醒每分钟被看一眼。 */
object ReminderScheduler {
    private const val WORK_NAME = "todo-reminder"

    fun ensureScheduled(context: Context) {
        val request = PeriodicWorkRequestBuilder<ReminderWorker>(
            15, TimeUnit.MINUTES,
        ).build()

        runCatching {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
