package me.rerere.rikkahub.data.ai.tools.local

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.phoneuse.PhoneController
import me.rerere.rikkahub.phoneuse.PhoneElement
import me.rerere.rikkahub.phoneuse.PhoneGlobalAction
import me.rerere.rikkahub.phoneuse.PhoneKey
import me.rerere.rikkahub.phoneuse.PhoneNodeFailure
import me.rerere.rikkahub.phoneuse.PhoneNodeQuery
import me.rerere.rikkahub.phoneuse.PhoneNodeQueryBy
import me.rerere.rikkahub.phoneuse.PhoneNodeSearchResult
import me.rerere.rikkahub.phoneuse.PhoneScreen
import me.rerere.rikkahub.phoneuse.PhoneUseActionEntry
import me.rerere.rikkahub.phoneuse.PhoneUseActionLog
import me.rerere.rikkahub.phoneuse.PhoneUseManager

const val PHONE_USE_TOOL_NAME = "phone_use"

// 坐标统一用 0-1000 的网格：截图发给模型前会被缩放，像素坐标对不上
private const val GRID = 1000

// 悬浮窗收到通知后要过一帧才真正从屏幕上消失
private const val OVERLAY_HIDE_MS = 120L

// 操作之后等界面稳定再读屏幕，结果直接带回新界面，省掉模型再调一次 observe
private const val SETTLE_MS = 800L
private const val OPEN_APP_SETTLE_MS = 1500L
private const val TAP_MS = 60L
private const val LONG_PRESS_MS = 700L
private const val SWIPE_MS = 350L
private const val SCREENSHOT_MAX_SIDE = 1568
// 节点摘要/观察结果里展示的标签和描述上限；只影响展示，find_node 用服务里的原始字段精确比对
private const val LABEL_DISPLAY_CHARS = 80
private const val FIND_VALUE_LOG_CHARS = 40

// 应用刚被拉起时系统还在绑定无障碍服务，稍等一下再判定服务没在运行
private const val SERVICE_CONNECT_WAIT_MS = 2000L

/**
 * 不允许 AI 操作的应用：支付和银行类
 * 不能打开，从别的应用跳转进去后也不能读屏和操作，只能返回或回到桌面
 */
internal val PHONE_USE_BLOCKED_APPS = setOf(
    "com.eg.android.AlipayGphone", // 支付宝
    "com.unionpay", // 云闪付
    "com.tencent.mm", // 微信
    "com.paypal.android.p2pmobile", // PayPal
    "com.google.android.apps.walletnfcrel", // Google Wallet
    "com.google.android.apps.nbu.paisa.user", // Google Pay
    "com.icbc", // 工商银行
    "com.chinamworld.main", // 建设银行
    "com.android.bankabc", // 农业银行
    "com.chinamworld.bocmbci", // 中国银行
    "com.bankcomm.Bankcomm", // 交通银行
    "cmb.pb", // 招商银行
    "com.yitong.mbank.psbc", // 邮储银行
)

private val ACTIONS = listOf(
    "observe", "screenshot", "tap", "long_press", "swipe", "scroll", "type", "press", "open_app", "list_apps", "wait",
    "find_node", "click_node", "global_action",
)

// 旧 press 键里属于全局动作的四个；ENTER 是输入法动作，不算全局动作
private val PRESS_GLOBAL_KEYS = setOf("back", "home", "recents", "notifications")

/** 悬浮窗和通知里显示当前在做哪个动作；参数还在流式输出时解析不出来，返回 null */
fun phoneUseActionOf(input: String): String? = runCatching {
    Json.parseToJsonElement(input).jsonObject["action"]?.jsonPrimitive?.contentOrNull
}.getOrNull()

/**
 * 是否需要用户审批：只有全局动作需要。
 * - global_action 无条件审批（参数不合法的调用也先审批再报错，不能借参数错误绕开）；
 * - 旧 press 的 back/home/recents/notifications 也是系统全局动作，同样审批；enter 是输入法动作，不需要；
 * - find_node / click_node / type(node_id) 不扩大授权边界，不额外审批。
 */
