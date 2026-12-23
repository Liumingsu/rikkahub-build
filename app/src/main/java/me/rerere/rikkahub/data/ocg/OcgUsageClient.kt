package me.rerere.rikkahub.data.ocg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * OCG（OpenCode Go）余量查询数据层：用量、模型配额、DeepSeek 余额与 USD/CNY 汇率。
 *
 * 数据源与容错策略移植自本机 DSH 插件 @verneuil/dsh-opencode-go-usage（MIT）：
 * - 用量：GET [USAGE_URL]（Bearer 鉴权），返回 `{ usage: { rolling, weekly, monthly } }`；
 *   每个窗口的 percent 一律归一成「已使用百分比」0..100（1 位小数）。
 * - 模型：GET [MODELS_URL]（公开），`data[].go.monthly_usage.go` 是 Go 档月度配额（美元）。
 * - 余额：GET [DEEPSEEK_BALANCE_URL]（Bearer 鉴权），`balance_infos[]` 优先取 CNY 行。
 * - 汇率：依次尝试 [FX_URLS]，取 `rates.CNY`；都失败返回 failure，由调用方回退 [DEFAULT_FX_USD_CNY]。
 *
 * 所有网络请求都在 [Dispatchers.IO] 上用 OkHttp 同步调用执行，超时 20 秒。
 * API Key 只放进 Authorization 请求头：不写日志、不出现在异常消息里（服务端回显的 key 也会被抹掉）。
 */
