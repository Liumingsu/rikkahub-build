package me.rerere.rikkahub.phoneuse

import android.content.ComponentName
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.data.datastore.Settings

/** 屏幕上一个可以操作或带文字的元素，[index] 在下一次 [PhoneController.captureScreen] 之前有效，坐标是屏幕像素 */
data class PhoneElement(
    val index: Int,
    val className: String,
    val label: String,
    /** 布局里的资源 ID 名（如 btn_send），应用没有设置或被系统隐藏时为空 */
    val resourceId: String?,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean?,
    val focused: Boolean,
    /** 节点自身的 android:text（未截断），find_node by=text 精确比对用 */
    val text: String? = null,
    /** 节点自身的 contentDescription（未截断），observe 展示与 find_node by=content_description 用 */
    val contentDescription: String? = null,
)

data class PhoneScreen(
    val packageName: String?,
    val appLabel: String?,
    /** 这份元素来自哪些应用的窗口，[packageName] 只是最上层的那个 */
    val packages: Set<String>,
    val width: Int,
    val height: Int,
    val keyboardVisible: Boolean,
    val elements: List<PhoneElement>,
    /** 元素太多时只保留前面的一部分 */
    val truncated: Boolean,
)

data class PhoneApp(val packageName: String, val label: String)

enum class PhoneKey { BACK, HOME, RECENTS, NOTIFICATIONS, ENTER }

/** find_node 的查询维度；除 editable 外都是整串精确比对（不是包含匹配） */
enum class PhoneNodeQueryBy(val wireName: String) {
    TEXT("text"),
    CONTENT_DESCRIPTION("content_description"),
    VIEW_ID_RESOURCE_NAME("view_id_resource_name"),
    EDITABLE("editable");

