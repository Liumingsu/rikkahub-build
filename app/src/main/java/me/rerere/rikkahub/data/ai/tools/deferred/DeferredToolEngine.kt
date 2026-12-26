package me.rerere.rikkahub.data.ai.tools.deferred

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * #068 工具延迟发现与调用（按需加载）。
 *
 * 纯 JVM 逻辑：分区、索引、两个元工具（elowen_tool_discover / elowen_tool_call）与规模估算。
 * 不触碰任何既有 Tool 定义；只有开启灰度且存在非核心工具时才由 [applyDeferredToolsIfEnabled] 替换列表。
 */

internal const val DEFERRED_DISCOVER_TOOL_NAME = "elowen_tool_discover"
internal const val DEFERRED_CALL_TOOL_NAME = "elowen_tool_call"
internal const val DEFERRED_PAGE_SIZE = 10
internal const val DEFERRED_MAX_QUERY_CHARS = 200
internal const val DEFERRED_MAX_NAME_CHARS = 200
internal const val DEFERRED_MAX_PAGE_OFFSET = 10_000
internal const val DEFERRED_PREVIEW_DESC_CHARS = 240
internal const val DEFERRED_MAX_PREVIEW_REQUIRED = 16
internal const val DEFERRED_MAX_PREVIEW_REQUIRED_CHARS = 256
internal const val CATALOG_SOURCE = "assistant_deferred_index"

internal const val DEFERRED_PREFS_NAME = "elowen_deferred_tools"
internal const val DEFERRED_ESTIMATE_TAG = "DeferredTools"
internal const val CHARS_PER_TOKEN_CJK = 0.6
internal const val CHARS_PER_TOKEN_OTHER = 4.0

/**
 * 始终直挂的核心工具名：全部逐字取自已装配工具的真实运行时名称（LocalTools / SearchTools /
 * SkillsTools / WorkspaceTools / BookTools / PhoneUseTool / RemotePhoneTool / GetNotificationsTool），
 * 不做语义泛化，也不引用不存在的别名（错误别名会让真实工具被误折叠、元入口反而无法直调）。
 *
 * 直挂理由分三类，避免折叠改变宿主专属链路：
 * 1. 宿主 HITL / 审批专属：`ask_user` 依赖工具名识别问答流且 execute 故意抛错；`book_annotate`
 *    的审批卡预览与预检 gate 绑定工具名；`get_notifications` 的安全规则与敏感读取审批应直接可见。
 * 2. 宿主 UI / 悬浮窗按工具名识别：`search_web`（来源与引用跳转）、`phone_use` / `remote_phone`
 *    （悬浮跟踪、截图统计与专属渲染）；`workspace_write_file` / `workspace_edit_file`（已编辑文件 UI）；
 *    `get_time_info` / `clipboard_tool` / `text_to_speech` / `get_screen_time` / `calendar_query` /
 *    `calendar_create` / `chart_display` / `recent_chats` / `conversation_search`（ToolUIRegistry 专属
 *    渲染器，其中 `chart_display` 靠工具名从入参直接绘图，折叠会丢失图表展示能力）。
 * 3. 高频核心工作流：`workspace_read_file` / `workspace_shell` / `workspace_shell_output` /
 *    `workspace_shell_kill`、`use_skill`、`scrape_web`。
 *
 * 其余工具（MCP、云端记忆、对话检索、记忆/陪伴/游戏/媒体/日程/通知发送等大 schema 或低频工具）
 * 一律进稳定索引；它们的 needsApproval 仍由元入口透传，systemPrompt 由元入口原样携带。
 */
