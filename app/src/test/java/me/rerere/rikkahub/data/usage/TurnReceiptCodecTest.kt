package me.rerere.rikkahub.data.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回合小票（027）持久化编解码的纯 JVM 测试：往返无损、未知字段忽略、坏数据不崩溃、
 * 旧/缺省字段回退默认值、null 未知项不被写成 0。不依赖 Android / SharedPreferences。
 * 本次未执行（无 Android SDK / gradle 缓存）。
 */
class TurnReceiptCodecTest {

    private val entry = TurnReceiptEntry(
        id = "turn:conv-1:t1",
        conversationId = "conv-1",
        assistantMessageId = "msg-1",
        startedAtMs = 1_700_000_000_000L,
        finishedAtMs = 1_700_000_012_345L,
        elapsedMs = 12_345L,
        generationTimeMs = 9_000L,
        toolDurationMs = 1_500L,
        stepCount = 2,
        model = TurnModelRef(
            providerId = "p1",
            providerKind = "openai",
            providerName = "Provider One",
            modelId = "gpt-x",
            modelDisplayName = "GPT X",
        ),
        modelCallCount = 2,
        calls = listOf(
            TurnReceiptCall(
                index = 1,
                startedAtMs = 1_700_000_000_000L,
                finishedAtMs = 1_700_000_005_000L,
                elapsedMs = 5_000L,
                generationTimeMs = 4_000L,
                promptTokens = 1_000,
                completionTokens = 200,
                cachedTokens = null, // 未知 → 不应落成 0
                totalTokens = 1_200,
                streamed = true,
            ),
            TurnReceiptCall(
                index = 2,
                startedAtMs = 1_700_000_006_000L,
                finishedAtMs = 1_700_000_012_345L,
                promptTokens = 1_500,
                completionTokens = 350,
                totalTokens = 1_850,
                streamed = false,
            ),
        ),
        aggregatedUsage = TurnTokenSnapshot(
            promptTokens = 2_500,
            completionTokens = 550,
            totalTokens = 3_050,
            cachedTokens = null,
            reasoningTokens = null,
        ),
        promptTokens = 2_500,
        completionTokens = 550,
        totalTokens = 3_050,
        cachedTokens = null,
        reasoningTokens = null,
        cacheWriteTokens = null,
        toolCount = 1,
        toolTimedCount = 1,
        imageInputCount = 1,
        imageInputEstimatedTokens = 1_024,
        noticeCount = 0,
        streamed = true,
        interrupted = false,
        provisional = false,
        status = TurnReceiptStatus.COMPLETED,
        receiptKind = TurnReceiptKind.RUNTIME,
        source = TurnReceiptSource.RUNTIME,
    )

    private val settings = TurnReceiptSettings(
        displayCurrency = TurnCurrency.CNY,
        usdToCnyRate = "7.25", // 字符串原文保真，不经 Double
        priceBook = TurnPriceBook(
            currency = TurnCurrency.USD,
            rules = listOf(
                TurnModelPriceRule(
                    providerId = "p1",
                    providerName = "Provider One",
                    modelId = "gpt-x",
                    modelDisplayName = "GPT X",
                    inputPerMillion = "3",
                    outputPerMillion = "15",
                    cachedInputPerMillion = "0.3",
                    reasoningOutputPerMillion = "20",
                ),
            ),
        ),
        manualPrices = mapOf(
            "conv-manual" to TurnManualPrice(
                mode = TurnManualPriceMode.FIXED_PER_TURN,
                currency = TurnCurrency.CNY,
                inputPrice = "1.25",
                outputPrice = "0.75",
            ),
        ),
    )

    @Test
    fun entries_roundTrip_lossless_includingNullUnknowns() {
        val json = TurnReceiptCodec.encodeEntries(listOf(entry))
        assertTrue(json.contains("\"version\":1"))
        // explicitNulls=false：未知（null）字段不写出，读取后仍为 null，而不是 0
        assertFalse(json.contains("\"cachedTokens\":0"))
        assertFalse(json.contains("\"reasoningTokens\":0"))
        assertFalse(json.contains("\"cacheWriteTokens\":0"))
        val decoded = TurnReceiptCodec.decodeEntries(json)
        assertNotNull(decoded)
        assertEquals(listOf(entry), decoded)
        assertEquals(entry.aggregatedUsage, decoded!!.single().aggregatedUsage)
        assertNull(decoded.single().cachedTokens)
        assertNull(decoded.single().cachedTokens?.let { 0 })
        assertNull(decoded.single().calls[0].cachedTokens)
        assertEquals(TurnReceiptKind.RUNTIME, decoded.single().receiptKind)
        assertEquals(TurnReceiptSource.RUNTIME, decoded.single().source)
    }

