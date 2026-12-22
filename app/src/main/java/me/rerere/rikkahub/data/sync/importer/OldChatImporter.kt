package me.rerere.rikkahub.data.sync.importer

import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.guessMimeTypeFromFileName
import kotlin.time.Instant as KotlinInstant

/**
 * 旧聊天导入：把 ChatGPT / Claude / DeepSeek 的官方导出转成 Elowen 的会话。
 *
 * 支持的输入：
 * - ChatGPT 导出：conversations.json（顶层数组或 `conversations` 数组），或官方导出 zip 里的 conversations.json；
 *   只沿 `current_node` 的父链取当前分支，跳过隐藏消息和系统/工具消息。
 * - Claude 导出：conversations.json（顶层数组），或官方导出 zip 里的 conversations.json；
 *   转换 text / thinking / image（base64 图片会保存到 Elowen 附件库）。
 * - DeepSeek 导出：官方 zip（manifest.json 版本 3 + chat_sessions/ 下的 json），也接受单个会话 JSON；
 *   只沿 `current_message_id` 的父链，附件从 zip 内读取。
 *
 * 约定：
 * - conversations.json 用 android.util.JsonReader 流式读取，一次只保留一条对话，避免大文件 OOM；
 * - identity 与仓库已有导入器保持同一套稳定 UUID 规则，重复导入会被识别为“已存在”；
 * - 解析失败/字段缺失抛出带中文原因的 [OldChatImportException]，单条对话解析失败只在 warnings 里提示并继续。
 */
object OldChatImporter {
    private const val MAX_ZIP_ENTRY_BYTES = 64 * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024
    private const val MAX_WARNINGS = 30

