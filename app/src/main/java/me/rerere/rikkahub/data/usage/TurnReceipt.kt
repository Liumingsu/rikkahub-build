package me.rerere.rikkahub.data.usage

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.math.BigDecimal

/*
 * 027 回合小票与会话费用 —— 纯数据模型（不依赖 Android / Compose / provider SDK）。
 *
 * 口径约定（与 handoff-turn-receipt.md 一致）：
 * 1. token 字段为 null 表示"未知"，绝不是 0；已知的 0 只来自提供方显式返回或计算舍入。
 * 2. 回执只存事实（tokens / 耗时 / 模型 / 工具）；价格与金额不落库。费用估算由展示层按
 *    "当前价格设置"通过 TurnReceiptCalculator 实时计算 —— 补填模型价、改价、改显示币种后
 *    历史回合的估算会同步变化（估算不是账单）。
 * 3. 按模型价估算：prompt 与 completion 必须已知；cached 未知时按 0 处理（输入全部按未命中
 *    输入价估算并备注"可能偏高"）；cacheWrite 不入价；reasoning 未知时整段 completion 按输出价；
 *    推理/缓存子单价留空时分别回退到输出价/输入价。
 * 4. 分项先按最小货币单位 HALF_UP 舍入（USD/CNY=2 位），再相加为合计。跨币种必须提供有效
 *    汇率（1 USD = ? CNY），缺汇率则金额未知（MISSING_FX_RATE），不猜默认汇率。
 * 5. 会话手动固定价优先于模型价，可独立于 usage 估算。pricing == null 表示费用未知；
 *    金额为 0 且 pricing != null（status = ZERO_AMOUNT）才是"已知的 0"。
 */

/** 一轮可见快照：null = 未知。cached 是 prompt 的子集（缓存命中输入）；reasoning 是 completion 的子集。 */
@Serializable
data class TurnTokenSnapshot(
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val totalTokens: Int? = null,
    val cachedTokens: Int? = null,
    val cacheWriteTokens: Int? = null,
    val reasoningTokens: Int? = null,
) {
    val isEmpty: Boolean
        get() = promptTokens == null && completionTokens == null && totalTokens == null &&
            cachedTokens == null && cacheWriteTokens == null && reasoningTokens == null
}

/** 回执里的模型身份快照（会话结束后改配置/删模型不影响历史小票）。 */
@Serializable
data class TurnModelRef(
    val providerId: String = "",
    val providerKind: String = "",
    val providerName: String = "",
    val modelId: String = "",
    val modelDisplayName: String = "",
)

@Serializable
enum class TurnReceiptKind {
    /** 运行时落账：由 ChatRequestFactory/AgentLoop/ChatService 写出的真实回合。 */
    RUNTIME,

    /** 由旧消息只读推导并按会话保存的派生记录，不迁移不改写旧消息。 */
    LEGACY_DERIVED,
}

@Serializable
enum class TurnReceiptStatus {
    COMPLETED,
    INTERRUPTED,
    AWAITING_APPROVAL,
    FAILED,
}

@Serializable
enum class TurnReceiptSource {
    /** 运行时最终消息 + 落账记录。 */
    RUNTIME,

    /** 运行中/中断时的兜底记录（无落账或落账为 provisional）。 */
    INTERRUPTED_FALLBACK,

    /** 旧消息只读推导（不写回消息）。 */
    LEGACY_DERIVED,
}

/**
 * usage 快照的状态（由 TurnReceiptCalculator.classify 计算，不落库）。
 * 注意：cached / cacheWrite / reasoning 为 null 不算 PARTIAL —— 它们缺失时按备注口径估算并明确标注。
 */
@Serializable
enum class TurnUsageState {
    /** prompt 与 completion 都已知且字段自洽 → 可按模型价估算。 */
    KNOWN,

    /** 完全没有 usage（或全是"未知"）→ tokens 未返回，费用未知（除非手动固定价）。 */
    MISSING,

    /** 有 usage 但 prompt 或 completion 缺失 → 无法按量估算，费用未知。 */
    PARTIAL,

    /** 快照自相矛盾（负数、total < prompt+completion、cached/cacheWrite > prompt、reasoning > completion）→ 不估算。 */
    INCONSISTENT,
}

