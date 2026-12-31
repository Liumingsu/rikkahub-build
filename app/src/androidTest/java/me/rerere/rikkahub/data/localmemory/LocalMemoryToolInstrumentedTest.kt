package me.rerere.rikkahub.data.localmemory

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonObjectBuilder
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.local.LOCAL_MEMORY_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.local.buildLocalMemoryTool
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * `local_memory` 工具的端到端仪器测试（真实 SQLite + SharedPreferences）。
 *
 * 覆盖：
 * - schema 安全契约（不暴露 assistant_id / clear；action 必填；无需人工审批）；
 * - 写开关默认关闭、只读会话 fail-closed、未绑定助手拒绝；
 * - 写/读/改/删/恢复/历史/搜索/列表全链路与错误码；
 * - 按助手隔离：跨助手 read/update/delete 返回 not_found，显式 assistant_id 越权写入返回 cross_assistant_denied；
 * - 私密/暂停条目不出现在 search/list；关键词回退（semantic 关闭时 mode=keyword，不触网/不加载模型）。
 *
 * 说明：本测试未安装语义模型；setUp 关闭 semantic 以让召回确定性地走关键词。
 * 语义路径的纯逻辑（融合/阈值）由 test/.../LocalMemory*Test.kt 覆盖。
 */
@RunWith(AndroidJUnit4::class)
class LocalMemoryToolInstrumentedTest {
    private lateinit var context: Context
    private lateinit var assistantA: String
    private lateinit var assistantB: String

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        assistantA = "it-tool-a-${UUID.randomUUID()}"
        assistantB = "it-tool-b-${UUID.randomUUID()}"
        LocalMemoryPrefs.setRecallEnabled(context, false)
        LocalMemoryPrefs.setSemanticEnabled(context, false)
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, false)
        LocalMemoryPrefs.setWriteEnabled(context, assistantB, false)
        LocalMemoryStore.purgeAssistant(context, assistantA)
        LocalMemoryStore.purgeAssistant(context, assistantB)
    }

    @After
    fun tearDown() {
        LocalMemorySessionGate.setReadOnlySessionProvider { false }
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, false)
        LocalMemoryPrefs.setWriteEnabled(context, assistantB, false)
        LocalMemoryPrefs.setRecallEnabled(context, false)
        LocalMemoryPrefs.setSemanticEnabled(context, true)
        LocalMemoryStore.purgeAssistant(context, assistantA)
        LocalMemoryStore.purgeAssistant(context, assistantB)
    }

    // ------------------------------------------------------------------
    // 契约 / 开关 / 闸门
    // ------------------------------------------------------------------

    @Test
    fun tool_contract_schema_and_gating() = runBlocking {
        val tool = buildLocalMemoryTool(context, assistantA, "conv-a")
        assertEquals("local_memory", LOCAL_MEMORY_TOOL_NAME)
        assertEquals(LOCAL_MEMORY_TOOL_NAME, tool.name)
        assertFalse(
            "工具不应请求人工审批（安全性由写入开关 + 会话闸门 + 按助手隔离控制）",
            tool.needsApproval(buildJsonObject { put("action", "store") }),
        )
        assertTrue("描述应告知模型写开关与只能读写当前助手", tool.description.contains("local_memory_disabled"))
        assertTrue(tool.description.contains("当前助手"))

        val schema = tool.parameters() as InputSchema.Obj
        assertEquals(listOf("action"), schema.required)
        assertEquals(
            setOf(
                "action", "id", "content", "summary", "tags", "pinned", "important",
                "is_private", "status", "version", "query", "limit",
            ),
            schema.properties.keys,
        )
        assertFalse("assistant_id 不是公开参数", schema.properties.containsKey("assistant_id"))
        assertFalse("clear 不开放给模型（清空只能由用户在管理页执行）", schema.properties.containsKey("clear"))
        val actionEnum = schema.properties["action"]!!.jsonObject["enum"]!!.jsonArray
            .map { it.jsonPrimitive.content }.toSet()
        assertEquals(
            setOf("store", "read", "update", "delete", "restore", "history", "search", "list"),
            actionEnum,
        )
        val statusEnum = schema.properties["status"]!!.jsonObject["enum"]!!.jsonArray
            .map { it.jsonPrimitive.content }.toSet()
        assertEquals(setOf("active", "paused"), statusEnum)

        // 1) 默认关闭写入
        val disabled = call(tool) {
            put("action", "store")
            put("content", "默认关闭时不应写入")
        }
        assertFalse(disabled.ok())
        assertEquals("local_memory_disabled", disabled.errorCode())
        assertTrue("开关关闭时不应落库", LocalMemoryStore.list(context, assistantA).isEmpty())

        // 2) 写开关关闭时，读动作仍可用（只读不要求写入开关）
        val emptyList = call(tool) { put("action", "list") }
        assertTrue(emptyList.ok())
        assertEquals(0, emptyList["count"]!!.jsonPrimitive.int)

        // 3) 写开关打开但没有绑定会话（conversationId 为空 → fail-closed 只读）
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, true)
        val unbound = buildLocalMemoryTool(context, assistantA, null)
        val readonly = call(unbound) {
            put("action", "store")
            put("content", "未绑定会话不应写入")
        }
        assertFalse(readonly.ok())
        assertEquals("readonly_session", readonly.errorCode())
        assertTrue("只读会话不应落库", LocalMemoryStore.list(context, assistantA).isEmpty())

        // 4) lead 注入的真实只读判定（如游玩期只读）：即使写开关打开也拒绝
        try {
            LocalMemorySessionGate.setReadOnlySessionProvider { true }
            val ro = call(buildLocalMemoryTool(context, assistantA, "conv-ro")) {
                put("action", "store")
                put("content", "只读会话不应写入")
            }
            assertFalse(ro.ok())
            assertEquals("readonly_session", ro.errorCode())
            assertTrue("只读会话不应落库", LocalMemoryStore.list(context, assistantA).isEmpty())
        } finally {
            LocalMemorySessionGate.setReadOnlySessionProvider { false }
        }

        // 5) 未绑定助手：所有动作拒绝
        for (badId in listOf(null, "", "   ")) {
            val noScope = buildLocalMemoryTool(context, badId, "conv-a")
            val res = call(noScope) { put("action", "list") }
            assertFalse(res.ok())
            assertEquals("assistant_scope_required", res.errorCode())
        }

        // 6) 未知 action → invalid_argument（不抛异常给上层）
        val unknown = call(tool) { put("action", "clear") }
        assertFalse(unknown.ok())
        assertEquals("invalid_argument", unknown.errorCode())
        assertTrue("错误消息不包含堆栈", unknown.errorMessage()?.contains("Exception") != true)
    }

    // ------------------------------------------------------------------
    // 全链路 CRUD + 按助手隔离
    // ------------------------------------------------------------------

    @Test
    fun write_requires_switch_and_never_crosses_assistant() = runBlocking {
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, true)
        val toolA = buildLocalMemoryTool(context, assistantA, "conv-a")
        val toolB = buildLocalMemoryTool(context, assistantB, "conv-b")

        // --- store ---
        val stored = call(toolA) {
            put("action", "store")
            put("content", "用户喜欢喝乌龙茶，不加糖。")
            put("tags", buildJsonArray { add("偏好"); add("饮品") })
            put("important", true)
        }
        assertTrue(stored.ok())
        assertEquals("store", stored["action"]!!.jsonPrimitive.content)
        val e1 = stored.entry()
        val id = e1.str("id")!!
        assertEquals(1, e1["version"]!!.jsonPrimitive.int)
        assertEquals("active", e1.str("status"))
        assertEquals("model", e1.str("source"))
        assertEquals("conv-a", e1.str("sourceConversationId"))
        assertTrue(e1["important"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("偏好", "饮品"), e1["tags"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue(stored.str("note")!!.contains(id))
        assertTrue("未安装语义模型时 semanticIndexed 应为 false 且不报错", stored["semanticIndexed"]!!.jsonPrimitive.boolean.not())
        assertNotNull(LocalMemoryStore.find(context, assistantA, id))

        // --- read ---
        val read = call(toolA) {
            put("action", "read")
            put("id", id)
        }
        assertTrue(read.ok())
        assertEquals("用户喜欢喝乌龙茶，不加糖。", read.entry().str("content"))
        assertEquals(1, read.entry()["version"]!!.jsonPrimitive.int)

        // --- update（带版本号的乐观锁）---
        val staleUpdate = call(toolA) {
            put("action", "update")
            put("id", id)
            put("content", "过期版本不应写入")
            put("version", 99)
        }
        assertFalse(staleUpdate.ok())
        assertEquals("conflict", staleUpdate.errorCode())
        assertEquals("用户喜欢喝乌龙茶，不加糖。", LocalMemoryStore.find(context, assistantA, id)?.content)

        val updated = call(toolA) {
            put("action", "update")
            put("id", id)
            put("content", "用户喜欢喝乌龙茶（无糖），也喜欢茉莉花茶。")
            put("version", 1)
            put("pinned", true)
        }
        assertTrue(updated.ok())
        val e2 = updated.entry()
        assertEquals(2, e2["version"]!!.jsonPrimitive.int)
        assertEquals("用户喜欢喝乌龙茶（无糖），也喜欢茉莉花茶。", e2.str("content"))
        assertTrue(e2["pinned"]!!.jsonPrimitive.boolean)
        assertTrue("置顶应返回 pinHint", updated.str("pinHint")?.isNotBlank() == true)

        // --- history ---
        val history = call(toolA) {
            put("action", "history")
            put("id", id)
            put("limit", 10)
        }
        assertTrue(history.ok())
        assertEquals(2, history["count"]!!.jsonPrimitive.int)
        assertEquals("active", history.str("currentStatus"))
        assertEquals(2, history["currentVersion"]!!.jsonPrimitive.int)
        val revActions = history["revisions"]!!.jsonArray.map { it.jsonObject.str("action") }
        assertEquals(listOf("updated", "created"), revActions)

        // --- delete（软删；带错误版本冲突；正确版本成功）---
        val wrongDelete = call(toolA) {
            put("action", "delete")
            put("id", id)
            put("version", 1)
        }
        assertEquals("conflict", wrongDelete.errorCode())
        val deleted = call(toolA) {
            put("action", "delete")
            put("id", id)
            put("version", 2)
        }
        assertTrue(deleted.ok())
        assertEquals("deleted", deleted.entry().str("status"))
        assertEquals(3, deleted.entry()["version"]!!.jsonPrimitive.int)
        assertTrue("软删后 list 不显示", call(toolA) { put("action", "list") }["count"]!!.jsonPrimitive.int == 0)
        assertEquals("not_found", call(toolA) { put("action", "read"); put("id", id) }.errorCode())
        val historyDeleted = call(toolA) { put("action", "history"); put("id", id) }
        assertEquals("deleted", historyDeleted.str("currentStatus"))
        assertEquals(3, historyDeleted["count"]!!.jsonPrimitive.int)
        assertEquals(
            listOf("deleted", "updated", "created"),
            historyDeleted["revisions"]!!.jsonArray.map { it.jsonObject.str("action") },
        )

        // --- restore（指定历史版本 v1 → 内容回到 v1）---
        val restored = call(toolA) {
            put("action", "restore")
            put("id", id)
            put("version", 1)
        }
        assertTrue(restored.ok())
        val e4 = restored.entry()
        assertEquals(4, e4["version"]!!.jsonPrimitive.int)
        assertEquals("active", e4.str("status"))
        assertEquals("用户喜欢喝乌龙茶，不加糖。", e4.str("content"))
        assertEquals(1, e4["restoredFromVersion"]!!.jsonPrimitive.int)
        assertFalse("恢复旧版本后 pinned 应为旧版本的 false", e4["pinned"]!!.jsonPrimitive.boolean)

        // --- 跨助手：B 即使打开写入也看不到/改不了/删不了 A 的条目 ---
        LocalMemoryPrefs.setWriteEnabled(context, assistantB, true)
        assertEquals("not_found", call(toolB) { put("action", "read"); put("id", id) }.errorCode())
        assertEquals(
            "not_found",
            call(toolB) { put("action", "update"); put("id", id); put("content", "越权修改") }.errorCode(),
        )
        assertEquals("not_found", call(toolB) { put("action", "delete"); put("id", id) }.errorCode())
        assertEquals("not_found", call(toolB) { put("action", "restore"); put("id", id) }.errorCode())
        val listB = call(toolB) { put("action", "list") }
        assertEquals(0, listB["count"]!!.jsonPrimitive.int)
        assertNull(LocalMemoryStore.find(context, assistantB, id))
        val searchB = call(toolB) { put("action", "search"); put("query", "乌龙茶") }
        assertTrue(searchB.ok())
        assertEquals(0, searchB["count"]!!.jsonPrimitive.int)

        // B 显式指定 assistant_id=A（不是公开参数）→ 拒绝，且 A 数据不变
        val spoof = call(toolB) {
            put("action", "store")
            put("content", "伪造写入 A 的助手")
            put("assistant_id", assistantA)
        }
        assertFalse(spoof.ok())
        assertEquals("cross_assistant_denied", spoof.errorCode())
        val listA = call(toolA) { put("action", "list") }
        assertEquals(1, listA["count"]!!.jsonPrimitive.int)

        // A 的条目未被任何越权调用改动
        val after = LocalMemoryStore.find(context, assistantA, id)!!
        assertEquals("用户喜欢喝乌龙茶，不加糖。", after.content)
        assertEquals(4, after.version)
        assertTrue("跨助手调用后 B 仍无条目", LocalMemoryStore.list(context, assistantB).isEmpty())
    }

    // ------------------------------------------------------------------
    // 私密 / 暂停 / 搜索关键词回退 / 列表过滤
    // ------------------------------------------------------------------

    @Test
    fun private_and_paused_entries_hidden_from_model_search_and_list() = runBlocking {
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, true)
        val toolA = buildLocalMemoryTool(context, assistantA, "conv-a")

        val secret = call(toolA) {
            put("action", "store")
            put("content", "私密记忆：乌龙茶暗号是青瓷。")
            put("is_private", true)
        }
        assertTrue(secret.ok())
        val secretId = secret.entry().str("id")!!
        assertTrue(secret.entry()["isPrivate"]!!.jsonPrimitive.boolean)

        val paused = call(toolA) {
            put("action", "store")
            put("content", "暂停记忆：乌龙茶只在周末喝。")
        }
        assertTrue(paused.ok())
        val pausedId = paused.entry().str("id")!!
        val pause = call(toolA) {
            put("action", "update")
            put("id", pausedId)
            put("status", "paused")
        }
        assertTrue(pause.ok())
        assertEquals("paused", pause.entry().str("status"))

        val normal = call(toolA) {
            put("action", "store")
            put("content", "普通记忆：乌龙茶喜欢铁观音。")
            put("tags", buildJsonArray { add("茶") })
        }
        assertTrue(normal.ok())
        val normalId = normal.entry().str("id")!!

        // search：关闭语义 → 关键词回退；只命中普通条目；私密/暂停不出现
        val search = call(toolA) {
            put("action", "search")
            put("query", "乌龙茶")
            put("limit", 10)
        }
        assertTrue(search.ok())
        assertEquals("keyword", search.str("mode"))
        assertTrue("无模型时应回退关键词，不阻塞", search["count"]!!.jsonPrimitive.int >= 1)
        val hits = search["hits"]!!.jsonArray.map { it.jsonObject }
        val hitIds = hits.map { it["entry"]!!.jsonObject.str("id") }
        assertEquals(listOf(normalId), hitIds)
        assertFalse(secretId in hitIds)
        assertFalse(pausedId in hitIds)
        val firstHit = hits.first()
        assertEquals("keyword", firstHit.str("matchSource"))
        assertEquals(0.0, firstHit["semanticScore"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertTrue(firstHit.str("matchedTerms")?.isNotEmpty() == true)

        // list：排除私密与已删除，保留 paused（带状态徽章由 UI 展示）
        val list = call(toolA) { put("action", "list"); put("limit", 10) }
        assertTrue(list.ok())
        val listedIds = list["entries"]!!.jsonArray.map { it.jsonObject.str("id") }
        assertEquals(setOf(pausedId, normalId), listedIds.toSet())
        assertEquals(2, list["count"]!!.jsonPrimitive.int)
        assertEquals(2, list["total"]!!.jsonPrimitive.int)
        assertFalse("list 的默认条目应为预览而非全文", list["entries"]!!.jsonArray.first().jsonObject.containsKey("content"))
        assertTrue(list["entries"]!!.jsonArray.first().jsonObject.containsKey("contentPreview"))

        // 私密条目仍可凭 id 显式 read（用户让模型记住并明确给了 id 的场景）
        val readSecret = call(toolA) { put("action", "read"); put("id", secretId) }
        assertTrue(readSecret.ok())
        assertEquals("私密记忆：乌龙茶暗号是青瓷。", readSecret.entry().str("content"))

        // 空查询 → invalid_argument；不存在 id → not_found
        assertEquals("invalid_argument", call(toolA) { put("action", "search"); put("query", "   ") }.errorCode())
        assertEquals("not_found", call(toolA) { put("action", "read"); put("id", "no-such-id-000") }.errorCode())
        assertEquals("not_found", call(toolA) { put("action", "history"); put("id", "no-such-id-000") }.errorCode())
    }

    @Test
    fun store_rejects_blank_and_oversized_content_via_tool() = runBlocking {
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, true)
        val toolA = buildLocalMemoryTool(context, assistantA, "conv-a")

        val blank = call(toolA) { put("action", "store"); put("content", "   ") }
        assertFalse(blank.ok())
        assertEquals("invalid_argument", blank.errorCode())

        val tooLong = call(toolA) {
            put("action", "store")
            put("content", "长".repeat(LocalMemoryLimits.MAX_CONTENT_CODEPOINTS + 1))
        }
        assertFalse(tooLong.ok())
        assertEquals("invalid_argument", tooLong.errorCode())
        assertTrue(LocalMemoryStore.list(context, assistantA).isEmpty())

        val noId = call(toolA) { put("action", "update"); put("content", "没有 id") }
        assertEquals("invalid_argument", noId.errorCode())

        val noPatch = call(toolA) { put("action", "update"); put("id", "whatever") }
        assertEquals("invalid_argument", noPatch.errorCode())

        // 恰好上限可通过
        val exact = call(toolA) {
            put("action", "store")
            put("content", "长".repeat(LocalMemoryLimits.MAX_CONTENT_CODEPOINTS))
        }
        assertTrue(exact.ok())
        assertEquals(LocalMemoryLimits.MAX_CONTENT_CODEPOINTS, exact.entry().str("content")!!.codePointCount(0, exact.entry().str("content")!!.length))
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private suspend fun call(tool: Tool, build: JsonObjectBuilder.() -> Unit): JsonObject {
        val parts = tool.execute(buildJsonObject(build))
        val text = parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun JsonObject.ok(): Boolean = this["ok"]?.jsonPrimitive?.boolean == true

    private fun JsonObject.errorCode(): String =
        this["error"]!!.jsonObject["code"]!!.jsonPrimitive.content

    private fun JsonObject.errorMessage(): String? =
        (this["error"]?.jsonObject?.get("message") as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.entry(): JsonObject = this["entry"]!!.jsonObject

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
