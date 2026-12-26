package me.rerere.rikkahub.phoneuse

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG = "PhoneUseService"
private const val MAX_ELEMENTS = 150
private const val MAX_LABEL_CHARS = 80
private const val ACTION_LOG_FILE = "phoneuse-actions.log"
private const val ACTION_LOG_MAX_LINES = 200
private val ACTION_LOG_FILE_LOCK = Any()

// 没有自己文字的可点击容器，用里面的前几段文字当名字
private const val MAX_LABEL_PARTS = 3
private const val SCREENSHOT_RETRY_DELAY_MS = 1000L
private const val JPEG_QUALITY = 80

private data class NodeSnapshotEntry(val node: AccessibilityNodeInfo)

private data class NodeSnapshot(
    val id: Long,
    val createdAtMs: Long,
    val packageName: String,
    val entries: List<NodeSnapshotEntry>,
)

private sealed class SnapshotLookup {
    data class Found(val node: AccessibilityNodeInfo) : SnapshotLookup()
    data class Failed(val failure: PhoneNodeFailure, val message: String) : SnapshotLookup()
}

/**
 * Phone Use 的执行端：用户在系统无障碍设置里开启后，把自己登记到 [PhoneUseManager]。
 * 不监听无障碍事件，只在工具调用时读取窗口、派发手势。
 */
class PhoneUseAccessibilityService : AccessibilityService(), PhoneController {
    private val manager: PhoneUseManager by inject()
    private val indicator by lazy { GestureIndicator(this) }

    // 和最近一次 captureScreen 返回的元素一一对应，setText 靠它找到节点
    @Volatile
    private var nodes: List<AccessibilityNodeInfo> = emptyList()

    // find_node 最近一次命中的节点快照；click_node/type(node_id) 只在这份快照内解析 node_id
    @Volatile
    private var nodeSnapshot: NodeSnapshot? = null
    private val snapshotIds = AtomicLong(0L)

    override fun onServiceConnected() {
        Log.i(TAG, "onServiceConnected")
        installActionLogFile()
        manager.attach(this)
        me.rerere.rikkahub.data.applock.AppLockGuard.attach(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        manager.detach(this)
        PhoneUseActionLog.installFileSink(null)
        me.rerere.rikkahub.data.applock.AppLockGuard.detach()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        manager.detach(this)
        PhoneUseActionLog.installFileSink(null)
        indicator.dismiss()
        super.onDestroy()
    }

    /** 动作日志写到应用私有目录，只保留最近 200 条；文件 I/O 失败不影响动作结果 */
    private fun installActionLogFile() {
        val file = File(applicationContext.filesDir, ACTION_LOG_FILE)
        PhoneUseActionLog.installFileSink { entry ->
            synchronized(ACTION_LOG_FILE_LOCK) {
                val previous = if (file.exists()) file.readLines() else emptyList()
                val lines = (previous + PhoneUseActionLog.format(entry)).takeLast(ACTION_LOG_MAX_LINES)
                file.writeText(lines.joinToString("\n") + "\n")
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 应用锁：只关心窗口切换，拿到前台包名就交给拦截器判断
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            me.rerere.rikkahub.data.applock.AppLockLog.d(this, "窗口切到 " + pkg)
            me.rerere.rikkahub.data.applock.AppLockGuard.onForeground(this, pkg)
        }
    }

    override fun onInterrupt() {}

    // ---- 读取屏幕 ----

    override fun visiblePackages(): Set<String> = targetRoots().packages()

    private fun List<AccessibilityNodeInfo>.packages(): Set<String> =
        mapNotNullTo(mutableSetOf()) { it.packageName?.toString() }

    override suspend fun captureScreen(): PhoneScreen = withContext(Dispatchers.Default) {
        val size = screenSize()
        val screenBounds = Rect(0, 0, size.x, size.y)
        val roots = targetRoots()
        val elements = mutableListOf<PhoneElement>()
        val collected = mutableListOf<AccessibilityNodeInfo>()
        var truncated = false

        fun visit(node: AccessibilityNodeInfo, absorbed: Boolean) {
            if (elements.size >= MAX_ELEMENTS) {
                truncated = true
                return
            }
            var childrenAbsorbed = absorbed
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val interactive = node.isClickable || node.isLongClickable || node.isEditable ||
                    node.isScrollable || node.isCheckable
                var label = node.ownLabel()
                if (label.isEmpty() && node.isClickable) {
                    label = node.descendantLabels().joinToString(" ")
                    // 文字已经算进这个容器了，子节点里的纯文字不再单独列一遍
                    childrenAbsorbed = label.isNotEmpty()
                }
                val listed = interactive || (label.isNotEmpty() && !absorbed)
                if (listed && bounds.intersect(screenBounds)) {
                    elements += PhoneElement(
                        index = elements.size,
                        className = node.className?.toString()?.substringAfterLast('.') ?: "View",
                        label = label.clean(),
                        text = node.text?.toString()?.takeIf { it.isNotBlank() },
                        contentDescription = node.contentDescription?.toString()?.takeIf { it.isNotBlank() },
                        // 形如 com.example:id/btn_send，只留名字
                        resourceId = node.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() },
                        left = bounds.left,
                        top = bounds.top,
                        right = bounds.right,
                        bottom = bounds.bottom,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        checked = if (node.isCheckable) node.isChecked else null,
                        focused = node.isEditable && node.isFocused,
                    )
                    collected += node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { visit(it, childrenAbsorbed) }
            }
        }
        roots.forEach { visit(it, absorbed = false) }
        nodes = collected

        val topPackage = roots.firstOrNull()?.packageName?.toString()
        PhoneScreen(
            packageName = topPackage,
            appLabel = topPackage?.let(::appLabel),
            packages = roots.packages(),
            width = size.x,
            height = size.y,
            keyboardVisible = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD },
            elements = elements,
            truncated = truncated,
        )
    }