internal val CORE_TOOL_NAMES: Set<String> = setOf(
    "ask_user",
    "search_web",
    "scrape_web",
    "use_skill",
    "workspace_read_file",
    "workspace_write_file",
    "workspace_edit_file",
    "workspace_shell",
    "workspace_shell_output",
    "workspace_shell_kill",
    "book_annotate",
    "phone_use",
    "remote_phone",
    "get_notifications",
    "get_time_info",
    "clipboard_tool",
    "text_to_speech",
    "get_screen_time",
    "calendar_query",
    "calendar_create",
    "chart_display",
    "recent_chats",
    "conversation_search",
)

internal const val DISCOVER_DESCRIPTION =
    "查询当前助手未直接展示的按需工具目录（只读，不执行工具）。核心工具已直接提供，无需查询。" +
        "query 填中文用途或英文名称关键词（多个词用空格分隔，任一命中即可），省略则按名称排序列出全部按需工具；每页 10 条，用 offset 翻页。" +
        "name 填完整工具名可精确查询并返回完整描述与参数 schema。结果中 invoke_via=elowen_tool_call 的工具用 elowen_tool_call(name, arguments) 调用；invoke_via=direct 的工具直接调用。"

internal const val CALL_DESCRIPTION =
    "按需调用未直接展示的工具（元入口，不绕过能力或审批）。name 填 elowen_tool_discover 返回的完整工具名；" +
        "arguments 填该工具的参数 JSON 对象（无参数可省略或传 {}）。" +
        "执行时使用原工具的完整定义，并原样保留该工具的 needsApproval 审批流程与宿主审批，需要审批时先进入审批。" +
        "不要用它调用已直接提供的核心工具或此元入口本身；先 discover 确认名称与参数。"

internal data class DeferredToolPartition(
    val directTools: List<Tool>,
    val deferredTools: List<Tool>,
)

internal fun isDirectToolName(name: String): Boolean =
    name in CORE_TOOL_NAMES || name == DEFERRED_DISCOVER_TOOL_NAME || name == DEFERRED_CALL_TOOL_NAME

/** 以原始工具顺序做一次稳定分区：直挂保持原相对顺序，按需索引再按名称稳定排序。 */
internal fun partitionDeferredTools(tools: List<Tool>): DeferredToolPartition {
    val direct = ArrayList<Tool>()
    val deferred = ArrayList<Tool>()
    tools.forEach { tool ->
        if (isDirectToolName(tool.name)) direct.add(tool) else deferred.add(tool)
    }
    return DeferredToolPartition(direct, deferred)
}

private val deferredNameOrder: Comparator<Tool> =
    compareBy<Tool>({ it.name.lowercase(Locale.ROOT) }, { it.name })

private fun indexDeferred(tools: List<Tool>): List<Tool> =
    tools.distinctBy { it.name }.sortedWith(deferredNameOrder)

private fun indexByName(tools: List<Tool>): Map<String, Tool> {
    val result = LinkedHashMap<String, Tool>()
    tools.forEach { tool -> result.putIfAbsent(tool.name, tool) }
    return result
}

internal fun buildDeferredMetaTools(directTools: List<Tool>, deferredTools: List<Tool>): List<Tool> =
    listOf(
        buildDeferredDiscoverTool(directTools, deferredTools),
        buildDeferredCallTool(directTools, deferredTools),
    )