@Serializable
enum class TurnPriceStatus {
    /** 按模型单价或手动固定价估出金额。 */
    PRICED,

    /** 没有可用价格（未配置/手动价非法等）；金额未知。 */
    NO_PRICE,

    /** 有价格但 usage 不完整，无法计算；金额未知。 */
    UNKNOWN_USAGE,

    /** 手动单价非法（负数/非数字）。 */
    INVALID_MANUAL_PRICE,

    /** 手动价格币种与显示币种不同且没有有效汇率。 */
    MISSING_FX_RATE,

    /** 金额四舍五入后为 0（请求极小或单价极低），属于已知的零。 */
    ZERO_AMOUNT,
}

/** 会话费用显示币种；取值用于把不同模型价/手动价统一到同一显示口径。 */
object TurnCurrency {
    const val USD: String = "USD"
    const val CNY: String = "CNY"
    const val DISPLAY_CURRENCIES: List<String> = listOf(USD, CNY)

    /** 渲染给用户看的中文名称。 */
    fun displayName(code: String): String = when (normalize(code)) {
        USD -> "美元 USD"
        CNY -> "人民币 CNY"
        else -> normalize(code).ifEmpty { "未知币种" }
    }

    /** 1 单位该币种折合多少 USD；USD 固定 1。用于展示"折算口径"，不用于实际换算。 */
    fun usdPerUnit(code: String): BigDecimal? = when (normalize(code)) {
        USD -> BigDecimal.ONE
        CNY -> null
        else -> null
    }

    fun symbol(code: String): String = when (normalize(code)) {
        USD -> "$"
        CNY -> "¥"
        else -> normalize(code).ifEmpty { "" }
    }

    fun normalize(code: String?): String = code?.trim()?.uppercase().orEmpty()

    /** 金额的小数位数：CNY/USD 2 位；JPY/KRW 0 位；其余 2 位。 */
    fun minorUnitDigits(code: String): Int = when (normalize(code)) {
        "JPY", "KRW" -> 0
        else -> 2
    }
}

/** 四舍五入之后金额的显示；与 [TurnReceiptCalculator.roundMoney] 使用同一 HALF_UP 口径。 */
fun BigDecimal.moneyText(currencyCode: String): String =
    this.setScale(TurnCurrency.minorUnitDigits(currencyCode), java.math.RoundingMode.HALF_UP).toPlainString()

/** 本次估算实际采用的价格依据（由 TurnReceiptCalculator 计算，不落库）。 */
@Serializable
enum class TurnPricingBasis {
    /** 当前设置里的本会话手动固定价（每次模型调用或每回合），优先于模型价。 */
    MANUAL_FIXED,

    /** 按当前价目表里匹配到的模型每百万 token 单价估算（无需汇率折算）。 */
    MODEL_PRICE,

    /** 价格币种与显示币种不同，按当前汇率设置把原生金额折算为显示币种展示。 */
    SESSION_FX,
}

/** 回执里引用的价格来源；只存 id 与快照标签，不依赖模型对象。 */
@Serializable
data class TurnPriceRef(
    val providerId: String? = null,
    val providerName: String? = null,
    val modelId: String? = null,
    val modelDisplayName: String? = null,
    /** 1 = 直接使用；单次请求 = 按次使用。 */
    val priceId: String? = null,
    val inputPerMillion: String? = null,
    val outputPerMillion: String? = null,
    val cachedInputPerMillion: String? = null,
    val reasoningOutputPerMillion: String? = null,
    val priceCurrency: String? = null,
    /** 仅 MANUAL_FIXED 使用。 */
    val fixedInputPrice: String? = null,
    val fixedOutputPrice: String? = null,
    /** 仅 SESSION_FX 使用：1 单位价格币种 = fxRateToDisplay 单位显示币种（即原始金额 × 汇率 = 显示金额）。 */
    val fxRateToDisplay: String? = null,
)

