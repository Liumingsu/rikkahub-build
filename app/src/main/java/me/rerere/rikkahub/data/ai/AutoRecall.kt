package me.rerere.rikkahub.data.ai

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.memory.MemoryConflictStore
import me.rerere.rikkahub.data.model.Conversation

/**
 * 确定性自动召回档位。
 *
 * - OFF：完全关闭，零行为变化、零延迟。
 * - SHADOW：并发计算并记录日志，但不注入提示词。
 * - ON：计算并注入到本轮系统提示词（内置记忆之后、工具说明之前）。
 */
@Serializable
enum class AutoRecallMode {
    OFF,
    SHADOW,
    ON,
}

/** 单条自动召回结果。 */
private data class AutoRecallEntry(
    val source: String,
    val date: String,
    val content: String,
    val toolName: String = "",
    val rank: Int = 0,
)

/** 一次自动召回要调用的工具及其参数。 */
private data class RecallToolSpec(
    val toolName: String,
    val args: JsonObject,
)

/** 单个工具的调用结果。 */
private data class ToolOutcome(
    val spec: RecallToolSpec,
    val elapsedMs: Long,
    val entries: List<AutoRecallEntry>,
    val outputChars: Int,
    val errorType: String?,
)

private const val TAG = "AutoRecall"

/** 单工具超时（毫秒）。 */
private const val TOOL_TIMEOUT_MS = 1200L

/** 注入块总预算（字符数，含头部）。 */
private const val MAX_TOTAL_CHARS = 1200

/** 单条最大字符数（含来源/日期前缀，超了截断加「…」）。 */
private const val MAX_ENTRY_CHARS = 200

/** 默认每轮最多注入条数（助手设置里可调 1–3）。 */
private const val DEFAULT_MAX_ENTRIES = 3

/** 每轮上限的硬顶，设置值会被夹到这个范围内。 */
private const val MAX_ENTRIES_CAP = 3

/** 默认冷却小时数：同一条记忆在这段时间内不重复注入。 */
private const val DEFAULT_COOLDOWN_HOURS = 6

/** 一次召回最多记录多少条明细，避免日志无限膨胀。 */
private const val MAX_RECALL_HITS = 12

/** 日志里查询文本最多保留的字符数。 */
private const val QUERY_LOG_CHARS = 40

/** 日志里注入块预览最多保留的字符数。 */
private const val BLOCK_LOG_CHARS = 120

/** 应用内记录里影子预览最多保留的字符数。 */
private const val SHADOW_LOG_CHARS = 300

/** 固定头部。 */
private const val HEADER = "【本轮自动召回：仅供你自然使用，可忽略；日期优先，冲突时以更新者为准】"

private val WHITESPACE = Regex("\\s+")
private val MEMORY_LINE = Regex("""^-\s*(\d{4}-\d{2}-\d{2})\s*·\s*(.+)$""")
private val ARCHIVE_LINE = Regex("""^-\s*(\d{2}-\d{2}\s+\d{2}:\d{2})\s*\[([^\]]+)\]\s*(.*)$""")

/** 寒暄和语气词：整句只有这些词时不翻记忆库。 */
private val SMALL_TALK_WORDS = setOf(
    "你好", "您好", "在吗", "在么", "在不在", "哈喽", "嗨", "早上好", "早安", "上午好", "中午好",
    "下午好", "晚上好", "晚安", "早", "hi", "hello", "hey", "hiya",
    "好的", "好", "嗯", "嗯嗯", "哦", "噢", "喔", "啊", "好呀", "好啊", "行", "可以", "ok", "okay",
    "哈哈", "哈哈哈", "呵呵", "嘿嘿", "谢谢", "多谢", "感谢", "辛苦了", "不客气", "没事",
    "拜拜", "再见", "回见", "么么", "抱抱",
)

private const val TRIM_CHARS = "，。！？!?.,~～…、:：;；\"'“”‘’()（）[]【】<>《》"

/**
 * 寒暄、语气词、单字（“早”“嗯”）不值得翻记忆库：省一次查询，也避免把这类词拿去语义检索。
 * 两三个字的正常问题（“头疼”“失业”）仍然会查。
 */
internal fun isSmallTalk(query: String): Boolean {
    val compact = query.filterNot { it.isWhitespace() || it in TRIM_CHARS }
    if (compact.isEmpty()) return true
    if (compact.length <= 1) return true
    val lower = compact.lowercase()
    if (lower in SMALL_TALK_WORDS) return true
    // “你好呀”“在吗呀”这类带语气词尾巴的寒暄
    val stripped = lower.dropLastWhile { it in "呀啊吧呢吖啦" }
    return stripped.isNotEmpty() && stripped in SMALL_TALK_WORDS
}

