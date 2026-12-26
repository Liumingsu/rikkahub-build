package me.rerere.rikkahub.data.mediagen

import me.rerere.mediagen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：费用估算与展示。
 *
 * 重点：应用不内置价格；未配置价目时 [WorkshopCost.amount] 必须为 null，展示必须是「未知（…）」而不是 0。
 */
class WorkshopCostTest {
    private val imageRule = WorkshopPriceRule(
        providerId = "provider",
        modelId = "image-model",
        unitAmount = 0.5,
        currency = "CNY",
        per = "image",
    )

    @Test
    fun `missing price rule is unknown and never displayed as zero`() {
        val cost = WorkshopPriceBook().estimate(MediaKind.IMAGE, "provider", "image-model", count = 4)

        assertFalse(cost.isKnown)
        assertNull(cost.amount)
        val text = cost.display()
        assertTrue(text, text.startsWith("未知（"))
        assertFalse(text, text.contains("¥"))
        assertFalse(text, text.contains("0.00"))
    }

    @Test
    fun `explicit zero and non-finite costs are unknown`() {
        val zero = WorkshopCost(amount = 0.0)
        val negative = WorkshopCost(amount = -3.0)
        val nan = WorkshopCost(amount = Double.NaN)
        val infinite = WorkshopCost(amount = Double.POSITIVE_INFINITY)

        assertFalse(zero.isKnown)
        assertFalse(negative.isKnown)
        assertFalse(nan.isKnown)
        assertFalse(infinite.isKnown)
        listOf(zero, negative, nan, infinite).forEach { cost ->
            assertTrue(cost.display(), cost.display().startsWith("未知（"))
        }
    }

    @Test
    fun `image price multiplies by requested count`() {
        val book = WorkshopPriceBook(listOf(imageRule))

        val four = book.estimate(MediaKind.IMAGE, "provider", "image-model", count = 4)

        assertTrue(four.isKnown)
        assertNotNull(four.amount)
        assertEquals(2.0, four.amount!!, 1e-9)
        assertTrue(four.display(), four.display().contains("≈ ¥2.00"))
        assertTrue(four.display(), four.display().contains("4 张"))
    }

    @Test
    fun `invalid rules are skipped and fall through to the next valid rule`() {
        val book = WorkshopPriceBook(
            listOf(
                imageRule.copy(unitAmount = 0.0),
                imageRule.copy(unitAmount = -1.0),
                imageRule.copy(unitAmount = Double.NaN),
                imageRule.copy(unitAmount = 0.25),
            ),
        )

        val cost = book.estimate(MediaKind.IMAGE, "provider", "image-model", count = 2)

        assertTrue(cost.isKnown)
        assertEquals(0.5, cost.amount!!, 1e-9)
    }

    @Test
    fun `only invalid rules produce unknown rather than zero`() {
        val book = WorkshopPriceBook(listOf(imageRule.copy(unitAmount = 0.0)))

        val cost = book.estimate(MediaKind.IMAGE, "provider", "image-model", count = 3)

        assertFalse(cost.isKnown)
        assertNull(cost.amount)
        assertTrue(cost.display(), cost.display().startsWith("未知（"))
    }

    @Test
    fun `price rule matches provider and model exactly`() {
        val book = WorkshopPriceBook(listOf(imageRule))

        val otherProvider = book.estimate(MediaKind.IMAGE, "other", "image-model", count = 1)
        val otherModel = book.estimate(MediaKind.IMAGE, "provider", "other-model", count = 1)

        assertFalse(otherProvider.isKnown)
        assertFalse(otherModel.isKnown)
    }

    @Test
    fun `video task price is a flat amount regardless of count`() {
        val rule = WorkshopPriceRule(
            providerId = "provider",
            modelId = "video-model",
            unitAmount = 1.8,
            per = "task",
        )
        val book = WorkshopPriceBook(listOf(rule))

        val cost = book.estimate(MediaKind.VIDEO, "provider", "video-model", count = 4, durationSeconds = 10)

        assertTrue(cost.isKnown)
        assertEquals(1.8, cost.amount!!, 1e-9)
        assertTrue(cost.display(), cost.display().contains("≈ ¥1.80"))
    }

    @Test
    fun `video per-second price requires a known duration`() {
        val rule = WorkshopPriceRule(
            providerId = "provider",
            modelId = "video-model",
            unitAmount = 0.3,
            currency = "USD",
            per = "second",
        )
        val book = WorkshopPriceBook(listOf(rule))

        val unknownDuration = book.estimate(MediaKind.IMAGE, "provider", "video-model", durationSeconds = null)
        val autoDuration = book.estimate(MediaKind.IMAGE, "provider", "video-model", durationSeconds = -1)
        val sixSeconds = book.estimate(MediaKind.VIDEO, "provider", "video-model", durationSeconds = 6)

        assertFalse(unknownDuration.isKnown)
        assertFalse(autoDuration.isKnown)
        assertTrue(unknownDuration.display(), unknownDuration.display().startsWith("未知（"))
        assertTrue(sixSeconds.isKnown)
        assertEquals(1.8, sixSeconds.amount!!, 1e-9)
        assertTrue(sixSeconds.display(), sixSeconds.display().contains("≈ $1.80"))
    }

    @Test
    fun `unknown currency falls back to code prefix`() {
        val book = WorkshopPriceBook(listOf(imageRule.copy(currency = "EUR")))

        val cost = book.estimate(MediaKind.IMAGE, "provider", "image-model", count = 1)

        assertTrue(cost.display(), cost.display().contains("≈ EUR 0.50"))
    }
}