/** 计算输入：一次结算/一次预览所需的 usage、模型标识、价格来源与手动覆盖。 */
@Serializable
data class TurnPricingContext(
    /** 显示币种（默认 USD；可设 CNY）。 */
    val displayCurrency: String = TurnCurrency.USD,
    /** "1 USD = ? CNY"（与设置里的 usdToCnyRate 同义）；仅在显示币种为 CNY 时用于折算"等价 USD"参考。 */
    val displayCurrencyUsdRate: String? = null,
    /** 所选模型价格快照；为 null 表示玩家没在模型列表里填。 */
    val modelPrice: TurnModelPriceSnapshot? = null,
    /** 手动固定单价；优先于模型价。 */
    val manualPrice: TurnManualPrice? = null,
    /** 价格币种（模型价币种或手动价币种）与显示币种不同时必填：1 单位价格币种 = X 单位显示币种。 */
    val fxRateToDisplay: String? = null,
)

/** 从 Model 里读出来的模型价格与币种（运行时可从 ProviderSetting 取；旧消息可能需要从当前 Model 反查）。 */
@Serializable
data class TurnModelPriceSnapshot(
    val inputPerMillion: String,
    val outputPerMillion: String? = null,
    val cachedInputPerMillion: String? = null,
    val cacheWriteInputPerMillion: String? = null,
    val reasoningOutputPerMillion: String? = null,
    val currency: String = TurnCurrency.USD,
    val priceId: String? = null,
    val providerId: String? = null,
    val providerName: String? = null,
    val modelId: String? = null,
    val modelDisplayName: String? = null,
)

/** 用户手动填写的固定价格：按每一次模型调用计（回合计则乘模型调用数；单次请求计则只算一次）。 */
@Serializable
data class TurnManualPrice(
    /** FIXED_PER_CALL = 每次模型调用；FIXED_PER_TURN = 每回合一次。 */
    val mode: TurnManualPriceMode = TurnManualPriceMode.FIXED_PER_CALL,
    val currency: String = TurnCurrency.USD,
    val inputPrice: String? = null,
    val outputPrice: String? = null,
    /** 模型调用次数；FIXED_PER_CALL 时用实际模型调用数（未知按 1 并备注）；FIXED_PER_TURN 时忽略（恒按 1 回合）。 */
    val modelCallCount: Int? = null,
)

@Serializable
enum class TurnManualPriceMode { FIXED_PER_CALL, FIXED_PER_TURN }

/** 价格解析结果。pricing == null 时 [status] 说明原因，金额位置不得显示 0。 */
@Serializable
data class TurnPriceResolution(
    val status: TurnPriceStatus,
    val currencyCode: String,
    val pricing: TurnCostBreakdown? = null,
    val basis: TurnPricingBasis? = null,
    val priceRef: TurnPriceRef? = null,
    val message: String? = null,
)

/** 一条回执 + 按当前价格设置实时算出的费用估算。 */
data class TurnPricedReceipt(
    val entry: TurnReceiptEntry,
    val resolution: TurnPriceResolution,
)

/** 一笔金额的明细；total 是已四舍五入分项之和（不是先合计再舍入）。 */
@Serializable
data class TurnCostBreakdown(
    val currencyCode: String,
    val uncachedInputCost: String,
    val cachedInputCost: String,
    val outputCost: String,
    val reasoningPortionCost: String,
    /** 汇率折算口径说明，仅在 SESSION_FX 时非空。 */
    val fxNote: String? = null,
    /** 折算原生币种金额（仅 SESSION_FX 且能算时）。 */
    val originalCurrencyCode: String? = null,
    val originalTotal: String? = null,
    /** 可选的等价 USD 金额（仅展示口径为 CNY 且给了汇率时）。 */
    val equivalent: TurnCostBreakdown? = null,
) {
    fun inputCost(): String = (BigDecimal(uncachedInputCost) + BigDecimal(cachedInputCost)).toPlainString()
    fun total(): String = (BigDecimal(inputCost()) + BigDecimal(outputCost)).toPlainString()
    fun toBigDecimal(): BigDecimal = BigDecimal(total())
    fun isZero(): Boolean = toBigDecimal().compareTo(BigDecimal.ZERO) == 0
    fun money(currencyCode: String = this.currencyCode): String = toBigDecimal().moneyText(currencyCode)
    fun inputMoney(): String = BigDecimal(inputCost()).moneyText(currencyCode)
    fun outputMoney(): String = BigDecimal(outputCost).moneyText(currencyCode)
    fun reasoningMoney(): String = BigDecimal(reasoningPortionCost).moneyText(currencyCode)
    fun cachedMoney(): String = BigDecimal(cachedInputCost).moneyText(currencyCode)
    fun uncachedMoney(): String = BigDecimal(uncachedInputCost).moneyText(currencyCode)
}

