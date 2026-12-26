package me.rerere.rikkahub.data.mediagen

import kotlinx.serialization.Serializable
import me.rerere.mediagen.model.MediaKind

/**
 * 价目表里的一条规则：按「供应商 id + 模型 modelId」精确匹配。
 *
 * 应用**不内置任何价格**（价格随供应商/活动变化，内置会过期并误导）；默认价目表为空，
 * 因此所有估算默认显示「未知（以供应商实际扣费为准）」，不会显示成 0。
 * 用户可在设置里自行填写单价后，提交前才能显示「≈ ¥x.xx」的预估。
 */
@Serializable
data class WorkshopPriceRule(
    val providerId: String = "",
    val modelId: String = "",
    /** 正数单价；<= 0 或非有限值视为无效规则（按未知处理）。 */
    val unitAmount: Double = 0.0,
    val currency: String = "CNY",
    /** 计价单位：image（每张）、task/video（整条任务）、second（每秒）。 */
    val per: String = "image",
    val note: String? = null,
)

@Serializable
data class WorkshopPriceBook(
    val rules: List<WorkshopPriceRule> = emptyList(),
) {
    /** 按模型匹配规则；同一模型有多条时取第一条有效规则。 */
    fun estimate(
        kind: MediaKind,
        providerId: String,
        modelId: String,
        count: Int = 1,
        durationSeconds: Int? = null,
    ): WorkshopCost {
        val candidates = rules.filter { it.providerId == providerId && it.modelId == modelId }
        if (candidates.isEmpty()) {
            return WorkshopCost.unknown("价目表未配置该模型，以供应商实际扣费为准")
        }
        for (rule in candidates) {
            val unit = rule.unitAmount
            if (!unit.isFinite() || unit <= 0.0) continue
            val amount: Double
            val unitText: String
            when (rule.per.trim().lowercase()) {
                "image" -> {
                    val n = count.coerceAtLeast(1)
                    amount = unit * n
                    unitText = "单价 × $n 张"
                }

                "task", "video" -> {
                    amount = unit
                    unitText = "整条任务"
                }

                "second" -> {
                    val seconds = durationSeconds?.takeIf { it > 0 } ?: continue
                    amount = unit * seconds
                    unitText = "单价 × $seconds 秒"
                }

                else -> continue
            }
            if (!amount.isFinite() || amount <= 0.0) continue
            return WorkshopCost(
                amount = amount,
                currency = rule.currency.ifBlank { "CNY" },
                unit = unitText,
                note = rule.note?.takeIf(String::isNotBlank) ?: "按已填写价目估算，实际扣费以供应商为准",
            )
        }
        return WorkshopCost.unknown(
            if (kind == MediaKind.VIDEO && candidates.any { it.per.trim().lowercase() == "second" && (durationSeconds == null || durationSeconds <= 0) }) {
                "按秒计价但时长由模型决定，无法预估，以供应商实际扣费为准"
            } else {
                "价目表里没有该模型的有效单价，以供应商实际扣费为准"
            },
        )
    }
}