    /**
     * 要读取的窗口根节点，最上层的在前。只看应用窗口和拿着焦点的系统窗口（比如下拉的通知栏），
     * 状态栏、导航栏、输入法的按键不列出来；本应用自己的窗口（悬浮窗）也跳过。
     */
    private fun targetRoots(): List<AccessibilityNodeInfo> {
        val roots = windows
            .filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                    (it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.isFocused)
            }
            .mapNotNull { it.root }
        // 个别系统拿不到窗口列表，退回当前活动窗口
        return roots.ifEmpty { listOfNotNull(rootInActiveWindow) }.filter { it.packageName != packageName }
    }

    private fun AccessibilityNodeInfo.ownLabel(): String =
        text?.toString()?.takeIf { it.isNotBlank() }
            ?: contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: hintText?.toString()?.takeIf { it.isNotBlank() }
            ?: ""

    private fun AccessibilityNodeInfo.descendantLabels(): List<String> {
        val labels = mutableListOf<String>()
        fun collect(node: AccessibilityNodeInfo) {
            for (i in 0 until node.childCount) {
                if (labels.size >= MAX_LABEL_PARTS) return
                val child = node.getChild(i) ?: continue
                // 可点击的子节点自己会单独列出
                if (child.isClickable) continue
                child.ownLabel().takeIf { it.isNotEmpty() }?.let(labels::add)
                collect(child)
            }
        }
        collect(this)
        return labels
    }

    private fun String.clean() = replace('\n', ' ').trim().let {
        if (it.length > MAX_LABEL_CHARS) it.take(MAX_LABEL_CHARS) + "…" else it
    }

    private fun screenSize(): Point {
        val windowManager = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            return Point(bounds.width(), bounds.height())
        }
        @Suppress("DEPRECATION")
        return Point().also { windowManager.defaultDisplay.getRealSize(it) }
    }

    private fun appLabel(packageName: String): String? = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()

    // ---- 截图 ----

    override suspend fun screenshot(maxSide: Int): ByteArray {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { "Screenshots need Android 11 or later." }
        val bitmap = try {
            takeScreenshot()
        } catch (e: ScreenshotIntervalException) {
            // 系统限制了两次截图的最小间隔
            delay(SCREENSHOT_RETRY_DELAY_MS)
            takeScreenshot()
        }
        // 一张全屏位图十几 MB，连续截图时等 GC 回收来不及，用完立刻释放
        return try {
            withContext(Dispatchers.Default) {
                val ratio = maxSide.toFloat() / maxOf(bitmap.width, bitmap.height)
                val scaled = if (ratio < 1f) {
                    bitmap.scale((bitmap.width * ratio).toInt(), (bitmap.height * ratio).toInt())
                } else {
                    bitmap
                }
                try {
                    ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
                        .toByteArray()
                } finally {
                    if (scaled !== bitmap) scaled.recycle()
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private class ScreenshotIntervalException : IllegalStateException("Screenshot requested too frequently.")

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun takeScreenshot(): Bitmap = suspendCancellableCoroutine { continuation ->
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    // 硬件位图不能缩放和压缩，转成普通位图；硬件位图自己还引用着屏幕缓冲区，拷完就释放
                    val bitmap = screenshot.hardwareBuffer.use { buffer ->
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        try {
                            hardware?.copy(Bitmap.Config.ARGB_8888, false)
                        } finally {
                            hardware?.recycle()
                        }
                    }
                    if (bitmap != null) {
                        continuation.resume(bitmap)
                    } else {
                        continuation.resumeWithException(IllegalStateException("Screenshot failed."))
                    }
                }

                override fun onFailure(errorCode: Int) {
                    continuation.resumeWithException(
                        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                            ScreenshotIntervalException()
                        } else {
                            IllegalStateException("Screenshot failed (code $errorCode).")
                        }
                    )
                }
            },
        )
    }

    // ---- 操作 ----

    override suspend fun gesture(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long): Boolean {
        // 坐标不能为负；点击也补一段到原地的线，保证路径不为空
        val path = Path().apply {
            moveTo(fromX.coerceAtLeast(0f), fromY.coerceAtLeast(0f))
            lineTo(toX.coerceAtLeast(0f), toY.coerceAtLeast(0f))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        // 效果和手势同时开始；覆盖层不接收触摸，不会挡住手势
        withContext(Dispatchers.Main) { indicator.show(fromX, fromY, toX, toY, durationMs) }
        return suspendCancellableCoroutine { continuation ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                },
                null,
            )
            if (!dispatched && continuation.isActive) continuation.resume(false)
        }
    }

    override suspend fun setText(elementIndex: Int?, text: String): Boolean = withContext(Dispatchers.Default) {
        val target = if (elementIndex != null) nodes.getOrNull(elementIndex) else focusedInput()
        // 模型可能选中了输入框外面的容器
        val input = target?.let { if (it.isEditable) it else it.firstEditableDescendant() }
            ?: return@withContext false
        // 拿到输入焦点，之后按回车才会落在这个输入框上
        input.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        input.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) },
        )
    }

    private fun focusedInput(): AccessibilityNodeInfo? =
        targetRoots().firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }

    private fun AccessibilityNodeInfo.firstEditableDescendant(): AccessibilityNodeInfo? {
        for (i in 0 until childCount) {
            val child = getChild(i) ?: continue
            if (child.isEditable) return child
            child.firstEditableDescendant()?.let { return it }
        }
        return null
    }

    override suspend fun pressKey(key: PhoneKey): Boolean = when (key) {
        PhoneKey.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
        PhoneKey.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
        PhoneKey.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        PhoneKey.NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        PhoneKey.ENTER -> withContext(Dispatchers.Default) {
            check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                "Enter needs Android 11 or later. Tap the search or send button on screen instead."
            }
            focusedInput()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) == true
        }
    }

    override fun isDeviceLocked(): Boolean =
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    // ---- 节点查找、点击与输入 ----

    /**
     * 只取最上层应用（当前前台）自己的窗口根节点：分屏另一侧、通知栏/状态栏、输入法、
     * 本应用悬浮窗都不参与，find_node 因此不会跨应用翻找节点。
     */
    private fun foregroundRoots(): List<AccessibilityNodeInfo> {
        val roots = targetRoots()
        val foreground = roots.firstOrNull()?.packageName?.toString() ?: return emptyList()
        return roots.filter { it.packageName?.toString() == foreground }
    }

    private fun walkNodes(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Unit) {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            visit(node)
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.addLast(it) }
            }
        }
    }

    /** 节点自己或父链上最近的可点击祖先；都没有时返回 null，调用方必须报错而不是按坐标盲点 */
    private fun nearestClickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) return current
            current = current.parent
        }
        return null
    }

    private fun AccessibilityNodeInfo.matchesQuery(query: PhoneNodeQuery, editableWanted: Boolean): Boolean =
        when (query.by) {
            PhoneNodeQueryBy.TEXT -> text?.toString() == query.value
            PhoneNodeQueryBy.CONTENT_DESCRIPTION -> contentDescription?.toString() == query.value
            PhoneNodeQueryBy.VIEW_ID_RESOURCE_NAME -> viewIdResourceName?.let { id ->
                id == query.value || id.substringAfterLast('/') == query.value
            } == true
            PhoneNodeQueryBy.EDITABLE -> isEditable == editableWanted
        }

    override suspend fun findNodes(query: PhoneNodeQuery): PhoneNodeSearchResult = withContext(Dispatchers.Default) {
        val roots = foregroundRoots()
        val pkg = roots.firstOrNull()?.packageName?.toString()
        val editableWanted = query.value != "false"
        val found = mutableListOf<AccessibilityNodeInfo>()
        var total = 0
        roots.forEach { root ->
            walkNodes(root) { node ->
                if (node.isVisibleToUser && node.matchesQuery(query, editableWanted)) {
                    total++
                    if (found.size < PHONE_NODE_MATCH_LIMIT) found.add(node)
                }
            }
        }
        // 每次 find_node 都替换旧快照（空结果也清掉旧节点），旧 node_id 随即失效
        val snapshot = if (pkg != null && found.isNotEmpty()) {
            NodeSnapshot(
                id = snapshotIds.incrementAndGet(),
                createdAtMs = SystemClock.elapsedRealtime(),
                packageName = pkg,
                entries = found.map(::NodeSnapshotEntry),
            )
        } else {
            null
        }
        nodeSnapshot = snapshot
        val matches = snapshot?.let { snap ->
            found.mapIndexed { index, node ->
                val bounds = Rect().also(node::getBoundsInScreen)
                PhoneNodeMatch(
                    nodeId = "${snap.id}:$index",
                    className = node.className?.toString()?.substringAfterLast('.') ?: "View",
                    text = node.text?.toString()?.takeIf { it.isNotBlank() },
                    contentDescription = node.contentDescription?.toString()?.takeIf { it.isNotBlank() },
                    resourceId = node.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() },
                    editable = node.isEditable,
                    clickable = node.isClickable,
                    hasClickableTarget = nearestClickable(node) != null,
                    left = bounds.left,
                    top = bounds.top,
                    right = bounds.right,
                    bottom = bounds.bottom,
                )
            }
        }.orEmpty()
        PhoneNodeSearchResult(
            packageName = pkg,
            appLabel = pkg?.let(::appLabel),
            matches = matches,
            truncated = total > found.size,
            totalMatches = total,
            limit = PHONE_NODE_MATCH_LIMIT,
        )
    }

    /**
     * 校验 node_id 对应的快照：过期（30s）、换了前台应用、节点被移出界面都返回可读失败，
     * 并让旧快照失效；不会退回到按坐标点击。
     */
    private fun resolveSnapshotNode(nodeId: String): SnapshotLookup {
        val snapshot = nodeSnapshot ?: return SnapshotLookup.Failed(
            PhoneNodeFailure.NO_SNAPSHOT,
            "No node snapshot is available (no_snapshot). Run find_node first and pass one of the node ids from its result.",
        )
        val ageMs = SystemClock.elapsedRealtime() - snapshot.createdAtMs
        if (ageMs > PHONE_NODE_SNAPSHOT_TTL_MS) {
            nodeSnapshot = null
            return SnapshotLookup.Failed(
                PhoneNodeFailure.SNAPSHOT_EXPIRED,
                "The find_node result expired after ${PHONE_NODE_SNAPSHOT_TTL_MS / 1000}s (snapshot_expired). Run find_node again and use a new node id.",
            )
        }
        val prefix = "${snapshot.id}:"
        val suffix = nodeId.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
        // 只接受 find_node 原样返回的规范 id（如 "3:12"），不接受 "3:012" 这类别名
        val index = suffix?.toIntOrNull()?.takeIf { it >= 0 && it.toString() == suffix }
        val node = index?.let { snapshot.entries.getOrNull(it)?.node } ?: return SnapshotLookup.Failed(
            PhoneNodeFailure.UNKNOWN_NODE,
            "Node $nodeId is not in the latest find_node result (unknown_node). Run find_node again and use a node id it returns.",
        )
        val currentPackage = foregroundRoots().firstOrNull()?.packageName?.toString()
        if (currentPackage != snapshot.packageName) {
            nodeSnapshot = null
            return SnapshotLookup.Failed(
                PhoneNodeFailure.SCREEN_CHANGED,
                "The foreground app is now ${currentPackage ?: "unknown"} (find_node ran on ${snapshot.packageName}), so node $nodeId is no longer valid (screen_changed). Run find_node again on the current screen.",
            )
        }
        if (!node.refresh() || !node.isVisibleToUser) {
            nodeSnapshot = null
            return SnapshotLookup.Failed(
                PhoneNodeFailure.NODE_STALE,
                "Node $nodeId is no longer on screen (node_stale). Run find_node again and pick a current node.",
            )
        }
        return SnapshotLookup.Found(node)
    }

    override suspend fun clickNode(nodeId: String): PhoneNodeActionResult = withContext(Dispatchers.Default) {
        val node = when (val lookup = resolveSnapshotNode(nodeId)) {
            is SnapshotLookup.Failed -> return@withContext PhoneNodeActionResult(
                success = false,
                error = lookup.failure,
                message = lookup.message,
            )
            is SnapshotLookup.Found -> lookup.node
        }
        val target = nearestClickable(node) ?: return@withContext PhoneNodeActionResult(
            success = false,
            error = PhoneNodeFailure.NO_CLICKABLE_ANCESTOR,
            message = "Node $nodeId is not clickable and has no clickable ancestor (no_clickable_ancestor), so it cannot be clicked by node lookup. Do not guess coordinates; run observe and choose a clickable target.",
        )
        if (target !== node && (!target.refresh() || !target.isVisibleToUser)) {
            nodeSnapshot = null
            return@withContext PhoneNodeActionResult(
                success = false,
                error = PhoneNodeFailure.NODE_STALE,
                message = "The clickable ancestor of node $nodeId is no longer on screen (node_stale). Run find_node again and pick a current node.",
            )
        }
        val clicked = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (!clicked) {
            return@withContext PhoneNodeActionResult(
                success = false,
                error = PhoneNodeFailure.REJECTED_BY_OS,
                message = "The system rejected the click on node $nodeId (rejected_by_os). The control may be disabled or the screen changed; observe the screen and try another way.",
            )
        }
        // 点击可能改变界面，之后的 node_id 不再可信，必须重新 find_node
        nodeSnapshot = null
        PhoneNodeActionResult(
            success = true,
            resolvedViaAncestor = target !== node,
            targetClassName = target.className?.toString()?.substringAfterLast('.') ?: "View",
        )
    }

    override suspend fun setNodeText(nodeId: String, text: String): PhoneNodeActionResult =
        withContext(Dispatchers.Default) {
            val node = when (val lookup = resolveSnapshotNode(nodeId)) {
                is SnapshotLookup.Failed -> return@withContext PhoneNodeActionResult(
                    success = false,
                    error = lookup.failure,
                    message = lookup.message,
                )
                is SnapshotLookup.Found -> lookup.node
            }
            // 命中的可能是输入框里的文字节点：沿父链找可编辑的输入框；找不到就明确报错，不按坐标点
            var candidate: AccessibilityNodeInfo? = node
            while (candidate != null && !candidate.isEditable) {
                candidate = candidate.parent
            }
            val editable = candidate ?: return@withContext PhoneNodeActionResult(
                success = false,
                error = PhoneNodeFailure.NOT_EDITABLE,
                message = "Node $nodeId is not an editable input field, directly or in its ancestors (not_editable), so no text was typed. Use find_node with by=editable or observe to locate an input field.",
            )
            if (editable !== node && (!editable.refresh() || !editable.isVisibleToUser)) {
                nodeSnapshot = null
                return@withContext PhoneNodeActionResult(
                    success = false,
                    error = PhoneNodeFailure.NODE_STALE,
                    message = "The editable ancestor of node $nodeId is no longer on screen (node_stale). Run find_node again and pick a current node.",
                )
            }
            // 和现有 setText 一样先拿焦点，之后回车才会落在这个输入框上
            editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val changed = editable.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) },
            )
            if (!changed) {
                return@withContext PhoneNodeActionResult(
                    success = false,
                    error = PhoneNodeFailure.REJECTED_BY_OS,
                    message = "The system rejected setting text on node $nodeId (rejected_by_os). The field may be read-only or the screen changed; observe the screen and try another way.",
                )
            }
            PhoneNodeActionResult(
                success = true,
                resolvedViaAncestor = editable !== node,
                targetClassName = editable.className?.toString()?.substringAfterLast('.') ?: "View",
            )
        }

    // ---- 全局动作 ----

    /**
     * 白名单七个系统动作全部走 performGlobalAction；不提供解锁、绕过密钥/锁屏或系统安全页的动作。
     * 返回值就是系统结果：false 由工具层如实回报 rejected_by_os，不伪造成功。
     */
    override suspend fun globalAction(action: PhoneGlobalAction): Boolean = when (action) {
        PhoneGlobalAction.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
        PhoneGlobalAction.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
        PhoneGlobalAction.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        PhoneGlobalAction.NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        // 这三个系统动作是较新版本才有的；旧系统直接按系统拒绝回报，不向框架发送未知动作
        PhoneGlobalAction.QUICK_SETTINGS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        } else {
            false
        }
        PhoneGlobalAction.LOCK_SCREEN -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }
        PhoneGlobalAction.POWER_DIALOG -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        } else {
            false
        }
    }

    // ---- 应用 ----

    override fun listApps(): List<PhoneApp> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, 0)
            .map { PhoneApp(it.activityInfo.packageName, it.loadLabel(packageManager).toString()) }
            .filter { it.packageName != packageName }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    // 开启了无障碍服务的应用可以从后台启动 Activity
    override fun openApp(packageName: String): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}
