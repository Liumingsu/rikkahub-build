package me.rerere.rikkahub.data.applock

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * 应用锁的拦截器。
 *
 * 前台应用由无障碍服务的窗口事件送进来；命中被锁的应用就弹解锁页。
 * 解锁后有 60 秒宽限，避免切个后台再回来又被拦。
 */
object AppLockGuard {
    private const val TAG = "AppLockGuard"
    private const val GRACE_MS = 60_000L
    private const val REENTRY_GUARD_MS = 1_000L

    @Volatile
    private var service: AccessibilityService? = null

    private val graceUntil = ConcurrentHashMap<String, Long>()

    @Volatile
    private var lastInterceptAt = 0L

    fun attach(s: AccessibilityService) {
        service = s
    }

    fun detach() {
        service = null
    }

    /** 无障碍服务有没有被系统连上。 */
    fun isServiceReady(): Boolean = service != null

    /** 手动触发一次拦截，用来验证权限和悬浮窗是否正常。 */
    fun forceCheck(context: Context, pkg: String) {
        graceUntil.remove(pkg)
        onForeground(context, pkg)
    }

    fun goHome() {
        runCatching {
            service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }.onFailure { Log.w(TAG, "goHome failed", it) }
    }

    /** 用户输对密码后调用，给这个应用一段免打扰时间。 */
    fun grantGrace(pkg: String, durationMs: Long = GRACE_MS) {
        graceUntil[pkg] = System.currentTimeMillis() + durationMs
    }

    /** 锁住的应用被切到前台时调用。 */
    fun onForeground(context: Context, pkg: String?) {
        if (pkg.isNullOrBlank()) return
        val app = context.applicationContext
        if (pkg == app.packageName) return
        if (AppLockStore.lockedPackages(app).isEmpty()) return
        if (!AppLockStore.isLocked(app, pkg)) return
        if (System.currentTimeMillis() < (graceUntil[pkg] ?: 0L)) return

        val now = System.currentTimeMillis()
        if (now - lastInterceptAt < REENTRY_GUARD_MS) return
        lastInterceptAt = now

        Log.i(TAG, "lock hit: $pkg")
        AppLockLog.d(app, "命中被锁应用 " + pkg)

        // 被锁应用一律顶回桌面，提醒用户去聊天里跟小机说
        goHome()
        AppLockLog.d(app, "已顶回桌面：" + pkg)
        AppLockNotifier.notifyLocked(app, pkg)
        return
    }
}