internal fun buildDeferredDiscoverTool(directTools: List<Tool>, deferredTools: List<Tool>): Tool {
    val directByName = indexByName(directTools)
    val deferredByName = indexByName(deferredTools)
    // 直接工具与按需索引同名时以直挂为准（调用解析也优先直挂），索引中隐藏同名影子项。
    val deferredIndex = indexDeferred(deferredTools.filter { it.name !in directByName })
    val directIndex = indexDeferred(directTools)
    return Tool(
        name = DEFERRED_DISCOVER_TOOL_NAME,
        description = DISCOVER_DESCRIPTION,
        // 折叠不丢工具专属系统说明：把被收纳工具原本会随 request.tools 注入的 systemPrompt
        // 按稳定名称顺序挂在本元入口上（仍是请求静态前缀的一部分，动态 discover 结果绝不写入）。
        systemPrompt = { model, messages -> foldedToolsSystemPrompt(deferredIndex, model, messages) },
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    putJsonObject("query") {
                        put("type", "string")
                        put(
                            "description",
                            "中文用途或英文名称关键词；多个词用空格分隔，任一命中即返回；最多 $DEFERRED_MAX_QUERY_CHARS 字；省略或空白列出全部按需工具。",
                        )
                    }
                    putJsonObject("name") {
                        put("type", "string")
                        put(
                            "description",
                            "完整工具名，精确查询并返回完整描述与参数 schema（优先于 query）；最多 $DEFERRED_MAX_NAME_CHARS 字。",
                        )
                    }
                    putJsonObject("offset") {
                        put("type", "integer")
                        put("description", "分页偏移，默认 0；每页 $DEFERRED_PAGE_SIZE 条，从 0 开始。")
                    }
                }
            )
        },
        execute = { input ->
            val response = try {
                buildDiscoverResponse(input, directIndex, deferredIndex, directByName, deferredByName)
            } catch (e: DeferredInputException) {
                deferredErrorObject(e.code, e.message)
            }
            listOf(UIMessagePart.Text(response.toString()))
        },
    )
}

internal const val FOLDED_TOOLS_PROMPT_HEADER =
    "【按需工具说明】下列工具的专用说明随按需加载保留。它们没有直接出现在工具列表中：" +
        "先调用 elowen_tool_discover（按中文用途或名称关键词查询），再用 " +
        "elowen_tool_call(name, arguments) 调用；说明里提到的工具名即调用时的 name。"

/**
 * 汇总被折叠工具原本随 Tool.systemPrompt 注入的专用说明，避免折叠后丢失规则/使用引导。
 * 顺序与 discover 索引一致（名称稳定排序、去重、同名的直挂影子不重复携带）；全部为空时返回空串，
 * 不改变原 system prompt。动态取值仍由各工具自己的 systemPrompt(model, messages) 决定。
 */
private fun foldedToolsSystemPrompt(
    deferredIndex: List<Tool>,
    model: Model,
    messages: List<UIMessage>,
): String {
    val entries = deferredIndex.mapNotNull { tool ->
        val prompt = tool.systemPrompt(model, messages).trim()
        if (prompt.isEmpty()) null else tool.name to prompt
    }
    if (entries.isEmpty()) return ""
    return buildString {
        append(FOLDED_TOOLS_PROMPT_HEADER)
        entries.forEach { (name, prompt) ->
            append("\n\n### ").append(name).append('\n').append(prompt)
        }
    }
}

