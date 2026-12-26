package me.rerere.rikkahub.data.applock

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * 应用锁的本地存储（SharedPreferences + 应用私有目录日志），不参与云同步、不写数据库。
 *
 * 数据模型（SharedPreferences 文件名 app_lock_store，全部可选、旧数据零迁移兼容）：
 * - locked_packages: StringSet       已锁定包名（旧字段，保持原名）
 * - lock_ai_only: StringSet          仅 AI（先生）可解除的包名；不在集合内 = 普通密码模式（旧锁天然为普通模式）
 * - lock_until_<pkg>: Long           普通模式的自动解除时间戳（epoch ms）；不存在或 <=0 = 不自动解除
 * - pin_hash: String                 PIN 的 SHA-256 十六进制哈希（不存明文，旧字段）
 * - pin_length: Int                  PIN 位数（旧字段）
 * - lock_messages: String            JSON 对象：pkg -> 留言，__default__ -> 默认留言（旧字段）
 *
 * 不变量：
 * 1. 仅 AI 模式（requirePin=false）不接受自动到期，只有模型调用 unlock 才能解除；
 *    即便旧/异常数据里存在 lock_until_<pkg>，ai-only 应用也不会按到期解锁，读取时会清掉脏的到期时间。
 * 2. 普通模式（requirePin=true）的到期是惰性判定：下一次 isLocked / lockedPackages / 前台事件 /
 *    工具 list / 设置页刷新 / 锁屏悬浮层到期定时器触发时移除锁定并写本地日志。不申请精确闹钟权限。
 * 3. 永久禁锁名单内的包在存储层也会被拒绝或自动清理；锁屏与工具入口另有同样的拒绝。
 * 4. 留言非空且 <= 120 字才写入；空白由 setMessage 拒绝，清除自定义留言走 clearMessage。
 * 5. PIN 只接受 ASCII 数字 4–6 位；setPin 与 verifyPin 都会先做格式校验，不存明文。
 */
object AppLockStore {
    private const val PREFS_NAME = "app_lock_store"
    private const val KEY_LOCKED = "locked_packages"
    private const val KEY_AI_ONLY = "lock_ai_only"
    private const val KEY_UNTIL_PREFIX = "lock_until_"
    private const val KEY_PIN_HASH = "pin_hash"
    private const val KEY_PIN_LENGTH = "pin_length"
    private const val KEY_MESSAGES = "lock_messages"

    const val DEFAULT_MESSAGE_KEY = "__default__"
    const val BUILTIN_DEFAULT_MESSAGE = "输入密码才能打开。"
    private const val AI_ONLY_FALLBACK_MESSAGE = "这回是先生上的锁，回对话里跟先生说一声再打开。"
    const val MAX_MESSAGE_LENGTH = 120
    const val MAX_MINUTES = 10080
    const val MIN_PIN_LENGTH = 4
    const val MAX_PIN_LENGTH = 6
    const val DEFAULT_PIN_LENGTH = 6

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun untilKey(pkg: String): String = "$KEY_UNTIL_PREFIX$pkg"

    private fun readLockedSet(p: SharedPreferences): Set<String> =
        (p.getStringSet(KEY_LOCKED, emptySet()) ?: emptySet()).toSet()

    private fun readAiOnlySet(p: SharedPreferences): Set<String> =
        (p.getStringSet(KEY_AI_ONLY, emptySet()) ?: emptySet()).toSet()

    // ---------------------------------------------------------------- 锁定状态

    /**
     * 当前已锁定且仍然有效的包名（已剔除到期与受保护应用）。顺序按包名排序，页面/测试可复现。
     */
    fun lockedPackages(context: Context): Set<String> {
        val p = prefs(context)
        val raw = readLockedSet(p).sorted()
        return raw.filter { isLocked(context, it) }.toCollection(LinkedHashSet())
    }

    /**
     * 应用当前是否处于有效锁定状态。
     *
     * 会顺带完成：受保护应用清理、普通模式到期自动解除（写本地日志）、仅 AI 模式脏到期字段清理。
     */
    fun isLocked(context: Context, pkg: String): Boolean {
        val p = prefs(context)
        val locked = readLockedSet(p)
        val aiOnly = readAiOnlySet(p)
        if (pkg !in locked) {
            // 未锁定但残留辅助键：静默清理，避免旧到期/模式影响下次上锁。
            if (p.contains(untilKey(pkg)) || pkg in aiOnly) {
                val editor = p.edit().remove(untilKey(pkg))
                if (pkg in aiOnly) editor.putStringSet(KEY_AI_ONLY, aiOnly - pkg)
                editor.apply()
            }
            return false
        }
        if (AppLockPolicy.isProtected(context, pkg)) {
            removeLock(context, pkg, clearMessage = true)
            AppLockLog.d(context, "[清理] 受保护应用 $pkg 自动解除，不能锁定")
            return false
        }
        val until = p.getLong(untilKey(pkg), 0L)
        if (until > 0) {
            if (pkg in aiOnly) {
                // 仅 AI 模式只能由模型 unlock 解除：忽略并清掉异常到期时间，保持锁定。
                p.edit().remove(untilKey(pkg)).apply()
            } else if (System.currentTimeMillis() >= until) {
                removeLock(context, pkg)
                AppLockLog.d(context, "[到期] $pkg 自动解除锁定")
                return false
            }
        }
        return true
    }

