package me.rerere.rikkahub.data.export

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.model.InjectionPosition
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.utils.toLocalString
import java.time.LocalDateTime
import kotlin.uuid.Uuid

@Serializable
data class ExportData(
    val version: Int = 1,
    val type: String,
    val data: JsonElement
)

interface ExportSerializer<T> {
    val type: String

    fun export(data: T): ExportData
    fun import(context: Context, uri: Uri): Result<T>

    // 获取导出文件名
    fun getExportFileName(data: T): String = "${type}.json"

    // 便捷方法：直接导出为 JSON 字符串
    fun exportToJson(data: T, json: Json = DefaultJson): String {
        return json.encodeToString(ExportData.serializer(), export(data))
    }

    // 读取 URI 内容的便捷方法
    fun readUri(context: Context, uri: Uri): String {
        return context.contentResolver.openInputStream(uri)
            ?.bufferedReader()
            ?.use { it.readText() }
            ?: error("Failed to read file")
    }

    fun getUriFileName(context: Context, uri: Uri): String? {
        return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1) cursor.getString(nameIndex) else null
            } else null
        }
    }

    companion object {
        val DefaultJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }
    }
}

object ModeInjectionSerializer : ExportSerializer<PromptInjection.ModeInjection> {
    override val type = "mode_injection"

    override fun getExportFileName(data: PromptInjection.ModeInjection): String {
        return "${data.name.ifEmpty { type }}.json"
    }

    override fun export(data: PromptInjection.ModeInjection): ExportData {
        return ExportData(
            type = type,
            data = ExportSerializer.DefaultJson.encodeToJsonElement(data)
        )
    }

    override fun import(context: Context, uri: Uri): Result<PromptInjection.ModeInjection> {
        return runCatching {
            val json = readUri(context, uri)
            // 首先尝试解析为自己的格式
            tryImportNative(json)
                ?: throw IllegalArgumentException("Unsupported format")
        }
    }

    private fun tryImportNative(json: String): PromptInjection.ModeInjection? {
        return runCatching {
            val exportData = ExportSerializer.DefaultJson.decodeFromString(
                ExportData.serializer(),
                json
            )
            if (exportData.type != type) return null
            ExportSerializer.DefaultJson
                .decodeFromJsonElement<PromptInjection.ModeInjection>(exportData.data)
                .copy(id = Uuid.random())
        }.getOrNull()
    }
}

object LorebookSerializer : ExportSerializer<Lorebook> {
    override val type = "lorebook"

    override fun getExportFileName(data: Lorebook): String {
        return "${data.name.ifEmpty { type }}.json"
    }

    override fun export(data: Lorebook): ExportData {
        return ExportData(
            type = type,
            data = ExportSerializer.DefaultJson.encodeToJsonElement(data)
        )
    }

    override fun import(context: Context, uri: Uri): Result<Lorebook> {
        return runCatching {
            val json = readUri(context, uri)
            // 首先尝试解析为自己的格式
            tryImportNative(json)
            // 然后尝试解析为 Aru 导出的世界书
                ?: tryImportAru(json, getUriFileName(context, uri)?.removeSuffix(".json"))
            // 然后尝试解析为 SillyTavern 格式
                ?: tryImportSillyTavern(json, getUriFileName(context, uri)?.removeSuffix(".json"))
                ?: throw IllegalArgumentException("Unsupported format")
        }
    }

    private fun tryImportNative(json: String): Lorebook? {
        return runCatching {
            val exportData = ExportSerializer.DefaultJson.decodeFromString(
                ExportData.serializer(),
                json
            )
            if (exportData.type != type) return null
            ExportSerializer.DefaultJson
                .decodeFromJsonElement<Lorebook>(exportData.data)
                .copy(
                    id = Uuid.random(),
                    entries = ExportSerializer.DefaultJson
                        .decodeFromJsonElement<Lorebook>(exportData.data)
                        .entries.map { it.copy(id = Uuid.random()) }
                )
        }.getOrNull()
    }

    private fun tryImportSillyTavern(json: String, fileName: String?): Lorebook? {
        return runCatching {
            val stLorebook = ExportSerializer.DefaultJson.decodeFromString(
                SillyTavernLorebook.serializer(),
                json
            )
            Lorebook(
                id = Uuid.random(),
                name = fileName ?: LocalDateTime.now().toLocalString(),
                description = "",
                enabled = true,
                entries = stLorebook.entries.values.map { entry ->
                    PromptInjection.RegexInjection(
                        id = Uuid.random(),
                        name = entry.comment.orEmpty().ifEmpty { entry.key.firstOrNull().orEmpty() },
                        enabled = !entry.disable,
                        priority = entry.order,
                        position = mapSillyTavernPosition(entry.position),
                        injectDepth = entry.depth,
                        content = entry.content,
                        keywords = entry.key,
                        useRegex = false, // SillyTavern 格式不支持 useRegex
                        caseSensitive = entry.caseSensitive ?: false,
                        scanDepth = entry.scanDepth ?: 4,
                        constantActive = entry.constant,
                    )
                }
            )
        }.getOrNull()
    }

