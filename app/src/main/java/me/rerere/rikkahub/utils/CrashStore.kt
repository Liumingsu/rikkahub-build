package me.rerere.rikkahub.utils

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.serialization.Serializable
import me.rerere.rikkahub.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val TAG = "CrashStore"

/**
 * 一份崩溃记录的盘上格式。字段名就是落进 JSON 的键名，只许加不许改；
 * 读取端用的是 [JsonInstant]（ignoreUnknownKeys = true），将来加字段不会让旧文件读不出来。
 */
@Serializable
data class CrashRecord(
    val at: String,
    val atMillis: Long = 0L,
    val versionName: String,
    val versionCode: String,
    val sdk: Int,
    val device: String,
    val thread: String,
    val type: String,
    val stack: String,
    val foreground: Boolean = true,
    val unclean: Boolean = false,
    val note: String = "",
)

/**
 * 一条记录 + 它在盘上的文件。
 * [record] 为空表示这份文件读不出来（写到一半被中断、内容被改坏了），这时只能按 [rawText] 原文展示。
 */
data class CrashEntry(
    val file: File,
    val record: CrashRecord?,
    val rawText: String,
) {
    val at: String
        get() = record?.at?.ifBlank { "时间未知" } ?: "时间未知"

    val version: String
        get() = record?.let { rec ->
            if (rec.versionCode.isNotBlank()) "${rec.versionName}（${rec.versionCode}）" else rec.versionName
        } ?: ""

    /** 列标题：真实崩溃放异常类型，异常退出放那句人话，读取失败放文件名 */
    val title: String
        get() = when {
            record == null -> file.name
            record.unclean || record.note.isNotBlank() -> record.note.ifBlank { "未正常退出" }
            record.type.isNotBlank() -> record.type
            else -> "崩溃（无类型）"
        }

    /** 列表里那一行摘要：堆栈第一行非空内容 */
    val preview: String
        get() = (record?.stack ?: rawText)
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?: "（没有可显示的内容）"
}

/**
 * 崩溃记录的落盘仓库：`filesDir/crash/crash-<yyyyMMdd-HHmmss>.json`。
 *
 * 三个刻意的设计：
 * 1. **同步写**。崩溃之后进程随时会被系统杀掉，协程/异步写会丢，所以用 [FileOutputStream] + `fd.sync()`，
 *    写完才返回。宁可卡几十毫秒，也不能丢现场。
 * 2. **只留最近 5 份**。文件名带时间戳，按名字倒序天然就是「新的在前」。
 * 3. **session.lock 只做辅助**。真正崩溃时 uncaught handler 会把锁删掉，避免同一次事故记两遍；
 *    用户正常退到后台也会删锁。剩下的「锁还在」≈ 上次被强停/被系统在前台带走。
 */
object CrashStore {
    const val DIR_NAME = "crash"
    private const val FILE_PREFIX = "crash-"
    private const val FILE_SUFFIX = ".json"
    private const val UNCLEAN_MARK = "-unclean"
    private const val SESSION_LOCK_NAME = "session.lock"

    /** 留几份 */
    const val KEEP_FILES = 5

    /** 单个文件硬上限：超过就截堆栈（保头部、保前 400KB） */
    private const val MAX_FILE_BYTES = 512 * 1024
    private const val MAX_STACK_CHARS = 400 * 1024

    /** 会话锁距今不足这么久，当成「刚打开就被杀」，不记（避免启动瞬间的清屏误报） */
    private const val UNCLEAN_MIN_GAP_MS = 30_000L

    private val READABLE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun dir(context: Context): File = File(context.filesDir, DIR_NAME)