    @Test
    fun emptyCollections_roundTripAsEmptyNotNull() {
        assertEquals(emptyList<TurnReceiptEntry>(), TurnReceiptCodec.decodeEntries(TurnReceiptCodec.encodeEntries(emptyList())))
        assertEquals(emptyMap<String, TurnReceiptEntry>(), TurnReceiptCodec.decodePending(TurnReceiptCodec.encodePending(emptyMap())))
    }

    @Test
    fun settings_roundTrip_keepsPriceStringVerbatim_andDefaultsDoNotInventRate() {
        val json = TurnReceiptCodec.encodeSettings(settings)
        val decoded = TurnReceiptCodec.decodeSettings(json)
        assertEquals(settings, decoded)
        assertEquals("7.25", decoded!!.usdToCnyRate) // 原样字符串，不变成 7.250000 / Double 误差
        assertEquals("0.3", decoded.priceBook.rules.single().cachedInputPerMillion)
        assertEquals("1.25", decoded.manualPrices.getValue("conv-manual").inputPrice)

        val defaults = TurnReceiptSettings()
        val decodedDefaults = TurnReceiptCodec.decodeSettings(TurnReceiptCodec.encodeSettings(defaults))
        assertEquals(TurnCurrency.USD, decodedDefaults!!.displayCurrency)
        assertEquals("", decodedDefaults.usdToCnyRate) // 空 = 未填；不是 7.2 / 1.0 之类的猜测值
        assertTrue(decodedDefaults.priceBook.rules.isEmpty())
        assertTrue(decodedDefaults.manualPrices.isEmpty())
        assertTrue(decodedDefaults.saveReceipts) // 默认保存回合小票

        // 关闭保存可往返；其余字段不变
        val off = TurnReceiptSettings(saveReceipts = false, displayCurrency = TurnCurrency.CNY, usdToCnyRate = "7.2")
        val decodedOff = TurnReceiptCodec.decodeSettings(TurnReceiptCodec.encodeSettings(off))
        assertEquals(off, decodedOff)
        assertFalse(decodedOff!!.saveReceipts)
    }

    @Test
    fun legacyJson_missingNewFields_fallsBackToDefaults() {
        // 只有 displayCurrency 的"旧版本"设置 JSON：新字段应走默认值（USD、空汇率、空价目）
        val decoded = TurnReceiptCodec.decodeSettings("""{"displayCurrency":"CNY"}""")
        assertNotNull(decoded)
        assertEquals("CNY", decoded!!.displayCurrency)
        assertEquals("", decoded.usdToCnyRate)
        assertTrue(decoded.priceBook.rules.isEmpty())
        assertTrue(decoded.manualPrices.isEmpty())
        assertTrue(decoded.saveReceipts) // 旧版本 JSON 没有 saveReceipts 字段 → 默认 true（保持保存）

        // 旧条目/缺字段（无 kind/source/status/aggregatedUsage）→ 默认 RUNTIME / COMPLETED，未知 usage 仍为 null
        val oldEntry = TurnReceiptCodec.decodeEntries(
            """{"version":1,"entries":[{"id":"turn:c:t","conversationId":"c","startedAtMs":1,"model":{"modelId":"gpt-x"},"promptTokens":10}]}""",
        )
        assertNotNull(oldEntry)
        val e = oldEntry!!.single()
        assertEquals(TurnReceiptKind.RUNTIME, e.receiptKind)
        assertEquals(TurnReceiptSource.RUNTIME, e.source)
        assertEquals(TurnReceiptStatus.COMPLETED, e.status)
        assertEquals(10, e.promptTokens)
        assertNull(e.totalTokens)
        assertNull(e.aggregatedUsage)
        assertTrue(e.calls.isEmpty())
        assertEquals("gpt-x", e.model?.modelId)
    }