private fun buildDiscoverResponse(
    input: JsonElement,
    directIndex: List<Tool>,
    deferredIndex: List<Tool>,
    directByName: Map<String, Tool>,
    deferredByName: Map<String, Tool>,
): JsonObject {
    val obj = input as? JsonObject ?: throw DeferredInputException(
        "deferred_invalid_input",
        "elowen_tool_discover 需要 JSON 对象参数，例如 {\"query\":\"记忆\"}。",
    )
    val query = obj.readStringOrNull("query").orEmpty().trim()
    if (query.length > DEFERRED_MAX_QUERY_CHARS) {
        throw DeferredInputException(
            "deferred_query_too_long",
            "query 最多 $DEFERRED_MAX_QUERY_CHARS 字（当前 ${query.length} 字）；请改用更短的中文用途或名称关键词。",
        )
    }
    val name = obj.readStringOrNull("name").orEmpty().trim()
    if (name.length > DEFERRED_MAX_NAME_CHARS) {
        throw DeferredInputException(
            "deferred_name_too_long",
            "name 最多 $DEFERRED_MAX_NAME_CHARS 字（当前 ${name.length} 字）；请填 discover 返回的完整工具名。",
        )
    }
    val offset = obj.readOffset()

    if (name.isNotEmpty()) {
        if (name == DEFERRED_DISCOVER_TOOL_NAME || name == DEFERRED_CALL_TOOL_NAME) {
            throw DeferredInputException(
                "deferred_tool_is_meta",
                "工具 $name 是已直接提供的元入口，直接调用即可，无需用 name 查询。",
            )
        }
        // 直挂优先，其次按需索引；精确名区分大小写，避免模型拿到不可调用的名字。
        val matches: List<Pair<Tool, Boolean>> = directByName[name]?.let { listOf(it to false) }
            ?: deferredByName[name]?.let { listOf(it to true) }
            ?: emptyList()
        if (matches.isEmpty()) {
            throw DeferredInputException(
                "deferred_tool_not_found",
                "没有名为「$name」的按需工具（精确名区分大小写）。请用 query 按中文用途或英文名称关键词查询；核心工具已直接提供，可直接调用。",
            )
        }
        val page = matches.drop(offset).take(DEFERRED_PAGE_SIZE)
        return buildJsonObject {
            put("ok", true)
            put("mode", "name")
            put("source", CATALOG_SOURCE)
            put("total", matches.size)
            put("offset", offset)
            put("page_size", DEFERRED_PAGE_SIZE)
            put("has_more", offset + page.size < matches.size)
            putJsonArray("tools") {
                page.forEach { (tool, deferred) -> add(toolEntry(tool, detail = true, deferred = deferred)) }
            }
        }
    }

    val terms = query.lowercase(Locale.ROOT)
        .split(QUERY_SPLIT_REGEX)
        .filter { it.isNotEmpty() }
        .distinct()
    val matched = if (terms.isEmpty()) {
        deferredIndex
    } else {
        deferredIndex.filter { tool ->
            val haystack = searchableText(tool)
            terms.any { term -> term in haystack }
        }
    }
    val mode = if (terms.isEmpty()) "list" else "query"
    val page = matched.drop(offset).take(DEFERRED_PAGE_SIZE)
    val message = when {
        deferredIndex.isEmpty() -> "当前没有按需工具；核心工具已直接提供。"
        matched.isEmpty() -> "没有匹配「$query」的按需工具；可换中文用途或英文名称关键词，或省略 query 列出全部按需工具。"
        else -> null
    }
    return buildJsonObject {
        put("ok", true)
        put("mode", mode)
        put("source", CATALOG_SOURCE)
        put("total", matched.size)
        put("offset", offset)
        put("page_size", DEFERRED_PAGE_SIZE)
        put("has_more", offset + page.size < matched.size)
        put("direct_count", directIndex.size)
        put("deferred_count", deferredIndex.size)
        if (message != null) put("message", message)
        putJsonArray("tools") {
            page.forEach { tool -> add(toolEntry(tool, detail = false, deferred = true)) }
        }
    }
}

private val QUERY_SPLIT_REGEX = Regex("[\\s\\u3000]+")

private fun searchableText(tool: Tool): String = buildString {
    append(tool.name)
    append(' ')
    append(tool.name.replace('_', ' '))
    append(' ')
    append(tool.description)
}.lowercase(Locale.ROOT)

private fun previewDescription(description: String): String {
    val normalized = description.replace(Regex("\\s+"), " ").trim()
    if (normalized.length <= DEFERRED_PREVIEW_DESC_CHARS) return normalized
    return normalized.take(DEFERRED_PREVIEW_DESC_CHARS).trimEnd() + "…"
}

private data class SchemaLookup(val schema: InputSchema?, val failed: Boolean)

private fun lookupSchema(tool: Tool): SchemaLookup = try {
    SchemaLookup(tool.parameters(), false)
} catch (_: Exception) {
    SchemaLookup(null, true)
}

private fun encodeSchema(schema: InputSchema): JsonElement =
    Json.encodeToJsonElement(InputSchema.serializer(), schema)