    companion object {
        fun from(value: String?): PhoneNodeQueryBy? {
            val normalized = value?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireName == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** [value] 对 text/content_description/view_id_resource_name 是精确匹配值；对 editable 是 "true"/"false" */
data class PhoneNodeQuery(val by: PhoneNodeQueryBy, val value: String)

/** find_node 命中节点的摘要；[nodeId] 只对生成它的那次前台界面快照有效 */
data class PhoneNodeMatch(
    val nodeId: String,
    val className: String,
    val text: String?,
    val contentDescription: String?,
    val resourceId: String?,
    val editable: Boolean,
    val clickable: Boolean,
    /** 自己或祖先里有可点击节点；false 时 click_node 明确报错，不按坐标盲点 */
    val hasClickableTarget: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

data class PhoneNodeSearchResult(
    val packageName: String?,
    val appLabel: String?,
    val matches: List<PhoneNodeMatch>,
    /** 命中总数超过每次返回上限 [limit] 时为 true，[matches] 只含前 [limit] 个 */
    val truncated: Boolean,
    val totalMatches: Int,
    val limit: Int,
)

/** 节点定位/点击/输入失败的可读原因码 */
enum class PhoneNodeFailure(val code: String) {
    NO_SNAPSHOT("no_snapshot"),
    UNKNOWN_NODE("unknown_node"),
    SNAPSHOT_EXPIRED("snapshot_expired"),
    SCREEN_CHANGED("screen_changed"),
    NODE_STALE("node_stale"),
    NO_CLICKABLE_ANCESTOR("no_clickable_ancestor"),
    NOT_EDITABLE("not_editable"),
    REJECTED_BY_OS("rejected_by_os"),
}

/** 节点动作结果；失败时 [message] 是给模型看的可读错误，不允许静默回退到坐标点击 */
data class PhoneNodeActionResult(
    val success: Boolean,
    val error: PhoneNodeFailure? = null,
    val message: String? = null,
    /** 命中的节点自己不可点/不可编辑，实际操作的是最近的可点击/可编辑祖先 */
    val resolvedViaAncestor: Boolean = false,
    val targetClassName: String? = null,
)

/**
 * 全局动作白名单（对齐 Emyth GlobalActionTool 的七个动作），全部经
 * AccessibilityService.performGlobalAction 执行；没有解锁、绕过锁屏或系统安全页的动作。
 */
enum class PhoneGlobalAction(val wireName: String) {
    BACK("back"),
    HOME("home"),
    RECENTS("recents"),
    NOTIFICATIONS("notifications"),
    QUICK_SETTINGS("quick_settings"),
    LOCK_SCREEN("lock_screen"),
    POWER_DIALOG("power_dialog");

    companion object {
        fun from(value: String?): PhoneGlobalAction? {
            val normalized = value?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireName == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** find_node 每次最多返回/保存的节点数，超过时结果带 truncated 标记 */
internal const val PHONE_NODE_MATCH_LIMIT = 50

/** find_node 节点快照有效期；超时后 click_node/type(node_id) 给出可读的超时错误 */
internal const val PHONE_NODE_SNAPSHOT_TTL_MS = 30_000L

/**
 * 操作手机的底层能力，坐标都是屏幕像素。
 * 实现是 github 渠道的无障碍服务，用户在系统设置里开启后才存在；Play 版没有实现。
 */
interface PhoneController {
    /**
     * 屏幕上所有可见窗口所属的应用，和 [captureScreen] 读取的窗口范围一致，不算本应用自己的悬浮窗。
     * 分屏或下拉通知栏时不止一个；只用来判断屏幕上有谁，不影响元素编号
     */
    fun visiblePackages(): Set<String>

    /** 读取当前屏幕上的元素，不包含本应用自己的悬浮窗 */
    suspend fun captureScreen(): PhoneScreen

    /** JPEG 截图，长边不超过 [maxSide] */
    suspend fun screenshot(maxSide: Int): ByteArray

    /** 起点和终点相同时是点击，[durationMs] 决定是轻点还是长按 */
    suspend fun gesture(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long): Boolean

    /** 把文字填进 [elementIndex] 指向的输入框；为空时填进当前有输入焦点的输入框 */
    suspend fun setText(elementIndex: Int?, text: String): Boolean

    suspend fun pressKey(key: PhoneKey): Boolean

    fun listApps(): List<PhoneApp>

    fun openApp(packageName: String): Boolean

    /** 设备是否在锁屏（含安全锁屏）；锁屏期间不读屏、不操作，也不尝试解锁 */
    fun isDeviceLocked(): Boolean

    /**
     * 只在当前前台应用里按字段精确查找可见节点（不跨应用、不包含分屏另一侧）。
     * 命中最多 [PHONE_NODE_MATCH_LIMIT] 个并保存为新节点快照；找不到时清空旧快照。
     */
    suspend fun findNodes(query: PhoneNodeQuery): PhoneNodeSearchResult

    /** 点击快照里 [nodeId] 对应节点自己，或沿父链最近的可点击祖先；不回退到坐标点击 */
    suspend fun clickNode(nodeId: String): PhoneNodeActionResult

    /** 把文字写进快照里 [nodeId] 对应的可编辑节点或其可编辑祖先；不做坐标点击 */
    suspend fun setNodeText(nodeId: String, text: String): PhoneNodeActionResult

    /** 经系统无障碍 GLOBAL_ACTION_* 执行全局动作；返回 false 表示系统拒绝 */
    suspend fun globalAction(action: PhoneGlobalAction): Boolean
}

/**
 * 后台悬浮窗是否真的能显示：开关打开并且有悬浮窗权限。
 * Phone Use 要求它开着，用户才看得到 AI 在做什么、随时能停。
 */
fun isFloatingChatWindowOn(context: Context, settings: Settings): Boolean =
    settings.displaySetting.enableFloatingChatWindow && android.provider.Settings.canDrawOverlays(context)

// 服务类只在 github 渠道里，这里按名字找
private const val PHONE_USE_SERVICE_CLASS = "me.rerere.rikkahub.phoneuse.PhoneUseAccessibilityService"

/**
 * 系统无障碍设置里是否勾选了 Phone Use。勾选了不代表服务在运行：
 * ColorOS 等系统在最近任务里划掉应用后会停掉服务，设置里却仍显示开启，也不会再自动绑定，只能让用户关掉重开。
 */
fun isPhoneUseCheckedInSystem(context: Context): Boolean {
    val enabled = android.provider.Settings.Secure.getString(
        context.contentResolver,
        android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ) ?: return false
    val target = ComponentName(context.packageName, PHONE_USE_SERVICE_CLASS)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == target }
}

/** 无障碍服务连接后把自己登记在这里，工具和设置页从这里拿 */
class PhoneUseManager {
    companion object {
        /** Play 版没有无障碍服务；截图和回车键是 Android 11 才有的接口，更低的版本不提供 */
        val isSupported: Boolean
            get() = !BuildConfig.IS_PLAY_STORE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    }

    private val _controller = MutableStateFlow<PhoneController?>(null)
    val controller: StateFlow<PhoneController?> = _controller.asStateFlow()

    private val _acting = MutableStateFlow(false)

    /** 正在截图或执行手势，这期间悬浮窗要让出屏幕：不能出现在截图里，也不能挡住点击 */
    val acting: StateFlow<Boolean> = _acting.asStateFlow()

    fun attach(controller: PhoneController) {
        _controller.value = controller
    }

    fun detach(controller: PhoneController) {
        _controller.compareAndSet(controller, null)
    }

    fun setActing(acting: Boolean) {
        _acting.value = acting
    }
}
