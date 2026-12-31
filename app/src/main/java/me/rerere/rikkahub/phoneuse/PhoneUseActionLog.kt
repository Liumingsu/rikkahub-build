package me.rerere.rikkahub.phoneuse

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一条 Phone Use 动作日志：系统全局动作、节点查找/点击/输入都留痕，失败带原因码。
 * 不记录输入的文字内容，查询文字也只留前 40 个字符。
 */
data class PhoneUseActionEntry(
    val kind: String,
    val target: String,
    val success: Boolean,
    val reason: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Phone Use 动作日志：内存环形缓冲（最多 200 条，单测可直接断言）+ 可选文件 sink。
 * 无障碍服务连接时把 sink 装到应用私有目录的 phoneuse-actions.log；纯 JVM 单测不装 sink。
 */
object PhoneUseActionLog {
    private const val MAX_ENTRIES = 200
    private val entries = ArrayDeque<PhoneUseActionEntry>()

    @Volatile
    private var fileSink: ((PhoneUseActionEntry) -> Unit)? = null

    fun installFileSink(sink: ((PhoneUseActionEntry) -> Unit)?) {
        fileSink = sink
    }

    fun record(entry: PhoneUseActionEntry) {
        synchronized(this) {
            entries.addLast(entry)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
        val sink = fileSink
        if (sink != null) {
            // 日志落盘失败不能影响动作本身的结果回报
            runCatching { sink(entry) }
        }
    }

    @Synchronized
    fun recent(): List<PhoneUseActionEntry> = entries.toList()

    @Synchronized
    fun clear() {
        entries.clear()
    }

    fun format(entry: PhoneUseActionEntry): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(entry.timestampMs))
        val safeTarget = entry.target.replace('\n', ' ').replace('\r', ' ')
        val safeReason = entry.reason?.replace('\n', ' ')?.replace('\r', ' ') ?: "-"
        return "$time kind=${entry.kind} target=\"$safeTarget\" success=${entry.success} reason=$safeReason"
    }
}
