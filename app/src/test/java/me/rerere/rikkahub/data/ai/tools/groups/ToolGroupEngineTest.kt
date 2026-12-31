package me.rerere.rikkahub.data.ai.tools.groups

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolGroupEngineTest {
    private val model = Model(modelId = "group-test-model")

    private fun tool(name: String, prompt: String = "") = Tool(
        name = name,
        description = "description-$name",
        parameters = {
            InputSchema.Obj(
                properties = JsonObject(mapOf("text" to JsonPrimitive("string"))),
                required = listOf("text"),
            )
        },
        systemPrompt = { _, _ -> prompt },
        execute = { listOf(UIMessagePart.Text("ok")) },
    )

    private fun detailMessage(groupId: String, executed: Boolean = true) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(
            UIMessagePart.Tool(
                toolCallId = "detail-1",
                toolName = TOOL_GROUP_DETAIL_NAME,
                input = JsonObject(mapOf("group_id" to JsonPrimitive(groupId))).toString(),
                output = if (executed) listOf(UIMessagePart.Text("ok")) else emptyList(),
            )
        ),
    )

    private fun prompt(tool: Tool): String = tool.systemPrompt(model, emptyList())

    @Test
    fun `catalog keeps every enabled tool once and never exposes meta tools as ordinary tools`() {
        val catalog = buildToolGroupCatalog(
            listOf(
                tool("search_web"),
                tool("memory_context"),
                tool("get_health_data"),
                tool("mcp__server__hello"),
                tool("some_future_tool"),
                tool("search_web"),
                tool(TOOL_GROUPS_LIST_NAME),
                tool(TOOL_GROUP_DETAIL_NAME),
            )
        )

        assertEquals(5, catalog.totalTools)
        assertEquals("web_skills", catalog.groups.single { "search_web" in it.tools.map { t -> t.name } }.id)
        assertEquals("memory_archive", catalog.groups.single { "memory_context" in it.tools.map { t -> t.name } }.id)
        assertEquals("home", catalog.groups.single { "get_health_data" in it.tools.map { t -> t.name } }.id)
        assertEquals("extensions", catalog.groups.single { "mcp__server__hello" in it.tools.map { t -> t.name } }.id)
        assertEquals("extensions", catalog.groups.single { "some_future_tool" in it.tools.map { t -> t.name } }.id)
        assertTrue(catalog.groups.none { group -> group.tools.any { it.name in setOf(TOOL_GROUPS_LIST_NAME, TOOL_GROUP_DETAIL_NAME) } })
    }

    @Test
    fun `initial request exposes only the two meta tools`() {
        val catalog = buildToolGroupCatalog(listOf(tool("search_web"), tool("memory_context")))
        val exposed = resolveExposedTools(catalog, currentAssistantMessage = null, ::prompt)

        assertEquals(listOf(TOOL_GROUPS_LIST_NAME, TOOL_GROUP_DETAIL_NAME), exposed.map { it.name })
        assertTrue(exposed.flatMap { it.systemPrompt(model, emptyList()).lines() }.any { "web_skills" in it })
    }

    @Test
    fun `detail call adds exactly the requested group on the next step`() {
        val catalog = buildToolGroupCatalog(
            listOf(tool("search_web", prompt = "web rules"), tool("memory_context", prompt = "memory rules"), tool("use_skill"))
        )

        val exposed = resolveExposedTools(catalog, detailMessage("web_skills"), ::prompt)
        assertEquals(
            listOf(TOOL_GROUPS_LIST_NAME, TOOL_GROUP_DETAIL_NAME, "search_web", "use_skill"),
            exposed.map { it.name },
        )
        assertEquals("web rules", exposed.single { it.name == "search_web" }.systemPrompt(model, emptyList()))
        assertFalse(exposed.any { it.name == "memory_context" })
    }

    @Test
    fun `unexecuted detail call and a new assistant message do not activate a group`() {
        val catalog = buildToolGroupCatalog(listOf(tool("search_web"), tool("memory_context")))

        val pending = resolveExposedTools(catalog, detailMessage("web_skills", executed = false), ::prompt)
        assertEquals(listOf(TOOL_GROUPS_LIST_NAME, TOOL_GROUP_DETAIL_NAME), pending.map { it.name })

        val newTurn = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("hello")))
        val fresh = resolveExposedTools(catalog, newTurn, ::prompt)
        assertEquals(listOf(TOOL_GROUPS_LIST_NAME, TOOL_GROUP_DETAIL_NAME), fresh.map { it.name })
    }

    @Test
    fun `group detail returns original descriptions schemas and tool system prompts`() = runBlocking {
        val catalog = buildToolGroupCatalog(listOf(tool("search_web", prompt = "web rules")))
        val detailTool = buildMetaTools(catalog, ::prompt).single { it.name == TOOL_GROUP_DETAIL_NAME }
        val output = detailTool.execute(
            Json.parseToJsonElement("""{"group_id":"web_skills"}""")
        ).single() as UIMessagePart.Text
        val payload = Json.parseToJsonElement(output.text) as JsonObject
        val toolJson = (payload["tools"]!! as kotlinx.serialization.json.JsonArray).single() as JsonObject

        assertEquals("search_web", (toolJson["name"] as JsonPrimitive).content)
        assertEquals("description-search_web", (toolJson["description"] as JsonPrimitive).content)
        assertEquals("web rules", (toolJson["system_prompt"] as JsonPrimitive).content)
        assertTrue("schema_unavailable" !in toolJson)
        assertTrue("text" in toolJson["parameters"].toString())
    }
}