    /**
     * 锁定应用。
     *
     * @param requirePin true = 普通密码模式（旧默认，用户输对 PIN 可自助解锁，可设自动到期）；
     *                   false = 仅 AI 可解除（不展示 PIN 键盘/自助解锁，不允许自动到期）。
     * @param lockedUntil 普通模式的自动到期时间戳（毫秒）；<= 当前时间或仅 AI 模式时按 0 处理（不自动解除）。
     *                    参数校验在页面与工具层完成，存储层只兜底归一化。
     */
    fun lock(
        context: Context,
        pkg: String,
        requirePin: Boolean = true,
        lockedUntil: Long = 0L,
    ) {
        val safePkg = pkg.trim()
        if (safePkg.isEmpty()) return
        if (AppLockPolicy.isProtected(context, safePkg)) return
        val now = System.currentTimeMillis()
        val normalizedUntil = if (requirePin && lockedUntil > now) lockedUntil else 0L

        val p = prefs(context)
        val locked = readLockedSet(p) + safePkg
        val aiOnly = readAiOnlySet(p).toMutableSet()
        if (requirePin) aiOnly.remove(safePkg) else aiOnly.add(safePkg)

        val editor = p.edit()
            .putStringSet(KEY_LOCKED, locked)
            .putStringSet(KEY_AI_ONLY, aiOnly)
        if (normalizedUntil > 0) {
            editor.putLong(untilKey(safePkg), normalizedUntil)
        } else {
            editor.remove(untilKey(safePkg))
        }
        editor.apply()
    }

    /**
     * 解除锁定（模型 unlock 与普通模式的用户自助解锁/设置页关闭都走这里）。
     * 不清理留言：沿用既有设计，方便下次上锁继续使用；AI-only 的 requirePin=false 也会一并清除。
     */
    fun unlock(context: Context, pkg: String) {
        removeLock(context, pkg)
    }

    private fun removeLock(context: Context, pkg: String, clearMessage: Boolean = false) {
        val p = prefs(context)
        val locked = readLockedSet(p) - pkg
        val aiOnly = readAiOnlySet(p) - pkg
        val editor = p.edit()
            .putStringSet(KEY_LOCKED, locked)
            .putStringSet(KEY_AI_ONLY, aiOnly)
            .remove(untilKey(pkg))
        if (clearMessage) {
            val messages = readMessages(p).toMutableMap()
            if (messages.remove(pkg) != null) {
                editor.putString(KEY_MESSAGES, encodeMessages(messages))
            }
        }
        editor.apply()
    }

    /**
     * 该应用是否要求用户输入 PIN 才能解锁。
     * 仅 AI 模式返回 false；未锁定或旧数据默认返回 true（普通模式）。
     */
    fun requirePin(context: Context, pkg: String): Boolean {
        val p = prefs(context)
        return pkg !in readAiOnlySet(p)
    }

    /**
     * 自动解除时间戳（毫秒）；0 表示不自动解除或当前为仅 AI 模式。
     * 仅 AI 模式即使有脏值也返回 0。
     */
    fun lockUntil(context: Context, pkg: String): Long {
        val p = prefs(context)
        if (pkg in readAiOnlySet(p)) return 0L
        val until = p.getLong(untilKey(pkg), 0L)
        return if (until > 0) until else 0L
    }

    // ---------------------------------------------------------------- PIN

    fun hasPin(context: Context): Boolean {
        val hash = prefs(context).getString(KEY_PIN_HASH, null)
        return !hash.isNullOrBlank()
    }

    fun pinLength(context: Context): Int {
        val stored = prefs(context).getInt(KEY_PIN_LENGTH, DEFAULT_PIN_LENGTH)
        return stored.coerceIn(MIN_PIN_LENGTH, MAX_PIN_LENGTH)
    }

