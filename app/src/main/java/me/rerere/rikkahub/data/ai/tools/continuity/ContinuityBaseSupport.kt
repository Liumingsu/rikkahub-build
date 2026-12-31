@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package me.rerere.rikkahub.data.ai.tools.continuity

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.document.DocxParser
import me.rerere.document.EpubParser
import me.rerere.document.PdfParser
import me.rerere.document.PptxParser
import me.rerere.search.SearchResult
import me.rerere.search.SearchService
import me.rerere.search.SearchServiceOptions
import me.rerere.workspace.WorkspaceShellStatus
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

/**
 * Continuity 基础工具的实现辅助代码。
 *
 * 这里刻意不依赖任何新建的数据库表 / 新依赖：
 * - 会话原文读取复用 [ConversationRepository]；
 * - 搜索 / 抓取复用已配置的 [SearchService] 与 Koin 中的 OkHttpClient；
 * - Python 复用工作区命令执行通道；
 * - 书签存 SharedPreferences 里的 JSON（按 assistant.id 隔离）。
 *
 * 所有网络 / 文件 / 工作区 I/O 都在 Dispatchers.IO 上执行；错误以可读文本返回
 * （由 ContinuityBaseTools.kt 的 jsonTool 统一兜底），CancellationException 原样抛出。
 */

internal const val MAX_READ_FILE_BYTES = 64 * 1024
private const val MAX_READ_DOCUMENT_BYTES = 20 * 1024 * 1024

private const val MAX_SEARCH_OUTPUT = 12_000
private const val MAX_FETCH_CHARS = 12_000
private const val MAX_FETCH_BYTES = 256 * 1024
private const val MAX_FEED_BYTES = 1024 * 1024
private const val MAX_READ_CHARS = 12_000
private const val MAX_LINE_CHARS = 4_000
private const val MAX_NEWS_OUTPUT = 12_000
private const val MAX_PYTHON_OUTPUT = 8_000
private const val MAX_WIDGET_CHARS = 16_000
private const val MAX_WIDGET_CODE = 8_000
private const val MAX_BOOKMARKS = 500
private const val MAX_REWIND_CHARS = 14_000

private const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0 Mobile Safari/537.36 RikkaHub-Continuity/1.0"
private const val RSS_USER_AGENT = "RikkaHub-Continuity/1.0 (Android; RSS reader)"

private const val PACKAGE_NAME = "me.rerere.rikkahub"

private val BOOKMARK_PREFS_NAME = "${PACKAGE_NAME}.continuous_bookmarks"

// ---------------------------------------------------------------------------
// JSON 参数读取
// ---------------------------------------------------------------------------

internal fun JsonElement.argsObject(): JsonObject =
    this as? JsonObject ?: throw IllegalArgumentException("参数必须是 JSON 对象。")

internal fun JsonObject.textArg(name: String): String? {
    val element = this[name] ?: return null
    if (element is kotlinx.serialization.json.JsonNull) return null
    return (element as? JsonPrimitive)?.contentOrNull
}

internal fun JsonObject.intArg(name: String): Int? {
    val element = this[name] ?: return null
    if (element is kotlinx.serialization.json.JsonNull) return null
    return (element as? JsonPrimitive)?.intOrNull
}

// ---------------------------------------------------------------------------
// 通用小工具
// ---------------------------------------------------------------------------

/** 与 runCatching 类似，但 CancellationException 必须原样抛出，不能被吞成错误文本。 */
private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

private fun Throwable.readableMessage(): String {
    val message = message?.trim().orEmpty()
    if (message.isNotEmpty()) return message
    val causeMessage = cause?.message?.trim().orEmpty()
    if (causeMessage.isNotEmpty()) return causeMessage
    return javaClass.simpleName.ifBlank { "未知错误" }
}

private fun shorten(text: String, maxLength: Int): String {
    if (maxLength <= 0) return ""
    if (text.length <= maxLength) return text
    var end = maxLength
    if (end > 0 && text[end - 1].isHighSurrogate()) end -= 1
    return text.substring(0, end).trimEnd() + "…"
}

private fun capText(text: String, maxLength: Int, note: String = "…（内容过长，已截断）"): String {
    if (text.length <= maxLength) return text
    return shorten(text, maxLength) + "\n" + note
}

private fun formatEpochMillis(millis: Long): String = try {
    Instant.ofEpochMilli(millis)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
} catch (e: Exception) {
    millis.toString()
}

// ---------------------------------------------------------------------------
// bookmark：SharedPreferences 中的本地 JSON 书签，按 character（assistant.id）隔离
// ---------------------------------------------------------------------------

@Serializable
internal data class BookmarkEntry(
    val id: String,
    val characterId: String,
    val content: String,
    val note: String = "",
    val source: String = "",
    val conversationId: String? = null,
    val messageId: String? = null,
    val createdAt: Long = 0L,
)