    @Test
    fun unknownFields_areIgnored_notFatal() {
        val decoded = TurnReceiptCodec.decodeSettings(
            """{"displayCurrency":"USD","usdToCnyRate":"7.2","futureField":{"a":1},"priceBook":{"currency":"USD","rules":[],"extra":[1,2,3]}}""",
        )
        assertNotNull(decoded)
        assertEquals("7.2", decoded!!.usdToCnyRate)

        val entries = TurnReceiptCodec.decodeEntries(
            """{"version":99,"futureTop":true,"entries":[{"id":"x","conversationId":"c","startedAtMs":1,"futureEntryField":"ignored","newUsageField":42}]}""",
        )
        assertNotNull(entries)
        assertEquals("x", entries!!.single().id)
    }

    @Test
    fun corruptOrBlankInput_returnsNull_notCrashes_andNeverFabricatesEmpty() {
        assertNull(TurnReceiptCodec.decodeFile(null))
        assertNull(TurnReceiptCodec.decodeFile(""))
        assertNull(TurnReceiptCodec.decodeFile("   "))
        assertNull(TurnReceiptCodec.decodeFile("{not-json"))
        assertNull(TurnReceiptCodec.decodeFile("[1,2,3]"))
        assertNull(TurnReceiptCodec.decodeFile("""{"entries":"oops"}"""))
        assertNull(TurnReceiptCodec.decodeEntries("{{{"))

        assertNull(TurnReceiptCodec.decodeSettings(null))
        assertNull(TurnReceiptCodec.decodeSettings(""))
        assertNull(TurnReceiptCodec.decodeSettings("{broken"))
        assertNull(TurnReceiptCodec.decodeSettings("\"just a string\""))
        assertNull(TurnReceiptCodec.decodeSettings("""{"usdToCnyRate":{"nested":1}}"""))

        assertNull(TurnReceiptCodec.decodePending(null))
        assertNull(TurnReceiptCodec.decodePending(""))
        assertNull(TurnReceiptCodec.decodePending("not-json"))
        assertNull(TurnReceiptCodec.decodePending("[]"))
    }

    @Test
    fun pending_roundTrip_provisionalStreamingEntry() {
        val streaming = entry.copy(
            id = "turn:conv-1:t9",
            finishedAtMs = null,
            elapsedMs = 2_000L,
            generationTimeMs = null,
            aggregatedUsage = null,
            promptTokens = null,
            completionTokens = null,
            totalTokens = null,
            streamed = true,
            provisional = true,
            status = TurnReceiptStatus.COMPLETED,
            calls = listOf(
                TurnReceiptCall(index = 1, startedAtMs = 1_700_000_000_000L, streamed = true, generationTimeMs = null),
            ),
            stepCount = 1,
            modelCallCount = 1,
        )
        val awaiting = entry.copy(
            id = "turn:conv-1:t10",
            provisional = true,
            status = TurnReceiptStatus.AWAITING_APPROVAL,
            finishedAtMs = null,
            elapsedMs = 3_000L,
            generationTimeMs = null,
            aggregatedUsage = null,
            promptTokens = null,
            completionTokens = null,
            totalTokens = null,
            toolCount = 1,
            toolTimedCount = 0,
            toolDurationMs = null,
        )
        val map = mapOf("conv-1:t9" to streaming, "conv-1:t10" to awaiting)
        val json = TurnReceiptCodec.encodePending(map)
        val decoded = TurnReceiptCodec.decodePending(json)
        assertEquals(map, decoded)
        assertTrue(decoded!!.getValue("conv-1:t9").provisional)
        assertEquals(TurnReceiptStatus.AWAITING_APPROVAL, decoded.getValue("conv-1:t10").status)
        assertNull(decoded.getValue("conv-1:t10").totalTokens)
        assertNull(decoded.getValue("conv-1:t10").finishedAtMs)
        // 待审批条目读出来与完整条目用同一套字段，可原样落回会话账本
        assertEquals(awaiting, decoded.getValue("conv-1:t10"))
    }
}
