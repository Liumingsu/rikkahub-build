package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.local.PhoneUseSession
import me.rerere.rikkahub.data.ai.tools.local.buildPhoneUseTool
import me.rerere.rikkahub.data.ai.tools.local.phoneUseActionOf
import me.rerere.rikkahub.data.ai.tools.local.phoneUseNeedsApproval
import me.rerere.rikkahub.phoneuse.PHONE_NODE_MATCH_LIMIT
import me.rerere.rikkahub.phoneuse.PhoneApp
import me.rerere.rikkahub.phoneuse.PhoneController
import me.rerere.rikkahub.phoneuse.PhoneElement
import me.rerere.rikkahub.phoneuse.PhoneGlobalAction
import me.rerere.rikkahub.phoneuse.PhoneKey
import me.rerere.rikkahub.phoneuse.PhoneNodeActionResult
import me.rerere.rikkahub.phoneuse.PhoneNodeFailure
import me.rerere.rikkahub.phoneuse.PhoneNodeMatch
import me.rerere.rikkahub.phoneuse.PhoneNodeQuery
import me.rerere.rikkahub.phoneuse.PhoneNodeQueryBy
import me.rerere.rikkahub.phoneuse.PhoneNodeSearchResult
import me.rerere.rikkahub.phoneuse.PhoneScreen
import me.rerere.rikkahub.phoneuse.PhoneUseActionEntry
import me.rerere.rikkahub.phoneuse.PhoneUseActionLog
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PhoneUseToolTest {
    private val manager = PhoneUseManager()
    private val controller = FakeController(manager)
    private var selfInForeground = false
    private var floatingWindowOn = true
    private var checkedInSystem = false
    private val tool: Tool = buildPhoneUseTool(
        ownPackageName = "me.rerere.rikkahub",
        manager = manager,
        saveScreenshot = { "file:///screenshot.jpg" },
        isFloatingWindowOn = { floatingWindowOn },
        isCheckedInSystem = { checkedInSystem },
        isSelfInForeground = { selfInForeground },
    )

    private suspend fun call(build: JsonObjectBuilder.() -> Unit): String =
        tool.execute(buildJsonObject(build)).filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }

    @Before
    fun clearActionLog() {
        PhoneUseActionLog.clear()
    }

    @Test
    fun `fails with guidance when the accessibility service is off`() = runTest {
        val error = runCatching { call { put("action", "observe") } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("not enabled"))
    }

    @Test
    fun `explains a service stopped by the system while still checked in settings`() = runTest {
        checkedInSystem = true
        val error = runCatching { call { put("action", "observe") } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("turn it off and on again"))
    }

    @Test
    fun `waits for a service that is still connecting`() = runTest {
        checkedInSystem = true
        launch {
            delay(500)
            manager.attach(controller)
        }
        assertTrue(call { put("action", "observe") }.isNotEmpty())
    }

    @Test
    fun `refuses to run while the floating window is off`() = runTest {
        manager.attach(controller)
        floatingWindowOn = false
        val error = runCatching {
            call {
                put("action", "press")
                put("key", "home")
            }
        }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("floating window"))
        assertTrue(controller.keys.isEmpty())
    }

    @Test
    fun `observe lists elements on the grid`() = runTest {
        manager.attach(controller)
        val output = call { put("action", "observe") }
        assertTrue(output.contains("App: Demo (com.demo)"))
        assertTrue(
            output.contains("Elements as [index] type \"label\" #resource-id desc \"content description\" flags @(x,y):"),
        )
        // 中心 (540,1200) 在 1080x2400 的屏幕上是网格的 (500,500)
        // 资源 ID 始终保留；控件描述与显示文字不同则一并给出，相同时不重复
        assertTrue(
            output.contains("[0] Button \"Send\" #btn_send desc \"Send message\" clickable @(500,500)"),
        )
        assertTrue(
            output.contains("[1] EditText \"Message\" #input_message desc \"Message input\" editable focused @(250,900)"),
        )
        // 没有文字的图标按钮：label 退回控件描述，desc 不再重复
        assertTrue(output.contains("[2] ImageView \"More options\" #btn_more clickable @(879,62)"))
        assertFalse(output.contains("desc \"More options\""))
        // 索引只对这份列表有效
        assertTrue(output.contains("Indexes are only valid for this element list; observe again after the screen changes."))
    }

    @Test
    fun `tap on element hits its center in pixels while overlays yield`() = runTest {
        manager.attach(controller)
        call { put("action", "observe") }
        val output = call {
            put("action", "tap")
            put("element", 0)
        }
        assertEquals(listOf(540f, 1200f, 540f, 1200f), controller.gestures.single())
        assertEquals(listOf(true), controller.actingDuringGesture)
        assertFalse(manager.acting.value)
        // 结果直接带回操作后的界面
        assertTrue(output.startsWith("tap done."))
        assertTrue(output.contains("Elements"))
    }

    @Test
    fun `tap by grid coordinates converts to pixels`() = runTest {
        manager.attach(controller)
        // 模型有时把数字写成字符串
        call {
            put("action", "tap")
            put("x", "250")
            put("y", 750)
        }
        assertEquals(listOf(270f, 1800f, 270f, 1800f), controller.gestures.single())
    }

    @Test
    fun `scroll down moves the finger up`() = runTest {
        manager.attach(controller)
        call {
            put("action", "scroll")
            put("direction", "down")
        }
        val (fromX, fromY, toX, toY) = controller.gestures.single()
        assertEquals(fromX, toX)
        assertTrue(fromY > toY)
    }

    @Test
    fun `stale element index is rejected`() = runTest {
        manager.attach(controller)
        call { put("action", "observe") }
        val error = runCatching {
            call {
                put("action", "tap")
                put("element", 9)
            }
        }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("Observe the screen again"))
        assertTrue(controller.gestures.isEmpty())
    }

    @Test
    fun `refuses to operate while this app is in the foreground except leaving it`() = runTest {
        manager.attach(controller)
        selfInForeground = true
        val error = runCatching {
            call {
                put("action", "tap")
                put("x", 1)
                put("y", 1)
            }
        }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("foreground"))
        assertTrue(controller.gestures.isEmpty())

        call {
            put("action", "press")
            put("key", "home")
        }
        assertEquals(listOf(PhoneKey.HOME), controller.keys)
        call {
            put("action", "open_app")
            put("app", "demo")
        }
        assertEquals(listOf("com.demo"), controller.opened)
    }

    @Test
    fun `blocked apps cannot be listed or opened`() = runTest {
        manager.attach(controller)
        assertFalse(call { put("action", "list_apps") }.contains("Alipay"))
        val error = runCatching {
            call {
                put("action", "open_app")
                put("app", "Alipay")
            }
        }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("blocked"))
        assertTrue(controller.opened.isEmpty())
    }

    @Test
    fun `inside a blocked app nothing is read or operated but leaving works`() = runTest {
        manager.attach(controller)
        call { put("action", "observe") }
        // 从别的应用跳转进了支付宝
        controller.visible = listOf("com.eg.android.AlipayGphone")
        listOf("observe", "screenshot", "tap").forEach { action ->
            val error = runCatching {
                call {
                    put("action", action)
                    put("element", 0)
                }
            }.exceptionOrNull()
            assertTrue(action, error!!.message!!.contains("blocked"))
        }
        assertTrue(controller.gestures.isEmpty())

        // 返回可以用，但结果里不带支付宝界面的内容
        val output = call {
            put("action", "press")
            put("key", "back")
        }
        assertEquals(listOf(PhoneKey.BACK), controller.keys)
        assertTrue(output.contains("blocked"))
        assertFalse(output.contains("Send"))
    }

    @Test
    fun `a blocked app that is visible but not on top still blocks everything`() = runTest {
        manager.attach(controller)
        // 分屏或下拉通知栏：最上层是别的应用，支付宝的界面还在屏幕上
        controller.visible = listOf("com.android.systemui", "com.eg.android.AlipayGphone")
        listOf("observe", "screenshot", "tap").forEach { action ->
            val error = runCatching {
                call {
                    put("action", action)
                    put("x", 500)
                    put("y", 500)
                }
            }.exceptionOrNull()
            assertTrue(action, error!!.message!!.contains("blocked"))
        }
        assertTrue(controller.gestures.isEmpty())

        // 操作之后才出现的也不把界面交给模型
        controller.visible = listOf("com.demo")
        controller.afterGesture = { controller.visible = listOf("com.demo", "com.eg.android.AlipayGphone") }
        val output = call {
            put("action", "tap")
            put("x", 500)
            put("y", 500)
        }
        assertTrue(output.contains("blocked"))
        assertFalse(output.contains("Send"))
    }

    @Test
    fun `type with submit sets text then presses enter`() = runTest {
        manager.attach(controller)
        call { put("action", "observe") }
        call {
            put("action", "type")
            put("element", 1)
            put("text", "hi")
            put("submit", true)
        }
        assertEquals(listOf(1 to "hi"), controller.texts)
        assertEquals(listOf(PhoneKey.ENTER), controller.keys)
    }

    @Test
    fun `action name is read from complete input only`() {
        assertEquals("tap", phoneUseActionOf("""{"action":"tap","element":3}"""))
        assertNull(phoneUseActionOf("""{"action":"ta"""))
        assertNull(phoneUseActionOf(""))
    }

    @Test
    fun `only global actions ask for approval`() {
        fun needs(json: String) = phoneUseNeedsApproval(Json.parseToJsonElement(json))

        assertTrue(needs("""{"action":"global_action","global_action":"quick_settings"}"""))
        // 参数不合法的 global_action 也不能借参数错误绕过审批
        assertTrue(needs("""{"action":"global_action"}"""))
        listOf("back", "home", "recents", "notifications").forEach { key ->
            assertTrue(key, needs("""{"action":"press","key":"$key"}"""))
            assertTrue(key, needs("""{"action":"press","key":"${key.uppercase()}"}"""))
        }
        assertFalse(needs("""{"action":"press","key":"enter"}"""))
        assertFalse(needs("""{"action":"press"}"""))
        assertFalse(needs("""{"action":"find_node","by":"text","value":"Send"}"""))
        assertFalse(needs("""{"action":"click_node","node_id":"1:0"}"""))
        assertFalse(needs("""{"action":"type","node_id":"1:1","text":"hi"}"""))
        assertFalse(needs("""{"action":"observe"}"""))
        assertFalse(needs("""{"action":"tap"}"""))
        assertFalse(needs("\"observe\""))

        assertEquals(
            listOf("back", "home", "recents", "notifications", "quick_settings", "lock_screen", "power_dialog"),
            PhoneGlobalAction.entries.map { it.wireName },
        )
        assertEquals(PhoneGlobalAction.QUICK_SETTINGS, PhoneGlobalAction.from(" Quick_Settings "))
        assertEquals(PhoneGlobalAction.LOCK_SCREEN, PhoneGlobalAction.from("lock_screen"))
        assertNull(PhoneGlobalAction.from("volume"))
    }

    @Test
    fun `find_node locates exact text, description and resource id with node summaries`() = runTest {
        manager.attach(controller)

        val byText = call {
            put("action", "find_node")
            put("by", "text")
            put("value", "Send")
        }
        assertTrue(byText.contains("find_node by=text value=\"Send\" in Demo (com.demo)"))
        assertTrue(byText.contains("Found 1 matching node(s); showing 1."))
        assertTrue(
            byText.contains(
                "[node \"1:0\"] Button \"Send\" #btn_send desc \"Send message\" clickable " +
                    "click_target=self bounds=(440,1100,640,1300)",
            ),
        )
        assertFalse(byText.contains("[node \"1:1\"]"))

        val byDescription = call {
            put("action", "find_node")
            put("by", "content_description")
            put("value", "Send message")
        }
        assertTrue(byDescription.contains("[node \"2:0\"] Button \"Send\" #btn_send desc \"Send message\""))
        assertEquals("find_node", PhoneUseActionLog.recent().last().kind)
        assertNull(PhoneUseActionLog.recent().last().reason)

        val byId = call {
            put("action", "find_node")
            put("by", "view_id_resource_name")
            put("value", "btn_more")
        }
        assertTrue(
            byId.contains(
                "[node \"3:2\"] ImageView \"More options\" #btn_more clickable " +
                    "click_target=self bounds=(900,100,1000,200)",
            ),
        )
        // 与显示 label 相同的控件描述不重复输出
        assertFalse(byId.contains("desc \"More options\""))

        assertEquals(
            listOf(
                PhoneNodeQuery(PhoneNodeQueryBy.TEXT, "Send"),
                PhoneNodeQuery(PhoneNodeQueryBy.CONTENT_DESCRIPTION, "Send message"),
                PhoneNodeQuery(PhoneNodeQueryBy.VIEW_ID_RESOURCE_NAME, "btn_more"),
            ),
            controller.findQueries,
        )
    }

    @Test
    fun `find_node text is matched as a whole field and misses explain the scope`() = runTest {
        manager.attach(controller)

        val partial = call {
            put("action", "find_node")
            put("by", "text")
            put("value", "Sen")
        }
        assertTrue(partial.contains("No visible nodes in the current foreground app matched exactly."))
        assertTrue(partial.contains("does not search other apps"))
        assertFalse(partial.contains("[node "))

        // 文字查询只看节点文字：控件描述与资源 ID 的值不会跨字段命中
        listOf("More options", "Send message", "btn_send").forEach { value ->
            val output = call {
                put("action", "find_node")
                put("by", "text")
                put("value", value)
            }
            assertTrue(value, output.contains("No visible nodes"))
        }
        val log = PhoneUseActionLog.recent().last()
        assertEquals("find_node", log.kind)
        assertTrue(log.success)
        assertEquals("no_matches", log.reason)
    }

    @Test
    fun `find_node editable lookup defaults to true and reports truncation`() = runTest {
        manager.attach(controller)
        val editable = call {
            put("action", "find_node")
            put("by", "editable")
        }
        assertTrue(editable.contains("[node \"1:1\"] EditText \"Message\" #input_message"))
        assertTrue(editable.contains("editable click_target=none bounds=(0,2100,540,2220)"))
        assertEquals(PhoneNodeQuery(PhoneNodeQueryBy.EDITABLE, "true"), controller.findQueries.last())

        val notEditable = call {
            put("action", "find_node")
            put("by", "editable")
            put("value", "false")
        }
        assertTrue(notEditable.contains("Found 2 matching node(s); showing 2."))
        assertTrue(notEditable.contains("[node \"2:0\"] Button"))
        assertTrue(notEditable.contains("[node \"2:2\"] ImageView"))
        assertEquals(PhoneNodeQuery(PhoneNodeQueryBy.EDITABLE, "false"), controller.findQueries.last())

        controller.elements = controller.manyEditable(PHONE_NODE_MATCH_LIMIT + 5)
        val truncated = call {
            put("action", "find_node")
            put("by", "editable")
        }
        assertTrue(
            truncated.contains(
                "Found ${PHONE_NODE_MATCH_LIMIT + 5} matching node(s); showing $PHONE_NODE_MATCH_LIMIT.",
            ),
        )
        assertTrue(
            truncated.contains(
                "truncated=true: 5 more match(es) were omitted (limit $PHONE_NODE_MATCH_LIMIT per find_node).",
            ),
        )
        assertEquals(PHONE_NODE_MATCH_LIMIT, Regex("\\[node ").findAll(truncated).count())
        val log = PhoneUseActionLog.recent().last()
        assertEquals("find_node", log.kind)
        assertTrue(log.success)
        assertEquals("truncated", log.reason)
    }

    @Test
    fun `click_node clicks the node or its nearest clickable ancestor without coordinate gestures`() = runTest {
        manager.attach(controller)
        call {
            put("action", "find_node")
            put("by", "text")
            put("value", "Send")
        }
        val direct = call {
            put("action", "click_node")
            put("node_id", "1:0")
        }
        assertEquals(listOf("1:0"), controller.clickedNodes)
        assertTrue(direct.startsWith("click_node done on Button 1:0."))
        assertTrue(direct.contains("Elements as [index]"))
        assertTrue(controller.gestures.isEmpty())
        assertFalse(manager.acting.value)
        val directLog = PhoneUseActionLog.recent().last()
        assertEquals("click_node", directLog.kind)
        assertEquals("1:0", directLog.target)
        assertTrue(directLog.success)
        assertNull(directLog.reason)

        call {
            put("action", "find_node")
            put("by", "editable")
        }
        val viaAncestor = call {
            put("action", "click_node")
            put("node_id", "2:1")
        }
        assertTrue(viaAncestor.startsWith("click_node done on LinearLayout 2:1 via its nearest clickable ancestor."))
        assertEquals(listOf("1:0", "2:1"), controller.clickedNodes)
        assertTrue(controller.texts.isEmpty())
        assertTrue(controller.gestures.isEmpty())
    }

    @Test
    fun `click_node failures are readable and never fall back to coordinates`() = runTest {
        manager.attach(controller)
        val missingId = runCatching {
            call { put("action", "click_node") }
        }.exceptionOrNull()
        assertTrue(missingId!!.message!!.contains("node_id is required"))

        val unknown = runCatching {
            call {
                put("action", "click_node")
                put("node_id", "9:0")
            }
        }.exceptionOrNull()
        assertTrue(unknown!!.message!!.contains("unknown_node"))
        assertTrue(unknown.message!!.contains("Run find_node again"))
        assertTrue(controller.clickedNodes.contains("9:0"))

        // 节点存在但自身不可点击、也没有可点击祖先：返回可读原因，不猜坐标
        controller.elements = listOf(controller.plainLabel("Plain label", "label_row"))
        call {
            put("action", "find_node")
            put("by", "view_id_resource_name")
            put("value", "label_row")
        }
        val noAncestor = runCatching {
            call {
                put("action", "click_node")
                put("node_id", "1:0")
            }
        }.exceptionOrNull()
        assertTrue(noAncestor!!.message!!.contains("no_clickable_ancestor"))
        assertTrue(noAncestor.message!!.contains("not clickable and has no clickable ancestor"))
        assertTrue(noAncestor.message!!.contains("Do not guess coordinates"))
        val noAncestorLog = PhoneUseActionLog.recent().last()
        assertEquals("click_node", noAncestorLog.kind)
        assertFalse(noAncestorLog.success)
        assertEquals("no_clickable_ancestor", noAncestorLog.reason)
        assertTrue(controller.gestures.isEmpty())
        assertTrue(controller.texts.isEmpty())

        // 超时、切走应用、节点失效等由服务层给出的可读原因，工具原样上报并记失败日志
        listOf(
            Triple(
                PhoneNodeFailure.SNAPSHOT_EXPIRED,
                "The find_node result expired after 30s. Run find_node again and use a new node id.",
                "expired after 30s",
            ),
            Triple(
                PhoneNodeFailure.SCREEN_CHANGED,
                "The foreground app is now com.other, so node 1:0 is no longer valid. Run find_node again on the current screen.",
                "no longer valid",
            ),
            Triple(
                PhoneNodeFailure.NODE_STALE,
                "Node 1:0 is no longer on screen (stale). Run find_node again and pick a current node.",
                "no longer on screen",
            ),
            Triple(
                PhoneNodeFailure.UNKNOWN_NODE,
                "Node 1:0 is not in the latest find_node result. Run find_node again and use a node id it returns.",
                "not in the latest find_node result",
            ),
        ).forEach { (failure, message, expected) ->
            call {
                put("action", "find_node")
                put("by", "view_id_resource_name")
                put("value", "label_row")
            }
            controller.clickResult = PhoneNodeActionResult(success = false, error = failure, message = message)
            val error = runCatching {
                call {
                    put("action", "click_node")
                    put("node_id", "1:0")
                }
            }.exceptionOrNull()
            assertEquals(failure.name, message, error!!.message)
            assertTrue(failure.name, error.message!!.contains(expected))
            val log = PhoneUseActionLog.recent().last()
            assertEquals("click_node", log.kind)
            assertFalse(failure.name, log.success)
            assertEquals(failure.code, log.reason)
        }
        controller.clickResult = null
        assertTrue(controller.gestures.isEmpty())
    }

    @Test
    fun `a click rejected by the system is reported and logged without retrying coordinates`() = runTest {
        manager.attach(controller)
        call {
            put("action", "find_node")
            put("by", "text")
            put("value", "Send")
        }
        controller.clickResult = PhoneNodeActionResult(
            success = false,
            error = PhoneNodeFailure.REJECTED_BY_OS,
            message = "The system rejected the click on node 1:0 (rejected_by_os). The control may be " +
                "disabled or the screen changed; observe the screen and try another way.",
        )
        val output = call {
            put("action", "click_node")
            put("node_id", "1:0")
        }
        assertTrue(output.contains("click_node failed: The system rejected the click on node 1:0 (rejected_by_os)."))
        assertFalse(output.contains("done."))
        assertFalse(output.contains("Elements as [index]"))
        val log = PhoneUseActionLog.recent().last()
        assertEquals("click_node", log.kind)
        assertFalse(log.success)
        assertEquals("rejected_by_os", log.reason)
        assertTrue(controller.gestures.isEmpty())
        assertTrue(controller.texts.isEmpty())
    }

    @Test
    fun `type with node_id fills a located editable node without taps`() = runTest {
        manager.attach(controller)
        call {
            put("action", "find_node")
            put("by", "editable")
        }
        val output = call {
            put("action", "type")
            put("node_id", "1:1")
            put("text", "hello")
        }
        assertEquals(listOf("1:1" to "hello"), controller.nodeTexts)
        assertTrue(controller.texts.isEmpty())
        assertTrue(controller.gestures.isEmpty())
        assertTrue(controller.keys.isEmpty())
        assertTrue(output.startsWith("type done on node 1:1."))
        val log = PhoneUseActionLog.recent().last()
        assertEquals("type_node", log.kind)
        assertEquals("1:1", log.target)
        assertTrue(log.success)

        val submitted = call {
            put("action", "type")
            put("node_id", "1:1")
            put("text", "hi")
            put("submit", true)
        }
        assertEquals(listOf(PhoneKey.ENTER), controller.keys)
        assertEquals(listOf("1:1" to "hello", "1:1" to "hi"), controller.nodeTexts)
        assertTrue(submitted.startsWith("type done on node 1:1."))

        // 文字已写入但回车被系统拒绝：如实说明文字还在输入框里，不能谎报整个完成
        controller.pressResult = false
        val enterRejected = call {
            put("action", "type")
            put("node_id", "1:1")
            put("text", "again")
            put("submit", true)
        }
        assertTrue(enterRejected.contains("pressing enter failed: the system rejected it"))
        assertTrue(enterRejected.contains("The text is in the field"))
        assertEquals("again", controller.nodeTexts.last().second)
        assertEquals(listOf(PhoneKey.ENTER), controller.keys)
        assertTrue(controller.gestures.isEmpty())
        controller.pressResult = true

        // 系统拒绝写入：返回失败说明，不转去点坐标
        controller.setNodeTextResult = PhoneNodeActionResult(
            success = false,
            error = PhoneNodeFailure.REJECTED_BY_OS,
            message = "The system rejected setting text on node 1:1 (rejected_by_os). The field may be " +
                "read-only or the screen changed; observe the screen and try another way.",
        )
        val typeRejected = call {
            put("action", "type")
            put("node_id", "1:1")
            put("text", "nope")
        }
        assertTrue(typeRejected.contains("type failed:"))
        assertTrue(typeRejected.contains("rejected_by_os"))
        assertEquals(3, controller.nodeTexts.size)
        val rejectedLog = PhoneUseActionLog.recent().last()
        assertEquals("type_node", rejectedLog.kind)
        assertFalse(rejectedLog.success)
        assertEquals("rejected_by_os", rejectedLog.reason)
        controller.setNodeTextResult = null

        // 命中不是输入框的节点：可读报错，不写入也不盲点
        call {
            put("action", "find_node")
            put("by", "text")
            put("value", "Send")
        }
        val sendNodeId = controller.issuedNodes.last()
        val notEditable = runCatching {
            call {
                put("action", "type")
                put("node_id", sendNodeId)
                put("text", "oops")
            }
        }.exceptionOrNull()
        assertTrue(notEditable!!.message!!.contains("not_editable"))
        assertTrue(notEditable.message!!.contains("not an editable input field"))
        assertEquals(3, controller.nodeTexts.size)
        assertTrue(controller.gestures.isEmpty())
        assertTrue(controller.texts.isEmpty())
    }

    @Test
    fun `new node and global actions validate parameters before touching the screen`() = runTest {
        manager.attach(controller)
        val noBy = runCatching {
            call {
                put("action", "find_node")
                put("value", "Send")
            }
        }.exceptionOrNull()
        assertTrue(noBy!!.message!!.contains("by is required"))

        val unknownBy = runCatching {
            call {
                put("action", "find_node")
                put("by", "label")
                put("value", "Send")
            }
        }.exceptionOrNull()
        assertTrue(unknownBy!!.message!!.contains("by is required and must be one of"))

        val noValue = runCatching {
            call {
                put("action", "find_node")
                put("by", "text")
            }
        }.exceptionOrNull()
        assertTrue(noValue!!.message!!.contains("value is required for find_node by=text"))

        val badEditable = runCatching {
            call {
                put("action", "find_node")
                put("by", "editable")
                put("value", "maybe")
            }
        }.exceptionOrNull()
        assertTrue(badEditable!!.message!!.contains("true or false"))

        val badGlobal = runCatching {
            call { put("action", "global_action") }
        }.exceptionOrNull()
        assertTrue(badGlobal!!.message!!.contains("global_action is required"))

        val unknownGlobal = runCatching {
            call {
                put("action", "global_action")
                put("global_action", "unlock")
            }
        }.exceptionOrNull()
        assertTrue(unknownGlobal!!.message!!.contains("global_action is required"))

        assertTrue(controller.findQueries.isEmpty())
        assertTrue(controller.globalActions.isEmpty())
        assertTrue(controller.gestures.isEmpty())
    }

    @Test
    fun `global_action runs whitelisted actions and logs each success`() = runTest {
        manager.attach(controller)
        listOf(PhoneGlobalAction.QUICK_SETTINGS, PhoneGlobalAction.POWER_DIALOG).forEach { action ->
            val output = call {
                put("action", "global_action")
                put("global_action", action.wireName)
            }
            assertTrue(output.startsWith("global_action ${action.wireName} done."))
            assertTrue(output.contains("Elements as [index]"))
            val log = PhoneUseActionLog.recent().last()
            assertEquals("global_action", log.kind)
            assertEquals(action.wireName, log.target)
            assertTrue(log.success)
            assertNull(log.reason)
        }
        assertEquals(
            listOf(PhoneGlobalAction.QUICK_SETTINGS, PhoneGlobalAction.POWER_DIALOG),
            controller.globalActions,
        )
        assertTrue(controller.gestures.isEmpty())
    }

    @Test
    fun `system-rejected global actions are reported honestly and logged`() = runTest {
        manager.attach(controller)
        controller.globalActionResults[PhoneGlobalAction.QUICK_SETTINGS] = false
        val output = call {
            put("action", "global_action")
            put("global_action", "quick_settings")
        }
        assertTrue(output.startsWith("global_action quick_settings failed: the system rejected it (rejected_by_os)."))
        assertFalse(output.contains("done."))
        assertFalse(output.contains("Elements"))
        val log = PhoneUseActionLog.recent().last()
        assertEquals("global_action", log.kind)
        assertEquals("quick_settings", log.target)
        assertFalse(log.success)
        assertEquals("rejected_by_os", log.reason)
        assertEquals(listOf(PhoneGlobalAction.QUICK_SETTINGS), controller.globalActions)

        // 旧 press 的全局键走同一路径：系统拒绝时同样不报 done，并写失败日志
        PhoneUseActionLog.clear()
        controller.pressResult = false
        val pressOutput = call {
            put("action", "press")
            put("key", "back")
        }
        assertTrue(pressOutput.startsWith("press back failed: the system rejected it (rejected_by_os)."))
        assertFalse(pressOutput.contains("done."))
        assertTrue(controller.keys.isEmpty())
        val pressLog = PhoneUseActionLog.recent().last()
        assertEquals("global_action", pressLog.kind)
        assertEquals("back", pressLog.target)
        assertFalse(pressLog.success)
        assertEquals("rejected_by_os", pressLog.reason)
    }

    @Test
    fun `legacy global press keys are logged while enter is not a global action`() = runTest {
        manager.attach(controller)
        call {
            put("action", "press")
            put("key", "notifications")
        }
        val log = PhoneUseActionLog.recent().last()
        assertEquals("global_action", log.kind)
        assertEquals("notifications", log.target)
        assertTrue(log.success)
        assertNull(log.reason)
        assertEquals(listOf(PhoneKey.NOTIFICATIONS), controller.keys)

        PhoneUseActionLog.clear()
        call {
            put("action", "press")
            put("key", "enter")
        }
        assertTrue(controller.keys.contains(PhoneKey.ENTER))
        assertTrue(PhoneUseActionLog.recent().isEmpty())
    }

    @Test
    fun `a locked device blocks screen actions while list_apps still works`() = runTest {
        manager.attach(controller)
        controller.locked = true

        val observeError = runCatching { call { put("action", "observe") } }.exceptionOrNull()
        assertTrue(observeError!!.message!!.contains("locked"))
        assertTrue(observeError.message!!.contains("will not bypass"))
        val tapError = runCatching {
            call {
                put("action", "tap")
                put("x", 500)
                put("y", 500)
            }
        }.exceptionOrNull()
        assertTrue(tapError!!.message!!.contains("locked"))
        val findError = runCatching {
            call {
                put("action", "find_node")
                put("by", "text")
                put("value", "Send")
            }
        }.exceptionOrNull()
        assertTrue(findError!!.message!!.contains("locked"))
        val clickError = runCatching {
            call {
                put("action", "click_node")
                put("node_id", "1:0")
            }
        }.exceptionOrNull()
        assertTrue(clickError!!.message!!.contains("locked"))
        val globalError = runCatching {
            call {
                put("action", "global_action")
                put("global_action", "quick_settings")
            }
        }.exceptionOrNull()
        assertTrue(globalError!!.message!!.contains("locked"))
        val pressError = runCatching {
            call {
                put("action", "press")
                put("key", "home")
            }
        }.exceptionOrNull()
        assertTrue(pressError!!.message!!.contains("locked"))
        val typeError = runCatching {
            call {
                put("action", "type")
                put("node_id", "1:1")
                put("text", "hi")
            }
        }.exceptionOrNull()
        assertTrue(typeError!!.message!!.contains("locked"))

        assertTrue(controller.gestures.isEmpty())
        assertTrue(controller.clickedNodes.isEmpty())
        assertTrue(controller.nodeTexts.isEmpty())
        assertTrue(controller.findQueries.isEmpty())
        assertTrue(controller.globalActions.isEmpty())
        assertTrue(controller.keys.isEmpty())
        assertEquals(0, controller.captureCount)
        assertTrue(call { put("action", "list_apps") }.contains("Demo App"))
    }

    @Test
    fun `lock_screen locks only when the system accepts it and later actions stay blocked`() = runTest {
        manager.attach(controller)
        val output = call {
            put("action", "global_action")
            put("global_action", "lock_screen")
        }
        assertTrue(output.startsWith("global_action lock_screen done."))
        assertTrue(output.contains("will not bypass or operate the lock screen"))
        assertFalse(output.contains("Elements as [index]"))
        assertEquals(listOf(PhoneGlobalAction.LOCK_SCREEN), controller.globalActions)
        assertTrue(controller.locked)
        // 锁屏成功后不再读屏
        assertEquals(0, controller.captureCount)
        val log = PhoneUseActionLog.recent().last()
        assertEquals("global_action", log.kind)
        assertEquals("lock_screen", log.target)
        assertTrue(log.success)

        val afterLock = runCatching { call { put("action", "observe") } }.exceptionOrNull()
        assertTrue(afterLock!!.message!!.contains("locked"))
        assertEquals(0, controller.captureCount)

        // 系统拒绝锁屏：不能报成功，也不能把它当成已锁
        PhoneUseActionLog.clear()
        controller.locked = false
        controller.globalActionResults[PhoneGlobalAction.LOCK_SCREEN] = false
        val rejected = call {
            put("action", "global_action")
            put("global_action", "lock_screen")
        }
        assertTrue(rejected.startsWith("global_action lock_screen failed: the system rejected it (rejected_by_os)."))
        assertFalse(rejected.contains("done."))
        assertFalse(controller.locked)
        val rejectedLog = PhoneUseActionLog.recent().last()
        assertFalse(rejectedLog.success)
        assertEquals("rejected_by_os", rejectedLog.reason)
    }

    @Test
    fun `find, click and global_action respect foreground and blocked app guards`() = runTest {
        manager.attach(controller)
        selfInForeground = true
        val selfFind = runCatching {
            call {
                put("action", "find_node")
                put("by", "text")
                put("value", "Send")
            }
        }.exceptionOrNull()
        assertTrue(selfFind!!.message!!.contains("foreground"))
        selfInForeground = false

        call {
            put("action", "find_node")
            put("by", "text")
            put("value", "Send")
        }
        val issued = controller.issuedNodes.last()
        controller.visible = listOf("com.eg.android.AlipayGphone")
        val blockedFind = runCatching {
            call {
                put("action", "find_node")
                put("by", "text")
                put("value", "Send")
            }
        }.exceptionOrNull()
        assertTrue(blockedFind!!.message!!.contains("blocked"))
        val blockedClick = runCatching {
            call {
                put("action", "click_node")
                put("node_id", issued)
            }
        }.exceptionOrNull()
        assertTrue(blockedClick!!.message!!.contains("blocked"))
        val blockedGlobal = runCatching {
            call {
                put("action", "global_action")
                put("global_action", "quick_settings")
            }
        }.exceptionOrNull()
        assertTrue(blockedGlobal!!.message!!.contains("blocked"))
        assertEquals(1, controller.findQueries.size)
        assertTrue(controller.clickedNodes.isEmpty())
        assertTrue(controller.globalActions.isEmpty())
        assertTrue(controller.gestures.isEmpty())
    }

    @Test
    fun `a session without allowGlobalActions cannot run the new global_action`() = runTest {
        manager.attach(controller)
        val remoteLike = PhoneUseSession(
            ownPackageName = "me.rerere.rikkahub",
            manager = manager,
            saveScreenshot = { "file:///screenshot.jpg" },
            isFloatingWindowOn = { true },
            isCheckedInSystem = { true },
            isSelfInForeground = { false },
        )
        val error = runCatching {
            remoteLike.execute(
                buildJsonObject {
                    put("action", "global_action")
                    put("global_action", "quick_settings")
                },
            )
        }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("only available through the phone_use tool"))
        assertTrue(controller.globalActions.isEmpty())
    }

    @Test
    fun `action log format keeps one line and records failure reasons`() {
        val entry = PhoneUseActionEntry(
            kind = "global_action",
            target = "quick\nsettings",
            success = false,
            reason = "rejected_by_os",
            timestampMs = 0L,
        )
        val line = PhoneUseActionLog.format(entry)
        assertFalse(line.contains('\n'))
        assertFalse(line.contains('\r'))
        assertTrue(line.contains("kind=global_action"))
        assertTrue(line.contains("target=\"quick settings\""))
        assertTrue(line.contains("success=false"))
        assertTrue(line.contains("reason=rejected_by_os"))
    }

    private class FakeController(private val manager: PhoneUseManager) : PhoneController {
        val gestures = mutableListOf<List<Float>>()
        val actingDuringGesture = mutableListOf<Boolean>()
        val keys = mutableListOf<PhoneKey>()
        val texts = mutableListOf<Pair<Int?, String>>()
        val opened = mutableListOf<String>()
        val findQueries = mutableListOf<PhoneNodeQuery>()
        val issuedNodes = mutableListOf<String>()
        val clickedNodes = mutableListOf<String>()
        val nodeTexts = mutableListOf<Pair<String, String>>()
        val globalActions = mutableListOf<PhoneGlobalAction>()
        val globalActionResults = mutableMapOf<PhoneGlobalAction, Boolean>()
        var afterGesture: () -> Unit = {}
        var locked = false
        var captureCount = 0
        var pressResult = true

        // 需要模拟服务层失效原因/系统拒绝时，先设这里的返回值；空表示按元素自身能力正常执行
        var clickResult: PhoneNodeActionResult? = null
        var setNodeTextResult: PhoneNodeActionResult? = null
        private var snapshotId = 0

        // 最上层的在前
        var visible = listOf("com.demo")

        var elements = demoElements()

        override fun visiblePackages() = visible.toSet()

        override suspend fun captureScreen(): PhoneScreen {
            captureCount += 1
            return PhoneScreen(
                packageName = visible.first(),
                packages = visible.toSet(),
                appLabel = "Demo",
                width = 1080,
                height = 2400,
                keyboardVisible = false,
                elements = elements,
                truncated = false,
            )
        }

        override suspend fun screenshot(maxSide: Int) = ByteArray(0)

        override suspend fun gesture(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long): Boolean {
            gestures += listOf(fromX, fromY, toX, toY)
            afterGesture()
            actingDuringGesture += manager.acting.value
            return true
        }

        override suspend fun setText(elementIndex: Int?, text: String): Boolean {
            texts += elementIndex to text
            return true
        }

        override suspend fun pressKey(key: PhoneKey): Boolean {
            if (!pressResult) return false
            keys += key
            return true
        }

        override fun listApps() = listOf(
            PhoneApp("com.demo", "Demo App"),
            PhoneApp("com.eg.android.AlipayGphone", "Alipay"),
        )

        override fun openApp(packageName: String): Boolean {
            opened += packageName
            return true
        }

        override fun isDeviceLocked() = locked

        override suspend fun findNodes(query: PhoneNodeQuery): PhoneNodeSearchResult {
            findQueries += query
            val matched = elements.filter { e ->
                when (query.by) {
                    PhoneNodeQueryBy.TEXT -> e.text == query.value
                    PhoneNodeQueryBy.CONTENT_DESCRIPTION -> e.contentDescription == query.value
                    PhoneNodeQueryBy.VIEW_ID_RESOURCE_NAME -> e.resourceId == query.value
                    PhoneNodeQueryBy.EDITABLE -> e.editable == (query.value != "false")
                }
            }
            snapshotId += 1
            val shown = matched.take(PHONE_NODE_MATCH_LIMIT)
            val ids = shown.map { "${snapshotId}:${it.index}" }
            issuedNodes += ids
            return PhoneNodeSearchResult(
                packageName = visible.first(),
                appLabel = "Demo",
                matches = shown.zip(ids).map { (e, id) ->
                    PhoneNodeMatch(
                        nodeId = id,
                        className = e.className,
                        text = e.text,
                        contentDescription = e.contentDescription,
                        resourceId = e.resourceId,
                        editable = e.editable,
                        clickable = e.clickable,
                        hasClickableTarget = e.clickable,
                        left = e.left,
                        top = e.top,
                        right = e.right,
                        bottom = e.bottom,
                    )
                },
                truncated = matched.size > shown.size,
                totalMatches = matched.size,
                limit = PHONE_NODE_MATCH_LIMIT,
            )
        }

        override suspend fun clickNode(nodeId: String): PhoneNodeActionResult {
            clickedNodes += nodeId
            clickResult?.let { return it }
            val e = nodeAt(nodeId)
                ?: return PhoneNodeActionResult(success = false, error = PhoneNodeFailure.UNKNOWN_NODE)
            if (e.clickable) {
                return PhoneNodeActionResult(success = true, targetClassName = e.className)
            }
            // 模拟“节点自身不可点击，但最近的可点击父容器可用”：只点祖先，不按子节点坐标补点
            if (e.editable) {
                return PhoneNodeActionResult(
                    success = true,
                    resolvedViaAncestor = true,
                    targetClassName = "LinearLayout",
                )
            }
            return PhoneNodeActionResult(
                success = false,
                error = PhoneNodeFailure.NO_CLICKABLE_ANCESTOR,
                message = "Node $nodeId is not clickable and has no clickable ancestor (no_clickable_ancestor), so it cannot be clicked by " +
                    "node lookup. Do not guess coordinates; run observe and choose a clickable target.",
            )
        }

        override suspend fun setNodeText(nodeId: String, text: String): PhoneNodeActionResult {
            setNodeTextResult?.let { return it }
            val e = nodeAt(nodeId)
                ?: return PhoneNodeActionResult(success = false, error = PhoneNodeFailure.UNKNOWN_NODE)
            if (!e.editable) {
                return PhoneNodeActionResult(
                    success = false,
                    error = PhoneNodeFailure.NOT_EDITABLE,
                    message = "Node $nodeId is not an editable input field, directly or in its ancestors (not_editable), so no " +
                        "text was typed. Use find_node with by=editable or observe to locate an input field.",
                )
            }
            nodeTexts += nodeId to text
            return PhoneNodeActionResult(success = true, targetClassName = e.className)
        }

        override suspend fun globalAction(action: PhoneGlobalAction): Boolean {
            globalActions += action
            val accepted = globalActionResults[action] ?: true
            // 只有系统接受锁屏后设备才算已锁；被拒绝时保持原状
            if (accepted && action == PhoneGlobalAction.LOCK_SCREEN) locked = true
            return accepted
        }

        fun manyEditable(count: Int): List<PhoneElement> = List(count) { i ->
            element(
                index = i,
                className = "EditText",
                label = "Field $i",
                left = 0,
                top = 100 * i,
                right = 500,
                bottom = 100 * i + 80,
                editable = true,
                resourceId = "input_$i",
                text = "Field $i",
            )
        }

        fun plainLabel(label: String, resourceId: String): PhoneElement = element(
            index = 0,
            className = "TextView",
            label = label,
            left = 0,
            top = 100,
            right = 1000,
            bottom = 180,
            resourceId = resourceId,
            text = label,
        )

        private fun demoElements() = listOf(
            element(
                index = 0,
                className = "Button",
                label = "Send",
                left = 440,
                top = 1100,
                right = 640,
                bottom = 1300,
                clickable = true,
                resourceId = "btn_send",
                text = "Send",
                contentDescription = "Send message",
            ),
            element(
                index = 1,
                className = "EditText",
                label = "Message",
                left = 0,
                top = 2100,
                right = 540,
                bottom = 2220,
                editable = true,
                focused = true,
                resourceId = "input_message",
                text = "Message",
                contentDescription = "Message input",
            ),
            element(
                index = 2,
                className = "ImageView",
                label = "More options",
                left = 900,
                top = 100,
                right = 1000,
                bottom = 200,
                clickable = true,
                resourceId = "btn_more",
                text = null,
                contentDescription = "More options",
            ),
        )

        private fun nodeAt(nodeId: String): PhoneElement? {
            if (nodeId !in issuedNodes) return null
            val index = nodeId.substringAfter(':', "").toIntOrNull() ?: return null
            // 只认最新一次 find_node 的快照；旧快照的 id 视作失效
            return elements.getOrNull(index)?.takeIf { "${snapshotId}:${it.index}" == nodeId }
        }

        private fun element(
            index: Int,
            className: String,
            label: String,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            clickable: Boolean = false,
            editable: Boolean = false,
            focused: Boolean = false,
            resourceId: String? = null,
            text: String? = label,
            contentDescription: String? = null,
        ) = PhoneElement(
            index = index,
            className = className,
            label = label,
            resourceId = resourceId,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            clickable = clickable,
            editable = editable,
            scrollable = false,
            checked = null,
            focused = focused,
            text = text,
            contentDescription = contentDescription,
        )
    }
}