private fun toolEntry(tool: Tool, detail: Boolean, deferred: Boolean): JsonObject {
    val schemaLookup = lookupSchema(tool)
    return buildJsonObject {
        put("name", tool.name)
        put("invoke_via", if (deferred) DEFERRED_CALL_TOOL_NAME else "direct")
        if (detail) {
            put("description", tool.description)
            when {
                schemaLookup.failed -> {
                    put("parameters", JsonNull)
                    put("schema_unavailable", true)
                }
                schemaLookup.schema == null -> put("parameters", encodeSchema(InputSchema.Obj(JsonObject(emptyMap()))))
                else -> put("parameters", encodeSchema(schemaLookup.schema!!))
            }
        } else {
            put("description", previewDescription(tool.description))
            val schema = schemaLookup.schema
            val required = if (!schemaLookup.failed && schema is InputSchema.Obj) schema.required.orEmpty() else emptyList()
            if (
                required.isNotEmpty() &&
                required.size <= DEFERRED_MAX_PREVIEW_REQUIRED &&
                required.sumOf { it.length } <= DEFERRED_MAX_PREVIEW_REQUIRED_CHARS
            ) {
                put("required", JsonArray(required.map { JsonPrimitive(it) }))
            }
        }
    }
}

private fun deferredErrorObject(code: String, message: String): JsonObject = buildJsonObject {
    put("ok", false)
    put("code", code)
    put("message", message)
}

private class DeferredInputException(val code: String, override val message: String) : Exception(message)

private fun JsonObject.readStringOrNull(key: String): String? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: throw DeferredInputException(
        "deferred_invalid_arguments",
        "$key 必须是字符串。",
    )
    if (!primitive.isString) throw DeferredInputException(
        "deferred_invalid_arguments",
        "$key 必须是字符串，不能是数字或布尔。",
    )
    return primitive.content
}

private fun JsonObject.readOffset(): Int {
    val element = this["offset"] ?: return 0
    if (element is JsonNull) return 0
    val primitive = element as? JsonPrimitive ?: throw DeferredInputException(
        "deferred_invalid_arguments",
        "offset 必须是 0 到 $DEFERRED_MAX_PAGE_OFFSET 的整数。",
    )
    val numeric = primitive.intOrNull
    val value = when {
        numeric != null -> numeric
        primitive.isString -> primitive.content.trim().toIntOrNull()
        else -> null
    } ?: throw DeferredInputException(
        "deferred_invalid_arguments",
        "offset 必须是 0 到 $DEFERRED_MAX_PAGE_OFFSET 的整数。",
    )
    if (value !in 0..DEFERRED_MAX_PAGE_OFFSET) throw DeferredInputException(
        "deferred_invalid_arguments",
        "offset 必须在 0 到 $DEFERRED_MAX_PAGE_OFFSET 之间（当前 $value）。",
    )
    return value
}

internal fun buildDeferredCallTool(directTools: List<Tool>, deferredTools: List<Tool>): Tool {
    val directNames = directTools.mapTo(mutableSetOf()) { it.name }
    val deferredByName = indexByName(deferredTools)
    return Tool(
        name = DEFERRED_CALL_TOOL_NAME,
        description = CALL_DESCRIPTION,
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    putJsonObject("name") {
                        put("type", "string")
                        put("description", "要调用的按需工具完整名（来自 elowen_tool_discover 的 name）。")
                    }
                    putJsonObject("arguments") {
                        put("type", "object")
                        put("description", "该工具的参数 JSON 对象，例如 {\"key\":\"value\"}；无参数可省略或传 {}。")
                        put("additionalProperties", true)
                    }
                },
                required = listOf("name"),
            )
        },
        execute = { input ->
            when (val resolved = resolveDeferredCall(input, directNames, deferredByName)) {
                is DeferredCallResolution.Target -> resolved.tool.execute(resolved.arguments)
                is DeferredCallResolution.Failure -> {
                    // 参数/目标解析失败不执行任何原工具，不触碰审批状态。
                    listOf(UIMessagePart.Text(resolved.response.toString()))
                }
            }
        },
        needsApproval = { input ->
            when (val resolved = resolveDeferredCall(input, directNames, deferredByName)) {
                is DeferredCallResolution.Target -> resolved.tool.needsApproval(resolved.arguments)
                is DeferredCallResolution.Failure -> false
            }
        },
    )
}

