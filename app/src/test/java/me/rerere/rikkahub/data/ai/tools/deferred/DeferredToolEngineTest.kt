package me.rerere.rikkahub.data.ai.tools.deferred

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #068 纯 JVM 静态核对测试：不依赖 Android Context/SharedPreferences，不声称已编译或真机运行。
 * 覆盖：稳定分区/排序、分页、关键词与精确名查询、完整 schema、原样执行与审批透传、错误不触发执行、规模估算。
 */
class DeferredToolEngineTest {

    private fun tool(
        name: String,
        description: String = "",
        required: List<String> = emptyList(),
        properties: Map<String, String> = emptyMap(),
        withSchema: Boolean = true,
        needsApproval: (JsonElement) -> Boolean = { false },
        systemPrompt: (Model, List<UIMessage>) -> String = { _, _ -> "" },
        onExecute: (JsonElement) -> Unit = {},
    ): Tool = Tool(
        name = name,
        description = description,
        parameters = {
            if (!withSchema) null else InputSchema.Obj(
                properties = buildJsonObject {
                    properties.forEach { (key, type) ->
                        putJsonObject(key) { put("type", type) }
                    }
                },
                required = required.takeIf { it.isNotEmpty() },
            )
        },
        needsApproval = needsApproval,
        systemPrompt = systemPrompt,
        execute = { input ->
            onExecute(input)
            listOf(UIMessagePart.Text("executed:$name"))
        },
    )

    private fun Tool.runJson(input: JsonElement): JsonObject = runBlocking {
        val output = execute(input)
        val text = output.single() as UIMessagePart.Text
        Json.parseToJsonElement(text.text).jsonObject
    }

    private fun Tool.approval(input: JsonElement): Boolean = needsApproval(input)