    /** PIN 格式：仅 ASCII 数字 0-9，长度 4–6；空白、全角数字、小数、符号都拒绝。 */
    fun isValidPin(pin: String): Boolean =
        pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it in '0'..'9' }

    /**
     * 保存/更新 PIN。只接受 4–6 位 ASCII 数字；不合法返回 false 且不改动旧 PIN。
     * 只保存 SHA-256 哈希与长度，不保存明文，不写日志。
     */
    fun setPin(context: Context, pin: String): Boolean {
        if (!isValidPin(pin)) return false
        prefs(context).edit()
            .putString(KEY_PIN_HASH, sha256(pin))
            .putInt(KEY_PIN_LENGTH, pin.length)
            .apply()
        return true
    }

    fun clearPin(context: Context) {
        prefs(context).edit()
            .remove(KEY_PIN_HASH)
            .remove(KEY_PIN_LENGTH)
            .apply()
    }

    /**
     * 校验 PIN。格式不合法直接 false（不进入哈希比较）；合法则做常量时间比较。
     * 未设置 PIN 时恒为 false。
     */
    fun verifyPin(context: Context, pin: String): Boolean {
        if (!isValidPin(pin)) return false
        val stored = prefs(context).getString(KEY_PIN_HASH, null)
        if (stored.isNullOrBlank()) return false
        val candidate = sha256(pin)
        // 哈希是等长十六进制串，按字节常量时间比较。
        return MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            stored.toByteArray(Charsets.UTF_8),
        )
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    // ---------------------------------------------------------------- 留言

    /**
     * 读取单应用自定义留言；没有自定义时返回 null（不回落默认），空白与超长脏数据视为没有。
     */
    fun message(context: Context, pkg: String): String? = readMessages(prefs(context))[pkg]

    /**
     * 保存/修改单应用或默认（[DEFAULT_MESSAGE_KEY]）留言。
     * 会 trim；空留言与超过 [MAX_MESSAGE_LENGTH] 字的留言返回 false 且不改动旧值。
     * 要恢复默认提示语请用 [clearMessage] / [clearDefaultMessage]。
     */
    fun setMessage(context: Context, pkg: String, message: String): Boolean {
        val normalized = message.trim()
        if (normalized.isEmpty() || normalized.length > MAX_MESSAGE_LENGTH) return false
        val p = prefs(context)
        val messages = readMessages(p).toMutableMap()
        messages[pkg] = normalized
        p.edit().putString(KEY_MESSAGES, encodeMessages(messages)).apply()
        return true
    }

    /** 清除某个应用的自定义留言（回落到默认留言）；不存在的键无操作。 */
    fun clearMessage(context: Context, pkg: String) {
        val p = prefs(context)
        val messages = readMessages(p).toMutableMap()
        if (messages.remove(pkg) != null) {
            p.edit().putString(KEY_MESSAGES, encodeMessages(messages)).apply()
        }
    }

    /**
     * 清除默认留言覆盖（回落到内置 "输入密码才能打开。"）。
     */
    fun clearDefaultMessage(context: Context) {
        clearMessage(context, DEFAULT_MESSAGE_KEY)
    }

    /**
     * 实际展示给用户的留言：
     * 1. 单应用自定义留言；
     * 2. 默认留言（__default__ 覆盖）；
     * 3. 内置默认语（普通模式为“输入密码才能打开。”；仅 AI 模式用“先生上的锁”兜底，避免提示输密码却没有键盘）。
     *
     * 空白脏值会跳过；对仅 AI 模式，若默认留言仍是内置“输入密码才能打开。”则同样改用无密码的兜底语。
     */
    fun effectiveMessage(context: Context, pkg: String): String {
        val p = prefs(context)
        val messages = readMessages(p)
        val custom = messages[pkg]
        if (!custom.isNullOrBlank()) return custom
        val default = messages[DEFAULT_MESSAGE_KEY]
        val normalMode = pkg !in readAiOnlySet(p)
        if (!default.isNullOrBlank()) {
            if (!normalMode && default == BUILTIN_DEFAULT_MESSAGE) return AI_ONLY_FALLBACK_MESSAGE
            return default
        }
        return if (normalMode) BUILTIN_DEFAULT_MESSAGE else AI_ONLY_FALLBACK_MESSAGE
    }

    private fun readMessages(p: SharedPreferences): Map<String, String> {
        val raw = p.getString(KEY_MESSAGES, null) ?: return emptyMap()
        return runCatching {
            Json.parseToJsonElement(raw).jsonObject.mapNotNull { (key, element) ->
                val primitive = element as? JsonPrimitive ?: return@mapNotNull null
                if (primitive is JsonNull) return@mapNotNull null
                val text = primitive.content.trim()
                if (text.isEmpty() || text.length > MAX_MESSAGE_LENGTH) null else key to text
            }.toMap()
        }.getOrElse { emptyMap() }
    }

    private fun encodeMessages(messages: Map<String, String>): String =
        buildJsonObject {
            messages.forEach { (key, value) -> put(key, JsonPrimitive(value)) }
        }.toString()
}