internal fun phoneUseNeedsApproval(input: JsonElement): Boolean {
    val params = input as? JsonObject ?: return false
    return when (params.string("action")?.trim()?.lowercase()) {
        "global_action" -> true
        "press" -> params.string("key")?.trim()?.lowercase()?.let { it in PRESS_GLOBAL_KEYS } == true
        else -> false
    }
}

/**
 * [saveScreenshot] 把 JPEG 存成聊天文件并返回地址；[isSelfInForeground] 判断本应用是否在前台，单测里替换。
 * [isCheckedInSystem] 是系统无障碍设置里有没有勾选，用来区分「没开」和「开了但被系统停掉」。
 */
internal fun buildPhoneUseTool(
    ownPackageName: String,
    manager: PhoneUseManager,
    saveScreenshot: (ByteArray) -> String,
    isFloatingWindowOn: () -> Boolean,
    isCheckedInSystem: () -> Boolean,
    isSelfInForeground: suspend () -> Boolean = ::isAppInForeground,
): Tool {
    val session = PhoneUseSession(
        ownPackageName,
        manager,
        saveScreenshot,
        isFloatingWindowOn,
        isCheckedInSystem,
        isSelfInForeground,
        allowGlobalActions = true,
    )
    return Tool(
        name = PHONE_USE_TOOL_NAME,
        description = """
            Operate the user's Android phone: read the screen, tap, swipe, type and open apps.
            Workflow: open_app (or press home) first, then observe to get the on-screen elements, then act.
            Every action that changes the screen returns the new element list, so you rarely need to call observe again.
            Prefer targeting elements by their index from the latest element list; indexes are only valid for that list.
            Each element shows its resource id (#id), content description (desc "...") and editable flag when present.
            To locate a control precisely, call find_node with by = text | content_description | view_id_resource_name | editable and an exact value; it searches only the current foreground app and returns candidate summaries with node ids. Then call click_node with a node_id to click that node or its nearest clickable ancestor, or type with node_id to fill a located input field. Node ids are valid only for that screen snapshot and expire after 30 seconds; stale, changed or expired nodes return a readable error. Never fall back to guessing coordinates for a node that cannot be clicked: observe again and choose another target or ask the user.
            Coordinates are on a $GRID x $GRID grid: (0,0) is the top-left of the screen and ($GRID,$GRID) the bottom-right,
            in both the element list and screenshots.
            Use screenshot only when the element list is not enough (images, canvas, games, custom views).
            This app itself cannot be operated; leave it with open_app or press home before acting.
            Global system actions use global_action: back, home, recents, notifications, quick_settings, lock_screen, power_dialog. Every global action, including press with back/home/recents/notifications, asks the user for approval and is written to the action log; press enter is an input action. If the system rejects an action, report it honestly; never claim success.
            Payment and banking apps are blocked: you cannot open, read or operate them. If a task ends up in one,
            press back or home and tell the user to finish that step themselves.
            The lock screen and secure system screens are not bypassed: while the device is locked no action can read or operate the screen, and lock_screen only locks it. Ask the user to unlock the phone.
            Stop and ask the user before irreversible steps such as paying, sending messages or deleting data,
            unless they already told you to do exactly that.
        """.trimIndent().replace("\n", " "),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("action", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { ACTIONS.forEach { add(it) } })
                        put(
                            "description",
                            "observe: list on-screen elements. screenshot: capture the screen as an image. " +
                                "tap / long_press: on 'element' or at 'x','y'. " +
                                "swipe: drag from 'x','y' to 'to_x','to_y'. " +
                                "scroll: scroll the content in 'direction', optionally inside 'element'. " +
                                "type: replace the text of an input field ('element', 'node_id', or the focused field) with 'text'. " +
                                "press: press 'key' (back / home / recents / notifications are global actions and need approval). " +
                                "find_node: exact lookup in the current foreground app by 'by' and 'value'; returns node ids. " +
                                "click_node: click the node 'node_id' or its nearest clickable ancestor. " +
                                "open_app: launch an app by 'app' (name or package). list_apps: list installed apps. " +
                                "wait: wait 'seconds' for loading. " +
                                "global_action: system action 'global_action' (requires approval and is logged)."
                        )
                    })
                    put("element", buildJsonObject {
                        put("type", "integer")
                        put("description", "Element index from the latest element list")
                    })
                    put("by", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { PhoneNodeQueryBy.entries.forEach { add(it.wireName) } })
                        put(
                            "description",
                            "For find_node: which node field to match exactly. text / content_description / " +
                                "view_id_resource_name compare the whole value; editable matches input fields (value defaults to true).",
                        )
                    })
                    put("value", buildJsonObject {
                        put("type", "string")
                        put(
                            "description",
                            "For find_node: exact value to compare; for by=editable an optional \"true\" / \"false\" (default true)",
                        )
                    })
                    put("node_id", buildJsonObject {
                        put("type", "string")
                        put(
                            "description",
                            "For click_node / type: a node id from the latest find_node (valid only for that screen snapshot, up to 30s)",
                        )
                    })
                    put("x", buildJsonObject { put("type", "number"); put("description", "0-$GRID") })
                    put("y", buildJsonObject { put("type", "number"); put("description", "0-$GRID") })
                    put("to_x", buildJsonObject { put("type", "number"); put("description", "0-$GRID, swipe end") })
                    put("to_y", buildJsonObject { put("type", "number"); put("description", "0-$GRID, swipe end") })
                    put("direction", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { listOf("up", "down", "left", "right").forEach { add(it) } })
                        put("description", "For scroll: 'down' reveals content further down the page")
                    })
                    put("text", buildJsonObject { put("type", "string"); put("description", "Text for type") })
                    put("submit", buildJsonObject {
                        put("type", "boolean")
                        put("description", "For type: press enter afterwards (search, send)")
                    })
                    put("key", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { PhoneKey.entries.forEach { add(it.name.lowercase()) } })
                    })
                    put("global_action", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { PhoneGlobalAction.entries.forEach { add(it.wireName) } })
                        put(
                            "description",
                            "For global_action: back, home, recents, notifications, quick_settings, lock_screen or power_dialog. " +
                                "Requires user approval and is logged.",
                        )
                    })
                    put("app", buildJsonObject {
                        put("type", "string")
                        put("description", "App name or package name for open_app")
                    })
                    put("seconds", buildJsonObject { put("type", "number"); put("description", "For wait, up to 10") })
                },
                required = listOf("action"),
            )
        },
        execute = { session.execute(it.jsonObject) },
        needsApproval = { phoneUseNeedsApproval(it) },
    )
}

