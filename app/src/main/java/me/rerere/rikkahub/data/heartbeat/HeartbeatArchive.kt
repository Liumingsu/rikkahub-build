package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid
import java.security.MessageDigest

/**
 * 一条从 Continuity 导出的心跳。
 *
 * 原文就存在这台手机里：不联网，也不会发给对话里的模型。
 * [id] 是日期和原文的指纹，重复导入同一份导出时会认出旧记录。
 */
@Serializable
data class HeartbeatRecord(
    val id: String = "",
    val index: Int = 0,
    val dateLabel: String = "",
    val date: String = "",
    val dateEstimated: Boolean = false,
    val text: String = "",
    val importedAt: Long = 0L,
)

data class HeartbeatImportResult(
    val added: Int,
    val skipped: Int,
    val total: Int,
)

@Serializable
private data class HeartbeatExportFile(
    val items: List<HeartbeatExportItem> = emptyList(),
)

@Serializable
private data class HeartbeatExportItem(
    val index: Int = 0,
    @SerialName("date_label") val dateLabel: String = "",
    val date: String = "",
    @SerialName("date_is_estimated") val dateEstimated: Boolean = false,
    val text: String = "",
)

@Serializable
private data class HeartbeatArchiveState(
    val records: List<HeartbeatRecord> = emptyList(),
)

/**
 * Continuity 心跳 JSON 的读取器。只做纯文本解析，不接触界面，方便单独验证。
 */
object HeartbeatArchiveParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * 返回文件里的每一条心跳；空白条目会被跳过。
     * 文件不是心跳导出时抛出 [IllegalArgumentException]，界面直接把原因显示给用户。
     */
    fun parse(raw: String): List<HeartbeatRecord> {
        val payload = raw.trim().removePrefix("\uFEFF")
        if (payload.isEmpty()) throw IllegalArgumentException("这个文件是空的。")
        val parsed = try {
            json.decodeFromString<HeartbeatExportFile>(payload)
        } catch (error: Exception) {
            throw IllegalArgumentException("没有认出心跳导出文件，请选择从 Continuity 导出的 JSON 文件。", error)
        }
        if (parsed.items.isEmpty()) throw IllegalArgumentException("文件里没有心跳记录。")
        val importedAt = System.currentTimeMillis()
        val records = parsed.items.mapIndexedNotNull { position, item ->
            val text = item.text.trim()
            if (text.isEmpty()) return@mapIndexedNotNull null
            val date = item.date.trim()
            HeartbeatRecord(
                id = fingerprint(date, text),
                index = item.index.takeIf { it > 0 } ?: (position + 1),
                dateLabel = item.dateLabel.trim().ifEmpty { date.ifEmpty { "日期未记录" } },
                date = date,
                dateEstimated = item.dateEstimated,
                text = text,
                importedAt = importedAt,
            )
        }
        if (records.isEmpty()) throw IllegalArgumentException("文件里没有可查看的心跳内容。")
        return records
    }

    private fun fingerprint(date: String, text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$date\u0000$text".toByteArray(Charsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            for (byte in digest) {
                append("%02x".format(byte.toInt() and 0xFF))
            }
        }
        return "hb-${hex.take(24)}"
    }
}

/**
 * 心跳册：存在 filesDir/heartbeat/records.json。
 *
 * 只在导入时追加新记录；重复记录靠指纹跳过。文件写成功后才更新内存缓存。
 */
object HeartbeatArchiveStore {
    private const val FILE = "heartbeat/records.json"
    private const val TAG = "HeartbeatArchiveStore"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val order = compareByDescending<HeartbeatRecord> { it.date }
        .thenBy { it.index }
        .thenByDescending { it.importedAt }

    private val caches = java.util.concurrent.ConcurrentHashMap<Uuid, HeartbeatArchiveState>()

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, FILE)

    @Synchronized
    fun load(context: Context, assistantId: Uuid): List<HeartbeatRecord> {
        caches[assistantId]?.let { return it.records }
        val target = file(context, assistantId)
        val parsed = if (!target.exists()) {
            HeartbeatArchiveState()
        } else {
            runCatching {
                json.decodeFromString<HeartbeatArchiveState>(target.readText())
            }.getOrElse { error ->
                Log.w(TAG, "心跳册读取失败，另存损坏文件后按空册继续", error)
                runCatching {
                    val backup = File(target.parentFile, "${target.name}.corrupt-${System.currentTimeMillis()}")
                    target.copyTo(backup, overwrite = false)
                }
                HeartbeatArchiveState()
            }
        }
        val sorted = parsed.copy(records = parsed.records.sortedWith(order))
        caches[assistantId] = sorted
        return sorted.records
    }

    /**
     * 合并一次导入。与现有记录相同的心跳（包括同一批里重复出现的）会被跳过。
     */
    @Synchronized
    fun import(context: Context, assistantId: Uuid, incoming: List<HeartbeatRecord>): HeartbeatImportResult {
        val current = load(context, assistantId)
        val known = current.mapTo(HashSet()) { it.id }
        val fresh = incoming.filter { it.id.isNotBlank() && it.text.isNotBlank() && known.add(it.id) }
        if (fresh.isEmpty()) {
            return HeartbeatImportResult(added = 0, skipped = incoming.size, total = current.size)
        }
        val next = HeartbeatArchiveState(records = (current + fresh).sortedWith(order))
        writeTextAtomic(file(context, assistantId), json.encodeToString(HeartbeatArchiveState.serializer(), next))
        caches[assistantId] = next
        return HeartbeatImportResult(
            added = fresh.size,
            skipped = incoming.size - fresh.size,
            total = next.records.size,
        )
    }

    private fun writeTextAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                Log.w(TAG, "心跳册原子替换失败，退回直接写入")
                target.writeText(text)
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }
}

