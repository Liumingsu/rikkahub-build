package me.rerere.rikkahub.utils

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import me.rerere.rikkahub.BuildConfig

private const val TAG = "CrashHandler"
private const val PREFS_NAME = "crash_handler"
private const val KEY_CRASHED = "crashed"
private const val KEY_STACKTRACE = "stacktrace"

/**
 * 崩溃兜底。两层：
 * 1. **落盘**（新的、主要的）：交给 [CrashStore] 在 `filesDir/crash` 下每份写成一个 json，属于 App 自己的私有文件，
 *    卸载才没了，重启还在，导得出来。
 * 2. **启动标记**（旧的、保留）：SharedPreferences 里只留一个布尔 + 堆栈前 8000 字符，
 *    只为让「启动时判断上次崩没崩」这件事保持原样，不再往里塞完整堆栈（SharedPreferences 不适合存大文本）。
 *
 * 两个接口都给：老的 [hasCrashed]/[getStackTrace]/[clearCrashed] 一个字没改，新代码用 [CrashStore]。
 */
object CrashHandler {
    /** 崩溃发生时没机会再查生命周期，所以平时挂个开关，崩溃线程里直接读 */
    @Volatile
    private var appInForeground: Boolean = false

    fun install(context: Context) {
        val appContext = context.applicationContext
        // 顺序要紧：先结算上一次会话留下的锁，再给这一次记锁
        CrashStore.sweepUncleanExit(appContext)
        CrashStore.markSessionStarted(appContext)
        watchLifecycle(appContext)

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            // 自己先记：写盘是同步的，耗时几十毫秒可以接受；不能让系统的 handler 先跑（它可能直接杀进程）
            markCrashed(appContext, thread, throwable)
            defaultHandler?.uncaughtException(thread, throwable)
        }
        Log.i(TAG, "crash handler installed, crash dir = ${CrashStore.dir(appContext)}")
    }

    /**
     * 退到后台 = 这次会话算正常结束（锁删掉），这样下次启动就不会误报「异常退出」。
     * 反过来说：后台被系统 OOM 杀掉的，这里也删了锁，检测不到（已知限制，写进报告，不假装能解决）。
     */
    private fun watchLifecycle(appContext: Context) {
        runCatching {
            ProcessLifecycleOwner.get().lifecycle.addObserver(
                LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> appInForeground = true
                        Lifecycle.Event.ON_STOP -> {
                            appInForeground = false
                            CrashStore.markSessionStopped(appContext)
                        }
                        else -> Unit
                    }
                }
            )
        }.onFailure { Log.e(TAG, "watchLifecycle failed", it) }
    }

    private fun markCrashed(context: Context, thread: Thread, throwable: Throwable) {
        runCatching {
            val stack = throwable.stackTraceToString()
            val type = throwable::class.java.name
            val now = System.currentTimeMillis()

            // 新的：落盘（同步写，尽力而为，失败不影响下面的旧标记）
            CrashStore.write(
                context = context,
                record = CrashRecord(
                    at = CrashStore.formatTime(now),
                    atMillis = now,
                    versionName = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE.toString(),
                    sdk = android.os.Build.VERSION.SDK_INT,
                    device = CrashStore.deviceLabel(),
                    thread = thread.name,
                    type = type,
                    stack = stack,
                    foreground = appInForeground,
                    unclean = false,
                ),
            )
            // 已经落盘了，锁要删掉，否则下次启动会多记一条「异常退出」，同一次事故记两遍
            CrashStore.markSessionStopped(context)

            // 旧的：启动标记 + 截断堆栈，保持老行为不变
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
                putBoolean(KEY_CRASHED, true)
                putString(KEY_STACKTRACE, stack.take(MAX_STACKTRACE_LENGTH))
            }
        }.onFailure { Log.e(TAG, "markCrashed failed", it) }
    }

    fun hasCrashed(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CRASHED, false)
    }

    fun getStackTrace(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_STACKTRACE, "") ?: ""
    }

    fun clearCrashed(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            remove(KEY_CRASHED)
            remove(KEY_STACKTRACE)
        }
    }

    private const val MAX_STACKTRACE_LENGTH = 8000
}