/**
 * 从会话末尾取本轮正常用户轮的纯文本查询。
 *
 * 只在“最后一条是真正的 USER 消息”时返回非空：工具结果续轮携带 Tool 部分、
 * 助手重新生成轮的末条是 ASSISTANT，仅通知轮只有 Notice、压缩检查点会被排除。
 */
internal fun autoRecallQuery(conversation: Conversation): String? {
    val node = conversation.messageNodes.lastOrNull() ?: return null
    val message = node.messages.getOrNull(node.selectIndex) ?: return null
    if (message.role != MessageRole.USER) return null
    if (message.isContextCheckpoint || message.isNoticeOnly) return null
    if (message.getTools().isNotEmpty()) return null
    val text = message.parts
        .filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
        .trim()
    return text.ifEmpty { null }
}

/**
 * 并发执行自动召回。
 *
 * @return mode 为 ON 且有可用条目时返回渲染好的提示块；SHADOW / OFF / 无结果 / 全部失败时返回 null。
 */
internal suspend fun prefetchAutoRecall(
    tools: List<Tool>,
    query: String,
    mode: AutoRecallMode,
    assistantId: String = "",
    maxEntries: Int = DEFAULT_MAX_ENTRIES,
    cooldownHours: Int = DEFAULT_COOLDOWN_HOURS,
    skipGreeting: Boolean = true,
    conflictMemoryId: String? = null,
): String? {
    if (mode == AutoRecallMode.OFF) return null
    val trimmedQuery = query.replace(WHITESPACE, " ").trim()
    if (trimmedQuery.isEmpty()) return null

    val startedAt = System.nanoTime()
    val now = System.currentTimeMillis()
    val entryLimit = maxEntries.coerceIn(1, MAX_ENTRIES_CAP)

    // 寒暄/短句不翻库：只记一条说明，省一次工具调用
    if (skipGreeting && isSmallTalk(trimmedQuery)) {
        Log.i(TAG, "autoRecall skipped: small talk query=\"${trimmedQuery.take(QUERY_LOG_CHARS)}\"")
        runCatching {
            AutoRecallLog.append(
                AutoRecallRecord(
                    time = now,
                    mode = mode.name,
                    query = trimmedQuery,
                    block = "未翻库：寒暄或短句",
                    ms = (System.nanoTime() - startedAt) / 1_000_000,
                    assistantId = assistantId,
                )
            )
        }
        return null
    }

    // 冷却：同一条在 cooldownHours 内已经被 ON 档注入过，就不再重复注入
    val cooldownMs = cooldownHours.coerceAtLeast(0).toLong() * 60L * 60L * 1000L
    val cooldownKeys = if (cooldownMs > 0) {
        runCatching {
            AutoRecallLog.load()
                .asSequence()
                .filter { it.mode == AutoRecallMode.ON.name && it.assistantId == assistantId && it.time >= now - cooldownMs }
                .flatMap { it.hits.asSequence() }
                .filter { it.injected }
                .map { it.key }
                .filter { it.isNotEmpty() }
                .toSet()
        }.getOrElse { emptySet() }
    } else {
        emptySet()
    }
    val specs = listOf(
        RecallToolSpec(
            toolName = "memory_context",
            args = buildJsonObject {
                put("query", trimmedQuery)
                put("k", 4)
            },
        ),
        RecallToolSpec(
            toolName = "archive_search",
            args = buildJsonObject {
                put("query", trimmedQuery)
                put("days", 365)
                put("limit", 3)
            },
        ),
        RecallToolSpec(
            toolName = "conversation_search",
            args = buildJsonObject {
                put("query", trimmedQuery)
                put("limit", 3)
            },
        ),
    )

    val present = specs.mapNotNull { spec -> findTool(tools, spec.toolName)?.let { spec to it } }
    val absent = specs.filter { spec -> findTool(tools, spec.toolName) == null }.map { it.toolName }

    val outcomes: List<ToolOutcome> = coroutineScope {
        present.map { (spec, tool) ->
            async { executeTool(spec, tool) }
        }.awaitAll()
    }

    val entries = outcomes.flatMap { it.entries }
    val conflictStatements = if (conflictMemoryId != null) {
        runCatching {
            MemoryConflictStore.list(conflictMemoryId)
                .filter { it.isOpen }
                .flatMap { listOf(it.olderStatement, it.newerStatement) }
        }.getOrElse { emptyList() }
    } else {
        emptyList()
    }
    val rendered = renderAutoRecallBlock(
        entries = entries,
        maxEntries = entryLimit,
        cooldownKeys = cooldownKeys,
        cooldownHours = cooldownHours,
        conflictStatements = conflictStatements,
    )
    val block = rendered.block
    val injected = mode == AutoRecallMode.ON && block != null
    // SHADOW 档照常算出“本来会注入什么”，但标明只是影子，并没有进提示词
    val hits = if (mode == AutoRecallMode.ON) {
        rendered.hits
    } else {
        rendered.hits.map { hit ->
            if (hit.injected) hit.copy(injected = false, dropReason = "影子模式不注入") else hit
        }
    }

    logAutoRecall(
        mode = mode,
        query = trimmedQuery,
        outcomes = outcomes,
        absent = absent,
        block = block,
        injected = injected,
    )

    // 应用内「自动召回记录」：SHADOW 与 ON 都记一条，失败/超时由 block 里的说明体现
    runCatching {
        AutoRecallLog.append(
            AutoRecallRecord(
                time = now,
                mode = mode.name,
                query = trimmedQuery,
                block = autoRecallLogBlock(
                    mode = mode,
                    block = block,
                    outcomes = outcomes,
                    absent = absent,
                ),
                ms = (System.nanoTime() - startedAt) / 1_000_000,
                assistantId = assistantId,
                hits = hits,
            )
        )
    }

    return if (injected) block else null
}