    /**
     * 解析文件，返回可导入的对话列表（不写入数据库、不保存附件）。
     * 空对话不会出现在列表里，数量由 [OldChatPreview.emptyConversationCount] 给出。
     */
    suspend fun preview(
        file: File,
        isExisting: suspend (Uuid) -> Boolean = { false },
        onProgress: suspend (parsedCount: Int) -> Unit = {},
    ): OldChatPreview = withContext(Dispatchers.IO) {
        checkReadableFile(file)
        val warnings = mutableListOf<String>()
        val conversations = mutableListOf<OldChatConversationInfo>()
        val seen = mutableSetOf<String>()
        var emptyCount = 0
        var total = 0
        try {
            forEachConversation(
                file = file,
                saveAttachment = null,
                warnings = warnings,
                onMissingAttachment = null,
            ) { _, parsed ->
                total++
                if (parsed == null) return@forEachConversation
                if (parsed.nodes.isEmpty()) {
                    emptyCount++
                    return@forEachConversation
                }
                if (!seen.add(parsed.identity)) return@forEachConversation
                val existing = try {
                    isExisting(parsed.conversationId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw OldChatImportException("检查是否已导入时出错：${describe(e)}")
                }
                conversations += OldChatConversationInfo(
                    key = parsed.identity,
                    title = parsed.title,
                    source = parsed.source,
                    messageCount = parsed.nodes.size,
                    createAt = parsed.createAt,
                    updateAt = parsed.updateAt,
                    alreadyImported = existing,
                )
                onProgress(conversations.size)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OldChatImportException) {
            throw e
        } catch (e: Exception) {
            throw OldChatImportException("读取或解析文件失败：${describe(e)}")
        }
        if (total == 0) {
            throw OldChatImportException(
                "没有识别出 ChatGPT、Claude 或 DeepSeek 的对话。请选择导出的 conversations.json，或官方导出的 zip 文件。"
            )
        }
        if (conversations.isEmpty()) {
            throw OldChatImportException(
                when {
                    warnings.isNotEmpty() -> "文件里没能读出可导入的对话：${warnings.first()}"
                    else -> "文件里一共有 $total 条对话，但都是空的（没有可导入的消息）。"
                }
            )
        }
        OldChatPreview(
            conversations = conversations,
            emptyConversationCount = emptyCount,
            warnings = warnings.toList(),
        )
    }

    /**
     * 把文件里的对话写入 Elowen。
     *
     * @param selectedKeys 只导入这些 key（来自 [OldChatPreview.conversations]）；传 null 表示全部。
     * @param shouldImportConversation 返回 false 时计为 skippedExisting（例如数据库里已有同一 id）。
     * @param saveAttachment 保存附件并返回 Elowen 可用的地址；返回 null 时用文字占位并计入 missingAttachments。
     * @param onConversation 收到转换好的 Conversation；调用方负责落库和补 ConversationConfig。
     */
    suspend fun import(
        file: File,
        assistantId: Uuid,
        selectedKeys: Set<String>? = null,
        shouldImportConversation: suspend (Uuid) -> Boolean = { true },
        saveAttachment: suspend (OldChatAttachment) -> String? = { null },
        onConversation: suspend (Conversation) -> Unit,
        onProgress: suspend (done: Int, total: Int) -> Unit = { _, _ -> },
    ): OldChatImportResult = withContext(Dispatchers.IO) {
        checkReadableFile(file)
        if (selectedKeys != null && selectedKeys.isEmpty()) {
            throw OldChatImportException("没有选择要导入的对话。")
        }
        val warnings = mutableListOf<String>()
        var imported = 0
        var skippedExisting = 0
        var skippedEmpty = 0
        var skippedUnselected = 0
        var missingAttachments = 0
        var total = 0
        var processedSelected = 0
        val progressTotal = selectedKeys?.size ?: 0
        val seen = mutableSetOf<String>()
        val handledKeys = mutableSetOf<String>()
        try {
            forEachConversation(
                file = file,
                saveAttachment = saveAttachment,
                warnings = warnings,
                onMissingAttachment = { missingAttachments++ },
            ) { _, parsed ->
                total++
                if (parsed == null) return@forEachConversation
                if (selectedKeys != null && parsed.identity !in selectedKeys) {
                    skippedUnselected++
                    return@forEachConversation
                }
                if (!seen.add(parsed.identity)) {
                    skippedExisting++
                    handledKeys += parsed.identity
                    return@forEachConversation
                }
                if (parsed.nodes.isEmpty()) {
                    skippedEmpty++
                    handledKeys += parsed.identity
                    processedSelected++
                    onProgress(processedSelected, progressTotal)
                    return@forEachConversation
                }
                if (shouldImportConversation(parsed.conversationId)) {
                    onConversation(parsed.toConversation(assistantId))
                    imported++
                } else {
                    skippedExisting++
                }
                handledKeys += parsed.identity
                processedSelected++
                onProgress(processedSelected, progressTotal)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OldChatImportException) {
            throw e
        } catch (e: Exception) {
            throw OldChatImportException("导入过程中出错：${describe(e)}")
        }
        if (total == 0) {
            throw OldChatImportException(
                "没有识别出 ChatGPT、Claude 或 DeepSeek 的对话。请选择导出的 conversations.json，或官方导出的 zip 文件。"
            )
        }
        OldChatImportResult(
            imported = imported,
            skippedExisting = skippedExisting,
            skippedEmpty = skippedEmpty,
            skippedUnselected = skippedUnselected,
            missingAttachments = missingAttachments,
            handledKeys = handledKeys.toSet(),
            warnings = warnings.toList(),
        )
    }

    // ------------------------------------------------------------------
    // 文件入口：判断 zip / JSON，再分发到 ChatGPT、Claude、DeepSeek
    // ------------------------------------------------------------------

    private suspend fun forEachConversation(
        file: File,
        saveAttachment: (suspend (OldChatAttachment) -> String?)?,
        warnings: MutableList<String>,
        onMissingAttachment: (() -> Unit)?,
        onItem: suspend (index: Int, parsed: ParsedConversation?) -> Unit,
    ) {
        if (isZipFile(file)) {
            val zip = try {
                ZipFile(file)
            } catch (e: Exception) {
                throw OldChatImportException("这个压缩包打不开，可能不是有效的 zip 文件。")
            }
            zip.use { z ->
                val entries = z.entries().asSequence().filter { !it.isDirectory }.toList()
                val conversationsEntry = entries
                    .filter { it.name == "conversations.json" || it.name.endsWith("/conversations.json") }
                    .minByOrNull { it.name.length }
                if (conversationsEntry != null) {
                    z.getInputStream(conversationsEntry).use { input ->
                        streamJsonConversations(input) { index, obj ->
                            onItem(index, parseItem(index, obj, saveAttachment, warnings))
                        }
                    }
                    return
                }
                val manifestEntry = z.getEntry("manifest.json")
                val sessionEntries = entries.filter {
                    it.name.startsWith("chat_sessions/") &&
                        it.name.removePrefix("chat_sessions/").let { name -> '/' !in name && name.endsWith(".json") }
                }
                if (manifestEntry != null || sessionEntries.isNotEmpty()) {
                    if (manifestEntry != null) {
                        val manifest = readZipObject(z, manifestEntry, "manifest.json", MAX_MANIFEST_BYTES)
                        val version = (manifest["export_format_version"] as? JsonPrimitive)?.intOrNull
                        if (version != 3) {
                            throw OldChatImportException(
                                "不支持的 DeepSeek 导出格式：需要版本 3，文件里是${version?.let { "版本 $it" } ?: "未知版本"}。"
                            )
                        }
                    }
                    if (sessionEntries.isEmpty()) {
                        throw OldChatImportException("压缩包里没有可导入的 DeepSeek 会话（chat_sessions 目录为空）。")
                    }
                    sessionEntries.forEachIndexed { index, entry ->
                        currentCoroutineContext().ensureActive()
                        val session = try {
                            readZipObject(z, entry, entry.name, MAX_ZIP_ENTRY_BYTES)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            addWarning(warnings, "${entry.name} 解析失败，已跳过：${describe(e)}")
                            null
                        }
                        if (session == null) {
                            onItem(index, null)
                        } else {
                            val parsed = try {
                                parseDeepSeekSession(session, z, saveAttachment, onMissingAttachment)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                addWarning(warnings, "${entry.name} 解析失败，已跳过：${describe(e)}")
                                null
                            }
                            onItem(index, parsed)
                        }
                    }
                    return
                }
                throw OldChatImportException(
                    "压缩包里没有找到 conversations.json（ChatGPT / Claude），也没有找到 DeepSeek 的 manifest.json 和 chat_sessions。"
                )
            }
        }
        FileInputStream(file).use { input ->
            streamJsonConversations(input) { index, obj ->
                onItem(index, parseItem(index, obj, saveAttachment, warnings))
            }
        }
    }

    private suspend fun parseItem(
        index: Int,
        obj: JsonObject,
        saveAttachment: (suspend (OldChatAttachment) -> String?)?,
        warnings: MutableList<String>,
    ): ParsedConversation? = try {
        parseJsonConversation(obj, index, saveAttachment)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        addWarning(warnings, "第 ${index + 1} 条对话解析失败，已跳过：${describe(e)}")
        null
    }

    private suspend fun parseJsonConversation(
        obj: JsonObject,
        index: Int,
        saveAttachment: (suspend (OldChatAttachment) -> String?)?,
    ): ParsedConversation? {
        (obj["mapping"] as? JsonObject)?.let { return parseChatGpt(obj, it, index) }
        (obj["chat_messages"] as? JsonArray)?.let { return parseClaude(obj, it, index, saveAttachment) }
        val messages = obj["messages"] as? JsonArray
        if (messages != null && obj.str("id") != null) {
            return parseDeepSeekSession(obj, null, saveAttachment, null)
        }
        return null
    }

    // ------------------------------------------------------------------
    // ChatGPT
    // ------------------------------------------------------------------

    private fun parseChatGpt(
        obj: JsonObject,
        mapping: JsonObject,
        index: Int,
    ): ParsedConversation? {
        val nodes = LinkedHashMap<String, JsonObject>()
        for ((id, value) in mapping) {
            val node = value as? JsonObject ?: continue
            nodes[id] = node
        }
        if (nodes.isEmpty()) return null
        val rawId = obj.str("conversation_id") ?: obj.str("id") ?: obj.str("uuid")
        val title = obj.str("title")?.trim()?.takeIf { it.isNotBlank() } ?: "ChatGPT 对话"
        val createAt = epochSeconds(obj["create_time"]) ?: Instant.now()
        val updateAt = epochSeconds(obj["update_time"]) ?: createAt
        val fallback = "chatgpt:conversation:#$index:$title@${obj.rawString("create_time") ?: ""}"
        val identity = if (rawId != null) "chatgpt:conversation:$rawId" else fallback
        val orderedNodeIds = orderChatGptNodes(nodes, obj.str("current_node"))
        val parsedNodes = mutableListOf<ParsedNode>()
        orderedNodeIds.forEach { nodeId ->
            val message = nodes[nodeId]?.get("message") as? JsonObject ?: return@forEach
            val role = when (((message["author"] as? JsonObject)?.str("role")) ?: message.str("role")) {
                "user" -> MessageRole.USER
                "assistant" -> MessageRole.ASSISTANT
                else -> return@forEach
            }
            val metadata = message["metadata"] as? JsonObject
            if (metadata?.bool("is_visually_hidden_from_conversation") == true) return@forEach
            val content = message["content"] as? JsonObject ?: return@forEach
            val builder = PartsBuilder()
            when (content.str("content_type")) {
                "text", "multimodal_text" -> {
                    (content["parts"] as? JsonArray).orEmpty().forEach { builder.chatGptPart(it) }
                    if (builder.isEmpty()) builder.text(content.str("text"))
                }
                "code", "execution_output", "system_error" -> builder.text(content.str("text"))
                "tether_browsing_display" -> builder.text(content.str("result") ?: content.str("text"))
                "tether_quote" -> {
                    val quoteTitle = content.str("title")
                    val quoteText = content.str("text")
                    when {
                        quoteText != null -> builder.text((quoteTitle?.let { "$it\n" } ?: "") + quoteText)
                        quoteTitle != null -> builder.text("[引用：$quoteTitle]")
                    }
                }
                "thoughts" -> (content["thoughts"] as? JsonArray).orEmpty().forEach { thought ->
                    val thoughtObj = thought as? JsonObject ?: return@forEach
                    builder.reasoning(thoughtObj.str("content") ?: thoughtObj.str("summary"))
                }
                "reasoning_recap" -> builder.reasoning(content.str("content"))
                "user_editable_context" -> Unit
                else -> builder.text(content.str("text") ?: content.str("result"))
            }
            if (builder.isEmpty()) return@forEach
            val timestamp = epochSeconds(message["create_time"]) ?: createAt
            parsedNodes += ParsedNode(
                id = nodeId,
                message = UIMessage(
                    role = role,
                    parts = builder.build(),
                    createdAt = timestamp.toElowenLocalDateTime(),
                ),
            )
        }
        return ParsedConversation(
            identity = identity,
            source = OldChatSource.CHATGPT,
            title = title,
            createAt = createAt,
            updateAt = updateAt,
            pinned = false,
            nodes = parsedNodes,
        )
    }

    private fun orderChatGptNodes(nodes: Map<String, JsonObject>, current: String?): List<String> {
        if (nodes.isEmpty()) return emptyList()
        val leaf = current?.takeIf { nodes.containsKey(it) } ?: run {
            nodes.entries
                .filter { (_, node) ->
                    (node["children"] as? JsonArray).orEmpty().isEmpty() && node["message"] is JsonObject
                }
                .maxByOrNull { (_, node) ->
                    epochSeconds((node["message"] as? JsonObject)?.get("create_time"))?.toEpochMilli()
                        ?: Long.MIN_VALUE
                }
                ?.key
                ?: nodes.entries.lastOrNull { it.value["message"] is JsonObject }?.key
        } ?: return emptyList()
        val path = ArrayDeque<String>()
        val visited = HashSet<String>()
        var id: String? = leaf
        while (id != null) {
            if (!visited.add(id)) break
            val node = nodes[id] ?: break
            path.addFirst(id)
            id = node.str("parent")
        }
        return path.toList()
    }

    // ------------------------------------------------------------------
    // Claude
    // ------------------------------------------------------------------

    private suspend fun parseClaude(
        obj: JsonObject,
        messages: JsonArray,
        index: Int,
        saveAttachment: (suspend (OldChatAttachment) -> String?)?,
    ): ParsedConversation? {
        val rawId = obj.str("uuid") ?: obj.str("id")
        val title = (obj.str("name") ?: obj.str("title"))?.trim()?.takeIf { it.isNotBlank() } ?: "Claude 对话"
        val createAt = parseIsoInstant(obj.str("created_at")) ?: Instant.now()
        val updateAt = parseIsoInstant(obj.str("updated_at")) ?: createAt
        val fallback = "claude:conversation:#$index:$title@${obj.rawString("created_at") ?: ""}"
        val identity = if (rawId != null) "claude:conversation:$rawId" else fallback
        val parsedNodes = mutableListOf<ParsedNode>()
        messages.forEachIndexed { messageIndex, element ->
            val message = element as? JsonObject ?: return@forEachIndexed
            val role = when ((message.str("sender") ?: message.str("role"))?.lowercase()) {
                "human", "user" -> MessageRole.USER
                "assistant" -> MessageRole.ASSISTANT
                else -> return@forEachIndexed
            }
            val builder = PartsBuilder()
            when (val content = message["content"]) {
                is JsonArray -> content.forEach { block -> addClaudeBlock(builder, block, saveAttachment) }
                is JsonPrimitive -> builder.text(content.contentOrNull)
                else -> Unit
            }
            if (builder.isEmpty()) builder.text(message.str("text"))
            addClaudeAttachments(builder, message)
            if (builder.isEmpty()) return@forEachIndexed
            val timestamp = parseIsoInstant(message.str("created_at")) ?: createAt
            parsedNodes += ParsedNode(
                id = message.str("uuid") ?: "msg-$messageIndex",
                message = UIMessage(
                    role = role,
                    parts = builder.build(),
                    createdAt = timestamp.toElowenLocalDateTime(),
                ),
            )
        }
        return ParsedConversation(
            identity = identity,
            source = OldChatSource.CLAUDE,
            title = title,
            createAt = createAt,
            updateAt = updateAt,
            pinned = false,
            nodes = parsedNodes,
        )
    }

    private suspend fun addClaudeBlock(
        builder: PartsBuilder,
        block: JsonElement,
        saveAttachment: (suspend (OldChatAttachment) -> String?)?,
    ) {
        if (block is JsonPrimitive) {
            builder.text(block.contentOrNull)
            return
        }
        val content = block as? JsonObject ?: return
        when (content.str("type")) {
            "text" -> builder.text(content.str("text"))
            "thinking" -> builder.reasoning(content.str("thinking") ?: content.str("text"))
            "image" -> {
                val source = content["source"] as? JsonObject
                val url = when (source?.str("type")) {
                    "base64" -> {
                        val data = source?.str("data")
                        val mime = source?.str("media_type")?.takeIf { it.isNotBlank() } ?: "image/png"
                        if (data != null && saveAttachment != null) {
                            val bytes = try {
                                Base64.decode(data, Base64.DEFAULT)
                            } catch (e: Exception) {
                                null
                            }
                            if (bytes != null && bytes.isNotEmpty()) {
                                saveAttachment(
                                    OldChatAttachment(
                                        fileName = "attachment.${extensionFor(mime)}",
                                        mimeType = mime,
                                        bytes = bytes,
                                    )
                                )
                            } else {
                                null
                            }
                        } else {
                            null
                        }
                    }
                    "url" -> source?.str("url")?.takeIf {
                        it.startsWith("http://") || it.startsWith("https://") || it.startsWith("file:")
                    }
                    else -> null
                }
                if (url.isNullOrBlank()) builder.text("[图片]") else builder.image(url)
            }
            "document" -> {
                val source = content["source"] as? JsonObject
                val fileName = content.str("name") ?: content.str("title") ?: source?.str("filename")
                builder.text("[文档：${fileName ?: "未命名"}]")
            }
            "tool_use", "server_tool_use", "tool_result", "web_search_tool_result", "search_result", "redacted_thinking" -> Unit
            else -> builder.text(content.str("text"))
        }
    }

    private fun addClaudeAttachments(builder: PartsBuilder, message: JsonObject) {
        val names = HashSet<String>()
        (message["attachments"] as? JsonArray).orEmpty().forEach { element ->
            val attachment = element as? JsonObject ?: return@forEach
            val name = attachment.str("file_name") ?: "附件"
            names += name
            val extracted = attachment.str("extracted_content")
            if (extracted != null) {
                builder.text("[附件：$name]\n$extracted")
            } else {
                builder.text("[附件：$name]")
            }
        }
        (message["files"] as? JsonArray).orEmpty().forEach { element ->
            val file = element as? JsonObject ?: return@forEach
            val name = file.str("file_name") ?: return@forEach
            if (names.add(name)) builder.text("[附件：$name]")
        }
    }

    // ------------------------------------------------------------------
    // DeepSeek
    // ------------------------------------------------------------------

    private suspend fun parseDeepSeekSession(
        session: JsonObject,
        zip: ZipFile?,
        saveAttachment: (suspend (OldChatAttachment) -> String?)?,
        onMissingAttachment: (() -> Unit)?,
    ): ParsedConversation {
        val sessionId = session.str("id")?.takeIf { it.isNotBlank() }
            ?: throw OldChatImportException("DeepSeek 会话缺少 id。")
        val rawMessages = session["messages"] as? JsonArray
            ?: throw OldChatImportException("DeepSeek 会话 $sessionId 缺少消息列表（messages）。")
        val messages = LinkedHashMap<String, JsonObject>()
        rawMessages.forEach { element ->
            val message = element as? JsonObject
                ?: throw OldChatImportException("DeepSeek 会话 $sessionId 里有无法识别的消息。")
            val messageId = message.str("id")?.takeIf { it.isNotBlank() }
                ?: throw OldChatImportException("DeepSeek 会话 $sessionId 里有消息缺少 id。")
            if (messages.put(messageId, message) != null) {
                throw OldChatImportException("DeepSeek 会话 $sessionId 里有重复的消息 id：$messageId")
            }
        }
        val createAt = parseIsoInstant(session.str("inserted_at")) ?: Instant.now()
        val updateAt = parseIsoInstant(session.str("updated_at")) ?: createAt
        val branch = deepSeekBranch(messages, session.str("current_message_id"), sessionId)
        val savedFiles = mutableMapOf<String, String?>()
        val parsedNodes = mutableListOf<ParsedNode>()
        branch.forEach { messageId ->
            val message = messages.getValue(messageId)
            val role = when (message.str("role")) {
                "USER" -> MessageRole.USER
                "ASSISTANT" -> MessageRole.ASSISTANT
                else -> return@forEach
            }
            val timestamp = parseIsoInstant(message.str("inserted_at")) ?: createAt
            val parts = mutableListOf<UIMessagePart>()
            val citations = mutableListOf<UIMessageAnnotation.UrlCitation>()
            (message["fragments"] as? JsonArray).orEmpty().forEachIndexed { fragmentIndex, element ->
                val fragment = element as? JsonObject ?: return@forEachIndexed
                when (val type = fragment.str("type")) {
                    "THINK" -> fragment.str("content")?.takeIf { it.isNotBlank() }?.let { reasoning ->
                        val start = KotlinInstant.fromEpochMilliseconds(timestamp.toEpochMilli())
                        val seconds = (fragment["elapsed_secs"] as? JsonPrimitive)?.doubleOrNull
                            ?.takeIf { it.isFinite() && it >= 0 }
                        parts += UIMessagePart.Reasoning(
                            reasoning = reasoning,
                            createdAt = start,
                            finishedAt = start + (seconds ?: 0.0).seconds,
                        )
                    }
                    "FILE" -> (fragment["files"] as? JsonArray).orEmpty().forEach { fileElement ->
                        val attachment = fileElement as? JsonObject ?: return@forEach
                        val path = attachment.str("export_path")
                        val name = attachment.str("file_name") ?: "attachment"
                        val mime = guessMimeTypeFromFileName(name)
                        var url: String? = null
                        if (!path.isNullOrBlank() && zip != null && saveAttachment != null) {
                            if (!savedFiles.containsKey(path)) {
                                val entry = zip.getEntry(path)?.takeUnless { it.isDirectory }
                                val bytes = if (entry != null) {
                                    try {
                                        readZipBytes(zip, entry, MAX_ZIP_ENTRY_BYTES)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        null
                                    }
                                } else {
                                    null
                                }
                                savedFiles[path] = bytes?.let { saveAttachment(OldChatAttachment(name, mime, it)) }
                            }
                            url = savedFiles[path]
                        }
                        if (url.isNullOrBlank()) {
                            onMissingAttachment?.invoke()
                            parts += UIMessagePart.Text("[附件缺失：$name]")
                        } else if (attachment.bool("is_image") == true) {
                            parts += UIMessagePart.Image(url)
                        } else {
                            parts += UIMessagePart.Document(url = url, fileName = name, mime = mime)
                        }
                    }
                    "TOOL_SEARCH", "TOOL_OPEN", "TOOL_IMAGE_SEARCH" -> {
                        parts += UIMessagePart.ServerTool(
                            toolCallId = "deepseek:$sessionId:$messageId:$fragmentIndex",
                            toolName = type.lowercase().removePrefix("tool_"),
                            input = JsonObject(fragment.filterKeys { it == "queries" || it == "url" }),
                            output = fragment,
                            status = if (fragment.str("status") == "FINISHED") {
                                ServerToolStatus.COMPLETED
                            } else {
                                ServerToolStatus.FAILED
                            },
                        )
                        val sources = if (type == "TOOL_OPEN") {
                            listOf(fragment)
                        } else {
                            (fragment["results"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                        }
                        sources.forEach { source ->
                            source.str("url")?.takeIf { it.isNotBlank() }?.let { url ->
                                citations += UIMessageAnnotation.UrlCitation(
                                    title = source.str("title")?.takeIf { it.isNotBlank() } ?: url,
                                    url = url,
                                )
                            }
                        }
                    }
                    else -> fragment.str("content")?.takeIf { it.isNotBlank() }?.let {
                        parts += UIMessagePart.Text(it)
                    }
                }
            }
            if (parts.isEmpty()) return@forEach
            parsedNodes += ParsedNode(
                id = messageId,
                message = UIMessage(
                    role = role,
                    parts = parts,
                    annotations = citations.distinctBy { it.url },
                    createdAt = timestamp.toElowenLocalDateTime(),
                ),
            )
        }
        return ParsedConversation(
            identity = "deepseek:session:$sessionId",
            source = OldChatSource.DEEPSEEK,
            title = session.str("title")?.takeIf { it.isNotBlank() } ?: "DeepSeek",
            createAt = createAt,
            updateAt = updateAt,
            pinned = session.bool("pinned") == true,
            nodes = parsedNodes,
        )
    }

    private fun deepSeekBranch(messages: Map<String, JsonObject>, currentId: String?, sessionId: String): List<String> {
        if (currentId == null) return emptyList()
        if (currentId !in messages) {
            throw OldChatImportException("DeepSeek 会话 $sessionId 的当前消息不存在，无法确定对话分支。")
        }
        val path = mutableListOf<String>()
        val visited = HashSet<String>()
        var id: String? = currentId
        while (id != null) {
            if (!visited.add(id)) {
                throw OldChatImportException("DeepSeek 会话 $sessionId 的消息关系出现循环，无法确定对话分支。")
            }
            val message = messages[id]
                ?: throw OldChatImportException("DeepSeek 会话 $sessionId 的消息缺少父消息：$id")
            path += id
            id = message.str("parent_id")
        }
        return path.asReversed()
    }

    // ------------------------------------------------------------------
    // JSON 流式读取与 zip 小工具
    // ------------------------------------------------------------------

    private suspend fun streamJsonConversations(
        input: InputStream,
        onObject: suspend (index: Int, obj: JsonObject) -> Unit,
    ) {
        val reader = readerFor(input)
        reader.use {
            when (it.peek()) {
                JsonToken.BEGIN_ARRAY -> {
                    it.beginArray()
                    var index = 0
                    while (it.hasNext()) {
                        val element = readElement(it)
                        if (element is JsonObject) onObject(index, element)
                        index++
                    }
                    it.endArray()
                }
                JsonToken.BEGIN_OBJECT -> {
                    it.beginObject()
                    val fields = LinkedHashMap<String, JsonElement>()
                    var streamedAny = false
                    var streamedIndex = 0
                    while (it.hasNext()) {
                        val name = it.nextName()
                        if ((name == "conversations" || name == "chat_sessions") && it.peek() == JsonToken.BEGIN_ARRAY) {
                            it.beginArray()
                            while (it.hasNext()) {
                                val element = readElement(it)
                                if (element is JsonObject) {
                                    onObject(streamedIndex, element)
                                    streamedIndex++
                                }
                            }
                            it.endArray()
                            streamedAny = true
                        } else {
                            fields[name] = readElement(it)
                        }
                    }
                    it.endObject()
                    if (!streamedAny && fields.isNotEmpty()) {
                        onObject(0, JsonObject(fields))
                    }
                }
                else -> throw OldChatImportException("文件不是有效的 JSON 导出（顶层既不是列表也不是对象）。")
            }
        }
    }

    private fun readElement(reader: JsonReader): JsonElement = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> {
            reader.beginObject()
            val fields = LinkedHashMap<String, JsonElement>()
            while (reader.hasNext()) {
                val name = reader.nextName()
                fields[name] = readElement(reader)
            }
            reader.endObject()
            JsonObject(fields)
        }
        JsonToken.BEGIN_ARRAY -> {
            reader.beginArray()
            val items = ArrayList<JsonElement>()
            while (reader.hasNext()) items += readElement(reader)
            reader.endArray()
            JsonArray(items)
        }
        JsonToken.STRING -> JsonPrimitive(reader.nextString())
        JsonToken.NUMBER -> {
            val raw = reader.nextString()
            if (raw.contains('.') || raw.contains('e') || raw.contains('E')) {
                JsonPrimitive(raw.toDoubleOrNull() ?: 0.0)
            } else {
                raw.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(raw.toDoubleOrNull() ?: 0.0)
            }
        }
        JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
        JsonToken.NULL -> {
            reader.nextNull()
            JsonNull
        }
        else -> throw OldChatImportException("JSON 内容格式不正确（遇到了意外的标记）。")
    }

    private fun readerFor(input: InputStream): JsonReader {
        val buffered = if (input is BufferedInputStream) input else BufferedInputStream(input)
        buffered.mark(3)
        val b0 = buffered.read()
        val b1 = buffered.read()
        val b2 = buffered.read()
        if (!(b0 == 0xEF && b1 == 0xBB && b2 == 0xBF)) buffered.reset()
        return JsonReader(InputStreamReader(buffered, Charsets.UTF_8))
    }

    private fun isZipFile(file: File): Boolean = FileInputStream(file).use { input ->
        val header = ByteArray(4)
        val count = input.read(header)
        count >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
    }

    private fun readZipObject(zip: ZipFile, entry: ZipEntry, label: String, maxBytes: Int): JsonObject {
        val bytes = readZipBytes(zip, entry, maxBytes)
        val text = bytes.decodeToString().removePrefix("\uFEFF")
        return try {
            JsonInstant.parseToJsonElement(text) as? JsonObject
                ?: throw OldChatImportException("$label 不是有效的 JSON 对象。")
        } catch (e: OldChatImportException) {
            throw e
        } catch (e: Exception) {
            throw OldChatImportException("$label 不是有效的 JSON：${describe(e)}")
        }
    }

    private fun readZipBytes(zip: ZipFile, entry: ZipEntry, maxBytes: Int): ByteArray {
        if (entry.size > maxBytes) {
            throw OldChatImportException("压缩包里的 ${entry.name} 太大（超过 ${maxBytes / 1024 / 1024}MB），已跳过。")
        }
        return zip.getInputStream(entry).use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) {
                    throw OldChatImportException("压缩包里的 ${entry.name} 太大（超过 ${maxBytes / 1024 / 1024}MB），已跳过。")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    private fun checkReadableFile(file: File) {
        if (!file.exists() || !file.isFile) throw OldChatImportException("要导入的文件不存在：${file.name}")
        if (!file.canRead()) throw OldChatImportException("没有权限读取文件：${file.name}")
        if (file.length() == 0L) throw OldChatImportException("文件是空的，没有内容可导入。")
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.rawString(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun epochSeconds(value: JsonElement?): Instant? {
        val seconds = (value as? JsonPrimitive)?.doubleOrNull ?: return null
        if (!seconds.isFinite()) return null
        return try {
            val wholeSeconds = seconds.toLong()
            val nanos = ((seconds - wholeSeconds) * 1_000_000_000.0).toLong()
            Instant.ofEpochSecond(wholeSeconds, nanos)
        } catch (e: Exception) {
            null
        }
    }

    private fun parseIsoInstant(value: String?): Instant? =
        value?.takeIf { it.isNotBlank() }?.let {
            try {
                Instant.parse(it)
            } catch (e: Exception) {
                null
            }
        }

    private fun Instant.toElowenLocalDateTime(): LocalDateTime =
        KotlinInstant.fromEpochMilliseconds(toEpochMilli()).toLocalDateTime(TimeZone.currentSystemDefault())

    private fun extensionFor(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "bin"
    }

    private fun describe(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    private fun addWarning(warnings: MutableList<String>, message: String) {
        if (warnings.size < MAX_WARNINGS) {
            warnings += message
        } else if (warnings.size == MAX_WARNINGS) {
            warnings += "……还有更多解析提示未显示。"
        }
    }

    private fun stableUuid(value: String): Uuid = Uuid.parse(UUID.nameUUIDFromBytes(value.toByteArray()).toString())

    /** 把相邻的文本/思考碎片合并，避免一条消息里出现几十个 Text 部件。 */
    private class PartsBuilder {
        private val parts = mutableListOf<UIMessagePart>()

        fun isEmpty(): Boolean = parts.isEmpty()

        fun text(value: String?) {
            val text = value ?: return
            if (text.isBlank()) return
            val last = parts.lastOrNull()
            if (last is UIMessagePart.Text) {
                parts[parts.lastIndex] = UIMessagePart.Text(last.text + "\n" + text, last.metadata)
            } else {
                parts += UIMessagePart.Text(text)
            }
        }

        fun reasoning(value: String?) {
            val text = value ?: return
            if (text.isBlank()) return
            val last = parts.lastOrNull()
            if (last is UIMessagePart.Reasoning) {
                parts[parts.lastIndex] = last.copy(reasoning = last.reasoning + "\n" + text)
            } else {
                parts += UIMessagePart.Reasoning(reasoning = text)
            }
        }

        fun image(url: String) {
            parts += UIMessagePart.Image(url)
        }

        /** ChatGPT 的 content.parts 里既有纯字符串，也有图片/语音等对象。 */
        fun chatGptPart(part: JsonElement) {
            when (part) {
                is JsonPrimitive -> text(part.contentOrNull)
                is JsonObject -> {
                    val type = part.str("content_type") ?: part.str("type") ?: ""
                    when {
                        type == "image_asset_pointer" || type == "image_url" || type == "image" ||
                            part.containsKey("image_url") -> text("[图片]")
                        type.startsWith("audio") -> text("[语音]")
                        else -> part.str("text")?.let { text(it) } ?: text("[未支持的附件]")
                    }
                }
                else -> Unit
            }
        }

        fun build(): List<UIMessagePart> = parts
    }

    private data class ParsedNode(
        val id: String,
        val message: UIMessage,
    )

    private data class ParsedConversation(
        val identity: String,
        val source: OldChatSource,
        val title: String,
        val createAt: Instant,
        val updateAt: Instant,
        val pinned: Boolean,
        val nodes: List<ParsedNode>,
    ) {
        val conversationId: Uuid get() = stableUuid(identity)

        fun toConversation(assistantId: Uuid): Conversation = Conversation(
            id = conversationId,
            assistantId = assistantId,
            title = title,
            messageNodes = nodes.map { node ->
                MessageNode(
                    id = stableUuid("$identity:node:${node.id}"),
                    messages = listOf(node.message.copy(id = stableUuid("$identity:message:${node.id}"))),
                )
            },
            isPinned = pinned,
            createAt = createAt,
            updateAt = updateAt,
        )
    }
}

enum class OldChatSource(val displayName: String) {
    CHATGPT("ChatGPT"),
    CLAUDE("Claude"),
    DEEPSEEK("DeepSeek"),
}

data class OldChatAttachment(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
)

data class OldChatConversationInfo(
    val key: String,
    val title: String,
    val source: OldChatSource,
    val messageCount: Int,
    val createAt: Instant,
    val updateAt: Instant,
    val alreadyImported: Boolean,
)

data class OldChatPreview(
    val conversations: List<OldChatConversationInfo>,
    val emptyConversationCount: Int,
    val warnings: List<String>,
)

data class OldChatImportResult(
    val imported: Int,
    val skippedExisting: Int,
    val skippedEmpty: Int,
    val skippedUnselected: Int,
    val missingAttachments: Int,
    /** 这次实际处理过（已导入或确认已存在/为空）的对话 key，页面据此把它们标成“已导入过”。 */
    val handledKeys: Set<String> = emptySet(),
    val warnings: List<String>,
)

class OldChatImportException(message: String) : Exception(message)
