package me.rerere.rikkahub.data.ocg

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * OCG 数据层的纯 JVM 单测（不碰 Android / 真实网络）：
 * 用量窗口的字段容错、剩余百分比换算、重置时间换算与钳制；模型表与免费模型缺省；
 * 余额优先 CNY；汇率解析；内置模型快照与常量。
 *
 * 运行：./gradlew :app:testGithubDebugUnitTest --tests "me.rerere.rikkahub.data.ocg.OcgUsageClientTest"
 */
class OcgUsageClientTest {
    /**
     * 只用于调用 parse* 纯函数。这些用例不会发起任何网络请求：
     * 唯一走 fetch* 的用例传入空 key，会在发请求前直接失败。
     */
    private val client = OcgUsageClient(OkHttpClient())

    private fun failureMessage(block: () -> Unit): String {
        val error = runCatching(block).exceptionOrNull()
        assertNotNull("应抛出异常", error)
        return error?.message.orEmpty()
    }

    // ---------------------------------------------------------------- parseUsage

    @Test
    fun parseUsageReadsThreeWindowsAndRoundsToOneDecimal() {
        val raw = """{"usage":{"rolling":{"status":"active","percent":42.36,"resetsAt":"2026-12-24T00:00:00Z"},"weekly":{"status":"ok","percent":12.34,"resets_at":"2026-12-31T08:00:00+08:00"},"monthly":{"percent":99.96}}}"""
        val usage = client.parseUsage(raw)

        assertEquals("active", usage.rolling.status)
        assertEquals(42.4, usage.rolling.percent, 1e-9)
        assertEquals("2026-12-24T00:00:00Z", usage.rolling.resetsAt)

        assertEquals("ok", usage.weekly.status)
        assertEquals(12.3, usage.weekly.percent, 1e-9)
        assertEquals("带偏移的 resets_at 归一成 UTC", "2026-12-31T00:00:00Z", usage.weekly.resetsAt)

        assertEquals("缺 status 用默认空串", "", usage.monthly.status)
        assertEquals("99.96 四舍五入到 100.0", 100.0, usage.monthly.percent, 1e-9)
        assertEquals("缺 resetsAt 用空串", "", usage.monthly.resetsAt)
    }

    @Test
    fun parseUsageAcceptsAllUsedPercentSpellingsAndClamps() {
        for (key in listOf("percent", "usedPercent", "used_percent", "usagePercent", "usage_percent")) {
            val usage = client.parseUsage("""{"usage":{"rolling":{"$key":25.04}}}""")
            assertEquals("key=$key", 25.0, usage.rolling.percent, 1e-9)
        }

        val clamped = client.parseUsage(
            """{"usage":{"rolling":{"usedPercent":-8.2},"weekly":{"used_percent":120.4},"monthly":{"usagePercent":33.33,"resetAt":"2026-12-31T00:00:00Z","status":"limited"}}}"""
        )
        assertEquals("负数钳到 0", 0.0, clamped.rolling.percent, 1e-9)
        assertEquals("超过 100 钳到 100", 100.0, clamped.weekly.percent, 1e-9)
        assertEquals(33.3, clamped.monthly.percent, 1e-9)
        assertEquals("limited", clamped.monthly.status)
        assertEquals("2026-12-31T00:00:00Z", clamped.monthly.resetsAt)
    }

    @Test
    fun parseUsageConvertsRemainingPercentToUsedPercent() {
        for (key in listOf("remainingPercent", "remaining_percent", "leftPercent", "left_percent")) {
            val usage = client.parseUsage(
                """{"usage":{"rolling":{"$key":73.2},"weekly":{"$key":100.0},"monthly":{"$key":0.0}}}"""
            )
            assertEquals("key=$key 73.2% 剩余 → 26.8% 已用", 26.8, usage.rolling.percent, 1e-9)
            assertEquals("key=$key 100% 剩余 → 0% 已用", 0.0, usage.weekly.percent, 1e-9)
            assertEquals("key=$key 0% 剩余 → 100% 已用", 100.0, usage.monthly.percent, 1e-9)
        }

        // 已用字段存在时优先于剩余字段，不会两边都算。
        val both = client.parseUsage("""{"usage":{"rolling":{"percent":10.0,"remainingPercent":90.0}}}""")
        assertEquals(10.0, both.rolling.percent, 1e-9)
    }