private sealed interface DeferredCallResolution {
    data class Target(val tool: Tool, val arguments: JsonObject) : DeferredCallResolution
    data class Failure(val response: JsonObject) : DeferredCallResolution
}

private fun resolveDeferredCall(
    input: JsonElement,
    directNames: Set<String>,
    deferredByName: Map<String, Tool>,
): DeferredCallResolution {
    fun fail(code: String, message: String, target: String? = null): DeferredCallResolution.Failure =
        DeferredCallResolution.Failure(
            buildJsonObject {
                put("ok", false)
                put("code", code)
                put("message", message)
                if (target != null) put("tool", target)
            }
        )

    val obj = input as? JsonObject ?: return fail(
        "deferred_invalid_input",
        "elowen_tool_call 需要 JSON 对象参数，例如 {\"name\":\"工具名\",\"arguments\":{...}}。",
    )
    val targetName = try {
        obj.readStringOrNull("name")?.trim().orEmpty()
    } catch (e: DeferredInputException) {
        return fail(e.code, e.message ?: "name 必须是字符串。")
    }
    if (targetName.isEmpty()) return fail(
        "deferred_name_required",
        "缺少目标工具名 name；请先调用 elowen_tool_discover 查询完整工具名，再用 elowen_tool_call(name, arguments) 调用。",
    )
    if (targetName.length > DEFERRED_MAX_NAME_CHARS) return fail(
        "deferred_name_too_long",
        "name 最多 $DEFERRED_MAX_NAME_CHARS 字；请填 discover 返回的完整工具名。",
        targetName.take(80),
    )
    if (targetName == DEFERRED_CALL_TOOL_NAME || targetName == DEFERRED_DISCOVER_TOOL_NAME) return fail(
        "deferred_recursion_forbidden",
        "不能通过 elowen_tool_call 调用元入口 $targetName；它已直接提供，请直接调用。",
        targetName,
    )
    if (targetName in directNames) return fail(
        "deferred_tool_is_direct",
        "工具 $targetName 已直接提供，直接调用即可，无需经过 elowen_tool_call。",
        targetName,
    )
    val target = deferredByName[targetName] ?: return fail(
        "deferred_tool_not_found",
        "当前对话没有名为「$targetName」的按需工具（精确名区分大小写）。请先调用 elowen_tool_discover 确认准确名称；" +
            "若它是提供方内置工具或已直接提供的核心工具，请直接调用。",
        targetName,
    )
    val arguments = try {
        obj.readArguments()
    } catch (e: DeferredInputException) {
        return fail(e.code, e.message ?: "arguments 必须是 JSON 对象。", targetName)
    }
    return DeferredCallResolution.Target(target, arguments)
}

private fun JsonObject.readArguments(): JsonObject {
    val element = this["arguments"] ?: return JsonObject(emptyMap())
    if (element is JsonNull) return JsonObject(emptyMap())
    return when (element) {
        is JsonObject -> element
        is JsonPrimitive -> {
            if (!element.isString) throw DeferredInputException(
                "deferred_arguments_invalid",
                "arguments 必须是 JSON 对象（例如 {\"key\":\"value\"}），不能是数字或布尔。",
            )
            val raw = element.content.trim()
            if (raw.isEmpty()) return JsonObject(emptyMap())
            val parsed = try {
                Json.parseToJsonElement(raw)
            } catch (_: Exception) {
                null
            }
            parsed as? JsonObject ?: throw DeferredInputException(
                "deferred_arguments_invalid",
                "arguments 字符串不是合法 JSON 对象；请直接传对象 {\"key\":\"value\"}，无参数可省略或传 {}。",
            )
        }
        else -> throw DeferredInputException(
            "deferred_arguments_invalid",
            "arguments 必须是 JSON 对象（例如 {\"key\":\"value\"}）；无参数可省略或传 {}。",
        )
    }
}

