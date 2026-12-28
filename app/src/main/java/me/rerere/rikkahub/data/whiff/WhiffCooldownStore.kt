package me.rerere.rikkahub.data.whiff

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 按会话保存 whiff 冷却记录（只存 key 和时间戳，不存正文；只在本机应用私有存储里）。
 * 私密会话不会走到这里；即使共享 Preferences，也只按当前会话自己的 key 读写。
 */
object WhiffCooldownStore {
    private const val TAG = "WhiffCooldownStore"
    private const val PREFS = "whiff_cooldown_v1"
    private const val KEY_PREFIX = "c_"
    private val lock = Mutex()

    suspend fun recentKeys(
        context: Context,
        conversationId: String,
        now: Long = System.currentTimeMillis(),
    ): Set<String> {
        if (conversationId.isBlank()) return emptySet()
        return withContext(Dispatchers.IO) {
            try {
                lock.withLock {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    WhiffCooldown.active(prefs.getString(KEY_PREFIX + conversationId, null), now)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "read cooldown failed", t)
                emptySet()
            }
        }
    }

    suspend fun remember(
        context: Context,
        conversationId: String,
        keys: Collection<String>,
        now: Long = System.currentTimeMillis(),
    ) {
        if (conversationId.isBlank() || keys.isEmpty()) return
        withContext(Dispatchers.IO) {
            try {
                lock.withLock {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    val prefKey = KEY_PREFIX + conversationId
                    val next = WhiffCooldown.merged(prefs.getString(prefKey, null), keys, now)
                    val editor = prefs.edit()
                    if (next.isEmpty()) editor.remove(prefKey) else editor.putString(prefKey, next)
                    editor.apply()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "write cooldown failed", t)
            }
        }
    }

    /** 会话删除后清掉它的冷却记录，避免 SharedPreferences 里留下无人认领的 key。 */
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
                Log.w(TAG, "clear cooldown failed", t)
            }
        }
    }
}