/** 一条心跳里可以单独排版的内容。 */
sealed interface HeartbeatSection {
    /** 先生自己的思考。 */
    data class Thought(val text: String) : HeartbeatSection
    /** 思考、工具之外留下的正文。 */
    data class Plain(val text: String) : HeartbeatSection
    /** 一次工具调用：名字、输入、输出。 */
    data class Tool(val name: String, val input: String, val output: String) : HeartbeatSection
    /** `[sleep: Nmin]`：心跳末尾的睡眠间隔。 */
    data class Sleep(val minutes: Int?, val raw: String) : HeartbeatSection
}

private val SLEEP_MINUTES = Regex("""\[sleep:\s*(\d+)\s*min]""")
private val DURATION_LINE = Regex("""\d+\s*min""")

private fun isToolLine(lines: List<String>, index: Int): Boolean =
    index + 1 < lines.size && lines[index + 1].trim() == "输入" && lines[index].trim().isNotEmpty()

/**
 * 把导出的整段文本轻轻排成“思绪 / 工具 / 间隔”几块。只做展示分段，不改动原文；
 * 详情页的“复制全文”仍然复制原样的 [HeartbeatRecord.text]。
 */
fun heartbeatSections(text: String): List<HeartbeatSection> {
    if (text.isBlank()) return emptyList()
    val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val result = ArrayList<HeartbeatSection>()
    val plainBuffer = StringBuilder()
    fun flushPlain() {
        val plain = plainBuffer.toString().trim()
        if (plain.isNotEmpty()) result.add(HeartbeatSection.Plain(plain))
        plainBuffer.clear()
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed == "Thinking" -> {
                flushPlain()
                i += 1
                val thought = StringBuilder()
                while (i < lines.size) {
                    val current = lines[i]
                    val currentTrim = current.trim()
                    if (currentTrim == "Thinking" || currentTrim.startsWith("[sleep:")) break
                    if (isToolLine(lines, i)) break
                    thought.append(current).append('\n')
                    i += 1
                }
                val block = thought.toString().trim()
                if (block.isNotEmpty()) result.add(HeartbeatSection.Thought(block))
            }
            isToolLine(lines, i) -> {
                flushPlain()
                val name = trimmed
                i += 2
                val input = StringBuilder()
                var outputMarkerFound = false
                while (i < lines.size) {
                    val current = lines[i]
                    val currentTrim = current.trim()
                    if (currentTrim == "输出") {
                        outputMarkerFound = true
                        i += 1
                        break
                    }
                    if (currentTrim == "Thinking" || currentTrim.startsWith("[sleep:")) break
                    if (isToolLine(lines, i)) break
                    input.append(current).append('\n')
                    i += 1
                }
                val output = StringBuilder()
                if (outputMarkerFound) {
                    while (i < lines.size) {
                        val current = lines[i]
                        val currentTrim = current.trim()
                        if (currentTrim == "Thinking" || currentTrim.startsWith("[sleep:")) break
                        if (isToolLine(lines, i)) break
                        output.append(current).append('\n')
                        i += 1
                    }
                }
                result.add(
                    HeartbeatSection.Tool(
                        name = name.ifBlank { "工具" },
                        input = input.toString().trim(),
                        output = output.toString().trim(),
                    )
                )
            }
            trimmed.startsWith("[sleep:") -> {
                flushPlain()
                val minutes = SLEEP_MINUTES.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()
                result.add(HeartbeatSection.Sleep(minutes, trimmed))
                i += 1
                // 紧接着的 `55 min` 只是间隔的回声，不再当成正文重复展示。
                if (i < lines.size && DURATION_LINE.matches(lines[i].trim())) i += 1
            }
            else -> {
                plainBuffer.append(line).append('\n')
                i += 1
            }
        }
    }
    flushPlain()
    return result
}

/** 列表卡片上的一小段预览：优先用第一段思绪，没有思绪时用正文或工具名。 */
fun heartbeatPreview(text: String, limit: Int = 120): String {
    val sections = heartbeatSections(text)
    val source = sections.filterIsInstance<HeartbeatSection.Thought>()
        .firstOrNull { it.text.isNotBlank() }
        ?.text
        ?: sections.filterIsInstance<HeartbeatSection.Plain>()
            .firstOrNull { it.text.isNotBlank() }
            ?.text
        ?: sections.filterIsInstance<HeartbeatSection.Tool>()
            .firstOrNull()
            ?.let { "调用了 ${it.name}" }
        ?: "这一段心跳没有留下文字"
    val readable = source.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != "{" && it != "}" && it != "[" && it != "]" }
        .joinToString(" ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .ifEmpty { "这一段心跳没有留下文字" }
    return if (readable.length > limit) {
        readable.take(limit - 1).trimEnd() + "…"
    } else {
        readable
    }
}