internal class BookmarkStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(BOOKMARK_PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private fun entriesKey(characterId: String) = "entries_$characterId"

    private fun load(characterId: String): List<BookmarkEntry> = try {
        prefs.getString(entriesKey(characterId), null)
            ?.let { json.decodeFromString<List<BookmarkEntry>>(it) }
            ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    private fun persist(characterId: String, entries: List<BookmarkEntry>) {
        prefs.edit(commit = true) {
            putString(entriesKey(characterId), json.encodeToString(entries))
        }
    }

    private fun nextSequence(): Long {
        val current = prefs.getLong(KEY_NEXT_SEQUENCE, 1L)
        prefs.edit(commit = true) { putLong(KEY_NEXT_SEQUENCE, current + 1) }
        return current
    }

    /** 保存一条书签；entry.id 为空时分配新的 #bm_N，非空且存在时覆盖原内容（保留 createdAt）。 */
    fun save(entry: BookmarkEntry): BookmarkEntry = synchronized(lock) {
        val existing = load(entry.characterId).toMutableList()
        val existingIndex = if (entry.id.isNotBlank()) {
            existing.indexOfFirst { it.id == entry.id }
        } else {
            -1
        }
        if (existingIndex >= 0) {
            val updated = entry.copy(createdAt = existing[existingIndex].createdAt)
            existing[existingIndex] = updated
            persist(entry.characterId, existing)
            updated
        } else {
            var sequence = nextSequence()
            var newId = "bm_$sequence"
            while (existing.any { it.id == newId }) {
                sequence = nextSequence()
                newId = "bm_$sequence"
            }
            val saved = entry.copy(
                id = newId,
                createdAt = if (entry.createdAt > 0) entry.createdAt else System.currentTimeMillis(),
            )
            existing.add(0, saved)
            persist(entry.characterId, existing.take(MAX_BOOKMARKS))
            saved
        }
    }

    fun list(characterId: String, limit: Int = 50): List<BookmarkEntry> = synchronized(lock) {
        load(characterId)
            .sortedByDescending { it.createdAt }
            .take(limit.coerceAtLeast(1))
    }

    fun count(characterId: String): Int = synchronized(lock) {
        load(characterId).size
    }

    fun delete(characterId: String, id: String): Boolean = synchronized(lock) {
        val existing = load(characterId)
        val remaining = existing.filterNot { it.id == id }
        if (remaining.size == existing.size) {
            false
        } else {
            persist(characterId, remaining)
            true
        }
    }

    companion object {
        private const val KEY_NEXT_SEQUENCE = "next_sequence"
        private val lock = Any()
    }
}

internal suspend fun bookmarkForTool(context: Context, characterId: String, params: JsonObject): String {
    val store = BookmarkStore(context)
    val action = params.textArg("action")?.trim()?.lowercase().orEmpty().ifEmpty { "save" }
    return when (action) {
        "save", "add" -> {
            val content = params.textArg("content")?.trim().orEmpty()
            if (content.isEmpty()) throw IllegalArgumentException("action=save 时 content 必填。")
            val saved = store.save(
                BookmarkEntry(
                    id = "",
                    characterId = characterId,
                    content = content,
                    note = params.textArg("note")?.trim().orEmpty(),
                    source = params.textArg("source")?.trim().orEmpty(),
                    conversationId = params.textArg("conversation_id")?.trim()?.takeIf { it.isNotEmpty() },
                    messageId = params.textArg("message_id")?.trim()?.takeIf { it.isNotEmpty() },
                    createdAt = System.currentTimeMillis(),
                )
            )
            buildString {
                append("已保存书签 #").append(saved.id).append("（").append(characterId).append(" 的本地书签）\n")
                append("内容：").append(shorten(saved.content, 160)).append("\n")
                if (saved.note.isNotBlank()) append("备注：").append(saved.note).append("\n")
                if (saved.source.isNotBlank()) append("来源：").append(saved.source).append("\n")
                if (!saved.conversationId.isNullOrBlank()) {
                    append("会话：").append(saved.conversationId)
                    if (!saved.messageId.isNullOrBlank()) append(" / 消息 ").append(saved.messageId)
                    append("\n")
                }
                append("当前共 ").append(store.count(characterId)).append(" 条书签。之后可用 action=list 查看，action=delete + id 删除。")
            }.trim()
        }

        "list" -> {
            val limit = (params.intArg("limit") ?: 20).coerceIn(1, 50)
            val entries = store.list(characterId, limit)
            if (entries.isEmpty()) {
                "当前角色还没有书签。用 action=save 并提供 content 保存一条。"
            } else {
                buildString {
                    append("书签列表（").append(characterId).append("，最近 ").append(entries.size).append(" 条）：\n")
                    entries.forEach { entry ->
                        append("\n").append(formatBookmarkEntry(entry)).append("\n")
                    }
                }.trim()
            }
        }

        "delete" -> {
            val id = params.textArg("id")?.trim().orEmpty()
            if (id.isEmpty()) throw IllegalArgumentException("action=delete 时 id 必填（如 bm_1）。")
            if (store.delete(characterId, id)) {
                "已删除书签 #$id。"
            } else {
                "未找到书签 #$id（可能已删除，或不属于当前角色）。"
            }
        }

        else -> throw IllegalArgumentException("未知的 action：$action。可用：save（默认）/ list / delete。")
    }
}

private fun formatBookmarkEntry(entry: BookmarkEntry): String = buildString {
    append("#").append(entry.id).append("  ").append(formatEpochMillis(entry.createdAt)).append("\n")
    append("内容：").append(shorten(entry.content, 600)).append("\n")
    if (entry.note.isNotBlank()) append("备注：").append(entry.note).append("\n")
    if (entry.source.isNotBlank()) append("来源：").append(entry.source).append("\n")
    if (!entry.conversationId.isNullOrBlank()) {
        append("会话：").append(entry.conversationId)
        if (!entry.messageId.isNullOrBlank()) append(" / 消息 ").append(entry.messageId)
        append("\n")
    }
}

// ---------------------------------------------------------------------------
// rewind：回看当前会话的原文
// ---------------------------------------------------------------------------

internal suspend fun rewindForTool(conversationId: Uuid?, queryRaw: String?, turnsRaw: Int?): String {
    if (conversationId == null) {
        throw IllegalStateException("当前没有绑定会话，无法回看原文；请在聊天会话中调用 rewind。")
    }
    val repository = try {
        GlobalContext.get().get<ConversationRepository>()
    } catch (e: Exception) {
        throw IllegalStateException("会话存储暂不可用：${e.readableMessage()}")
    }
    val conversation = repository.getConversationById(conversationId)
        ?: throw IllegalStateException("找不到当前会话（可能尚未保存），暂时无法回看原文。")

    data class RewindEntry(val index: Int, val role: String, val text: String, val time: String)

    val entries = mutableListOf<RewindEntry>()
    conversation.currentMessages.forEachIndexed { zeroBasedIndex, message ->
        val role = when (message.role) {
            MessageRole.USER -> "用户"
            MessageRole.ASSISTANT -> "助手"
            else -> null
        } ?: return@forEachIndexed
        val text = message.parts
            .filterIsInstance<UIMessagePart.Text>()
            .joinToString("\n") { it.text }
            .trim()
        if (text.isEmpty()) return@forEachIndexed
        val stamp = message.createdAt.toString().replace('T', ' ').take(16)
        entries += RewindEntry(zeroBasedIndex + 1, role, text, stamp)
    }
    if (entries.isEmpty()) {
        return "当前会话里还没有可回看的用户/助手文本原文。"
    }

    val query = queryRaw?.trim().orEmpty()
    if (query.isNotEmpty()) {
        val keywords = query.lowercase()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .distinct()
        val matched = entries.filter { entry ->
            val haystack = entry.text.lowercase()
            keywords.all { haystack.contains(it) }
        }
        if (matched.isEmpty()) {
            return "在当前会话中（共 ${entries.size} 条用户/助手文本，按时间正序）没有找到同时包含「${keywords.joinToString(" ")}」的原文。可以换关键词，或不带 query 回看最近对话。"
        }
        val shown = matched.takeLast(8)
        val body = buildString {
            append("当前会话中匹配「").append(query).append("」的原文（共 ").append(matched.size)
                .append(" 条，显示最近 ").append(shown.size).append(" 条；方括号内是消息在会话中的序号，按时间正序）：\n")
            for (entry in shown) {
                append("\n[").append(entry.index).append("] ").append(entry.role).append(" · ").append(entry.time).append("\n")
                append(excerptAround(entry.text, keywords, 900)).append("\n")
            }
        }
        return capText(body.trim(), MAX_REWIND_CHARS, "…（回看内容过长，已截断；可缩小查询关键词）")
    }

    val turns = (turnsRaw ?: 6).coerceIn(1, 20)
    val shown = entries.takeLast((turns * 2).coerceAtMost(entries.size))
    val title = conversation.title.trim().ifBlank { "未命名会话" }
    val body = buildString {
        append("回看当前会话《").append(shorten(title, 60)).append("》：最近 ").append(shown.size)
            .append(" 条用户/助手原文（turns=").append(turns).append("，按时间正序；方括号内是消息在会话中的序号）：\n")
        for (entry in shown) {
            append("\n[").append(entry.index).append("] ").append(entry.role).append(" · ").append(entry.time).append("\n")
            append(shorten(entry.text, 1600)).append("\n")
        }
    }
    return capText(body.trim(), MAX_REWIND_CHARS, "…（回看内容过长，已截断；可减小 turns 或使用 query 精确查找）")
}

private fun excerptAround(text: String, keywords: List<String>, maxLength: Int): String {
    if (text.length <= maxLength) return text
    val firstMatch = keywords
        .mapNotNull { keyword -> text.indexOf(keyword, ignoreCase = true).takeIf { it >= 0 } }
        .minOrNull()
        ?: 0
    val start = (firstMatch - maxLength / 2).coerceIn(0, (text.length - maxLength).coerceAtLeast(0))
    val end = (start + maxLength).coerceAtMost(text.length)
    val prefix = if (start > 0) "…" else ""
    val suffix = if (end < text.length) "…" else ""
    return prefix + text.substring(start, end) + suffix
}

// ---------------------------------------------------------------------------
// read_file：工作区相对路径优先，其次应用私有目录（files/cache/external files）内的绝对路径
// ---------------------------------------------------------------------------

private val WINDOWS_DRIVE_PATH = Regex("^[A-Za-z]:/")

internal suspend fun readFileForTool(
    context: Context,
    assistant: Assistant,
    pathRaw: String,
    startLineRaw: Int?,
    endLineRaw: Int?,
): String {
    val rawPath = pathRaw.trim()
    if (rawPath.isEmpty()) throw IllegalArgumentException("path 不能为空。")
    if (rawPath.indexOf('\u0000') >= 0) throw IllegalArgumentException("path 含有非法字符。")
    val appContext = context.applicationContext
    val path = expandReadPath(appContext, rawPath)
    val looksAbsolute = path.startsWith("/") ||
        path.startsWith("~") ||
        WINDOWS_DRIVE_PATH.containsMatchIn(path) ||
        path.startsWith("file://", ignoreCase = true) ||
        path.startsWith("content://", ignoreCase = true)

    if (!looksAbsolute) {
        val workspaceError: Throwable? = if (assistant.workspaceId != null) {
            val workspaceAttempt = attempt { readWorkspaceRelative(assistant, path) }
            val workspaceText = workspaceAttempt.getOrNull()
            if (workspaceText != null) {
                return formatFileContent(path, "工作区", workspaceText, startLineRaw, endLineRaw)
            }
            workspaceAttempt.exceptionOrNull()
        } else {
            null
        }
        val localFile = resolveLocalFile(appContext, path)
        if (localFile != null) {
            return formatFileContent(localFile.absolutePath, "应用私有文件", decodeLocalFileContent(localFile), startLineRaw, endLineRaw)
        }
        // 没有工作区时，也允许相对路径直接落在应用私有目录（例如 upload/xxx、cache 子目录）下；
        // 仍然走 canonical path 校验，`..` 或符号链接越界会被拒绝。
        val localRelative = resolveLocalRelative(appContext, path)
        if (localRelative != null) {
            return formatFileContent(localRelative.absolutePath, "应用私有文件", decodeLocalFileContent(localRelative), startLineRaw, endLineRaw)
        }
        if (workspaceError != null) {
            throw IllegalStateException("读取工作区文件失败：$path（${workspaceError.readableMessage()}）")
        }
        throw IllegalArgumentException(
            "找不到文件：$path。相对路径优先在当前助手的工作区中查找，其次在应用私有目录（files / upload / cache 等）中查找；也可以传这些目录内的绝对路径或 file:// URI。"
        )
    }

    val localFile = resolveLocalFile(appContext, path)
        ?: throw IllegalArgumentException(
            "路径不存在或不在允许范围内：$rawPath。read_file 仅允许读取应用私有目录（files、cache、external files）内的文本文件；工作区文件请传工作区相对路径，由工作区工具处理。"
        )
    return formatFileContent(localFile.absolutePath, "应用私有文件", decodeLocalFileContent(localFile), startLineRaw, endLineRaw)
}

private fun expandReadPath(context: Context, raw: String): String {
    if (raw.startsWith("file://", ignoreCase = true) || raw.startsWith("content://", ignoreCase = true)) {
        return raw
    }
    var path = raw.replace('\\', '/')
    if (path == "~") {
        path = context.filesDir.absolutePath
    } else if (path.startsWith("~/")) {
        path = context.filesDir.absolutePath + "/" + path.removePrefix("~/")
    } else if (path.startsWith("~")) {
        path = context.filesDir.absolutePath + "/" + path.removePrefix("~").trimStart('/')
    }
    path = path
        .replace("\${filesDir}", context.filesDir.absolutePath)
        .replace("\${cacheDir}", context.cacheDir.absolutePath)
        .replace("\${externalFilesDir}", context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath)
    return path
}

private suspend fun readWorkspaceRelative(assistant: Assistant, path: String): String? {
    val workspaceId = assistant.workspaceId ?: return null
    val repository = GlobalContext.get().get<WorkspaceRepository>()
    repository.getById(workspaceId.toString()) ?: throw IllegalStateException("当前助手绑定的工作区不存在")
    return repository.readText(workspaceId.toString(), path)
}

private fun resolveLocalFile(context: Context, path: String): File? {
    val file = if (path.startsWith("file://", ignoreCase = true)) {
        val parsed = android.net.Uri.parse(path)
        val parsedPath = parsed.path ?: return null
        File(parsedPath)
    } else {
        if (path.startsWith("content://", ignoreCase = true)) return null
        if (!path.startsWith("/") && !WINDOWS_DRIVE_PATH.containsMatchIn(path)) return null
        File(path)
    }
    val canonical = try {
        file.canonicalFile
    } catch (e: Exception) {
        return null
    }
    val allowedRoots = listOfNotNull(
        runCatching { context.filesDir }.getOrNull(),
        runCatching { context.cacheDir }.getOrNull(),
        runCatching { context.getExternalFilesDir(null) }.getOrNull(),
        runCatching { context.externalCacheDir }.getOrNull(),
    ).mapNotNull { root ->
        runCatching { root.canonicalFile }.getOrNull()
    }
    return canonical.takeIf { target ->
        allowedRoots.any { root -> target == root || target.path.startsWith(root.path + File.separator) }
    }
}

private fun resolveLocalRelative(context: Context, relative: String): File? {
    val normalized = relative.replace('\\', '/').trimStart('/')
    if (normalized.isEmpty()) return null
    val roots = listOfNotNull(
        runCatching { context.filesDir }.getOrNull(),
        runCatching { context.cacheDir }.getOrNull(),
        runCatching { context.getExternalFilesDir(null) }.getOrNull(),
        runCatching { context.externalCacheDir }.getOrNull(),
    )
    for (root in roots) {
        val rootCanonical = try {
            root.canonicalFile
        } catch (e: Exception) {
            continue
        }
        val candidate = try {
            File(root, normalized).canonicalFile
        } catch (e: Exception) {
            continue
        }
        val insideRoot = candidate == rootCanonical || candidate.path.startsWith(rootCanonical.path + File.separator)
        if (insideRoot && candidate.exists() && candidate.isFile) return candidate
    }
    return null
}

private fun decodeLocalFileContent(file: File): String {
    val extension = file.extension.lowercase()
    val parser: (File) -> String = when (extension) {
        "pdf" -> { f -> PdfParser.parserPdf(f) }
        "docx" -> { f -> DocxParser.parse(f) }
        "pptx" -> { f -> PptxParser.parse(f) }
        "epub" -> { f -> EpubParser.parse(f) }
        else -> return decodeLocalTextFile(file)
    }
    if (!file.exists()) throw IllegalArgumentException("文件不存在：${file.name}")
    if (!file.isFile) throw IllegalArgumentException("不是普通文件：${file.name}")
    val length = file.length()
    if (length > MAX_READ_DOCUMENT_BYTES) {
        throw IllegalArgumentException(
            "文档过大（$length 字节，上限 ${MAX_READ_DOCUMENT_BYTES / (1024 * 1024)} MB）。"
        )
    }
    return parser(file)
}

private fun decodeLocalTextFile(file: File): String {
    val bytes = readLocalBytesLimited(file, MAX_READ_FILE_BYTES)
    val offset = if (bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
    ) {
        3
    } else {
        0
    }
    val slice = if (offset > 0) bytes.copyOfRange(offset, bytes.size) else bytes
    val decoded = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(slice))
            .toString()
    } catch (e: CharacterCodingException) {
        throw IllegalArgumentException("文件不是有效的 UTF-8 文本（可能是二进制文件或其它编码）。")
    }
    val text = decoded.replace("\u0000", "")
    if (text.any { it.code in 1..8 || it.code in 11..12 || it.code in 14..31 }) {
        throw IllegalArgumentException("文件看起来是二进制文件，无法作为 UTF-8 文本读取。")
    }
    return text
}