internal suspend fun isAppInForeground(): Boolean = withContext(Dispatchers.Main) {
    ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
}

internal class PhoneUseSession(
    private val ownPackageName: String,
    private val manager: PhoneUseManager,
    private val saveScreenshot: (ByteArray) -> String,
    private val isFloatingWindowOn: () -> Boolean,
    private val isCheckedInSystem: () -> Boolean,
    private val isSelfInForeground: suspend () -> Boolean,
    /** 远端 /phone/tool 复用本类时保持 false：新全局动作只挂在带审批的 phone_use 工具上 */
    private val allowGlobalActions: Boolean = false,
) {
    // 模型可能一次发出多个调用，手势和元素编号都依赖顺序
    private val mutex = Mutex()

    // 元素编号和坐标换算都以模型最后看到的那份为准
    private var lastScreen: PhoneScreen? = null

    private suspend fun awaitController(): PhoneController {
        check(isCheckedInSystem()) {
            "Phone Use is not enabled. Ask the user to turn on \"RikkaHub Phone Use\" in the system accessibility settings."
        }
        return withTimeoutOrNull(SERVICE_CONNECT_WAIT_MS) { manager.controller.filterNotNull().first() } ?: error(
            "\"RikkaHub Phone Use\" is on in the system accessibility settings, but the system has stopped the service " +
                "(some phones do this when the app is swiped away from recent apps) and will not restart it by itself. " +
                "Ask the user to turn it off and on again in the accessibility settings. To keep it from happening again, " +
                "they can lock RikkaHub in recent apps and allow it to auto-start."
        )
    }

    suspend fun execute(params: JsonObject): List<UIMessagePart> = mutex.withLock {
        // 开启工具时已经要求过，这里防的是之后又把悬浮窗或它的权限关掉
        check(isFloatingWindowOn()) {
            "The background floating window is turned off, so the user cannot watch or stop you. " +
                "Ask them to turn it on in Settings > Notifications (and grant the overlay permission) first."
        }
        val controller = manager.controller.value ?: awaitController()
        val action = params.string("action") ?: error("action is required")
        // 锁屏期间不读屏、不操作、不尝试解锁；只有列应用不碰屏幕
        if (action != "list_apps") ensureUnlocked(controller)
        when (action) {
            "list_apps" -> text(
                controller.listApps()
                    .filterNot { it.packageName in PHONE_USE_BLOCKED_APPS }
                    .joinToString("\n") { "${it.label} (${it.packageName})" }
            )

            "open_app" -> {
                val app = resolveApp(controller, params.string("app") ?: error("app is required"))
                check(app.packageName != ownPackageName) { "This app itself cannot be operated." }
                check(app.packageName !in PHONE_USE_BLOCKED_APPS) {
                    "${app.label} is blocked for safety. Tell the user to do this step themselves."
                }
                check(controller.openApp(app.packageName)) { "Failed to open ${app.label}" }
                delay(OPEN_APP_SETTLE_MS)
                text("Opened ${app.label}.\n" + describeCurrent(controller))
            }

            "wait" -> {
                delay(((params.number("seconds") ?: 2.0).coerceIn(0.5, 10.0) * 1000).toLong())
                text(describeCurrent(controller))
            }

            "press" -> {
                val key = params.string("key")?.let { name -> PhoneKey.entries.find { it.name.equals(name, true) } }
                    ?: error("key must be one of ${PhoneKey.entries.joinToString { it.name.lowercase() }}")
                when (key) {
                    // 回到桌面是离开本应用和被禁应用的办法
                    PhoneKey.HOME -> {}
                    // 返回也能离开被禁的应用，但本应用在前台时会落在本应用上
                    PhoneKey.BACK -> ensureNotSelf()
                    else -> ensureOperable(controller)
                }
                if (key == PhoneKey.ENTER) {
                    act(controller, "press ${key.name.lowercase()}") { controller.pressKey(key) }
                } else {
                    // 返回/主页/最近任务/通知栏也是全局动作：审批由 needsApproval 拦截，这里每次落日志
                    runGlobalAction(
                        controller = controller,
                        logName = key.name.lowercase(),
                        displayName = "press ${key.name.lowercase()}",
                        isLockScreen = false,
                    ) { controller.pressKey(key) }
                }
            }

            "observe" -> {
                ensureOperable(controller)
                text(describeCurrent(controller))
            }

            "screenshot" -> {
                ensureOperable(controller)
                val screen = capture(controller)
                val bytes = hidingOverlays { controller.screenshot(SCREENSHOT_MAX_SIDE) }
                listOf(
                    UIMessagePart.Image(url = saveScreenshot(bytes)),
                    UIMessagePart.Text(
                        "Screenshot of ${screen.appName()}. Locate points on a $GRID x $GRID grid: " +
                            "x = horizontal position / image width * $GRID, y = vertical position / image height * $GRID."
                    ),
                )
            }

            "tap", "long_press" -> {
                ensureOperable(controller)
                val (x, y) = targetPoint(controller, params)
                val duration = if (action == "tap") TAP_MS else LONG_PRESS_MS
                act(controller, action) { controller.gesture(x, y, x, y, duration) }
            }

            "swipe" -> {
                ensureOperable(controller)
                val screen = lastScreen ?: capture(controller)
                val (fromX, fromY) = targetPoint(controller, params)
                val toX = screen.gridToX(params.number("to_x") ?: error("to_x is required"))
                val toY = screen.gridToY(params.number("to_y") ?: error("to_y is required"))
                act(controller, action) { controller.gesture(fromX, fromY, toX, toY, SWIPE_MS) }
            }

            "scroll" -> {
                ensureOperable(controller)
                val screen = lastScreen ?: capture(controller)
                val area = params.int("element")?.let { screen.element(it) }
                val left = area?.left ?: 0
                val top = area?.top ?: 0
                val width = area?.let { it.right - it.left } ?: screen.width
                val height = area?.let { it.bottom - it.top } ?: screen.height
                val centerX = left + width / 2f
                val centerY = top + height / 2f
                // 手指移动方向和内容滚动方向相反；只滑中间一段，避开屏幕边缘的系统手势
                val dx = width * 0.3f
                val dy = height * 0.3f
                val (fromX, fromY, toX, toY) = when (params.string("direction") ?: "down") {
                    "down" -> listOf(centerX, centerY + dy, centerX, centerY - dy)
                    "up" -> listOf(centerX, centerY - dy, centerX, centerY + dy)
                    "right" -> listOf(centerX + dx, centerY, centerX - dx, centerY)
                    "left" -> listOf(centerX - dx, centerY, centerX + dx, centerY)
                    else -> error("direction must be one of up, down, left, right")
                }
                act(controller, action) { controller.gesture(fromX, fromY, toX, toY, SWIPE_MS) }
            }

            "type" -> {
                ensureOperable(controller)
                val input = params.string("text") ?: error("text is required")
                val nodeId = params.string("node_id")?.takeIf { it.isNotBlank() }
                if (nodeId != null) {
                    typeIntoNode(controller, nodeId, input, submit = params.boolean("submit") == true)
                } else {
                    val element = params.int("element")?.also { (lastScreen ?: capture(controller)).element(it) }
                    act(controller, action) {
                        controller.setText(element, input) &&
                            (params.boolean("submit") != true || controller.pressKey(PhoneKey.ENTER))
                    }
                }
            }

            "find_node" -> {
                ensureOperable(controller)
                val (by, value) = nodeSelector(params)
                findNode(controller, by, value)
            }

            "click_node" -> {
                ensureOperable(controller)
                val nodeId = params.string("node_id")?.takeIf { it.isNotBlank() } ?: error(
                    "node_id is required for click_node. Call find_node first and pass one of the node ids from its result.",
                )
                clickNode(controller, nodeId)
            }

            "global_action" -> {
                check(allowGlobalActions) {
                    "global_action is only available through the phone_use tool, where every call asks the user for approval."
                }
                val raw = params.string("global_action") ?: params.string("key")
                val globalAction = PhoneGlobalAction.from(raw) ?: error(
                    "global_action is required and must be one of " +
                        PhoneGlobalAction.entries.joinToString { it.wireName },
                )
                // 与旧 press 相同的边界：home 是离开本应用/被禁应用的逃生口；back 在本应用前台时会落在本应用上；
                // 其余系统面板不改动本应用内容（审批已是门槛），只要求当前不在被禁应用里
                when (globalAction) {
                    PhoneGlobalAction.HOME -> {}
                    PhoneGlobalAction.BACK -> ensureNotSelf()
                    else -> controller.visiblePackages().blocked()?.let { error(blockedMessage(it)) }
                }
                runGlobalAction(
                    controller = controller,
                    logName = globalAction.wireName,
                    displayName = "global_action ${globalAction.wireName}",
                    isLockScreen = globalAction == PhoneGlobalAction.LOCK_SCREEN,
                ) { controller.globalAction(globalAction) }
            }

            else -> error("unknown action: $action, must be one of $ACTIONS")
        }
    }

    /** 执行一个会改变界面的动作，返回执行后的新界面 */
    private suspend fun act(
        controller: PhoneController,
        name: String,
        block: suspend () -> Boolean,
    ): List<UIMessagePart> {
        val done = hidingOverlays { block() }
        if (!done) {
            return text("$name failed: the system rejected it. Observe the screen and try another way.")
        }
        delay(SETTLE_MS)
        return text("$name done.\n" + describeCurrent(controller))
    }

    /** 解析 find_node 的 by/value：文字/描述/资源 ID 必须给非空 value（精确整串比对）；editable 的 value 可省略（默认 true） */
    private fun nodeSelector(params: JsonObject): Pair<PhoneNodeQueryBy, String> {
        val choices = PhoneNodeQueryBy.entries.joinToString { it.wireName }
        val by = PhoneNodeQueryBy.from(params.string("by")) ?: error("by is required and must be one of $choices")
        if (by == PhoneNodeQueryBy.EDITABLE) {
            val value = when (val raw = params.string("value")?.trim()?.lowercase()) {
                null, "" -> "true"
                "true", "false" -> raw
                else -> error("value for by=editable must be true or false (or omit it to match editable fields)")
            }
            return by to value
        }
        val value = params.string("value") ?: error("value is required for find_node by=${by.wireName}")
        check(value.isNotEmpty()) { "value must not be empty for find_node by=${by.wireName}" }
        return by to value
    }

    private suspend fun findNode(
        controller: PhoneController,
        by: PhoneNodeQueryBy,
        value: String,
    ): List<UIMessagePart> {
        val result = controller.findNodes(PhoneNodeQuery(by, value))
        PhoneUseActionLog.record(
            PhoneUseActionEntry(
                kind = "find_node",
                target = "${by.wireName}=\"${value.take(FIND_VALUE_LOG_CHARS)}\"",
                success = true,
                reason = when {
                    result.truncated -> "truncated"
                    result.matches.isEmpty() -> "no_matches"
                    else -> null
                },
            ),
        )
        return text(describeNodeSearch(result, by, value))
    }

    private suspend fun clickNode(controller: PhoneController, nodeId: String): List<UIMessagePart> {
        // 只走节点的 ACTION_CLICK（或最近可点击祖先），没有坐标兜底；点击前让悬浮窗让位
        val result = hidingOverlays { controller.clickNode(nodeId) }
        PhoneUseActionLog.record(
            PhoneUseActionEntry(kind = "click_node", target = nodeId, success = result.success, reason = result.error?.code),
        )
        if (!result.success) {
            val readable = result.message
                ?: "click_node failed for node $nodeId (${result.error?.code ?: "unknown"}). Run find_node again and pick a current node."
            return if (result.error == PhoneNodeFailure.REJECTED_BY_OS) {
                text("click_node failed: $readable")
            } else {
                error(readable)
            }
        }
        delay(SETTLE_MS)
        val via = if (result.resolvedViaAncestor) " via its nearest clickable ancestor" else ""
        return text(
            "click_node done on ${result.targetClassName ?: "node"} $nodeId$via.\n" + describeCurrent(controller),
        )
    }

    private suspend fun typeIntoNode(
        controller: PhoneController,
        nodeId: String,
        input: String,
        submit: Boolean,
    ): List<UIMessagePart> {
        // 只对查到的可编辑节点执行 ACTION_SET_TEXT，不向输入框中心模拟点击
        val result = hidingOverlays { controller.setNodeText(nodeId, input) }
        PhoneUseActionLog.record(
            PhoneUseActionEntry(kind = "type_node", target = nodeId, success = result.success, reason = result.error?.code),
        )
        if (!result.success) {
            val readable = result.message
                ?: "type into node $nodeId failed (${result.error?.code ?: "unknown"}). Run find_node again and pick a current editable field."
            return if (result.error == PhoneNodeFailure.REJECTED_BY_OS) {
                text("type failed: $readable")
            } else {
                error(readable)
            }
        }
        if (submit && !hidingOverlays { controller.pressKey(PhoneKey.ENTER) }) {
            return text(
                "type put the text into node $nodeId, but pressing enter failed: the system rejected it. " +
                    "The text is in the field; tap the search or send button instead.",
            )
        }
        delay(SETTLE_MS)
        return text("type done on node $nodeId.\n" + describeCurrent(controller))
    }

    /**
     * 执行一个系统全局动作并写动作日志：只有系统返回 true 才报 done；false 如实报 rejected_by_os。
     * 锁屏成功时不读锁屏界面，后续动作由锁屏守卫拒绝。
     */
    private suspend fun runGlobalAction(
        controller: PhoneController,
        logName: String,
        displayName: String,
        isLockScreen: Boolean,
        block: suspend () -> Boolean,
    ): List<UIMessagePart> {
        val done = hidingOverlays { block() }
        PhoneUseActionLog.record(
            PhoneUseActionEntry(
                kind = "global_action",
                target = logName,
                success = done,
                reason = if (done) null else "rejected_by_os",
            ),
        )
        if (!done) {
            return text(
                "$displayName failed: the system rejected it (rejected_by_os). Nothing was performed; " +
                    "observe the screen and try another way.",
            )
        }
        if (isLockScreen) {
            return text(
                "$displayName done. The screen is now locked; Phone Use will not bypass or operate the lock screen. " +
                    "Ask the user to unlock the phone before further actions.",
            )
        }
        delay(SETTLE_MS)
        return text("$displayName done.\n" + describeCurrent(controller))
    }

    private suspend fun <T> hidingOverlays(block: suspend () -> T): T {
        manager.setActing(true)
        try {
            delay(OVERLAY_HIDE_MS)
            return block()
        } finally {
            manager.setActing(false)
        }
    }

    private suspend fun capture(controller: PhoneController): PhoneScreen =
        controller.captureScreen().also { lastScreen = it }

    // 本应用在前台时不操作：模型不能替用户点自己的工具审批，也不该改动应用设置
    private suspend fun ensureNotSelf() {
        check(!isSelfInForeground()) {
            "This app is in the foreground and cannot be operated. Use open_app or press home first."
        }
    }

    private fun lockedMessage() =
        "The device is locked. Phone Use cannot read or operate the lock screen and will not bypass it. " +
            "Ask the user to unlock the phone first."

    // 锁屏（含安全锁屏）期间不提供任何读屏、点击、输入或全局动作；先由用户自己解锁
    private fun ensureUnlocked(controller: PhoneController) {
        check(!controller.isDeviceLocked()) { lockedMessage() }
    }

    // 每次操作前都看一眼屏幕上有谁：被禁的应用可能是从别的应用跳转进来的（比如购物应用拉起支付）。
    // 要看所有可见窗口：分屏或下拉通知栏时最上层是别的应用，被禁应用的界面照样会被读到、点到、截进图里
    private suspend fun ensureOperable(controller: PhoneController) {
        ensureNotSelf()
        controller.visiblePackages().blocked()?.let { error(blockedMessage(it)) }
    }

    /** 读取并描述当前界面；到了被禁的应用里不把界面内容交给模型 */
    private suspend fun describeCurrent(controller: PhoneController): String {
        if (controller.isDeviceLocked()) return lockedMessage()
        val screen = capture(controller)
        return screen.packages.blocked()?.let(::blockedMessage) ?: describe(screen)
    }

    private fun Set<String>.blocked(): String? = firstOrNull { it in PHONE_USE_BLOCKED_APPS }

    private fun blockedMessage(packageName: String) =
        "$packageName is now on screen and is blocked for safety: you cannot read or operate anything " +
            "while it is visible. Press back or home, and tell the user to finish this step themselves."

    private suspend fun targetPoint(controller: PhoneController, params: JsonObject): Pair<Float, Float> {
        val screen = lastScreen ?: capture(controller)
        params.int("element")?.let { index ->
            val element = screen.element(index)
            return (element.left + element.right) / 2f to (element.top + element.bottom) / 2f
        }
        val x = params.number("x") ?: error("element or x,y is required")
        val y = params.number("y") ?: error("element or x,y is required")
        return screen.gridToX(x) to screen.gridToY(y)
    }

    private fun resolveApp(controller: PhoneController, query: String) = controller.listApps().let { apps ->
        apps.find { it.packageName == query }
            ?: apps.find { it.label.equals(query, ignoreCase = true) }
            ?: apps.find { it.label.contains(query, ignoreCase = true) }
            ?: error("App not found: $query. Use list_apps to see installed apps.")
    }
}