private fun findTool(tools: List<Tool>, name: String): Tool? {
    tools.firstOrNull { it.name == name }?.let { return it }
    // memory_context 通过 MCP 挂载时实际名为 mcp__<服务器名>__memory_context
    if (name == "memory_context") {
        return tools.firstOrNull { it.name.endsWith("__memory_context") }
    }
    return null
}

private suspend fun executeTool(spec: RecallToolSpec, tool: Tool): ToolOutcome {
    val startedAt = System.nanoTime()
    var errorType: String? = null
    val parts: List<UIMessagePart>? = try {
        withTimeoutOrNull(TOOL_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                tool.execute(spec.args)
            }
        }
    } catch (e: CancellationException) {
        // 仅当外层协程被取消时向外传播；工具自身的取消/超时按静默失败处理
        if (!currentCoroutineContext().isActive) throw e
        errorType = e.javaClass.simpleName
        Log.w(TAG, "tool ${spec.toolName} cancelled: ${e.javaClass.simpleName}", e)
        null
    } catch (e: Throwable) {
        errorType = e.javaClass.simpleName
        Log.w(TAG, "tool ${spec.toolName} failed: ${e.javaClass.simpleName}", e)
        null
    }

    val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
    if (parts == null) {
        if (errorType == null) errorType = "Timeout"
        return ToolOutcome(
            spec = spec,
            elapsedMs = elapsedMs,
            entries = emptyList(),
            outputChars = 0,
            errorType = errorType,
        )
    }

    val text = parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
    val entries = parseEntries(spec.toolName, text)
    return ToolOutcome(
        spec = spec,
        elapsedMs = elapsedMs,
        entries = entries,
        outputChars = text.length,
        errorType = null,
    )
}

private fun parseEntries(toolName: String, text: String): List<AutoRecallEntry> {
    return when (toolName) {
        "memory_context" -> parseMemoryEntries(text)
        "archive_search" -> parseArchiveEntries(text)
        "conversation_search" -> parseConversationEntries(text)
        else -> emptyList()
    }
}

/**
 * 服务端记忆格式（memory.py format_block）：
 * `- 2026-12-05 · fact · 标题：正文｜标签`
 * `- 2026-12-05 · 标题：正文`（【祂的笔记】段）
 */
private fun parseMemoryEntries(text: String): List<AutoRecallEntry> {
    val entries = mutableListOf<AutoRecallEntry>()
    var currentSource = "服务端记忆"
    text.lineSequence().forEach { raw ->
        val line = raw.trim()
        when {
            line.startsWith("【祂的笔记】") -> currentSource = "祂的笔记"
            line.startsWith("【你记得的事】") -> currentSource = "服务端记忆"
            line.startsWith("- ") -> {
                val match = MEMORY_LINE.matchEntire(line)
                val entry = if (match != null) {
                    AutoRecallEntry(
                        source = currentSource,
                        date = match.groupValues[1],
                        content = match.groupValues[2],
                    )
                } else {
                    val content = line.removePrefix("- ").trim()
                    if (content.isNotEmpty()) AutoRecallEntry(currentSource, "", content) else null
                }
                if (entry != null) {
                    entries += entry.copy(toolName = "memory_context", rank = entries.size + 1)
                }
            }
        }
    }
    return entries
}