    @Test
    fun parseUsageFillsMissingWindowsAndFieldsWithDefaults() {
        val usage = client.parseUsage("""{"usage":{"rolling":{"percent":10.0}}}""")
        assertEquals(10.0, usage.rolling.percent, 1e-9)
        assertEquals("", usage.rolling.status)
        assertEquals("", usage.rolling.resetsAt)
        assertEquals(OcgUsageWindow(), usage.weekly)
        assertEquals(OcgUsageWindow(), usage.monthly)

        // 没有 usage 外层、直接以 rolling/weekly/monthly 为根也可以；窗口只给 status 不报错。
        val bare = client.parseUsage("""{"rolling":{"status":"active"},"monthly":{"remainingPercent":50.0}}""")
        assertEquals("active", bare.rolling.status)
        assertEquals(0.0, bare.rolling.percent, 1e-9)
        assertEquals(50.0, bare.monthly.percent, 1e-9)
        assertEquals(OcgUsageWindow(), bare.weekly)
    }

    @Test
    fun parseUsageDerivesResetTimeFromSeconds() {
        val now = 1_766_500_000_000L
        for (key in listOf("resetInSec", "resetsInSeconds", "resetsInSec", "resetInSeconds", "secondsUntilReset")) {
            val usage = client.parseUsage("""{"usage":{"rolling":{"$key":3600}}}""", now)
            assertEquals(
                "key=$key",
                Instant.ofEpochMilli(now + 3_600_000L).toString(),
                usage.rolling.resetsAt,
            )
            assertEquals("换算重置时间不应改动 percent", 0.0, usage.rolling.percent, 1e-9)
        }

        // 字符串秒数同样接受。
        val stringSeconds = client.parseUsage("""{"usage":{"weekly":{"resetsInSeconds":"120"}}}""", now)
        assertEquals(Instant.ofEpochMilli(now + 120_000L).toString(), stringSeconds.weekly.resetsAt)

        // 绝对时间优先于相对秒数。
        val preferIso = client.parseUsage(
            """{"usage":{"rolling":{"resetsAt":"2026-12-24T00:00:00Z","resetsInSeconds":60}}}""",
            now,
        )
        assertEquals("2026-12-24T00:00:00Z", preferIso.rolling.resetsAt)
    }

    @Test
    fun parseUsageFallsBackToUsedOverLimitAmounts() {
        val usage = client.parseUsage(
            """{"usage":{"rolling":{"used":3.0,"limit":12.0},"weekly":{"spent":"5","cap":"20"},"monthly":{"used":10,"limit":0}}}"""
        )
        assertEquals(25.0, usage.rolling.percent, 1e-9)
        assertEquals(25.0, usage.weekly.percent, 1e-9)
        assertEquals("limit 为 0 不参与计算，回退 0", 0.0, usage.monthly.percent, 1e-9)
    }

    @Test
    fun parseUsageRejectsNonJsonOrPayloadWithoutWindows() {
        assertTrue(failureMessage { client.parseUsage("<html>502 Bad Gateway</html>") }.contains("非 JSON"))
        assertTrue(failureMessage { client.parseUsage("") }.contains("非 JSON"))
        assertTrue(
            "错误体不能被当成 0% 用量",
            failureMessage { client.parseUsage("""{"error":{"message":"unauthorized"}}""") }.contains("结构不符合预期"),
        )
        assertTrue(failureMessage { client.parseUsage("""{"usage":{}}""") }.contains("缺少 rolling/weekly/monthly"))
        assertTrue(failureMessage { client.parseUsage("""{"usage":"oops"}""") }.contains("usage 不是对象"))
    }

    // ---------------------------------------------------------------- parseModels

    @Test
    fun parseModelsReadsMonthlyQuotaAndFallsBackToId() {
        val raw = """{"data":[
            {"id":"alpha","name":"Alpha Model","go":{"monthly_usage":{"go":15}}},
            {"id":"beta","name":"Beta Model","go":{"monthly_usage":{"go":null}}},
            {"id":"gamma","go":{"monthly_usage":{"go":30.5}}},
            {"id":"delta","name":"   ","go":null},
            {"id":"","name":"blank id is skipped"},
            {"name":"missing id is skipped"},
            "not-a-model",
            {"id":"epsilon","name":"Epsilon","go":{"monthly_usage":{"go":"12.5"}}}
        ]}"""
        val models = client.parseModels(raw)
        assertEquals(listOf("alpha", "beta", "gamma", "delta", "epsilon"), models.map { it.id })
        assertEquals(listOf("Alpha Model", "Beta Model", "gamma", "delta", "Epsilon"), models.map { it.name })
        assertEquals(15.0, models[0].monthlyQuota ?: -1.0, 1e-9)
        assertNull("go 为 null 表示免费", models[1].monthlyQuota)
        assertEquals(30.5, models[2].monthlyQuota ?: -1.0, 1e-9)
        assertNull("缺 go 表示免费", models[3].monthlyQuota)
        assertEquals("数字字符串也接受", 12.5, models[4].monthlyQuota ?: -1.0, 1e-9)
    }