    fun formatTime(epochMillis: Long): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault())
            .format(READABLE_TIME)

    fun deviceLabel(): String = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}" +
        " / Android ${android.os.Build.VERSION.RELEASE}"

    /**
     * 写一份记录，返回落盘的文件；失败返回 null（调用方自己决定要不要吞掉）。
     * @param suffix 文件名后缀，异常退出用 [UNCLEAN_MARK]
     */
    fun write(context: Context, record: CrashRecord, suffix: String = ""): File? = runCatching {
        val dir = dir(context).apply { mkdirs() }
        var trimmed = record.copy(stack = record.stack.take(MAX_STACK_CHARS))
        var bytes = encode(trimmed)
        // 中文堆栈 + 长消息可能顶破 512KB：每次砍掉 1/4，直到装得下或只剩个头部
        while (bytes.size > MAX_FILE_BYTES && trimmed.stack.length > 1024) {
            trimmed = trimmed.copy(stack = trimmed.stack.take(trimmed.stack.length * 3 / 4))
            bytes = encode(trimmed)
        }
        val file = uniqueFile(dir, trimmed.at, suffix)
        FileOutputStream(file).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        Log.i(TAG, "crash file written: ${file.name} (${bytes.size} bytes)")
        trimToRecent(context)
        file
    }.onFailure { Log.e(TAG, "write crash record failed", it) }.getOrNull()

    private fun encode(record: CrashRecord): ByteArray =
        JsonInstant.encodeToString(CrashRecord.serializer(), record).toByteArray(Charsets.UTF_8)

    private fun uniqueFile(dir: File, at: String, suffix: String): File {
        val stamp = runCatching { LocalDateTime.parse(at, READABLE_TIME).format(FILE_TIME) }
            .getOrElse { LocalDateTime.now().format(FILE_TIME) }
        var candidate = File(dir, "$FILE_PREFIX$stamp$suffix$FILE_SUFFIX")
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$FILE_PREFIX$stamp-$index$suffix$FILE_SUFFIX")
            index++
        }
        return candidate
    }

    private fun trimToRecent(context: Context) {
        val all = allFiles(context)
        if (all.size <= KEEP_FILES) return
        all.drop(KEEP_FILES).forEach { file ->
            runCatching { file.delete() }
                .onSuccess { Log.i(TAG, "rotated out: ${file.name}") }
        }
    }

    private fun allFiles(context: Context): List<File> {
        val files = runCatching { dir(context).listFiles() }.getOrNull() ?: return emptyList()
        return files
            .filter { it.isFile && it.name.startsWith(FILE_PREFIX) && it.name.endsWith(FILE_SUFFIX) }
            .sortedByDescending { it.name }
    }

    /** 最多 [KEEP_FILES] 条，最新的在前。IO 很短（≤5 个小文件），页面里可以直接调 */
    fun list(context: Context): List<CrashEntry> = allFiles(context).map { read(it) }

    fun latest(context: Context): CrashEntry? = list(context).firstOrNull()

    fun read(file: File): CrashEntry {
        val raw = runCatching { file.readText() }.getOrDefault("")
        val record = runCatching { JsonInstant.decodeFromString(CrashRecord.serializer(), raw) }.getOrNull()
        return CrashEntry(file = file, record = record, rawText = raw)
    }

    fun delete(file: File): Boolean = runCatching { file.delete() }.getOrDefault(false)

    /**
     * 给人看的纯文本：头部是「什么时候、哪个版本、什么设备、前台还是后台」，
     * 后面才是原始堆栈。复制/分享/诊断页都用这一份，保证各处看到的内容完全一致。
     */
    fun renderText(entry: CrashEntry): String {
        val record = entry.record
            ?: return entry.rawText.ifBlank { "（这份记录读不出来：${entry.file.name}）" }
        val header = buildString {
            append("时间：").appendLine(record.at)
            append("App 版本：").append(record.versionName)
            append("（versionCode ").append(record.versionCode).appendLine("）")
            append("设备：").append(record.device).appendLine("（SDK ${record.sdk}）")
            append("进程：").appendLine(if (record.thread == "main") "主进程" else record.thread)
            append("类型：").appendLine(if (record.unclean) "异常退出（没有崩溃堆栈）" else record.type)
            append("崩溃时在前台：").appendLine(if (record.foreground) "是" else "否")
            if (record.note.isNotBlank()) append("说明：").appendLine(record.note)
            appendLine()
            appendLine("—— 原始堆栈 ——")
        }
        return header + record.stack
    }

    /** 安全模式页只显示前几行：异常类型 + 顶部几帧，够她判断「这次是不是老问题」。 */
    fun headLines(entry: CrashEntry, maxLines: Int = 12): String =
        renderText(entry).lines().take(maxLines).joinToString("\n")

    fun shareFileName(entry: CrashEntry): String {
        val stamp = runCatching {
            LocalDateTime.parse(entry.record?.at ?: "", READABLE_TIME).format(FILE_TIME)
        }.getOrElse { LocalDateTime.now().format(FILE_TIME) }
        return "elowen-crash-$stamp.txt"
    }

    /** 复制到剪贴板。返回是否成功，页面据此决定 toast 内容 */
    fun copyToClipboard(context: Context, entry: CrashEntry): Boolean = runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Elowen 崩溃信息", renderText(entry)))
        true
    }.getOrDefault(false)

    /**
     * 分享/导出：有缓存目录就附一份 .txt（对方拿到的是文件，粘进聊天工具也不会断行），
     * FileProvider 出任何问题就退回纯文本分享，绝不让用户点了没反应。
     * API 29+ 不能再用 file:// 直接分享，必须走 FileProvider（manifest 里已声明 authorities="${applicationId}.fileprovider"）。
     */
    fun buildShareIntent(context: Context, entry: CrashEntry): Intent {
        val text = renderText(entry)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            val dir = File(context.cacheDir, "crash-share").apply { mkdirs() }
            val file = File(dir, shareFileName(entry))
            file.writeText(text)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            intent.putExtra(Intent.EXTRA_STREAM, uri)
            intent.clipData = ClipData.newRawUri(file.name, uri)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.onFailure { Log.w(TAG, "attach crash file failed, fallback to text only", it) }
        return intent
    }

    // region 会话锁：辅助判断「上次是不是没正常退出」

    /** 进程起来时记一笔。注意顺序：先 [sweepUncleanExit] 结算上一次，再记这一次 */
    fun markSessionStarted(context: Context) {
        runCatching {
            dir(context).mkdirs()
            File(dir(context), SESSION_LOCK_NAME).writeText(System.currentTimeMillis().toString())
        }.onFailure { Log.e(TAG, "markSessionStarted failed", it) }
    }

    fun markSessionStopped(context: Context) {
        runCatching { File(dir(context), SESSION_LOCK_NAME).delete() }
    }

    /**
     * 上次的锁还在，且已经过了 30 秒 → 补一条「异常退出」记录。
     * 真崩溃走不到这里：handler 写完崩溃文件会先把锁删掉；正常退后台也删锁。
     * 所以剩下的基本是「被强停 / 前台被系统带走」（后台被 OOM 杀检测不到，见报告）。
     */
    fun sweepUncleanExit(context: Context) {
        runCatching {
            val lock = File(dir(context), SESSION_LOCK_NAME)
            if (!lock.exists()) return@runCatching
            val startedAt = lock.readText().trim().toLongOrNull() ?: 0L
            lock.delete()
            val now = System.currentTimeMillis()
            if (startedAt <= 0L || now - startedAt < UNCLEAN_MIN_GAP_MS) return@runCatching
            write(
                context = context,
                record = CrashRecord(
                    at = formatTime(now),
                    atMillis = now,
                    versionName = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE.toString(),
                    sdk = android.os.Build.VERSION.SDK_INT,
                    device = deviceLabel(),
                    thread = "未知",
                    type = "UncleanExit",
                    stack = "",
                    foreground = true,
                    unclean = true,
                    note = "上次未正常退出，可能是内存不足或被系统清理（那次启动于 ${formatTime(startedAt)}）",
                ),
                suffix = UNCLEAN_MARK,
            )
        }.onFailure { Log.e(TAG, "sweepUncleanExit failed", it) }
    }

    // endregion
}