/** 回执里的单次模型调用（一次 Agent loop 的模型请求）。 */
@Serializable
data class TurnReceiptCall(
    val index: Int,
    val startedAtMs: Long,
    val finishedAtMs: Long? = null,
    val elapsedMs: Long? = null,
    val generationTimeMs: Long? = null,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val cachedTokens: Int? = null,
    val cacheWriteTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val totalTokens: Int? = null,
    val streamed: Boolean? = null,
    val finishReason: String? = null,
    val toolCount: Int = 0,
    val toolDurationMs: Long? = null,
)

/**
 * 一条回合小票（持久化单元）。
 *
 * 顶层 token 字段与 [aggregatedUsage] 内容一致；保留顶层是为了兼容后续可能的扁平查询。
 * 这里只存事实（tokens/耗时/模型/工具统计）；费用估算不落库，由展示层按当前价格设置
 * 通过 [TurnReceiptCalculator] 实时计算 —— 所以补填模型价后旧回合也能立刻看到估算，
 * 改价/改显示币种也会同步反映为新的估算（估算不是账单）。
 */
@Serializable
data class TurnReceiptEntry(
    val id: String,
    val conversationId: String,
    val assistantMessageId: String? = null,
    val startedAtMs: Long,
    val finishedAtMs: Long? = null,
    val elapsedMs: Long? = null,
    val generationTimeMs: Long? = null,
    val toolDurationMs: Long? = null,
    /** 模型调用次数（stepCount）；null = 未知。 */
    val stepCount: Int? = null,
    val model: TurnModelRef? = null,
    val modelCallCount: Int? = null,
    val calls: List<TurnReceiptCall> = emptyList(),
    val aggregatedUsage: TurnTokenSnapshot? = null,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val cachedTokens: Int? = null,
    val totalTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val cacheWriteTokens: Int? = null,
    val toolCount: Int = 0,
    val toolTimedCount: Int = 0,
    val imageInputCount: Int = 0,
    val imageInputEstimatedTokens: Int? = null,
    val noticeCount: Int = 0,
    val streamed: Boolean? = null,
    val interrupted: Boolean = false,
    val provisional: Boolean = false,
    val status: TurnReceiptStatus = TurnReceiptStatus.COMPLETED,
    val receiptKind: TurnReceiptKind = TurnReceiptKind.RUNTIME,
    val source: TurnReceiptSource = TurnReceiptSource.RUNTIME,
) {
    /** 有效的聚合快照：新记录优先 aggregatedUsage，旧/扁平记录回退到顶层字段。 */
    fun effectiveSnapshot(): TurnTokenSnapshot = aggregatedUsage ?: TurnTokenSnapshot(
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        totalTokens = totalTokens,
        cachedTokens = cachedTokens,
        cacheWriteTokens = cacheWriteTokens,
        reasoningTokens = reasoningTokens,
    )

    /** 真正落账过的运行时记录（可用于与兜底记录区分/替换）。 */
    val isRuntimeBooked: Boolean
        get() = receiptKind == TurnReceiptKind.RUNTIME && source == TurnReceiptSource.RUNTIME

    fun modelLabel(): String = model?.let { m ->
        val modelName = m.modelId.ifBlank { m.modelDisplayName }.ifBlank { "未知模型" }
        val provider = m.providerName.ifBlank { null }
        if (provider != null) "$provider · $modelName" else modelName
    } ?: "未知模型"
}