/** 供设置页展示的估算快照；不含 schema 正文，仅计数。 */
@Serializable
internal data class DeferredToolEstimate(
    val totalCount: Int,
    val directCount: Int,
    val deferredCount: Int,
    val metaCount: Int = 0,
    val fullChars: Int,
    val fullTokens: Int,
    val initialChars: Int,
    val initialTokens: Int,
    val savedChars: Int,
    val savedTokens: Int,
    val savedPercent: Int,
)

private data class DefinitionSize(val chars: Int, val tokens: Int)

private data class DefinitionTotals(val chars: Int, val tokens: Int)

private fun schemaJsonText(tool: Tool): String = try {
    val schema = tool.parameters() ?: InputSchema.Obj(JsonObject(emptyMap()))
    Json.encodeToJsonElement(InputSchema.serializer(), schema).toString()
} catch (_: Exception) {
    ""
}

private fun definitionSize(tool: Tool): DefinitionSize {
    val schemaText = schemaJsonText(tool)
    return DefinitionSize(
        chars = tool.name.length + tool.description.length + schemaText.length,
        tokens = estimateTextTokens(tool.name) + estimateTextTokens(tool.description) + estimateTextTokens(schemaText),
    )
}

private fun totals(tools: List<Tool>): DefinitionTotals {
    var chars = 0
    var tokens = 0
    tools.forEach { tool ->
        val size = definitionSize(tool)
        chars += size.chars
        tokens += size.tokens
    }
    return DefinitionTotals(chars, tokens)
}

private val CJK_CHAR_REGEX =
    Regex("[\\u2E80-\\u9FFF\\uF900-\\uFAFF\\uFE30-\\uFE4F\\uFF00-\\uFFEF\\uAC00-\\uD7AF\\u3040-\\u30FF]")

/** 粗略估算：CJK/全角 0.6 字符≈1 token，其余 4 字符≈1 token；用于设置页对比，不用于计费。 */
internal fun estimateTextTokens(text: String): Int {
    if (text.isEmpty()) return 0
    var cjk = 0
    var other = 0
    text.forEach { ch ->
        if (ch.code > 127 && CJK_CHAR_REGEX.matches(ch.toString())) cjk++ else other++
    }
    return ceil(cjk / CHARS_PER_TOKEN_CJK + other / CHARS_PER_TOKEN_OTHER).toInt()
}

/**
 * 估算开启前后的工具定义规模：full=全部原始工具（未折叠）；initial=直挂核心工具+两个元入口。
 * 字符数=工具名+描述+schema JSON 字符数；token 为近似值。
 */
internal fun estimateDeferredTools(
    fullTools: List<Tool>,
    directTools: List<Tool>,
    deferredTools: List<Tool>,
    metaTools: List<Tool>,
): DeferredToolEstimate {
    val full = totals(fullTools)
    val initial = totals(directTools + metaTools)
    val savedChars = full.chars - initial.chars
    val savedTokens = full.tokens - initial.tokens
    val percent = if (full.chars == 0) 0 else ((savedChars * 100.0) / full.chars).roundToInt()
    return DeferredToolEstimate(
        totalCount = fullTools.size,
        directCount = directTools.size,
        deferredCount = deferredTools.size,
        metaCount = metaTools.size,
        fullChars = full.chars,
        fullTokens = full.tokens,
        initialChars = initial.chars,
        initialTokens = initial.tokens,
        savedChars = savedChars,
        savedTokens = savedTokens,
        savedPercent = percent,
    )
}
