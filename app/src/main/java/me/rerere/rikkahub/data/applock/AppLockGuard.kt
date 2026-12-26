package me.rerere.rikkahub.data.applock

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * 应用锁的前台拦截器。
 *
 * 边界：前台应用由无障碍服务的窗口事件送进来，命中被锁应用就顶回桌面并尽量盖上锁屏悬浮层。
 * 这只是无障碍前台拦截，不是系统级强制；用户关闭无障碍、系统回收服务或强行停止本应用后就会失效。
 *
 * 行为：
 * - 普通密码模式（requirePin=true）：悬浮层里可输 PIN 解锁，成功后放行 60 秒（锁保留）、拉起目标应用；
 *   点“回桌面”只关闭悬浮层，不放行；也可回对话让模型 unlock。无密码/无悬浮窗权限时只提醒，不展示假输入框。
 * - 仅 AI 可解除模式（requirePin=false）：悬浮层只有应用图标、留言、边界说明与“回桌面”逃生按钮，
 *   没有任何 PIN 键盘、指纹或自助解锁回调；模型 unlock 是唯一解除路径（本模式不设自动到期）。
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

    /** 最近一次 attach 的应用上下文，仅用于 detach 时写本地日志；不持有 Activity。 */
    @Volatile
    private var lastContextApp: Context? = null

    fun attach(s: AccessibilityService) {
        val app = s.applicationContext
        lastContextApp = app
        service = s
        AppLockLog.d(app, "[服务] 无障碍前台检测已连接")
    }

    fun detach() {
        val wasAttached = service != null
        val app = service?.applicationContext ?: lastContextApp
        service = null
        runCatching { AppLockOverlay.hide() }
        if (wasAttached && app != null) {
            AppLockLog.d(app, "[服务] 无障碍前台检测已断开（拦截暂停）")
        }
    }

    /** 无障碍服务有没有被系统连上。 */
    fun isServiceReady(): Boolean = service != null

    /** 手动触发一次拦截，用来验证权限和悬浮窗是否正常（会先清掉该应用的放行期与重入节流）。 */
    fun forceCheck(context: Context, pkg: String) {
        graceUntil.remove(pkg)
        lastInterceptAt = 0L
        onForeground(context, pkg)
    }

    fun goHome() {
        runCatching {
            service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }.onFailure { Log.w(TAG, "goHome failed", it) }
    }

    /**
     * 给这个应用一段免打扰时间。
     *
     * 只应由两条路径调用：普通模式 PIN 解锁成功、模型调用 unlock 动作。
     * 仅 AI 模式没有任何用户自助放行路径；[onUserUnlocked] 在放行前还会再次核对模式。
     */
    fun grantGrace(pkg: String, durationMs: Long = GRACE_MS) {
        graceUntil[pkg] = System.currentTimeMillis() + durationMs
    }

    /** 锁住的应用被切到前台时调用。 */
    fun onForeground(context: Context, pkg: String?) {
        if (pkg.isNullOrBlank()) return
        val app = context.applicationContext
        lastContextApp = app
        if (pkg == app.packageName) return

        // isLocked 内部完成：受保护应用清理、普通模式到期自动解除、仅 AI 模式脏到期字段清理。
        if (!AppLockStore.isLocked(app, pkg)) return
        if (System.currentTimeMillis() < (graceUntil[pkg] ?: 0L)) return

        val now = System.currentTimeMillis()
        if (now - lastInterceptAt < REENTRY_GUARD_MS) return
        lastInterceptAt = now

        val label = appLabel(app, pkg)
        val requirePin = AppLockStore.requirePin(app, pkg)
        val modeText = if (requirePin) "普通模式" else "仅先生可解除"
        AppLockLog.d(app, "[拦截] ${label}($pkg) 被打开，已顶回桌面（$modeText）")

        // 先顶回桌面，再尝试悬浮层；没有悬浮窗权限时退回通知提醒。
        goHome()

        if (AppLockOverlay.canShow(app)) {
            val shown = AppLockOverlay.show(
                context = app,
                pkg = pkg,
                onUnlocked = { unlockedPkg -> onUserUnlocked(app, unlockedPkg) },
                onGiveUp = {
                    // 用户点了“回桌面”撤下悬浮层后，清掉重入节流：若马上再次点开被锁应用，必须立刻重新拦截。
                    lastInterceptAt = 0L
                    AppLockLog.d(app, "[锁屏] 用户从锁屏层回桌面，锁保留 $pkg")
                },
                onExpired = { expiredPkg -> onLockExpired(app, expiredPkg) },
            )
            if (shown) {
                AppLockLog.d(app, "[锁屏] 已显示悬浮层 ${label}($pkg)")
                return
            }
            AppLockLog.d(app, "[锁屏] 悬浮层添加失败，改用通知提醒 $pkg")
        } else {
            AppLockLog.d(app, "[锁屏] 未授予悬浮窗权限，改用通知提醒 $pkg")
        }
        AppLockNotifier.notifyLocked(app, pkg)
    }

    /**
     * 普通模式在悬浮层里输对 PIN 后的回调。
     * 再次核对锁仍存在且是普通模式：仅 AI 模式即使被误回调也绝不授予放行期。
     */
    private fun onUserUnlocked(app: Context, pkg: String) {
        if (!AppLockStore.isLocked(app, pkg)) return
        if (!AppLockStore.requirePin(app, pkg)) {
            AppLockLog.d(app, "[拦截] 拒绝非普通模式的自助解锁回调 $pkg")
            return
        }
        val label = appLabel(app, pkg)
        grantGrace(pkg, GRACE_MS)
        AppLockLog.d(app, "[用户] 输入密码解锁 ${label}($pkg)，放行 ${GRACE_MS / 1000} 秒（锁保留）")
        launchApp(app, pkg)
    }

    /** 普通模式自动到期、悬浮层定时器撤下后的回调；Store 已在 isLocked 里完成解锁与日志。 */
    private fun onLockExpired(app: Context, pkg: String) {
        if (AppLockStore.isLocked(app, pkg)) return
        val label = appLabel(app, pkg)
        AppLockLog.d(app, "[到期] ${label}($pkg) 自动解除，悬浮层已撤下")
    }

    private fun appLabel(app: Context, pkg: String): String = runCatching {
        val pm = app.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun launchApp(app: Context, pkg: String) {
        runCatching {
            val intent = app.packageManager.getLaunchIntentForPackage(pkg) ?: return@runCatching
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            app.startActivity(intent)
        }.onFailure {
            Log.w(TAG, "launch after unlock failed", it)
            AppLockLog.d(app, "[解锁] 拉起 $pkg 失败；仍在 ${GRACE_MS / 1000} 秒放行期内，可手动重新打开")
        }
    }
}