    private fun tryImportAru(json: String, fileName: String?): Lorebook? {
        return runCatching {
            val aruBook = ExportSerializer.DefaultJson.decodeFromString(
                AruWorldBook.serializer(),
                json
            )
            val looksLikeAru = aruBook.format == "aru-world-book-v1" ||
                (aruBook.entries.isNotEmpty() && aruBook.entries.any {
                    it.content.isNotBlank() || it.keywordsJSON != "[]"
                })
            if (!looksLikeAru || aruBook.entries.isEmpty()) {
                null
            } else {
                Lorebook(
                    id = Uuid.random(),
                    name = aruBook.book?.title?.takeIf { it.isNotBlank() }
                        ?: fileName ?: "Aru 世界书",
                    description = aruBook.book?.bookDescription.orEmpty(),
                    enabled = aruBook.book?.enabled ?: true,
                    entries = aruBook.entries.sortedBy { it.sortOrder }.map { entry ->
                        val keywords = parseKeywordList(entry.keywordsJSON)
                        PromptInjection.RegexInjection(
                            id = Uuid.random(),
                            name = entry.title.ifBlank {
                                keywords.firstOrNull() ?: "世界书条目"
                            },
                            enabled = entry.enabled,
                            priority = entry.priority,
                            position = mapAruPosition(entry.position),
                            injectDepth = aruPositionDepth(entry.position) ?: entry.scanDepth,
                            content = entry.content,
                            role = mapAruRole(entry.role),
                            keywords = keywords,
                            useRegex = entry.useRegex,
                            caseSensitive = entry.caseSensitive,
                            scanDepth = entry.scanDepth,
                            constantActive = entry.constantActive,
                        )
                    }
                )
            }
        }.getOrNull()
    }

    private fun parseKeywordList(raw: String?): List<String> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "[]") return emptyList()
        val parsed = runCatching {
            ExportSerializer.DefaultJson.parseToJsonElement(text)
                .jsonArray
                .mapNotNull { it.jsonPrimitive.contentOrNull }
                .filter { it.isNotBlank() }
        }.getOrNull()
        return parsed ?: text.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun mapAruPosition(position: String?): InjectionPosition {
        val key = position?.trim()?.lowercase()?.substringBefore(':') ?: ""
        return when {
            key == "at_depth" || key == "depth" -> InjectionPosition.AT_DEPTH
            key == "before_system_prompt" || key == "before_character_definition" ||
                key == "before_character_prompt" || key == "before_collaborator_prompt" ||
                key == "before_char" -> InjectionPosition.BEFORE_SYSTEM_PROMPT
            key == "after_system_prompt" || key == "after_character_definition" ||
                key == "after_character_prompt" || key == "after_collaborator_prompt" ||
                key == "after_char" -> InjectionPosition.AFTER_SYSTEM_PROMPT
            key == "top_of_chat" || key == "in_chat" || key == "before_messages" ->
                InjectionPosition.TOP_OF_CHAT
            key == "bottom_of_chat" || key == "before_last_user_message" ->
                InjectionPosition.BOTTOM_OF_CHAT
            else -> InjectionPosition.AFTER_SYSTEM_PROMPT
        }
    }

    private fun aruPositionDepth(position: String?): Int? {
        val text = position?.trim()?.lowercase().orEmpty()
        val parts = text.split(':')
        return if (parts.size == 2) parts[1].trim().toIntOrNull() else null
    }

    private fun mapAruRole(role: String?): MessageRole {
        return when (role?.trim()?.lowercase()) {
            "assistant", "ai", "model" -> MessageRole.ASSISTANT
            else -> MessageRole.USER
        }
    }

    private fun mapSillyTavernPosition(position: Int): InjectionPosition {
        return when (position) {
            0 -> InjectionPosition.BEFORE_SYSTEM_PROMPT
            1 -> InjectionPosition.AFTER_SYSTEM_PROMPT
            2 -> InjectionPosition.TOP_OF_CHAT
            3 -> InjectionPosition.TOP_OF_CHAT // After Examples -> 聊天历史开头
            4 -> InjectionPosition.AT_DEPTH    // @Depth 模式
            else -> InjectionPosition.AFTER_SYSTEM_PROMPT
        }
    }
}

@Serializable
private data class SillyTavernLorebook(
    val entries: Map<String, SillyTavernEntry> = emptyMap(),
)

@Serializable
private data class SillyTavernEntry(
    val key: List<String> = emptyList(),
    val content: String = "",
    val comment: String? = null,
    val constant: Boolean = false,
    val position: Int = 0,
    val order: Int = 100,
    val disable: Boolean = false,
    val depth: Int = 4,
    val scanDepth: Int? = null,
    val caseSensitive: Boolean? = null,
)

@Serializable
private data class AruWorldBook(
    val format: String? = null,
    val book: AruBook? = null,
    val entries: List<AruEntry> = emptyList(),
)

@Serializable
private data class AruBook(
    val title: String = "",
    val bookDescription: String = "",
    val enabled: Boolean = true,
)

@Serializable
private data class AruEntry(
    val title: String = "",
    val content: String = "",
    val enabled: Boolean = true,
    val keywordsJSON: String = "[]",
    val constantActive: Boolean = false,
    val caseSensitive: Boolean = false,
    val useRegex: Boolean = false,
    val position: String = "",
    val priority: Int = 0,
    val sortOrder: Int = 1,
    val role: String? = null,
    val scanDepth: Int = 4,
    val stickyTurns: Int = 0,
)