private fun text(text: String) = listOf(UIMessagePart.Text(text))

private fun PhoneScreen.element(index: Int): PhoneElement =
    elements.getOrNull(index) ?: error("Element $index is not in the latest element list. Observe the screen again.")

private fun PhoneScreen.gridToX(value: Double) = (value.coerceIn(0.0, GRID.toDouble()) / GRID * width).toFloat()

private fun PhoneScreen.gridToY(value: Double) = (value.coerceIn(0.0, GRID.toDouble()) / GRID * height).toFloat()

private fun PhoneScreen.appName() = when {
    packageName == null -> "unknown app"
    appLabel != null -> "$appLabel ($packageName)"
    else -> packageName
}

internal fun describe(screen: PhoneScreen): String = buildString {
    appendLine("App: ${screen.appName()}")
    if (screen.keyboardVisible) appendLine("Keyboard: visible")
    if (screen.elements.isEmpty()) {
        append("No elements found. The screen may still be loading (wait), or needs a screenshot.")
        return@buildString
    }
    appendLine("Elements as [index] type \"label\" #resource-id desc \"content description\" flags @(x,y):")
    screen.elements.forEach { element ->
        append("[${element.index}] ${element.className}")
        if (element.label.isNotEmpty()) append(" \"${element.label}\"")
        // 资源 ID 始终保留（不只无文字时）：它是 find_node by=view_id_resource_name 的定位依据
        element.resourceId?.let { append(" #$it") }
        val description = element.contentDescription?.let { nodeLabel(it) }?.takeIf { it.isNotEmpty() }
        // 控件描述可能是按钮的无障碍说明，label 取不到时仍要展示；与 label 相同时不重复
        if (description != null && description != element.label) append(" desc \"$description\"")
        if (element.clickable) append(" clickable")
        if (element.editable) append(" editable")
        if (element.scrollable) append(" scrollable")
        element.checked?.let { append(if (it) " checked" else " unchecked") }
        if (element.focused) append(" focused")
        val x = (element.left + element.right) / 2 * GRID / screen.width.coerceAtLeast(1)
        val y = (element.top + element.bottom) / 2 * GRID / screen.height.coerceAtLeast(1)
        appendLine(" @($x,$y)")
    }
    append("Indexes are only valid for this element list; observe again after the screen changes.")
    if (screen.truncated) {
        append("\nMore elements were omitted; scroll or take a screenshot to see the rest.")
    }
}.trimEnd()