private fun readLocalBytesLimited(file: File, maxBytes: Int): ByteArray {
    if (!file.exists()) throw IllegalArgumentException("文件不存在：${file.name}")
    if (!file.isFile) throw IllegalArgumentException("不是普通文件：${file.name}")
    val length = file.length()
    if (length > maxBytes) {
        throw IllegalArgumentException("文件过大（$length 字节，上限 $maxBytes 字节，约 ${maxBytes / 1024} KB）。请改用工作区工具或缩小文件。")
    }
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    file.inputStream().use { input ->
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("文件过大（超过 $maxBytes 字节上限，约 ${maxBytes / 1024} KB）。")
            }
            out.write(buffer, 0, read)
        }
    }
    return out.toByteArray()
}

private fun formatFileContent(
    sourceLabel: String,
    source: String,
    content: String,
    startLineRaw: Int?,
    endLineRaw: Int?,
): String {
    val splitLines = content.split('\n')
    val lines = if (splitLines.size > 1 && splitLines.last().isEmpty()) splitLines.dropLast(1) else splitLines
    if (lines.isEmpty() || (lines.size == 1 && lines[0].isEmpty())) {
        return "文件为空（来源：$source，路径：$sourceLabel）。"
    }
    val start = (startLineRaw ?: 1).coerceAtLeast(1)
    val requestedEnd = endLineRaw ?: (start + 199)
    if (requestedEnd < start) {
        throw IllegalArgumentException("end_line（$requestedEnd）不能小于 start_line（$start）。")
    }
    if (start > lines.size) {
        return "文件共 ${lines.size} 行，start_line=$start 超出文件末尾（来源：$source，路径：$sourceLabel）。"
    }
    val end = requestedEnd.coerceAtMost(lines.size)
    val omitted = lines.size - end
    val body = buildString {
        for (lineNumber in start..end) {
            val line = lines[lineNumber - 1]
            append(lineNumber).append(": ")
            if (line.length > MAX_LINE_CHARS) {
                append(line.substring(0, MAX_LINE_CHARS))
                    .append(" …（本行过长，已截断；原长 ").append(line.length).append(" 字符）")
            } else {
                append(line)
            }
            append("\n")
        }
        append("\n（来源：").append(source).append("；路径：").append(sourceLabel)
            .append("；共 ").append(lines.size).append(" 行；显示第 ").append(start).append("-").append(end).append(" 行")
        if (omitted > 0) append("；另有 ").append(omitted).append(" 行未显示，可用 start_line/end_line 继续读取")
        append("）")
    }.trimEnd()
    return capText(body, MAX_READ_CHARS, "…（文件内容过长，已截断；请用 start_line/end_line 分段读取）")
}