class OcgUsageClient(
    client: OkHttpClient,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    },
) {
    /** 在调用方传入的 OkHttpClient 上叠加 20 秒超时（复用其代理、连接池与拦截器）。 */
    private val httpClient: OkHttpClient = client.newBuilder()
        .callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .connectTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** 查询一个 OCG 账户的 rolling / weekly / monthly 用量（已用百分比）。 */
    suspend fun fetchUsage(apiKey: String): Result<OcgUsage> = withContext(Dispatchers.IO) {
        runRequest {
            val key = apiKey.trim()
            require(key.isNotEmpty()) { "API Key 为空" }
            parseUsage(fetchText(USAGE_URL, key))
        }
    }

    /** 查询公开的 OCG 模型表与各模型 Go 档月度配额（美元）；空表按失败处理，便于调用方回退内置表。 */
    suspend fun fetchModels(): Result<List<OcgModel>> = withContext(Dispatchers.IO) {
        runRequest {
            val models = parseModels(fetchText(MODELS_URL))
            check(models.isNotEmpty()) { "模型接口返回异常：模型列表为空" }
            models
        }
    }

    /** 查询 DeepSeek 官方余额，balance_infos 优先取 CNY 行；没有可用行时返回 failure。 */
    suspend fun fetchBalance(apiKey: String): Result<OcgBalance> = withContext(Dispatchers.IO) {
        runRequest {
            val key = apiKey.trim()
            require(key.isNotEmpty()) { "API Key 为空" }
            parseBalance(fetchText(DEEPSEEK_BALANCE_URL, key))
        }
    }

    /** 依次尝试 [FX_URLS] 获取 USD/CNY 汇率；全部失败时返回带各源原因的 failure。 */
    suspend fun fetchFxUsdCny(): Result<Double> = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        for (url in FX_URLS) {
            try {
                val rate = parseFx(fetchText(url))
                return@withContext Result.success(rate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors += "${fxSourceName(url)}：${readableMessage(e)}"
            }
        }
        Result.failure(IllegalStateException("汇率获取失败：${errors.joinToString("；")}"))
    }

    /**
     * 解析用量 JSON。根节点可以是 `{ usage: { ... } }`，也可以直接是 `{ rolling, weekly, monthly }`；
     * 兼容参考实现里的别名（rolling/fiveHour/5h/session、weekly/week、monthly/month）。
     *
     * 某个窗口缺失时回退为默认窗口（0%、空状态、空重置时间）；但整份响应里一个窗口对象都找不到
     * （例如错误页、`{"error": ...}`）时抛 [IllegalArgumentException]，避免把异常响应当成 0% 展示。
     *
     * 百分比来源优先级：已用百分比字段 → 剩余百分比字段（100 - n）→ used/limit 金额比 → 0。
     * [nowMillis] 仅用于把 `resetsInSeconds` 这类相对秒数换算成绝对时间，单测可注入固定时间。
     */
    internal fun parseUsage(json: String, nowMillis: Long = System.currentTimeMillis()): OcgUsage {
        val root = parseJsonObject(json, "用量")
        val usage = when (val raw = root["usage"]) {
            null -> root
            is JsonObject -> raw
            else -> throw IllegalArgumentException("用量接口返回结构不符合预期：usage 不是对象")
        }
        val rolling = usage.firstObject("rolling", "fiveHour", "5h", "session")
        val weekly = usage.firstObject("weekly", "week")
        val monthly = usage.firstObject("monthly", "month")
        if (rolling == null && weekly == null && monthly == null) {
            throw IllegalArgumentException("用量接口返回结构不符合预期：缺少 rolling/weekly/monthly")
        }
        return OcgUsage(
            rolling = rolling?.let { parseWindow(it, nowMillis) } ?: OcgUsageWindow(),
            weekly = weekly?.let { parseWindow(it, nowMillis) } ?: OcgUsageWindow(),
            monthly = monthly?.let { parseWindow(it, nowMillis) } ?: OcgUsageWindow(),
        )
    }

    /**
     * 解析模型表：`data[].go.monthly_usage.go` 为 Go 档月度配额（美元），
     * `go` 为 null / 缺失 / 非数字时视为免费（monthlyQuota = null）。
     * id 为空或不是字符串的条目会被跳过；name 缺失或为空白时回退为 id。
     */
    internal fun parseModels(json: String): List<OcgModel> {
        val root = parseJsonObject(json, "模型")
        val data = root["data"] as? JsonArray
            ?: throw IllegalArgumentException("模型接口返回结构不符合预期：缺少 data 数组")
        return data.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val id = item.stringOrNull("id")?.trim().orEmpty()
            if (id.isEmpty()) return@mapNotNull null
            val name = item.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: id
            val quota = ((item["go"] as? JsonObject)?.get("monthly_usage") as? JsonObject)
                ?.numberOrNull("go")
            OcgModel(id = id, name = name, monthlyQuota = quota)
        }
    }

    /**
     * 解析 DeepSeek 余额：`balance_infos[]` 优先取 currency == "CNY" 的行，没有则取第一行；
     * 金额字段可能是字符串或数字，缺失/无法解析时按 0.0 处理。没有任何余额行时抛 [IllegalArgumentException]。
     */
    internal fun parseBalance(json: String): OcgBalance {
        val root = parseJsonObject(json, "余额")
        val infos = root["balance_infos"] as? JsonArray
            ?: throw IllegalArgumentException("余额接口返回结构不符合预期：缺少 balance_infos 数组")
        val rows = infos.mapNotNull { it as? JsonObject }
        if (rows.isEmpty()) {
            throw IllegalArgumentException("余额接口返回结构不符合预期：balance_infos 为空")
        }
        val row = rows.firstOrNull {
            it.stringOrNull("currency")?.trim()?.equals("CNY", ignoreCase = true) == true
        } ?: rows.first()
        return OcgBalance(
            currency = row.stringOrNull("currency")?.trim()?.takeIf { it.isNotEmpty() } ?: "CNY",
            total = row.numberOrNull("total_balance") ?: 0.0,
            granted = row.numberOrNull("granted_balance") ?: 0.0,
            toppedUp = row.numberOrNull("topped_up_balance") ?: 0.0,
        )
    }

    /** 解析汇率：取 `rates.CNY`，必须是正的有限数；否则抛 [IllegalArgumentException]。 */
    internal fun parseFx(json: String): Double {
        val root = parseJsonObject(json, "汇率")
        val rates = root["rates"] as? JsonObject
            ?: throw IllegalArgumentException("汇率接口返回结构不符合预期：缺少 rates")
        val rate = rates.numberOrNull("CNY")
        if (rate == null || rate <= 0.0) {
            throw IllegalArgumentException("汇率接口返回结构不符合预期：缺少有效的 CNY 汇率")
        }
        return rate
    }

    // ---------------------------------------------------------------- 内部工具

    /** 发 GET 请求并返回响应体文本。HTTP 非 2xx 抛带状态码与响应摘要的 [IllegalStateException]。 */
    private fun fetchText(url: String, apiKey: String? = null): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .apply { if (apiKey != null) header("Authorization", "Bearer $apiKey") }
            .get()
            .build()
        try {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = errorDetail(body, apiKey)
                    throw IllegalStateException(
                        "HTTP ${response.code}" + if (detail.isNotEmpty()) "：$detail" else ""
                    )
                }
                return body
            }
        } catch (e: IOException) {
            throw IllegalStateException("网络请求失败：${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private fun parseJsonObject(text: String, label: String): JsonObject {
        if (text.isBlank()) {
            throw IllegalArgumentException("${label}接口返回非 JSON：响应为空")
        }
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw IllegalArgumentException("${label}接口返回非 JSON：${text.take(120)}", e)
        }
        return element as? JsonObject
            ?: throw IllegalArgumentException("${label}接口返回结构不符合预期：${text.take(160)}")
    }

    /** 单个窗口的容错解析：已用百分比 → 剩余百分比 → used/limit 金额比；结果钳到 0..100 并保留 1 位小数。 */
    private fun parseWindow(window: JsonObject, nowMillis: Long): OcgUsageWindow {
        val status = window.stringOrNull("status")?.trim().orEmpty()

        var usedPercent: Double? = null
        for (key in USED_PERCENT_KEYS) {
            val value = window.numberOrNull(key)
            if (value != null) {
                usedPercent = value
                break
            }
        }
        if (usedPercent == null) {
            for (key in REMAINING_PERCENT_KEYS) {
                val value = window.numberOrNull(key)
                if (value != null) {
                    usedPercent = 100.0 - value
                    break
                }
            }
        }
        if (usedPercent == null) {
            val used = window.firstNumber(USED_AMOUNT_KEYS)
            val limit = window.firstNumber(LIMIT_AMOUNT_KEYS)
            if (used != null && limit != null && limit > 0.0) {
                usedPercent = used / limit * 100.0
            }
        }
        val percent = ((usedPercent ?: 0.0).coerceIn(0.0, 100.0) * 10.0).roundToInt() / 10.0

        var resetsAt = ""
        for (key in RESET_TIME_KEYS) {
            val raw = window.stringOrNull(key)?.trim().orEmpty()
            if (raw.isEmpty()) continue
            resetsAt = normalizeIso(raw) ?: raw
            break
        }
        if (resetsAt.isEmpty()) {
            for (key in RESET_SECONDS_KEYS) {
                val seconds = window.numberOrNull(key) ?: continue
                val millis = (seconds * 1000.0).toLong()
                resetsAt = Instant.ofEpochMilli(nowMillis + millis).toString()
                break
            }
        }
        return OcgUsageWindow(status = status, percent = percent, resetsAt = resetsAt)
    }

    /** 包装一次请求：取消要原样抛出（不能被 Result.failure 吞掉），其余异常变成 failure。 */
    private fun <T> runRequest(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** 从错误响应里提取可读摘要（`error.message` / `message` / 原文前 200 字），并抹掉可能回显的 API Key。 */
    private fun errorDetail(body: String, apiKey: String?): String {
        val raw = body.trim()
        if (raw.isEmpty()) return ""
        val fromJson = try {
            val obj = json.parseToJsonElement(raw) as? JsonObject
            val error = obj?.get("error")
            when (error) {
                is JsonObject -> error.stringOrNull("message")
                is JsonPrimitive -> error.contentOrNull
                else -> obj?.stringOrNull("message")
            }
        } catch (_: Exception) {
            null
        }
        var text = (fromJson?.trim()?.takeIf { it.isNotEmpty() } ?: raw)
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(200)
        if (!apiKey.isNullOrEmpty() && apiKey.length >= 4) {
            text = text.replace(apiKey, "***")
        }
        return text
    }

    private fun fxSourceName(url: String): String =
        url.substringAfter("://").substringBefore("/").ifEmpty { url }

    private fun readableMessage(error: Throwable): String =
        error.message?.trim().orEmpty().ifEmpty { error.javaClass.simpleName }

    companion object {
        const val USAGE_URL = "https://opencode.ai/zen/go/v1/usage"
        const val MODELS_URL = "https://opencode.ai/inference/go/v1/models"
        const val DEEPSEEK_BALANCE_URL = "https://api.deepseek.com/user/balance"

        val FX_URLS: List<String> = listOf(
            "https://open.er-api.com/v6/latest/USD",
            "https://api.frankfurter.app/latest?from=USD&to=CNY",
        )

        /** go-data.js 内置快照的 USD/CNY 汇率（open.er-api.com @ 2026-11-25）。 */
        const val DEFAULT_FX_USD_CNY = 6.678179

        private const val REQUEST_TIMEOUT_SECONDS = 20L

        private val USED_PERCENT_KEYS = listOf(
            "percent", "usedPercent", "used_percent", "usagePercent", "usage_percent",
        )
        private val REMAINING_PERCENT_KEYS = listOf(
            "remainingPercent", "remaining_percent", "leftPercent", "left_percent",
        )
        private val USED_AMOUNT_KEYS = listOf("used", "usedDollars", "used_dollars", "spend", "spent")
        private val LIMIT_AMOUNT_KEYS = listOf("limit", "limitDollars", "limit_dollars", "cap")
        private val RESET_TIME_KEYS = listOf("resetsAt", "resets_at", "resetAt", "reset_at")
        private val RESET_SECONDS_KEYS = listOf(
            "resetInSec", "resetsInSeconds", "resetsInSec", "resetInSeconds", "secondsUntilReset",
            "resets_in_seconds", "reset_in_seconds",
        )

        /**
         * 内置兜底模型表，逐条移植自参考插件 go-data.js 的 `GO_DATA_SNAPSHOT.models`
         * （快照日期 2026-11-26，来源 https://opencode.ai/inference/go/v1/models）。
         * id / name / go 三列照抄，保持源文件顺序；go 为 null 表示免费模型，共 37 条。
         */
        val BUILT_IN_MODELS: List<OcgModel> = listOf(
            OcgModel(id = "beam-free", name = "Beam Free", monthlyQuota = null),
            OcgModel(id = "claude-haiku-5-5", name = "Claude Haiku 5.5", monthlyQuota = 15.0),
            OcgModel(id = "deepseek-v4-pro", name = "DeepSeek V4 Pro", monthlyQuota = 15.0),
            OcgModel(id = "deepseek-v4.1-flash", name = "DeepSeek V4.1 Flash 1017", monthlyQuota = 100.0),
            OcgModel(id = "gemini-4-argon", name = "Gemini 4 Argon", monthlyQuota = 30.0),
            OcgModel(id = "gemini-decision-1", name = "Gemini Decision 1", monthlyQuota = 10.0),
            OcgModel(id = "gemini-embedding-2", name = "Gemini Embedding 2", monthlyQuota = 10.0),
            OcgModel(id = "glm-5.3", name = "GLM-5.3", monthlyQuota = 200.0),
            OcgModel(id = "glm-5.3-flash", name = "GLM-5.3-Flash", monthlyQuota = 60.0),
            OcgModel(id = "gpt-5.6-luna", name = "GPT-5.6 Luna", monthlyQuota = 15.0),
            OcgModel(id = "gpt-6-luna", name = "GPT-6 Luna", monthlyQuota = 15.0),
            OcgModel(id = "gpt-6-luna-decision", name = "GPT-6 Luna Decision", monthlyQuota = 10.0),
            OcgModel(id = "grok-4.7", name = "Grok 4.7", monthlyQuota = 15.0),
            OcgModel(id = "hungerg-free", name = "HungerG Free", monthlyQuota = null),
            OcgModel(id = "hy3", name = "Hy3", monthlyQuota = 60.0),
            OcgModel(id = "hy4", name = "Hy4", monthlyQuota = 60.0),
            OcgModel(id = "hy4-flash-free", name = "Hy4 flash Free", monthlyQuota = null),
            OcgModel(id = "hy4-preview", name = "Hy4 preview", monthlyQuota = 30.0),
            OcgModel(id = "iceman-contributor-free", name = "Iceman Contributor Free", monthlyQuota = null),
            OcgModel(id = "jev-1.14", name = "Jev 1.14", monthlyQuota = 10.0),
            OcgModel(id = "kimi-k2.7-code", name = "Kimi K2.7 Code", monthlyQuota = 60.0),
            OcgModel(id = "kimi-k3", name = "Kimi K3", monthlyQuota = 15.0),
            OcgModel(id = "kimi-k3.1-pro", name = "Kimi K3.1 Pro", monthlyQuota = 60.0),
            OcgModel(id = "longcat-2.5", name = "LongCat-2.5", monthlyQuota = 60.0),
            OcgModel(id = "mimo-v2.6-flash", name = "MiMo-V2.6-Flash", monthlyQuota = 60.0),
            OcgModel(id = "mimo-v2.6-pro", name = "MiMo-V2.6-Pro", monthlyQuota = 15.0),
            OcgModel(id = "minimax-m3.1-flash", name = "MiniMax M3.1 Flash", monthlyQuota = 20.0),
            OcgModel(id = "minimax-m3", name = "MiniMax-M3", monthlyQuota = 60.0),
            OcgModel(id = "muse-spark-1.2-contributor", name = "Muse Spark 1.2 Contributor", monthlyQuota = 60.0),
            OcgModel(id = "muse-spark-1.3-contributor", name = "Muse Spark 1.3 Contributor", monthlyQuota = 60.0),
            OcgModel(id = "qwen3-embedding-8b", name = "Qwen3 Embedding 8B", monthlyQuota = 10.0),
            OcgModel(id = "qwen3.7-plus", name = "Qwen3.7 Plus", monthlyQuota = 60.0),
            OcgModel(id = "qwen3.8-flash", name = "Qwen3.8 Flash", monthlyQuota = 30.0),
            OcgModel(id = "qwen3.8-max", name = "Qwen3.8 Max", monthlyQuota = 15.0),
            OcgModel(id = "qwen4-max", name = "Qwen4 Max", monthlyQuota = 15.0),
            OcgModel(id = "step-5-preview", name = "Step 5 Preview", monthlyQuota = 15.0),
            OcgModel(id = "text-embedding-3-small", name = "text-embedding-3-small", monthlyQuota = 10.0),
        )
    }
}

// ---------------------------------------------------------------- 顶层解析小工具

/** 仅接受字符串原始值（数字/布尔/null 都不算），避免把 JSON 数字误当名称或 id。 */
private fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/** 数字或数字字符串 → 有限 Double；其余（null、布尔、非数字文本、NaN/Infinity）返回 null。 */
private fun JsonObject.numberOrNull(key: String): Double? =
    (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

/** 按给定顺序取第一个对象字段。 */
private fun JsonObject.firstObject(vararg keys: String): JsonObject? {
    for (key in keys) {
        val value = this[key] as? JsonObject
        if (value != null) return value
    }
    return null
}

/** 按给定顺序取第一个可解析的数字字段。 */
private fun JsonObject.firstNumber(keys: List<String>): Double? {
    for (key in keys) {
        val value = numberOrNull(key)
        if (value != null) return value
    }
    return null
}

/** 把可解析的 ISO-8601 时间（Z 或带偏移）归一成 UTC 的 Instant 字符串；解析不了返回 null。 */
private fun normalizeIso(raw: String): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    return try {
        Instant.parse(text).toString()
    } catch (_: DateTimeParseException) {
        try {
            OffsetDateTime.parse(text).toInstant().toString()
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