/**
 * 回合小票的可调设置（持久化在独立的 SharedPreferences JSON 里，不修改 Model / Settings）。
 *
 * - [displayCurrency]：所有费用估算的显示币种，默认 USD；可切 CNY。
 * - [usdToCnyRate]：1 USD = ? CNY；用于把 USD 价目折算为 CNY 显示、或把 CNY 手动价折算为 USD 显示。
 *   关闭/留空/非法时不做跨币种折算，相关金额显示"未填汇率，无法折算"，不猜。
 * - [priceBook]：模型列表价目（每百万 token，币种统一为 [TurnPriceBook.currency]）。
 * - [manualPrices]：按会话的手动固定价；本会话所有回合优先用它，而不是模型价。
 * - [saveReceipts]：是否把回合小票明细保存在本机（默认保存）。关闭后不落账、不写临时回执、
 *   不从旧消息派生，并清除已保存的回执；价目/汇率/手动价属于价格设置，保留不清。旧版本 JSON
 *   没有该字段时按默认值 true（保存）读取。
 */
@Serializable
data class TurnReceiptSettings(
    val displayCurrency: String = TurnCurrency.USD,
    val usdToCnyRate: String = "",
    val priceBook: TurnPriceBook = TurnPriceBook(),
    val manualPrices: Map<String, TurnManualPrice> = emptyMap(),
    val saveReceipts: Boolean = true,
)

@Serializable
data class TurnPriceBook(
    val currency: String = TurnCurrency.USD,
    val rules: List<TurnModelPriceRule> = emptyList(),
)

@Serializable
data class TurnModelPriceRule(
    val providerId: String = "",
    val providerName: String = "",
    val modelId: String = "",
    val modelDisplayName: String = "",
    /** 每百万输入 token 单价；空 = 未配置（该模型不可按量估算）。 */
    val inputPerMillion: String = "",
    /** 每百万输出 token 单价；空按 0 计（仅填了输入价也允许估算输入部分）。 */
    val outputPerMillion: String = "",
    /** 每百万缓存命中输入 token 单价；空 = 按输入价计，不假设折扣。 */
    val cachedInputPerMillion: String = "",
    /** 每百万推理输出 token 单价；空 = 按输出价计。 */
    val reasoningOutputPerMillion: String = "",
)

/** 会话累计汇总；所有 token/cost 累加只加"已知"部分，未知回合单独计数，不混成 0。 */
@Serializable
data class TurnSessionSummary(
    val conversationId: String,
    val allEntries: Int = 0,
    val pricedEntries: Int = 0,
    val unpricedEntries: Int = 0,
    val legacyEntries: Int = 0,
    val provisionalEntries: Int = 0,
    val interruptedEntries: Int = 0,
    val unknownUsageEntries: Int = 0,
    val partialUsageEntries: Int = 0,
    val inconsistentUsageEntries: Int = 0,
    /** token 合计（仅计入 total 已知的回合）。 */
    val totalTokens: Long = 0,
    val countedTokenEntries: Int = 0,
    val uncountedTokenEntries: Int = 0,
    val promptTokens: Long? = null,
    val completionTokens: Long? = null,
    val cachedTokens: Long? = null,
    val reasoningTokens: Long? = null,
    /** 按币种+口径分组的已计价金额；未计价的不进任何组。 */
    val costGroups: List<TurnSessionCostGroup> = emptyList(),
    val zeroPricedEntries: Int = 0,
    val pricingBasisKeys: List<String> = emptyList(),
    /** 是否整段会话的费用都未知（没有任何已计价回合）。 */
    val allCostsUnknown: Boolean = true,
)

@Serializable
data class TurnSessionCostGroup(
    val currencyCode: String,
    val total: String,
    val inputCostTotal: String,
    val outputCostTotal: String,
    val cachedInputCostTotal: String,
    val reasoningPortionCostTotal: String? = null,
    val equivalentUsdTotal: String? = null,
    val equivalentUsdInputCostTotal: String? = null,
    val equivalentUsdOutputCostTotal: String? = null,
    val entryCount: Int = 0,
    val fxNotes: List<String> = emptyList(),
) {
    fun totalMoney(): String = BigDecimal(total).moneyText(currencyCode)
    fun inputMoney(): String = BigDecimal(inputCostTotal).moneyText(currencyCode)
    fun outputMoney(): String = BigDecimal(outputCostTotal).moneyText(currencyCode)
    fun cachedInputMoney(): String = BigDecimal(cachedInputCostTotal).moneyText(currencyCode)
}