// ---------------------------------------------------------------------------
// web_search / web_fetch：复用应用里已配置的 SearchService；抓取失败时降级为 OkHttp + Jsoup
// ---------------------------------------------------------------------------

private data class SearchRuntime(
    val options: SearchServiceOptions,
    val common: me.rerere.search.SearchCommonOptions,
)

private fun currentSearchRuntime(): SearchRuntime {
    val settings = GlobalContext.get().get<SettingsStore>().settingsFlow.value
    val options = settings.searchServices.getOrNull(settings.searchServiceSelected) ?: SearchServiceOptions.DEFAULT
    return SearchRuntime(options, settings.searchCommonOptions)
}

internal suspend fun webSearchForTool(query: String, countRaw: Int?): String {
    val queryText = query.trim()
    if (queryText.isEmpty()) throw IllegalArgumentException("query 不能为空。")
    val count = (countRaw ?: 8).coerceIn(1, 20)
    val runtime = currentSearchRuntime()
    val service = SearchService.getService(runtime.options)
    val result = service.search(
        params = buildJsonObject { put("query", queryText) },
        commonOptions = runtime.common.copy(resultSize = count),
        serviceOptions = runtime.options,
    ).getOrThrow()
    if (result.items.isEmpty() && result.answer.isNullOrBlank()) {
        throw IllegalStateException("搜索服务没有返回结果，请检查搜索服务配置或换一个关键词。")
    }
    return formatSearchResult(queryText, runtime.options, result, count)
}

private fun formatSearchResult(query: String, options: SearchServiceOptions, result: SearchResult, count: Int): String {
    val serviceName = options::class.simpleName ?: "搜索"
    val items = result.items.take(count)
    val answer = result.answer?.trim().orEmpty()
    val body = buildString {
        append("搜索 · ").append(query).append("（服务：").append(serviceName).append("；返回 ").append(items.size).append(" 条")
        if (answer.isNotEmpty()) append("，含综合摘要")
        append("）\n")
        if (answer.isNotEmpty()) {
            append("\n综合摘要：\n").append(answer).append("\n")
        }
        items.forEachIndexed { index, item ->
            append("\n[").append(index + 1).append("] ").append(item.title.ifBlank { "（无标题）" }).append("\n")
            if (item.url.isNotBlank()) append("链接：").append(item.url).append("\n")
            item.publishedDate?.takeIf { it.isNotBlank() }?.let { append("时间：").append(it).append("\n") }
            val text = listOf(item.text.trim()) + item.highlights.map { it.trim() }.filter { it.isNotEmpty() }
            val joined = text.filter { it.isNotEmpty() }.joinToString("\n")
            if (joined.isNotEmpty()) append(shorten(joined, 700)).append("\n")
        }
    }
    return capText(body.trim(), MAX_SEARCH_OUTPUT, "…（搜索结果过长，已截断；可减少 count 或换更精确的关键词）")
}

internal suspend fun webFetchForTool(urlRaw: String): String {
    val url = normalizeWebUrl(urlRaw)
    val serviceAttempt = attempt { fetchWithSearchService(url) }
    serviceAttempt.getOrNull()?.let { return it }
    val directAttempt = attempt { fetchWithOkHttp(url) }
    directAttempt.getOrNull()?.let { return it }
    val serviceError = serviceAttempt.exceptionOrNull()?.readableMessage() ?: "不可用"
    val directError = directAttempt.exceptionOrNull()?.readableMessage() ?: "不可用"
    throw IllegalStateException("抓取失败。搜索服务抓取：$serviceError；直接抓取：$directError")
}

