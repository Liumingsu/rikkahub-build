package me.rerere.rikkahub.data.applock

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 简单的滚动日志，写在应用私有目录，页面里能直接看。 */
object AppLockLog {
    private const val FILE = "applock.log"
    private const val MAX_LINES = 200
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    @Synchronized
    fun d(context: Context, msg: String) {
        runCatching {
            val f = File(context.applicationContext.filesDir, FILE)
            val line = "${fmt.format(Date())} $msg"
            val old = if (f.exists()) f.readLines() else emptyList()
            val next = (old + line).takeLast(MAX_LINES)
            f.writeText(next.joinToString("\n"))
        }
    }

    fun read(context: Context): String = runCatching {
        val f = File(context.applicationContext.filesDir, FILE)
        if (!f.exists()) "还没有日志" else f.readLines().takeLast(60).joinToString("\n")
    }.getOrDefault("读不到日志")
}