    @Test
    fun parseModelsHandlesEmptyDataAndRejectsMissingData() {
        assertEquals(emptyList<OcgModel>(), client.parseModels("""{"data":[]}"""))
        assertTrue(failureMessage { client.parseModels("""{"object":"list"}""") }.contains("data"))
        assertTrue(failureMessage { client.parseModels("not json") }.contains("非 JSON"))
    }

    // ---------------------------------------------------------------- parseBalance

    @Test
    fun parseBalancePrefersCnyRowAndConvertsStringAmounts() {
        val raw = """{"is_available":true,"balance_infos":[
            {"currency":"USD","total_balance":"1.50","granted_balance":"0.50","topped_up_balance":"1.00"},
            {"currency":"CNY","total_balance":"23.45","granted_balance":"3.45","topped_up_balance":"20.00"}
        ]}"""
        val balance = client.parseBalance(raw)
        assertEquals("CNY", balance.currency)
        assertEquals(23.45, balance.total, 1e-9)
        assertEquals(3.45, balance.granted, 1e-9)
        assertEquals(20.0, balance.toppedUp, 1e-9)
    }

    @Test
    fun parseBalanceFallsBackToFirstRowAndDefaultsMissingAmountsToZero() {
        val usd = client.parseBalance(
            """{"balance_infos":[{"currency":"USD","total_balance":"9.99","granted_balance":1.5,"topped_up_balance":"9.99"}]}"""
        )
        assertEquals("USD", usd.currency)
        assertEquals(9.99, usd.total, 1e-9)
        assertEquals("数字金额也接受", 1.5, usd.granted, 1e-9)
        assertEquals(9.99, usd.toppedUp, 1e-9)

        val sparse = client.parseBalance("""{"balance_infos":[{"currency":"CNY","total_balance":"5.00"}]}""")
        assertEquals("CNY", sparse.currency)
        assertEquals(5.0, sparse.total, 1e-9)
        assertEquals(0.0, sparse.granted, 1e-9)
        assertEquals(0.0, sparse.toppedUp, 1e-9)

        assertTrue(
            failureMessage { client.parseBalance("""{"is_available":false,"balance_infos":[]}""") }.contains("balance_infos")
        )
        assertTrue(failureMessage { client.parseBalance("""{"is_available":false}""") }.contains("balance_infos"))
    }

    // ---------------------------------------------------------------- parseFx

    @Test
    fun parseFxReadsCnyRateFromBothSources() {
        val erApi = """{"result":"success","time_last_update_unix":1766500000,"rates":{"USD":1,"CNY":7.1234,"EUR":0.9}}"""
        assertEquals(7.1234, client.parseFx(erApi), 1e-9)
        val frankfurter = """{"amount":1.0,"base":"USD","date":"2026-12-23","rates":{"CNY":6.98}}"""
        assertEquals(6.98, client.parseFx(frankfurter), 1e-9)
    }

    @Test
    fun parseFxRejectsMissingOrInvalidCnyRate() {
        assertTrue(failureMessage { client.parseFx("""{"rates":{"USD":1.0}}""") }.contains("CNY"))
        assertTrue(failureMessage { client.parseFx("""{"rates":{"CNY":0}}""") }.contains("CNY"))
        assertTrue(failureMessage { client.parseFx("""{"rates":{"CNY":-1}}""") }.contains("CNY"))
        assertTrue(failureMessage { client.parseFx("""{"result":"error"}""") }.contains("rates"))
        assertTrue(failureMessage { client.parseFx("not json") }.contains("非 JSON"))
    }

    // ---------------------------------------------------------------- 内置快照与常量