private fun normalizeWebUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) throw IllegalArgumentException("url 不能为空。")
    if (trimmed.contains("://") && !trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
        throw IllegalArgumentException("只支持 http:// 或 https:// 链接。")
    }
    val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        trimmed
    } else {
        "https://$trimmed"
    }
    val parsed = withScheme.toHttpUrlOrNull()
        ?: throw IllegalArgumentException("无效的 URL：$raw。请提供完整的 http:// 或 https:// 地址。")
    if (parsed.scheme != "http" && parsed.scheme != "https") {
        throw IllegalArgumentException("只支持 http:// 或 https:// 链接。")
    }
    return parsed.toString()
}

private suspend fun fetchWithSearchService(url: String): String {
    val runtime = currentSearchRuntime()
    val service = SearchService.getService(runtime.options)
    val schema = service.scrapingParameters(runtime.options)
        ?: throw IllegalStateException("当前搜索服务（${runtime.options::class.simpleName ?: "未知"}）未配置网页抓取能力")
    val schemaObj = schema as? InputSchema.Obj
    val properties = schemaObj?.properties
    val required = schemaObj?.required.orEmpty()
    val wantsUrls = "urls" in required || (properties != null && "urls" in properties && "url" !in properties)
    val params = buildJsonObject {
        if (wantsUrls) {
            put("urls", buildJsonArray { add(JsonPrimitive(url)) })
        } else {
            put("url", url)
        }
    }
    val result = service.scrape(
        params = params,
        commonOptions = runtime.common,
        serviceOptions = runtime.options,
    ).getOrThrow()
    val pages = result.urls.map { scraped ->
        buildString {
            append("URL: ").append(scraped.url.ifBlank { url }).append("\n")
            val metadata = scraped.metadata
            metadata?.title?.takeIf { it.isNotBlank() }?.let { append("标题: ").append(it).append("\n") }
            metadata?.description?.takeIf { it.isNotBlank() }?.let { append("描述: ").append(shorten(it, 400)).append("\n") }
            metadata?.publishedDate?.takeIf { it.isNotBlank() }?.let { append("发布时间: ").append(it).append("\n") }
            append("\n").append(scraped.content.ifBlank { "（页面正文为空）" })
        }
    }.filter { it.isNotBlank() }
    if (pages.isEmpty()) throw IllegalStateException("搜索服务没有返回页面内容")
    return capText(pages.joinToString("\n\n---\n\n"), MAX_FETCH_CHARS, "…（网页内容过长，已截断）")
}

private fun fetchWithOkHttp(url: String): String {
    val baseClient = try {
        GlobalContext.get().get<OkHttpClient>()
    } catch (e: Exception) {
        OkHttpClient()
    }
    val client = baseClient.newBuilder()
        .callTimeout(25, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", BROWSER_USER_AGENT)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,text/plain;q=0.8,application/json;q=0.7,*/*;q=0.5")
        .build()
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
            throw IllegalStateException("HTTP ${response.code} ${response.message}".trim())
        }
        val contentType = response.body?.contentType()
        val type = contentType?.type?.lowercase().orEmpty()
        val subtype = contentType?.subtype?.lowercase().orEmpty()
        val mime = if (type.isEmpty()) "" else "$type/$subtype"
        val binary = type == "image" || type == "audio" || type == "video" ||
            mime == "application/pdf" || mime == "application/octet-stream" ||
            mime == "application/zip" || mime == "application/gzip" || mime == "application/x-gzip"
        if (binary) {
            throw IllegalStateException("该链接不是文本页面（Content-Type: $mime），read_file 只读取文本")
        }
        val charset = contentType?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        val bytes = response.peekBody(MAX_FETCH_BYTES.toLong()).bytes()
        if (bytes.isEmpty()) throw IllegalStateException("页面内容为空")
        val raw = try {
            String(bytes, charset)
        } catch (e: Exception) {
            String(bytes, Charsets.UTF_8)
        }
        if (raw.isBlank()) throw IllegalStateException("页面内容为空")
        val isPlain = type == "text" && subtype == "plain" ||
            mime == "application/json" || mime.endsWith("+json") ||
            mime == "application/xml" || mime == "text/xml" ||
            mime == "application/rss+xml" || mime == "application/atom+xml"
        val extracted = if (isPlain) raw.trim() else extractHtmlText(raw, url)
        return capText(
            "URL: $url\nContent-Type: ${contentType?.toString() ?: "未知"}\n" +
                "（直接抓取页面；最多读取前 ${MAX_FETCH_BYTES / 1024} KB 字节" +
                (if (isPlain) "" else "，HTML 已转为纯文本") + "）\n\n" + extracted,
            MAX_FETCH_CHARS,
            "…（网页内容过长，已截断）",
        )
    }
}

private fun extractHtmlText(html: String, url: String): String {
    val document = Jsoup.parse(html, url)
    document.select("script, style, noscript, template, svg, iframe").remove()
    val body = document.body()
    val text = (document.selectFirst("article") ?: document.selectFirst("main") ?: body).text().trim()
    if (text.isNotBlank()) return text
    val fallback = body.text().trim()
    if (fallback.isNotBlank()) return fallback
    throw IllegalStateException("页面没有可提取的文本（可能需要登录，或内容由 JavaScript 动态渲染）")
}

// ---------------------------------------------------------------------------
// read_news：RSS/Atom 直连，失败时退回搜索；不写死任何 API key
// ---------------------------------------------------------------------------

private data class NewsFeed(val name: String, val url: String)

private data class NewsItem(
    val title: String,
    val link: String,
    val summary: String,
    val source: String,
    val publishedAt: Long,
)

private val NEWS_CATEGORY_NAMES = mapOf(
    "top" to "头条",
    "world" to "国际",
    "china" to "中国",
    "tech" to "科技",
    "business" to "财经",
    "science" to "科学",
    "sports" to "体育",
    "culture" to "文化娱乐",
)

