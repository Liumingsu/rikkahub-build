package me.rerere.rikkahub.data.todo

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 待办和提醒。她和它共用同一份。 */
object TodoStore {
    private const val FILE = "items.json"

    private val _items = MutableStateFlow<List<TodoItem>>(emptyList())
    val items: StateFlow<List<TodoItem>> = _items.asStateFlow()

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "todo/$FILE").apply { parentFile?.mkdirs() }

    @Synchronized
    fun load(context: Context) {
        val f = file(context)
        if (!f.exists()) return
        runCatching { _items.value = todoJson.decodeFromString<List<TodoItem>>(f.readText()) }
    }

    @Synchronized
    private fun persist(context: Context) {
        runCatching {
            file(context).writeText(todoJson.encodeToString(_items.value))
        }
    }

    fun add(
        context: Context,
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
        _items.value = (_items.value + item).sortedBy { it.dueAt ?: Long.MAX_VALUE }
        persist(context)
        ReminderScheduler.ensureScheduled(context)
        // 有具体时间的，另外挂一个精确闹钟
        if (dueAt != null) TodoAlarm.schedule(context, item)
        return item
    }

    fun toggleDone(context: Context, id: String) {
        var now: TodoItem? = null
        _items.value = _items.value.map {
            if (it.id == id) {
                it.copy(done = !it.done, doneAt = if (it.done) null else System.currentTimeMillis())
                    .also { updated -> now = updated }
            } else it
        }
        persist(context)
        val item = now ?: return
        if (item.done) {
            TodoAlarm.cancel(context, id)
        } else {
            TodoAlarm.schedule(context, item)
        }
    }

    fun setMuted(context: Context, id: String, muted: Boolean) {
        var now: TodoItem? = null
        _items.value = _items.value.map {
            if (it.id == id) it.copy(muted = muted).also { updated -> now = updated } else it
        }
        persist(context)
        val item = now ?: return
        if (muted) TodoAlarm.cancel(context, id) else TodoAlarm.schedule(context, item)
    }

    fun remove(context: Context, id: String) {
        _items.value = _items.value.filterNot { it.id == id }
        persist(context)
        TodoAlarm.cancel(context, id)
    }

    fun markNotified(context: Context, id: String, at: Long) {
        _items.value = _items.value.map { if (it.id == id) it.copy(notifiedAt = at) else it }
        persist(context)
    }

    /** 现在该响的：到点了、没做完、没静音、还没响过。 */
    fun due(context: Context, now: Long = System.currentTimeMillis()): List<TodoItem> =
        _items.value.filter { item ->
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
