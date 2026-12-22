package me.rerere.rikkahub.data.applock

import android.content.Context
import java.security.MessageDigest
import org.json.JSONObject

/**
 * 应用锁的本地存储：被锁的包名、解锁密码、每个应用的提示语。
 *
 * 用独立的 SharedPreferences 存，不走 Settings 那套（那是给助手配置用的，
 * 应用锁是设备级状态，不该跟着助手走）。
 */
object AppLockStore {
    private const val PREFS = "app_lock_store"
    private const val KEY_LOCKED = "locked_packages"
    private const val KEY_PIN_HASH = "pin_hash"
    private const val KEY_PIN_LENGTH = "pin_length"
    private const val KEY_MESSAGES = "lock_messages"
    private const val DEFAULT_PIN_LENGTH = 6

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun lockedPackages(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_LOCKED, emptySet())?.toSet() ?: emptySet()

    fun isLocked(context: Context, pkg: String): Boolean = pkg in lockedPackages(context)

    fun lock(context: Context, pkg: String) {
        val next = lockedPackages(context).toMutableSet().apply { add(pkg) }
        prefs(context).edit().putStringSet(KEY_LOCKED, next).apply()
    }

    fun unlock(context: Context, pkg: String) {
        val next = lockedPackages(context).toMutableSet().apply { remove(pkg) }
        prefs(context).edit().putStringSet(KEY_LOCKED, next).apply()
    }

    fun hasPin(context: Context): Boolean =
        !prefs(context).getString(KEY_PIN_HASH, null).isNullOrBlank()

    fun pinLength(context: Context): Int = prefs(context).getInt(KEY_PIN_LENGTH, DEFAULT_PIN_LENGTH)

    fun setPin(context: Context, pin: String) {
        prefs(context).edit()
            .putString(KEY_PIN_HASH, hash(pin))
            .putInt(KEY_PIN_LENGTH, pin.length)
            .apply()
    }

    fun clearPin(context: Context) {
        prefs(context).edit().remove(KEY_PIN_HASH).apply()
    }

    fun verifyPin(context: Context, pin: String): Boolean {
        val stored = prefs(context).getString(KEY_PIN_HASH, null) ?: return false
        return stored == hash(pin)
    }

    fun setMessage(context: Context, pkg: String, message: String) {
        val obj = JSONObject(prefs(context).getString(KEY_MESSAGES, "{}") ?: "{}")
        obj.put(pkg, message)
        prefs(context).edit().putString(KEY_MESSAGES, obj.toString()).apply()
    }

    fun message(context: Context, pkg: String): String? {
        val obj = JSONObject(prefs(context).getString(KEY_MESSAGES, "{}") ?: "{}")
        return if (obj.has(pkg)) obj.optString(pkg).takeIf { it.isNotBlank() } else null
    }

    private fun hash(pin: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(pin.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