private val NEWS_FEEDS: Map<String, List<NewsFeed>> = mapOf(
    "top" to listOf(
        NewsFeed("BBC Top Stories", "https://feeds.bbci.co.uk/news/rss.xml"),
        NewsFeed("The Guardian International", "https://www.theguardian.com/international/rss"),
    ),
    "world" to listOf(
        NewsFeed("BBC World", "https://feeds.bbci.co.uk/news/world/rss.xml"),
        NewsFeed("The Guardian World", "https://www.theguardian.com/world/rss"),
        NewsFeed("Google News World", "https://news.google.com/rss/headlines/section/topic/WORLD?hl=en-US&gl=US&ceid=US:en"),
    ),
    "china" to listOf(
        NewsFeed("Google News 中文", "https://news.google.com/rss?hl=zh-CN&gl=CN&ceid=CN:zh-Hans"),
        NewsFeed("BBC 中文", "https://feeds.bbci.co.uk/zhongwen/simp/rss.xml"),
    ),
    "tech" to listOf(
        NewsFeed("Hacker News", "https://hnrss.org/frontpage"),
        NewsFeed("The Verge", "https://www.theverge.com/rss/index.xml"),
        NewsFeed("Google News 科技", "https://news.google.com/rss/headlines/section/topic/TECHNOLOGY?hl=zh-CN&gl=CN&ceid=CN:zh-Hans"),
    ),
    "business" to listOf(
        NewsFeed("BBC Business", "https://feeds.bbci.co.uk/news/business/rss.xml"),
        NewsFeed("The Guardian Business", "https://www.theguardian.com/uk/business/rss"),
        NewsFeed("Google News 财经", "https://news.google.com/rss/headlines/section/topic/BUSINESS?hl=zh-CN&gl=CN&ceid=CN:zh-Hans"),
    ),
    "science" to listOf(
        NewsFeed("BBC Science", "https://feeds.bbci.co.uk/news/science_and_environment/rss.xml"),
        NewsFeed("ScienceDaily", "https://www.sciencedaily.com/rss/all.xml"),
    ),
    "sports" to listOf(
        NewsFeed("BBC Sport", "https://feeds.bbci.co.uk/news/sport/rss.xml"),
        NewsFeed("ESPN", "https://www.espn.com/espn/rss/news"),
    ),
    "culture" to listOf(
        NewsFeed("BBC Entertainment & Arts", "https://feeds.bbci.co.uk/news/entertainment_and_arts/rss.xml"),
        NewsFeed("The Guardian Culture", "https://www.theguardian.com/culture/rss"),
    ),
)

internal suspend fun readNewsForTool(categoryRaw: String?, topicRaw: String?, limitRaw: Int?): String {
    val limit = (limitRaw ?: 8).coerceIn(1, 15)
    var category = normalizeNewsCategory(categoryRaw)
    var topic = topicRaw?.trim().orEmpty()
    if (category == null) {
        if (topic.isEmpty()) topic = categoryRaw?.trim().orEmpty()
        category = "top"
    }
    if (topic.isNotEmpty()) {
        val searchAttempt = attempt { searchNews(topic, limit) }
        searchAttempt.getOrNull()?.let { return it }
        val searchError = searchAttempt.exceptionOrNull()?.readableMessage()
        val (items, errors) = fetchNews(category, limit)
        val keywords = topic.lowercase()
            .split(Regex("[\\s,，、;；]+"))
            .filter { it.isNotBlank() }
            .distinct()
        val matched = items.filter { item ->
            val haystack = (item.title + "\n" + item.summary).lowercase()
            keywords.any { haystack.contains(it) }
        }.take(limit)
        if (matched.isNotEmpty()) {
            return formatNewsList(
                items = matched,
                category = category,
                headline = "主题：$topic（搜索不可用，改用 RSS 关键词匹配）",
                limit = limit,
                errors = errors,
            )
        }
        return "没有找到与「$topic」相关的新闻。搜索服务：${searchError ?: "无结果"}；RSS 匹配 0 条" +
            (if (errors.isNotEmpty()) "（部分 RSS 源失败：${errors.joinToString("；").take(300)}）" else "") +
            "。可以换一个更常见的关键词，或用 category 查看分类新闻。"
    }
    val (items, errors) = fetchNews(category, limit)
    if (items.isEmpty()) {
        return "暂时无法获取「${NEWS_CATEGORY_NAMES[category] ?: category}」新闻：所有 RSS 源都请求失败（可能网络受限）。" +
            (if (errors.isNotEmpty()) "错误：${errors.joinToString("；").take(500)}" else "")
    }
    return formatNewsList(items, category, "", limit, errors)
}

private fun normalizeNewsCategory(raw: String?): String? {
    val key = raw?.trim()?.lowercase().orEmpty()
    if (key.isEmpty()) return "top"
    return when (key) {
        "top", "headline", "headlines", "home", "major", "general", "头条", "要闻" -> "top"
        "world", "global", "international", "国际", "世界" -> "world"
        "china", "cn", "chinese", "domestic", "中国", "国内", "中文" -> "china"
        "tech", "technology", "it", "ai", "科技", "技术" -> "tech"
        "business", "finance", "economy", "market", "markets", "财经", "商业", "经济" -> "business"
        "science", "sci", "科学" -> "science"
        "sports", "sport", "体育" -> "sports"
        "culture", "entertainment", "arts", "life", "文化", "娱乐", "艺术" -> "culture"
        else -> null
    }
}

private suspend fun searchNews(topic: String, limit: Int): String {
    val runtime = currentSearchRuntime()
    val service = SearchService.getService(runtime.options)
    val result = service.search(
        params = buildJsonObject { put("query", "$topic 新闻") },
        commonOptions = runtime.common.copy(resultSize = limit),
        serviceOptions = runtime.options,
    ).getOrThrow()
    if (result.items.isEmpty() && result.answer.isNullOrBlank()) {
        throw IllegalStateException("搜索服务没有返回结果")
    }
    return formatNewsSearch(topic, runtime.options, result, limit)
}

private fun formatNewsSearch(topic: String, options: SearchServiceOptions, result: SearchResult, limit: Int): String {
    val serviceName = options::class.simpleName ?: "搜索"
    val items = result.items.take(limit)
    val answer = result.answer?.trim().orEmpty()
    val body = buildString {
        append("新闻检索 · 主题：").append(topic).append("（通过当前已配置的搜索服务 ").append(serviceName)
            .append("；共 ").append(items.size).append(" 条）\n")
        if (answer.isNotEmpty()) append("\n综合摘要：\n").append(answer).append("\n")
        items.forEachIndexed { index, item ->
            append("\n[").append(index + 1).append("] ").append(item.title.ifBlank { "（无标题）" }).append("\n")
            item.publishedDate?.takeIf { it.isNotBlank() }?.let { append("时间：").append(it).append("\n") }
            if (item.url.isNotBlank()) append(item.url).append("\n")
            val text = item.text.trim()
            if (text.isNotEmpty()) append(shorten(text, 360)).append("\n")
        }
    }
    return capText(body.trim(), MAX_NEWS_OUTPUT, "…（新闻内容过长，已截断；可减少 limit）")
}

private suspend fun fetchNews(category: String, limit: Int): Pair<List<NewsItem>, List<String>> = coroutineScope {
    val feeds = NEWS_FEEDS[category] ?: NEWS_FEEDS.getValue("top")
    val client = try {
        GlobalContext.get().get<OkHttpClient>()
    } catch (e: Exception) {
        OkHttpClient()
    }
    val results = feeds.map { feed ->
        async(Dispatchers.IO) {
            feed.name to attempt { fetchNewsFeed(client, feed, limit) }
        }
    }.awaitAll()
    val errors = mutableListOf<String>()
    val collected = mutableListOf<NewsItem>()
    results.forEach { (name, result) ->
        result.onSuccess { items -> collected += items }
            .onFailure { error -> errors += "$name：${error.readableMessage()}" }
    }
    val deduplicated = LinkedHashMap<String, NewsItem>()
    collected.sortedByDescending { it.publishedAt }.forEach { item ->
        val key = item.title.trim().lowercase()
        if (key.isNotEmpty() && !deduplicated.containsKey(key)) {
            deduplicated[key] = item
        }
    }
    deduplicated.values.take(limit) to errors
}