/**
 * 往昔归档格式（ArchiveSearchTool）：
 * `- MM-dd HH:mm [她] 正文`
 */
private fun parseArchiveEntries(text: String): List<AutoRecallEntry> {
    val entries = mutableListOf<AutoRecallEntry>()
    text.lineSequence().forEach { raw ->
        val line = raw.trim()
        if (line.startsWith("- ")) {
            val match = ARCHIVE_LINE.matchEntire(line)
            if (match != null) {
                val who = match.groupValues[2].trim()
                val body = match.groupValues[3].trim()
                val content = if (who.isEmpty()) body else "$who：$body"
                if (content.isNotEmpty()) {
                    entries += AutoRecallEntry("往昔", match.groupValues[1], content)
                        .copy(toolName = "archive_search", rank = entries.size + 1)
                }
            } else {
                val content = line.removePrefix("- ").trim()
                if (content.isNotEmpty()) {
                    entries += AutoRecallEntry("往昔", "", content)
                        .copy(toolName = "archive_search", rank = entries.size + 1)
                }
            }
        }
    }
    return entries
}

/**
 * 最近聊天格式（ConversationTools）：JSON 数组，
 * 每项 `{conversation_id, title, snippet, date}`。
 */
private fun parseConversationEntries(text: String): List<AutoRecallEntry> {
    val elements = runCatching { Json.parseToJsonElement(text).jsonArray }
        .getOrNull()
        ?: return emptyList()
    return elements.mapIndexedNotNull { index, element ->
        val obj = element as? JsonObject ?: return@mapIndexedNotNull null
        val title = obj.stringField("title")
        val snippet = obj.stringField("snippet")
        val date = obj.stringField("date")
        val content = listOf(title, snippet)
            .filter { it.isNotEmpty() }
            .joinToString("：")
        if (content.isEmpty()) {
            null
        } else {
            AutoRecallEntry("最近聊天", date, content)
                .copy(toolName = "conversation_search", rank = index + 1)
        }
    }
}

private fun JsonObject.stringField(key: String): String =
    runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty().trim()

private class RenderedRecall(
    val block: String?,
    val hits: List<AutoRecallHit>,
)

private fun renderAutoRecallBlock(
    entries: List<AutoRecallEntry>,
    maxEntries: Int,
    cooldownKeys: Set<String>,
    cooldownHours: Int,
    conflictStatements: List<String> = emptyList(),
): RenderedRecall {
    val seen = HashSet<String>()
    val lines = ArrayList<String>()
    val hits = ArrayList<AutoRecallHit>()
    var used = HEADER.length

    for (entry in entries) {
        if (hits.size >= MAX_RECALL_HITS) break
        val content = entry.content.trim().replace(WHITESPACE, " ")
        if (content.isEmpty()) continue
        val toolLabel = entry.toolName.ifEmpty { "记忆库" }
        val hit = AutoRecallHit(
            source = entry.source,
            date = entry.date,
            content = clipContent(content, MAX_ENTRY_CHARS),
            reason = "${entry.source}｜${toolLabel} 返回第 ${entry.rank} 条",
            tool = entry.toolName,
            rank = entry.rank,
            key = recallKey(entry, content),
        )
        if (!seen.add(hit.key)) {
            hits += hit.copy(injected = false, dropReason = "重复")
            continue
        }
        if (hit.key in cooldownKeys) {
            hits += hit.copy(
                injected = false,
                dropReason = "冷却中（${cooldownHours.coerceAtLeast(1)} 小时内已注入过）",
            )
            continue
        }
        if (lines.size >= maxEntries) {
            hits += hit.copy(injected = false, dropReason = "超出每轮上限（$maxEntries 条）")
            continue
        }

        val prefix = if (entry.date.isBlank()) {
            "- ${entry.source}："
        } else {
            "- ${entry.source}｜${entry.date}｜"
        }
        val conflictNote = conflictReminderFor(content, conflictStatements)
        val budgetForContent = (MAX_ENTRY_CHARS - prefix.length - conflictNote.length).coerceAtLeast(1)
        val clipped = clipContent(content, budgetForContent)
        val line = prefix + clipped + conflictNote
        val added = 1 + line.length
        if (used + added > MAX_TOTAL_CHARS) {
            hits += hit.copy(injected = false, dropReason = "超出本轮长度预算")
            continue
        }
        lines += line
        used += added
        hits += hit.copy(injected = true, content = clipped)
    }

    if (lines.isEmpty()) return RenderedRecall(block = null, hits = hits)
    val block = buildString {
        append(HEADER)
        lines.forEach { line ->
            append('\n')
            append(line)
        }
    }
    return RenderedRecall(block = block, hits = hits)
}

