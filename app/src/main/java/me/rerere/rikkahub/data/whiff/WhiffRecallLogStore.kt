package me.rerere.rikkahub.data.whiff

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 按会话保存自动回想的最近几次留档，只存在本机应用私有存储里。
 *
 * 和冷却记录不同，这里保留当时真正注入的正文，供 [catch_whiff] 延后回看；
 * 内容只按当前会话的 key 读写，删会话时由 ChatService 一并清掉。
 */
object WhiffRecallLogStore {
    private const val TAG = "WhiffRecallLogStore"
    private const val PREFS = "whiff_recall_log_v1"
    private const val KEY_PREFIX = "r_"
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun append(
        context: Context,
        conversationId: String,
        query: String,
        text: String,
        now: Long = System.currentTimeMillis(),
    ) {
        if (conversationId.isBlank()) return
        val record = WhiffRecallLog.record(now, query, text) ?: return
        withContext(Dispatchers.IO) {
            try {
                lock.withLock {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    val key = KEY_PREFIX + conversationId
                    val next = WhiffRecallLog.append(decode(prefs.getString(key, null)), record)
                    prefs.edit().putString(key, json.encodeToString(next)).apply()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "write recall log failed", t)
            }
        }
    }

    suspend fun recent(
        context: Context,
        conversationId: String,
    ): List<WhiffRecallRecord> {
        if (conversationId.isBlank()) return emptyList()
        return withContext(Dispatchers.IO) {
            try {
                lock.withLock {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    decode(prefs.getString(KEY_PREFIX + conversationId, null))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "read recall log failed", t)
                emptyList()
            }
        }
    }

    suspend fun formatRecent(
        context: Context,
        conversationId: String,
        limit: Int = 3,
    ): String = WhiffRecallLog.render(recent(context, conversationId), limit)

    suspend fun clear(context: Context, conversationId: String) {
        if (conversationId.isBlank()) return
        withContext(Dispatchers.IO) {
            try {
                lock.withLock {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    prefs.edit().remove(KEY_PREFIX + conversationId).apply()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "clear recall log failed", t)
            }
        }
    }

    private fun decode(raw: String?): List<WhiffRecallRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<WhiffRecallRecord>>(raw) }
            .onFailure { Log.w(TAG, "decode recall log failed", it) }
            .getOrDefault(emptyList())
    }
}