private fun fetchNewsFeed(client: OkHttpClient, feed: NewsFeed, limit: Int): List<NewsItem> {
    val request = Request.Builder()
        .url(feed.url)
        .header("User-Agent", RSS_USER_AGENT)
        .header("Accept", "application/rss+xml, application/atom+xml, application/xml;q=0.9, text/xml;q=0.8, */*;q=0.5")
        .build()
    val feedClient = client.newBuilder()
        .callTimeout(15, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    return feedClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code} ${response.message}".trim())
        val contentType = response.body?.contentType()
        val charset = contentType?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        val bytes = response.peekBody(MAX_FEED_BYTES.toLong()).bytes()
        if (bytes.isEmpty()) throw IllegalStateException("RSS 内容为空")
        val xml = String(bytes, charset)
        parseNewsFeed(xml, feed.name, limit)
    }
}

private fun parseNewsFeed(xml: String, source: String, limit: Int): List<NewsItem> {
    val document = Jsoup.parse(xml, "", Parser.xmlParser())
    val entries = document.getAllElements().filter { element ->
        element.tagName().equals("item", ignoreCase = true) || element.tagName().equals("entry", ignoreCase = true)
    }
    val items = entries.mapNotNull { entry ->
        val title = childText(entry, "title").orEmpty()
        if (title.isBlank()) return@mapNotNull null
        val rawSummary = childText(entry, "description", "summary", "content:encoded", "content").orEmpty()
        val summary = if (rawSummary.contains("<") || rawSummary.contains("&")) {
            Jsoup.parse(rawSummary).text().trim()
        } else {
            rawSummary.trim()
        }
        val link = childLink(entry).ifBlank {
            childText(entry, "guid", "id").orEmpty().takeIf { it.startsWith("http", ignoreCase = true) }.orEmpty()
        }
        val dateText = childText(entry, "pubDate", "published", "updated", "dc:date", "date").orEmpty()
        NewsItem(
            title = title.trim(),
            link = link.trim(),
            summary = summary,
            source = source,
            publishedAt = parseNewsDate(dateText) ?: 0L,
        )
    }
    return items.take(limit)
}

private fun childText(element: Element, vararg names: String): String? {
    for (child in element.children()) {
        if (names.any { child.tagName().equals(it, ignoreCase = true) }) {
            val text = child.text().trim()
            if (text.isNotEmpty()) return text
        }
    }
    return null
}

private fun childLink(entry: Element): String {
    val links = entry.children().filter { it.tagName().equals("link", ignoreCase = true) }
    if (links.isEmpty()) return ""
    val preferred = links.firstOrNull { link ->
        val rel = link.attr("rel")
        rel.isBlank() || rel.equals("alternate", ignoreCase = true)
    } ?: links.first()
    val href = preferred.attr("href").trim()
    val text = preferred.text().trim()
    return text.ifBlank { href }
}

