package me.rerere.rikkahub.data.ocg

import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * OCG（OpenCode Go）数据层模型。
 *
 * 口径约定（与参考插件 @verneuil/dsh-opencode-go-usage 一致）：
 * - [OcgUsageWindow.percent] 一律是「已使用百分比」（0..100，保留一位小数），不是剩余百分比；
 *   参考源码明确说明界面默认展示「已使用」，内部始终以「已用」为基准。
 * - [OcgModel.monthlyQuota] 是 Go 档月度配额（美元），null 表示免费模型（无月度额度）。
 * - [OcgBalance] 是 DeepSeek 官方账户余额（优先人民币行），不等同于 OCG 配额。
 */

/** 一个 OCG 账户：每个账户一把 API Key，独立查询各自的套餐用量。 */
@Serializable
data class OcgAccount(
    val id: Uuid = Uuid.random(),
    val label: String = "",
    val apiKey: String = "",
    val enabled: Boolean = true,
)

/** 单个用量窗口。[percent] 为已使用百分比；[resetsAt] 为 ISO-8601 重置时间（取不到时为空串）。 */
@Serializable
data class OcgUsageWindow(
    val status: String = "",
    val percent: Double = 0.0,
    val resetsAt: String = "",
)

/** 三档用量窗口：rolling（滚动/5 小时）、weekly（本周）、monthly（本月）。 */
@Serializable
data class OcgUsage(
    val rolling: OcgUsageWindow = OcgUsageWindow(),
    val weekly: OcgUsageWindow = OcgUsageWindow(),
    val monthly: OcgUsageWindow = OcgUsageWindow(),
)

/** 模型表条目。[monthlyQuota] 为 Go 档月度配额（美元），null 表示免费模型。 */
@Serializable
data class OcgModel(
    val id: String,
    val name: String,
    val monthlyQuota: Double? = null,
)

/** DeepSeek 官方余额（CNY 优先）。金额已由接口的字符串转成 Double。 */
@Serializable
data class OcgBalance(
    val currency: String = "CNY",
    val total: Double = 0.0,
    val granted: Double = 0.0,
    val toppedUp: Double = 0.0,
)
