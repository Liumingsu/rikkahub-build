package me.rerere.rikkahub.data.applock

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 应用锁的本地可读日志，写入应用私有目录 filesDir/applock.log，不上传、不参与云同步。
 *
 * 记录范围：模型调用 lock/unlock/set_message/set_pin、用户在设置页与锁屏层的锁定/解锁/设置变更、
 * 前台拦截命中、到期或受保护应用的自动清理。单行只记动作与包名/应用名，不写入 PIN、
 * 也不写入留言全文（留言是用户可见内容，不是密钥；仍避免在日志里重复）。
 */
object AppLockLog {
    private const val FILE_NAME = "applock.log"
    private const val MAX_LINES = 200

    @Synchronized
    fun d(context: Context, message: String) {
        runCatching {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val lines = (if (file.exists()) file.readLines() else emptyList())
                .filter { it.isNotBlank() }
                .toMutableList()
            lines.add("$stamp $message")
            while (lines.size > MAX_LINES) {
                lines.removeAt(0)
            }
            file.writeText(lines.joinToString("\n") + "\n")
        }
    }

    /**
     * 读取最近日志，最新一条在最前，便于设置页直接展示。
     *
     * @param limit 最多返回多少条，默认 60，最大 200。
     */
    @Synchronized
    fun read(context: Context, limit: Int = 60): String {
        return runCatching {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            if (!file.exists()) return@runCatching "还没有应用锁记录。"
            val lines = file.readLines().filter { it.isNotBlank() }
            if (lines.isEmpty()) {
                "还没有应用锁记录。"
            } else {
                lines.takeLast(limit.coerceIn(1, MAX_LINES)).reversed().joinToString("\n")
            }
        }.getOrDefault("读取应用锁记录失败，请稍后再试。")
    }
}