private fun recallKey(entry: AutoRecallEntry, normalizedContent: String): String =
    "${entry.source}|${entry.date}|${normalizedContent.take(120)}"

private const val CONFLICT_REMINDER = "（这条记忆和之前说的有出入）"

private fun conflictReminderFor(content: String, statements: List<String>): String {
    if (statements.isEmpty()) return ""
    val normalized = normalizeForConflict(content)
    if (normalized.length < 4) return ""
    val hit = statements.any { raw ->
        val statement = normalizeForConflict(raw)
        statement.length >= 4 && (normalized.contains(statement) || statement.contains(normalized))
    }
    return if (hit) CONFLICT_REMINDER else ""
}

private fun normalizeForConflict(text: String): String =
    text.filterNot { ch ->
        ch.isWhitespace() || ch in "，。、；：！？,.;:!?（）()[]【】\"'“”‘’《》<>…—–-"
    }

private fun clipContent(text: String, maxChars: Int): String {
    if (text.length <= maxChars) return text
    if (maxChars <= 1) return "…"
    return text.take(maxChars - 1) + "…"
}

private fun logAutoRecall(
    mode: AutoRecallMode,
    query: String,
    outcomes: List<ToolOutcome>,
    absent: List<String>,
    block: String?,
    injected: Boolean,
) {
    val queryPreview = query.replace(WHITESPACE, " ").take(QUERY_LOG_CHARS)
    val toolSummary = outcomes.joinToString(separator = "; ") { outcome ->
        val base = "${outcome.spec.toolName}:${outcome.elapsedMs}ms," +
            "count=${outcome.entries.size},chars=${outcome.outputChars}"
        if (outcome.errorType == null) base else "$base,error=${outcome.errorType}"
    }
    val absentSummary = if (absent.isEmpty()) "" else " absent=[${absent.joinToString(",")}]"
    val blockPreview = block
        ?.replace('\n', ' ')
        ?.take(BLOCK_LOG_CHARS)
        .orEmpty()
    Log.i(
        TAG,
        "mode=${mode.name} query=\"$queryPreview\" tools=[$toolSummary]$absentSummary " +
            "totalChars=${block?.length ?: 0} injected=$injected blockPreview=\"$blockPreview\"",
    )
}

/** 应用内「自动召回记录」的 block 字段：ON 记实际注入文本，SHADOW 记命中条数和预览。 */
private fun autoRecallLogBlock(
    mode: AutoRecallMode,
    block: String?,
    outcomes: List<ToolOutcome>,
    absent: List<String>,
): String {
    val note = recallOutcomeNote(outcomes = outcomes, absent = absent, hasHits = block != null)
    return when (mode) {
        AutoRecallMode.SHADOW -> buildString {
            append("影子命中 ")
            append(block?.lineSequence()?.count { it.startsWith("- ") } ?: 0)
            append(" 条")
            if (block != null) {
                append("：")
                append(block.replace('\n', ' ').take(SHADOW_LOG_CHARS))
            }
            if (note.isNotEmpty()) append("（$note）")
        }
        AutoRecallMode.ON -> block ?: "未注入：$note"
        AutoRecallMode.OFF -> ""
    }
}

/** 工具缺席、超时、失败、无命中的简短说明。 */
private fun recallOutcomeNote(
    outcomes: List<ToolOutcome>,
    absent: List<String>,
    hasHits: Boolean,
): String {
    val parts = ArrayList<String>()
    val failures = outcomes.filter { it.errorType != null }
    if (failures.isNotEmpty()) {
        parts += failures.joinToString("、") { outcome ->
            val reason = if (outcome.errorType == "Timeout") "超时" else "失败(${outcome.errorType})"
            "${outcome.spec.toolName} $reason"
        }
    }
    if (outcomes.isEmpty() && absent.isNotEmpty()) {
        parts += "无工具可调（${absent.joinToString("、")} 未挂载）"
    }
    if (!hasHits && outcomes.any { it.errorType == null }) {
        parts += "无命中"
    }
    if (outcomes.isNotEmpty() && absent.isNotEmpty()) {
        parts += "未挂载：${absent.joinToString("、")}"
    }
    return parts.joinToString("；")
}