    @Test
    fun builtInModelsMirrorGoDataSnapshot() {
        val models = OcgUsageClient.BUILT_IN_MODELS
        assertEquals("go-data.js 快照实际有 37 个模型", 37, models.size)
        assertEquals("id 不能重复", 37, models.map { it.id }.toSet().size)
        assertEquals("beam-free", models.first().id)
        assertEquals("text-embedding-3-small", models.last().id)

        val byId = models.associateBy { it.id }
        assertEquals("DeepSeek V4.1 Flash 1017", byId.getValue("deepseek-v4.1-flash").name)
        assertEquals(100.0, byId.getValue("deepseek-v4.1-flash").monthlyQuota ?: -1.0, 1e-9)
        assertEquals("DeepSeek V4 Pro", byId.getValue("deepseek-v4-pro").name)
        assertEquals(15.0, byId.getValue("deepseek-v4-pro").monthlyQuota ?: -1.0, 1e-9)
        assertEquals("GLM-5.3", byId.getValue("glm-5.3").name)
        assertEquals(200.0, byId.getValue("glm-5.3").monthlyQuota ?: -1.0, 1e-9)
        assertEquals("Qwen4 Max", byId.getValue("qwen4-max").name)
        assertEquals(15.0, byId.getValue("qwen4-max").monthlyQuota ?: -1.0, 1e-9)

        val free = models.filter { it.monthlyQuota == null }.map { it.id }
        assertEquals(listOf("beam-free", "hungerg-free", "hy4-flash-free", "iceman-contributor-free"), free)
        assertTrue(
            "其余模型都应有正的月度配额",
            models.filter { it.monthlyQuota != null }.all { (it.monthlyQuota ?: 0.0) > 0.0 },
        )
    }

    @Test
    fun constantsMatchReferenceEndpoints() {
        assertEquals("https://opencode.ai/zen/go/v1/usage", OcgUsageClient.USAGE_URL)
        assertEquals("https://opencode.ai/inference/go/v1/models", OcgUsageClient.MODELS_URL)
        assertEquals("https://api.deepseek.com/user/balance", OcgUsageClient.DEEPSEEK_BALANCE_URL)
        assertEquals(
            listOf(
                "https://open.er-api.com/v6/latest/USD",
                "https://api.frankfurter.app/latest?from=USD&to=CNY",
            ),
            OcgUsageClient.FX_URLS,
        )
        assertEquals(6.678179, OcgUsageClient.DEFAULT_FX_USD_CNY, 0.0)
    }

    @Test
    fun modelsRoundTripThroughSerialization() {
        val codec = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val account = OcgAccount(label = "主力", apiKey = "sk-test-only", enabled = false)
        val decodedAccount = codec.decodeFromString(
            OcgAccount.serializer(),
            codec.encodeToString(OcgAccount.serializer(), account),
        )
        assertEquals(account, decodedAccount)
        assertTrue("id 默认随机生成", account.id.toString().isNotBlank())

        val usage = OcgUsage(
            rolling = OcgUsageWindow(status = "active", percent = 12.5, resetsAt = "2026-12-24T00:00:00Z"),
            weekly = OcgUsageWindow(percent = 3.0),
        )
        val decodedUsage = codec.decodeFromString(
            OcgUsage.serializer(),
            codec.encodeToString(OcgUsage.serializer(), usage),
        )
        assertEquals(usage, decodedUsage)

        val model = OcgModel(id = "beam-free", name = "Beam Free", monthlyQuota = null)
        assertEquals(
            model,
            codec.decodeFromString(OcgModel.serializer(), codec.encodeToString(OcgModel.serializer(), model)),
        )

        val balance = OcgBalance(currency = "CNY", total = 1.0, granted = 0.0, toppedUp = 1.0)
        assertEquals(
            balance,
            codec.decodeFromString(OcgBalance.serializer(), codec.encodeToString(OcgBalance.serializer(), balance)),
        )
    }

    // ---------------------------------------------------------------- 不走网络的 fetch* 路径

    @Test
    fun blankApiKeyFailsFastWithoutNetwork() = runBlocking {
        val usageError = client.fetchUsage("   ").exceptionOrNull()
        assertTrue(usageError is IllegalArgumentException)
        assertEquals("API Key 为空", usageError?.message)

        val balanceError = client.fetchBalance("").exceptionOrNull()
        assertTrue(balanceError is IllegalArgumentException)
        assertEquals("API Key 为空", balanceError?.message)
    }
}