    private fun listNames(json: JsonObject): List<String> =
        json["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }

    @Test
    fun partition_keepsDirectRelativeOrderAndDefersEverythingElse() {
        val core2 = tool("scrape_web")
        val mcpB = tool("mcp__b__search", "B server")
        val core1 = tool("search_web")
        val cloud = tool("memory_cloud_search", "云端记忆")
        val plugin = tool("plugin_demo_echo", "插件")
        val core3 = tool("workspace_read_file")
        val mcpA = tool("mcp__a__list", "A server")
        val input = listOf(core2, mcpB, core1, cloud, plugin, core3, mcpA)

        val partition = partitionDeferredTools(input)

        assertEquals(listOf("scrape_web", "search_web", "workspace_read_file"), partition.directTools.map { it.name })
        assertEquals(
            listOf("mcp__b__search", "memory_cloud_search", "plugin_demo_echo", "mcp__a__list"),
            partition.deferredTools.map { it.name },
        )
        assertEquals(input.size, partition.directTools.size + partition.deferredTools.size)
        // 分区不修改原工具定义；原始 execute 仍可用
        assertTrue(partition.directTools.first() === core2)
        assertTrue(partition.deferredTools.first() === mcpB)
    }

    @Test
    fun reservedMetaNamesAndCoreNamesAreAlwaysDirect() {
        // 核心名单必须是真实装配名：宿主 HITL / 特殊 UI / 高频工作流均不可被误折叠
        assertTrue(isDirectToolName("ask_user"))
        assertTrue(isDirectToolName("search_web"))
        assertTrue(isDirectToolName("scrape_web"))
        assertTrue(isDirectToolName("use_skill"))
        assertTrue(isDirectToolName("workspace_read_file"))
        assertTrue(isDirectToolName("workspace_write_file"))
        assertTrue(isDirectToolName("workspace_edit_file"))
        assertTrue(isDirectToolName("workspace_shell"))
        assertTrue(isDirectToolName("workspace_shell_output"))
        assertTrue(isDirectToolName("workspace_shell_kill"))
        assertTrue(isDirectToolName("book_annotate"))
        assertTrue(isDirectToolName("phone_use"))
        assertTrue(isDirectToolName("remote_phone"))
        assertTrue(isDirectToolName("get_notifications"))
        // ToolUIRegistry 专属渲染器依赖工具名（尤其 chart_display 直接按入参绘图），不得被折叠
        assertTrue(isDirectToolName("get_time_info"))
        assertTrue(isDirectToolName("clipboard_tool"))
        assertTrue(isDirectToolName("text_to_speech"))
        assertTrue(isDirectToolName("get_screen_time"))
        assertTrue(isDirectToolName("calendar_query"))
        assertTrue(isDirectToolName("calendar_create"))
        assertTrue(isDirectToolName("chart_display"))
        assertTrue(isDirectToolName("recent_chats"))
        assertTrue(isDirectToolName("conversation_search"))
        assertTrue(isDirectToolName(DEFERRED_DISCOVER_TOOL_NAME))
        assertTrue(isDirectToolName(DEFERRED_CALL_TOOL_NAME))
        // 不存在/低频工具不得混入核心名单，否则开启后仍会白白直挂大 schema
        assertFalse(isDirectToolName("web_search"))
        assertFalse(isDirectToolName("read_file"))
        assertFalse(isDirectToolName("mcp__x__tool"))
        assertFalse(isDirectToolName("memory_cloud_search"))
        assertFalse(isDirectToolName("generate_image"))
        assertFalse(isDirectToolName("human_thought"))
    }

    @Test
    fun discoverList_isSortedByNameAndPaginated() {
        val direct = listOf(tool("search_web"))
        val deferred = (0 until 25).map { i ->
            tool("mcp__s__tool_${i.toString().padStart(2, '0')}", "云端工具 $i")
        }.reversed()
        val discover = buildDeferredDiscoverTool(direct, deferred)

        val first = discover.runJson(buildJsonObject { put("query", "  ") })
        assertTrue(first["ok"]!!.jsonPrimitive.boolean)
        assertEquals("list", first["mode"]!!.jsonPrimitive.content)
        assertEquals(25, first["total"]!!.jsonPrimitive.int)
        assertEquals(10, first["page_size"]!!.jsonPrimitive.int)
        assertEquals(0, first["offset"]!!.jsonPrimitive.int)
        assertTrue(first["has_more"]!!.jsonPrimitive.boolean)
        assertEquals(10, first["tools"]!!.jsonArray.size)
        assertEquals((0 until 10).map { "mcp__s__tool_${it.toString().padStart(2, '0')}" }, listNames(first))
        // 列表项只给概要，不展开 parameters
        val firstEntry = first["tools"]!!.jsonArray.first().jsonObject
        assertEquals(DEFERRED_CALL_TOOL_NAME, firstEntry["invoke_via"]!!.jsonPrimitive.content)
        assertNull(firstEntry["parameters"])

        val second = discover.runJson(buildJsonObject {
            put("offset", 10)
        })
        assertEquals((10 until 20).map { "mcp__s__tool_${it.toString().padStart(2, '0')}" }, listNames(second))
        assertTrue(second["has_more"]!!.jsonPrimitive.boolean)

        val third = discover.runJson(buildJsonObject { put("offset", "20") })
        assertEquals((20 until 25).map { "mcp__s__tool_${it.toString().padStart(2, '0')}" }, listNames(third))
        assertFalse(third["has_more"]!!.jsonPrimitive.boolean)
        assertEquals(5, third["tools"]!!.jsonArray.size)

        val beyond = discover.runJson(buildJsonObject { put("offset", 25) })
        assertTrue(beyond["ok"]!!.jsonPrimitive.boolean)
        assertEquals(0, beyond["tools"]!!.jsonArray.size)
        assertFalse(beyond["has_more"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun discoverList_emptyDeferredReturnsEmptyCatalog() {
        val discover = buildDeferredDiscoverTool(listOf(tool("search_web")), emptyList())
        val json = discover.runJson(JsonObject(emptyMap()))
        assertTrue(json["ok"]!!.jsonPrimitive.boolean)
        assertEquals(0, json["total"]!!.jsonPrimitive.int)
        assertEquals(0, json["tools"]!!.jsonArray.size)
        assertTrue(json["message"]!!.jsonPrimitive.content.contains("没有按需工具"))
    }

    @Test
    fun discoverQuery_matchesChinesePurposeEnglishNameAndMultiTerms() {
        val deferred = listOf(
            tool("mcp__life__calendar", "读取日程与日历事件"),
            tool("memory_cloud_search", "查询云端长期记忆与用户画像"),
            tool("mcp__wisdom__note", "写入灵感 Note 到云端笔记本"),
        )
        val discover = buildDeferredDiscoverTool(emptyList(), deferred)

        val byChinese = discover.runJson(buildJsonObject { put("query", "记忆") })
        assertEquals("query", byChinese["mode"]!!.jsonPrimitive.content)
        assertEquals(listOf("memory_cloud_search"), listNames(byChinese))
        assertEquals(3, byChinese["deferred_count"]!!.jsonPrimitive.int)

        val multi = discover.runJson(buildJsonObject { put("query", "  日历   灵感 ") })
        assertEquals(listOf("mcp__life__calendar", "mcp__wisdom__note"), listNames(multi))

        // 英文关键词大小写不敏感，命中工具名
        val byName = discover.runJson(buildJsonObject { put("query", "CALENDAR") })
        assertEquals(listOf("mcp__life__calendar"), listNames(byName))

        val noMatch = discover.runJson(buildJsonObject { put("query", "不存在的用途") })
        assertTrue(noMatch["ok"]!!.jsonPrimitive.boolean)
        assertEquals(0, noMatch["total"]!!.jsonPrimitive.int)
        assertTrue(noMatch["message"]!!.jsonPrimitive.content.contains("没有匹配"))

        val tooLong = discover.runJson(buildJsonObject { put("query", "记".repeat(DEFERRED_MAX_QUERY_CHARS + 1)) })
        assertFalse(tooLong["ok"]!!.jsonPrimitive.boolean)
        assertEquals("deferred_query_too_long", tooLong["code"]!!.jsonPrimitive.content)
    }

    @Test
    fun discoverName_returnsFullSchemaAndPrefersExactName() {
        val target = tool(
            name = "memory_cloud_search",
            description = "查询云端长期记忆",
            required = listOf("query", "limit"),
            properties = mapOf("query" to "string", "limit" to "integer"),
        )
        val direct = tool("search_web", "联网搜索")
        val discover = buildDeferredDiscoverTool(listOf(direct), listOf(target))

        val exact = discover.runJson(buildJsonObject {
            put("name", "memory_cloud_search")
            put("query", "完全不匹配的用途也不影响精确名")
        })
        assertEquals("name", exact["mode"]!!.jsonPrimitive.content)
        assertEquals(1, exact["total"]!!.jsonPrimitive.int)
        assertFalse(exact["has_more"]!!.jsonPrimitive.boolean)
        val entry = exact["tools"]!!.jsonArray.single().jsonObject
        assertEquals("memory_cloud_search", entry["name"]!!.jsonPrimitive.content)
        assertEquals(DEFERRED_CALL_TOOL_NAME, entry["invoke_via"]!!.jsonPrimitive.content)
        assertEquals("查询云端长期记忆", entry["description"]!!.jsonPrimitive.content)
        val parameters = entry["parameters"]!!.jsonObject
        assertEquals("object", parameters["type"]!!.jsonPrimitive.content)
        assertEquals(setOf("query", "limit"), parameters["properties"]!!.jsonObject.keys)
        assertEquals(
            setOf("query", "limit"),
            parameters["required"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet(),
        )

        val directExact = discover.runJson(buildJsonObject { put("name", "search_web") })
        assertEquals("direct", directExact["tools"]!!.jsonArray.single().jsonObject["invoke_via"]!!.jsonPrimitive.content)

        val wrongCase = discover.runJson(buildJsonObject { put("name", "Memory_Cloud_Search") })
        assertFalse(wrongCase["ok"]!!.jsonPrimitive.boolean)
        assertEquals("deferred_tool_not_found", wrongCase["code"]!!.jsonPrimitive.content)

        val missing = discover.runJson(buildJsonObject { put("name", "no_such_tool") })
        assertEquals("deferred_tool_not_found", missing["code"]!!.jsonPrimitive.content)

        val meta = discover.runJson(buildJsonObject { put("name", DEFERRED_CALL_TOOL_NAME) })
        assertFalse(meta["ok"]!!.jsonPrimitive.boolean)
        assertEquals("deferred_tool_is_meta", meta["code"]!!.jsonPrimitive.content)
    }

    @Test
    fun discoverPreview_includesShortRequiredAndOmitsOversizedRequired() {
        val small = tool("mcp__s__small", "小工具", required = listOf("q"), properties = mapOf("q" to "string"))
        val huge = tool(
            "mcp__s__huge",
            "大工具",
            required = (0 until DEFERRED_MAX_PREVIEW_REQUIRED + 1).map { "field_$it" },
        )
        val discover = buildDeferredDiscoverTool(emptyList(), listOf(small, huge))
        val json = discover.runJson(JsonObject(emptyMap()))
        val smallEntry = json["tools"]!!.jsonArray.first { it.jsonObject["name"]!!.jsonPrimitive.content == "mcp__s__small" }.jsonObject
        val hugeEntry = json["tools"]!!.jsonArray.first { it.jsonObject["name"]!!.jsonPrimitive.content == "mcp__s__huge" }.jsonObject
        assertEquals(listOf("q"), smallEntry["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertNull(hugeEntry["required"])
        assertEquals("大工具", hugeEntry["description"]!!.jsonPrimitive.content)
    }

    @Test
    fun discoverPreview_truncatesLongDescriptionForListButNotExact() {
        val longDescription = "用途".repeat(300)
        val target = tool("mcp__s__verbose", longDescription, required = listOf("x"))
        val discover = buildDeferredDiscoverTool(emptyList(), listOf(target))
        val preview = discover.runJson(JsonObject(emptyMap())).let { it["tools"]!!.jsonArray.single().jsonObject }
        val previewDesc = preview["description"]!!.jsonPrimitive.content
        assertTrue(previewDesc.endsWith("…"))
        assertTrue(previewDesc.length <= DEFERRED_PREVIEW_DESC_CHARS + 1)
        val exact = discover.runJson(buildJsonObject { put("name", "mcp__s__verbose") })
            .let { it["tools"]!!.jsonArray.single().jsonObject }
        assertEquals(longDescription, exact["description"]!!.jsonPrimitive.content)
    }

    @Test
    fun discoverNullSchema_hasNoRequiredAndExactFallsBackToObjectSchema() {
        val target = tool("mcp__s__nullable", "无 schema", withSchema = false)
        val discover = buildDeferredDiscoverTool(emptyList(), listOf(target))
        val preview = discover.runJson(JsonObject(emptyMap())).let { it["tools"]!!.jsonArray.single().jsonObject }
        assertNull(preview["required"])
        val exact = discover.runJson(buildJsonObject { put("name", "mcp__s__nullable") })
            .let { it["tools"]!!.jsonArray.single().jsonObject }
        assertEquals("object", exact["parameters"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertFalse(exact.containsKey("schema_unavailable"))
    }

    @Test
    fun discoverMetaDefinition_isStableAcrossCatalogs() {
        val a = buildDeferredDiscoverTool(listOf(tool("search_web")), listOf(tool("mcp__a__one", "一")))
        val b = buildDeferredDiscoverTool(emptyList(), listOf(tool("mcp__z__two", "二")))
        assertEquals(DEFERRED_DISCOVER_TOOL_NAME, a.name)
        assertEquals(a.name, b.name)
        assertEquals(a.description, b.description)
        val schemaA = Json.encodeToJsonElement(InputSchema.serializer(), a.parameters()!!).toString()
        val schemaB = Json.encodeToJsonElement(InputSchema.serializer(), b.parameters()!!).toString()
        assertEquals(schemaA, schemaB)
    }

    @Test
    fun foldedToolSystemPrompt_isCarriedByDiscoverInStableOrder() {
        val knowledge = tool(
            name = "product_knowledge",
            description = "搜索产品知识手册",
            systemPrompt = { _, _ -> "【产品知识】先查手册再回答" },
        )
        val alpha = tool(
            name = "alpha_tool",
            description = "大写名工具",
            systemPrompt = { _, _ -> "alpha rule" },
        )
        val direct = tool(
            name = "search_web",
            description = "联网搜索",
            systemPrompt = { _, _ -> "direct rule stays with direct tool" },
        )
        val blank = tool("blank_tool", "无专属说明")

        val partition = partitionDeferredTools(listOf(direct, knowledge, alpha, blank))
        assertEquals(listOf("search_web"), partition.directTools.map { it.name })
        val meta = buildDeferredMetaTools(partition.directTools, partition.deferredTools)
        val discover = meta.first { it.name == DEFERRED_DISCOVER_TOOL_NAME }
        val call = meta.first { it.name == DEFERRED_CALL_TOOL_NAME }
        val prompt = discover.systemPrompt(Model(), emptyList())

        assertTrue(prompt.startsWith(FOLDED_TOOLS_PROMPT_HEADER))
        // 稳定按名称排序：alpha_tool 在 product_knowledge 前；直挂工具与空说明不重复携带
        val alphaIndex = prompt.indexOf("### alpha_tool\nalpha rule")
        val knowledgeIndex = prompt.indexOf("### product_knowledge\n【产品知识】先查手册再回答")
        assertTrue(alphaIndex > 0)
        assertTrue(knowledgeIndex > alphaIndex)
        assertFalse(prompt.contains("direct rule"))
        assertFalse(prompt.contains("blank_tool"))
        assertEquals("", call.systemPrompt(Model(), emptyList()))

        // 没有折叠工具带专属说明时完全不产生系统提示文本
        val emptyPrompt = buildDeferredDiscoverTool(
            listOf(direct),
            listOf(tool("plain_tool", "普通工具")),
        ).systemPrompt(Model(), emptyList())
        assertEquals("", emptyPrompt)
    }

    @Test
    fun discoverInvalidInputs_doNotCrashAndReturnErrorObjects() {
        val discover = buildDeferredDiscoverTool(emptyList(), listOf(tool("mcp__a__one")))
        val notObject = discover.runJson(JsonPrimitive("x"))
        assertFalse(notObject["ok"]!!.jsonPrimitive.boolean)
        assertEquals("deferred_invalid_input", notObject["code"]!!.jsonPrimitive.content)

        val badQuery = discover.runJson(buildJsonObject { put("query", 123) })
        assertEquals("deferred_invalid_arguments", badQuery["code"]!!.jsonPrimitive.content)

        val negativeOffset = discover.runJson(buildJsonObject { put("offset", -1) })
        assertEquals("deferred_invalid_arguments", negativeOffset["code"]!!.jsonPrimitive.content)

        val decimalOffset = discover.runJson(buildJsonObject { put("offset", 1.5) })
        assertEquals("deferred_invalid_arguments", decimalOffset["code"]!!.jsonPrimitive.content)

        val hugeOffset = discover.runJson(buildJsonObject { put("offset", DEFERRED_MAX_PAGE_OFFSET + 1) })
        assertEquals("deferred_invalid_arguments", hugeOffset["code"]!!.jsonPrimitive.content)
    }

    @Test
    fun call_executesOriginalToolWithResolvedArgumentsAndOriginalApproval() {
        var executed: JsonElement? = null
        val target = tool(
            name = "mcp__life__calendar",
            description = "读取日程",
            required = listOf("date"),
            properties = mapOf("date" to "string", "force" to "boolean"),
            needsApproval = { input ->
                input.jsonObject["force"]?.jsonPrimitive?.boolean == true
            },
            onExecute = { executed = it },
        )
        val call = buildDeferredCallTool(emptyList(), listOf(target))

        val args = buildJsonObject {
            put("date", "2026-12-27")
            put("force", true)
        }
        val input = buildJsonObject {
            put("name", "mcp__life__calendar")
            put("arguments", args)
        }
        // 原审批收到的是目标工具解析后的 arguments（而非代理外层 input）
        assertTrue(call.approval(input))
        assertTrue(target.approval(args))
        val output = runBlocking { call.execute(input) }
        assertEquals(listOf(UIMessagePart.Text("executed:mcp__life__calendar")), output)
        assertEquals(args, executed)

        val safeInput = buildJsonObject {
            put("name", "mcp__life__calendar")
            put("arguments", buildJsonObject { put("date", "2026-12-27") })
        }
        assertFalse(call.approval(safeInput))

        // arguments 也接受 JSON 字符串对象与省略（空对象）
        executed = null
        val stringArgs = buildJsonObject {
            put("name", "mcp__life__calendar")
            put("arguments", "{\"date\":\"2026-12-28\",\"force\":true}")
        }
        assertTrue(call.approval(stringArgs))
        runBlocking { call.execute(stringArgs) }
        assertEquals(
            buildJsonObject {
                put("date", "2026-12-28")
                put("force", true)
            },
            executed,
        )

        executed = null
        val noArgs = buildJsonObject { put("name", "mcp__life__calendar") }
        assertFalse(call.approval(noArgs))
        runBlocking { call.execute(noArgs) }
        assertEquals(JsonObject(emptyMap()), executed)
    }

    @Test
    fun call_failuresNeverExecuteTargetNorTriggerApproval() {
        var executions = 0
        val target = tool(
            name = "mcp__life__calendar",
            description = "读取日程",
            needsApproval = { true },
            onExecute = { executions++ },
        )
        val direct = tool("search_web", "联网搜索", needsApproval = { true }, onExecute = { executions++ })
        val call = buildDeferredCallTool(listOf(direct), listOf(target))

        val cases = listOf(
            "deferred_invalid_input" to JsonPrimitive("not-an-object"),
            "deferred_name_required" to buildJsonObject { put("arguments", buildJsonObject {}) },
            "deferred_tool_not_found" to buildJsonObject { put("name", "missing_tool") },
            "deferred_tool_not_found" to buildJsonObject { put("name", "MCP__LIFE__CALENDAR") },
            "deferred_tool_is_direct" to buildJsonObject { put("name", "search_web") },
            "deferred_recursion_forbidden" to buildJsonObject { put("name", DEFERRED_CALL_TOOL_NAME) },
            "deferred_recursion_forbidden" to buildJsonObject { put("name", DEFERRED_DISCOVER_TOOL_NAME) },
            "deferred_arguments_invalid" to buildJsonObject {
                put("name", "mcp__life__calendar")
                put("arguments", "not json")
            },
            "deferred_arguments_invalid" to buildJsonObject {
                put("name", "mcp__life__calendar")
                put("arguments", "[1,2]")
            },
            "deferred_arguments_invalid" to buildJsonObject {
                put("name", "mcp__life__calendar")
                put("arguments", 42)
            },
            "deferred_invalid_arguments" to buildJsonObject {
                put("name", 42)
                put("arguments", buildJsonObject {})
            },
        )
        cases.forEach { (expectedCode, input) ->
            assertFalse("approval should not run for error: $input", call.approval(input))
            val json = call.runJson(input)
            assertFalse(json["ok"]!!.jsonPrimitive.boolean)
            assertEquals("unexpected code for $input", expectedCode, json["code"]!!.jsonPrimitive.content)
        }
        assertEquals(0, executions)
    }

    @Test
    fun call_metaDefinitionIsStableAndHasStableName() {
        val a = buildDeferredCallTool(emptyList(), listOf(tool("mcp__a__one")))
        val b = buildDeferredCallTool(listOf(tool("x")), listOf(tool("mcp__z__two")))
        assertEquals(DEFERRED_CALL_TOOL_NAME, a.name)
        assertEquals(a.description, b.description)
        val schemaA = Json.encodeToJsonElement(InputSchema.serializer(), a.parameters()!!).toString()
        val schemaB = Json.encodeToJsonElement(InputSchema.serializer(), b.parameters()!!).toString()
        assertEquals(schemaA, schemaB)
        assertTrue(schemaA.contains("\"name\""))
        assertTrue(schemaA.contains("\"arguments\""))
    }

    @Test
    fun estimate_fullVsInitial_countsCharactersTokensAndSavings() {
        val direct = listOf(
            tool("search_web", "联网搜索", required = listOf("query"), properties = mapOf("query" to "string")),
            tool("workspace_read_file", "读取文件", required = listOf("path"), properties = mapOf("path" to "string")),
        )
        val deferred = (0 until 12).map { i ->
            tool(
                "mcp__cloud__service_$i",
                "云端服务工具 $i：处理日常事务并查询资料",
                required = listOf("id"),
                properties = mapOf("id" to "string"),
            )
        }
        val fullTools = direct + deferred
        val partition = partitionDeferredTools(fullTools)
        val metaTools = buildDeferredMetaTools(partition.directTools, partition.deferredTools)
        val estimate = estimateDeferredTools(fullTools, partition.directTools, partition.deferredTools, metaTools)

        fun chars(tools: List<Tool>): Int = tools.sumOf { t ->
            val schema = Json.encodeToJsonElement(InputSchema.serializer(), t.parameters() ?: InputSchema.Obj(JsonObject(emptyMap()))).toString()
            t.name.length + t.description.length + schema.length
        }
        assertEquals(fullTools.size, estimate.totalCount)
        assertEquals(2, estimate.directCount)
        assertEquals(12, estimate.deferredCount)
        assertEquals(2, estimate.metaCount)
        assertEquals(chars(fullTools), estimate.fullChars)
        assertEquals(chars(direct + metaTools), estimate.initialChars)
        assertEquals(estimate.fullChars - estimate.initialChars, estimate.savedChars)
        assertEquals(estimate.fullTokens - estimate.initialTokens, estimate.savedTokens)
        assertTrue(estimate.fullChars > estimate.initialChars)
        assertTrue(estimate.fullTokens > estimate.initialTokens)
        assertTrue(estimate.savedTokens > 0)
        assertTrue(estimate.savedChars > 0)
        assertTrue(estimate.savedPercent in 1..99)
        assertEquals(
            (estimate.savedChars * 100.0 / estimate.fullChars),
            estimate.savedPercent.toDouble(),
            0.5,
        )
        // 调用代理不改变原始工具集合
        assertEquals(12, deferred.size)
    }

    @Test
    fun estimateTextTokens_usesCjkAndOtherHeuristics() {
        assertEquals(0, estimateTextTokens(""))
        assertEquals(1, estimateTextTokens("abcd"))
        assertEquals(2, estimateTextTokens("abcdefgh"))
        assertEquals(4, estimateTextTokens("记忆")) // ceil(2 / 0.6) = 4
        assertEquals(7, estimateTextTokens("记忆宫殿")) // ceil(4 / 0.6) = 7
        assertEquals(5, estimateTextTokens("中文abcd")) // ceil(2 / 0.6 + 4 / 4) = 5
        assertEquals(2, estimateTextTokens("ab cd")) // ceil(5 / 4) = 2
    }
}