private fun parseNewsDate(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val patterns = listOf(
        "EEE, dd MMM yyyy HH:mm:ss Z",
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "EEE, dd MMM yyyy HH:mm Z",
        "EEE, d MMM yyyy HH:mm:ss Z",
        "dd MMM yyyy HH:mm:ss Z",
    )
    for (pattern in patterns) {
        try {
            return java.time.ZonedDateTime.parse(text, DateTimeFormatter.ofPattern(pattern, java.util.Locale.ENGLISH)).toInstant().toEpochMilli()
        } catch (e: Exception) {
            // try next pattern
        }
    }
    return try {
        java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (e: Exception) {
        try {
            Instant.parse(text).toEpochMilli()
        } catch (e2: Exception) {
            null
        }
    }
}

private fun formatNewsList(
    items: List<NewsItem>,
    category: String,
    headline: String,
    limit: Int,
    errors: List<String>,
): String {
    val header = buildString {
        append("新闻速览 · ").append(NEWS_CATEGORY_NAMES[category] ?: category)
        if (headline.isNotBlank()) append(" · ").append(headline)
        append("（RSS/Atom，共 ").append(items.size).append(" 条，limit=").append(limit)
            .append("；获取于 ").append(formatEpochMillis(System.currentTimeMillis())).append("）\n")
    }
    val body = buildString {
        items.forEachIndexed { index, item ->
            append("\n[").append(index + 1).append("] ").append(item.title).append("\n")
            append("来源：").append(item.source)
            if (item.publishedAt > 0) append(" ｜ 发布时间：").append(formatEpochMillis(item.publishedAt))
            append("\n")
            if (item.link.isNotBlank()) append(item.link).append("\n")
            if (item.summary.isNotBlank()) append("摘要：").append(shorten(item.summary, 320)).append("\n")
        }
        if (errors.isNotEmpty()) {
            append("\n（部分 RSS 源获取失败，已忽略：").append(errors.joinToString("；").take(300)).append("）")
        }
    }
    return capText((header + body).trim(), MAX_NEWS_OUTPUT, "…（新闻内容过长，已截断；可减少 limit）")
}

// ---------------------------------------------------------------------------
// run_python：只在已配置且 shell 就绪的工作区中执行，复用 WorkspaceRepository.executeCommand
// ---------------------------------------------------------------------------

internal suspend fun runPythonForTool(assistant: Assistant, code: String, timeoutSecondsRaw: Int?): String {
    if (code.isBlank()) throw IllegalArgumentException("code 不能为空。")
    val workspaceId = assistant.workspaceId
        ?: throw IllegalStateException("当前助手没有配置工作区，无法运行 Python。请先在助手设置中创建或选择一个工作区（需要内置 python3）。")
    val repository = try {
        GlobalContext.get().get<WorkspaceRepository>()
    } catch (e: Exception) {
        throw IllegalStateException("工作区服务暂不可用：${e.readableMessage()}")
    }
    val workspace = repository.getById(workspaceId.toString())
        ?: throw IllegalStateException("当前助手绑定的工作区不存在（id=$workspaceId），无法运行 Python。")
    val status = runCatching { WorkspaceShellStatus.valueOf(workspace.shellStatus) }.getOrNull()
    if (status != WorkspaceShellStatus.READY) {
        throw IllegalStateException("工作区「${workspace.name}」的终端环境尚未就绪（状态：${workspace.shellStatus}），请先在应用内完成环境安装后再试。")
    }
    val timeoutSeconds = (timeoutSecondsRaw ?: 30).coerceIn(1, 120)
    val result = repository.executeCommand(
        id = workspaceId.toString(),
        command = "python3 -",
        cwd = "",
        timeoutMillis = timeoutSeconds * 1000L,
        stdin = code.toByteArray(Charsets.UTF_8),
    )
    val stdout = result.stdout.trimEnd()
    val stderr = result.stderr.trimEnd()
    return buildString {
        append("Python 执行结果（工作区：").append(workspace.name)
            .append("；退出码：").append(result.exitCode)
            .append("；超时上限：").append(timeoutSeconds).append("s")
        if (result.timedOut) append("；已超时")
        if (result.truncated) append("；输出已被工作区截断")
        append("）\n")
        append("\n[stdout]\n")
        if (stdout.isEmpty()) append("（空）") else append(capText(stdout, MAX_PYTHON_OUTPUT, "…（stdout 过长，已截断）"))
        append("\n\n[stderr]\n")
        if (stderr.isEmpty()) append("（空）") else append(capText(stderr, MAX_PYTHON_OUTPUT, "…（stderr 过长，已截断）"))
        if (result.exitCode != 0 && stdout.isEmpty() && stderr.isEmpty()) {
            append("\n\n提示：没有输出且退出码非 0，工作区可能没有安装 python3；请确认工作区环境。")
        }
    }
}

// ---------------------------------------------------------------------------
// render_widget：返回聊天 UI 已支持的 Markdown / 代码块（mermaid、html、svg）
// ---------------------------------------------------------------------------

private val HTML_WIDGET_TAGS = setOf(
    "div", "p", "span", "h1", "h2", "h3", "h4", "h5", "h6",
    "ul", "ol", "li", "table", "thead", "tbody", "tfoot", "tr", "th", "td", "caption",
    "details", "summary", "strong", "em", "b", "i", "u", "s", "blockquote", "pre", "code",
    "hr", "br", "small", "mark", "dl", "dt", "dd", "figure", "figcaption",
    "section", "article", "header", "footer", "label", "kbd", "sub", "sup", "del", "ins", "abbr",
)

private val SVG_WIDGET_TAGS = setOf(
    "svg", "g", "defs", "title", "desc", "path", "rect", "circle", "ellipse", "line",
    "polyline", "polygon", "text", "tspan", "lineargradient", "radialgradient", "stop",
    "clippath", "pattern", "marker", "symbol", "use",
)

private val WIDGET_TAG_REGEX = Regex("<\\s*/?\\s*([a-zA-Z][a-zA-Z0-9:-]*)")

private val WIDGET_FORBIDDEN_PATTERNS = listOf(
    Regex("(?i)<!ENTITY"),
    Regex("(?i)\\bon[a-z]+\\s*="),
    Regex("(?i)javascript:"),
    Regex("(?i)vbscript:"),
    Regex("(?i)data\\s*:\\s*text/html"),
    Regex("(?i)srcdoc\\s*="),
    Regex("(?i)expression\\s*\\("),
    Regex("(?i)@import"),
    Regex("(?i)\\b(?:src|href)\\s*="),
    Regex("(?i)url\\s*\\("),
)

internal fun renderWidgetForTool(titleRaw: String?, contentRaw: String, kindRaw: String?): String {
    val title = titleRaw?.trim()?.replace(Regex("\\s+"), " ")?.take(80)?.ifEmpty { "小组件" } ?: "小组件"
    val content = contentRaw.trim()
    if (content.isEmpty()) throw IllegalArgumentException("content 不能为空。")
    val kind = kindRaw?.trim()?.lowercase().orEmpty().let { if (it.isEmpty()) detectWidgetKind(content) else it }
    val normalizedKind = when (kind) {
        "md", "markdown", "text", "table", "表格" -> "markdown"
        "mermaid", "diagram", "flowchart", "图表", "流程图" -> "mermaid"
        "html", "htm" -> "html"
        "svg" -> "svg"
        "code", "plain", "ascii", "纯文本" -> "code"
        else -> throw IllegalArgumentException("不支持的 kind：$kind。可用：markdown / mermaid / html / svg / code（不传时自动识别）。")
    }
    return when (normalizedKind) {
        "markdown" -> {
            if (content.length > MAX_WIDGET_CHARS) {
                throw IllegalArgumentException("Markdown 内容过长（${content.length} 字符，上限 $MAX_WIDGET_CHARS）。请精简后再试。")
            }
            "### $title\n\n$content"
        }

        "mermaid" -> {
            if (content.length > MAX_WIDGET_CODE) {
                throw IllegalArgumentException("Mermaid 源码过长（${content.length} 字符，上限 $MAX_WIDGET_CODE）。请精简后再试。")
            }
            if (Regex("(?i)<\\s*script|javascript:").containsMatchIn(content)) {
                throw IllegalArgumentException("Mermaid 内容包含不允许的脚本片段，已拒绝。")
            }
            "### $title\n\n" + fencedBlock("mermaid", content)
        }

        "html", "svg" -> {
            val safe = sanitizeWidgetMarkup(content, allowSvgRoot = normalizedKind == "svg", kind = normalizedKind)
            "### $title\n\n" + fencedBlock(normalizedKind, safe)
        }

        "code" -> {
            if (content.length > MAX_WIDGET_CODE) {
                throw IllegalArgumentException("代码内容过长（${content.length} 字符，上限 $MAX_WIDGET_CODE）。请精简后再试。")
            }
            "### $title\n\n" + fencedBlock("", content)
        }

        else -> throw IllegalArgumentException("不支持的 kind：$kind")
    }
}

private fun detectWidgetKind(content: String): String {
    val trimmed = content.trimStart()
    val lower = trimmed.lowercase()
    return when {
        lower.startsWith("<svg") || (lower.startsWith("<?xml") && lower.contains("<svg")) -> "svg"
        lower.startsWith("<!doctype html") || lower.startsWith("<html") || lower.startsWith("<body") ||
            lower.startsWith("<div") || lower.startsWith("<table") || lower.startsWith("<details") -> "html"
        lower.startsWith("```mermaid") -> "mermaid"
        lower.startsWith("graph ") || lower.startsWith("flowchart ") || lower.startsWith("sequencediagram") ||
            lower.startsWith("classdiagram") || lower.startsWith("statediagram") || lower.startsWith("erdiagram") -> "mermaid"
        else -> "markdown"
    }
}

private fun sanitizeWidgetMarkup(raw: String, allowSvgRoot: Boolean, kind: String): String {
    val trimmed = raw.trim()
    if (trimmed.length > MAX_WIDGET_CODE) {
        throw IllegalArgumentException("${kind.uppercase()} 内容过长（${trimmed.length} 字符，上限 $MAX_WIDGET_CODE）。请精简后再试。")
    }
    val allowed = if (allowSvgRoot) SVG_WIDGET_TAGS else HTML_WIDGET_TAGS
    val foundTags = WIDGET_TAG_REGEX.findAll(trimmed)
        .map { it.groupValues[1].lowercase() }
        .toSet()
    val forbiddenTags = foundTags.filterNot { it in allowed }
    if (forbiddenTags.isNotEmpty()) {
        throw IllegalArgumentException(
            "$kind 内容包含不允许的标签：${forbiddenTags.joinToString("、")}。" +
                "只支持静态 HTML/SVG（不能包含脚本、样式表、iframe、表单或外部资源）。"
        )
    }
    val matched = WIDGET_FORBIDDEN_PATTERNS.firstOrNull { it.containsMatchIn(trimmed) }
    if (matched != null) {
        throw IllegalArgumentException(
            "$kind 内容包含不安全片段（匹配 ${matched.pattern}），已拒绝渲染。" +
                "请移除事件属性、src/href、javascript:、data:text/html、srcdoc、@import、url() 与 CSS expression。"
        )
    }
    return trimmed
}

private fun fencedBlock(language: String, content: String): String {
    val longestTicks = Regex("`+").findAll(content).maxOfOrNull { it.value.length } ?: 0
    val fence = "`".repeat(maxOf(3, longestTicks + 1))
    return buildString {
        append(fence).append(language).append("\n")
        append(content).append("\n")
        append(fence)
    }
}