/**
 * find_node 的结果摘要：只含当前前台应用内的精确命中；node id 属于本次快照，30 秒或界面变化后失效。
 * bounds 是原屏幕像素（left,top,right,bottom），仅供判断位置，点击仍只能用 node_id。
 */
internal fun describeNodeSearch(
    result: PhoneNodeSearchResult,
    by: PhoneNodeQueryBy,
    value: String,
): String = buildString {
    val app = result.appLabel?.let { "$it (${result.packageName})" } ?: result.packageName
    appendLine("find_node by=${by.wireName} value=\"${nodeLabel(value, 80)}\" in $app")
    if (result.matches.isEmpty()) {
        append(
            "No visible nodes in the current foreground app matched exactly. This search only covers the " +
                "current foreground screen and does not search other apps. Use observe to see labels and " +
                "resource ids, or check that value is the complete exact text.",
        )
        return@buildString
    }
    appendLine(
        "Found ${result.totalMatches} matching node(s); showing ${result.matches.size}. Node ids are valid " +
            "only for this screen snapshot and for 30s: pass one to click_node, or to type with node_id on " +
            "an editable node.",
    )
    result.matches.forEach { node ->
        append("[node \"${node.nodeId}\"] ${node.className}")
        val textLabel = node.text?.let { nodeLabel(it) }?.takeIf { it.isNotEmpty() }
        val description = node.contentDescription?.let { nodeLabel(it) }?.takeIf { it.isNotEmpty() }
        val label = textLabel ?: description
        if (label != null) append(" \"$label\"")
        // 节点不展示 text 与 label 重复的字段；资源 ID 始终保留，作为下一轮精确定位依据
        node.resourceId?.let { append(" #$it") }
        if (description != null && description != label) append(" desc \"$description\"")
        if (node.editable) append(" editable")
        if (node.clickable) append(" clickable")
        val clickTarget = when {
            node.clickable -> "self"
            node.hasClickableTarget -> "ancestor"
            else -> "none"
        }
        append(" click_target=$clickTarget")
        append(" bounds=(${node.left},${node.top},${node.right},${node.bottom})")
        appendLine()
    }
    if (result.truncated) {
        append(
            "truncated=true: ${result.totalMatches - result.matches.size} more match(es) were omitted " +
                "(limit ${result.limit} per find_node). Refine the query or scroll, then find again.",
        )
    }
}.trimEnd()

// 节点文字/描述可能带换行或超长；摘要压成单行并截断，避免撑爆工具输出
private fun nodeLabel(value: String, max: Int = LABEL_DISPLAY_CHARS): String {
    val flat = value.replace(Regex("\\s+"), " ").trim()
    return if (flat.length > max) flat.take(max) + "…" else flat
}

// 模型有时把数字写成字符串，按内容解析
private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.number(key: String) = string(key)?.toDoubleOrNull()

private fun JsonObject.int(key: String) = number(key)?.toInt()

private fun JsonObject.boolean(key: String) = string(key)?.toBooleanStrictOrNull()
