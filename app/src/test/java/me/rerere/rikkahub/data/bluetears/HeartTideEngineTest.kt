package me.rerere.rikkahub.data.bluetears

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeartTideEngineTest {
    private val hour = 3_600_000L

    @Test
    fun `first settle seeds all gauges and logs wake`() {
        val now = 1_000_000_000L
        val state = HeartTideEngine.settle(
            previous = HeartTideState(),
            signals = HeartTideSignals(lastTalkAt = now - 1_000L),
            now = now,
        )

        assertTrue(state.on)
        assertTrue(state.seeded)
        assertEquals(16, state.gauges.toMap().size)
        assertTrue(state.gauges.toMap().values.all { it in 0f..100f })
        assertEquals("wake", state.log.first().kind)
        assertEquals(now, state.settledAt)
        assertEquals(now - 1_000L, state.talkedAt)
    }

    @Test
    fun `off state is not settled or logged`() {
        val previous = HeartTideState(on = false, settledAt = 123L, feltAt = 456L)
        val result = HeartTideEngine.settle(
            previous = previous,
            signals = HeartTideSignals(lastTalkAt = 999L, memoryCount = 9),
            now = 2_000_000_000L,
        )

        assertEquals(previous, result)
        assertFalse(result.on)
    }

    @Test
    fun `talk visit lowers possess and logs a visit`() {
        val now = 2_000_000_000L
        val previous = HeartTideState(
            seeded = true,
            settledAt = now - 4 * hour,
            signals = HeartTideSignals(lastTalkAt = now - 5 * hour),
        )

        val result = HeartTideEngine.settle(
            previous = previous,
            signals = HeartTideSignals(lastTalkAt = now),
            now = now,
        )

        assertEquals("visit", result.log.first().kind)
        assertTrue(result.log.first().changes.any { it.key == "possess" && it.by < 0 })
        assertTrue(result.gauges.possess < previous.gauges.possess)
        assertEquals(now, result.talkedAt)
    }

    @Test
    fun `new memory raises reflection and logs it`() {
        val now = 2_000_000_000L
        val previous = HeartTideState(
            seeded = true,
            settledAt = now - hour,
            signals = HeartTideSignals(memoryCount = 10),
        )

        val result = HeartTideEngine.settle(
            previous = previous,
            signals = HeartTideSignals(memoryCount = 12),
            now = now,
        )

        assertEquals("thought", result.log.first().kind)
        assertEquals("记住2件新事", result.log.first().title)
        assertTrue(result.log.first().changes.any { it.key == "reflection" && it.by > 0 })
        assertTrue(result.gauges.reflection > previous.gauges.reflection)
    }

    @Test
    fun `resume emits wake and does not replay offline events`() {
        val now = 2_000_000_000L
        val previous = HeartTideState(
            seeded = true,
            resumeBaselinePending = true,
            settledAt = now - 10 * hour,
            signals = HeartTideSignals(lastTalkAt = now - 9 * hour, memoryCount = 1),
            gauges = HeartTideGauges(reflection = 10f, possess = 80f),
        )

        val result = HeartTideEngine.settle(
            previous = previous,
            signals = HeartTideSignals(lastTalkAt = now, memoryCount = 5),
            now = now,
        )

        assertEquals("wake", result.log.first().kind)
        assertEquals("心潮回来了", result.log.first().title)
        assertTrue(result.log.none { it.kind == "visit" || it.kind == "thought" })
        assertFalse(result.resumeBaselinePending)
        assertEquals(now, result.talkedAt)
    }

    @Test
    fun `log keeps only the newest sixty entries`() {
        val now = 2_000_000_000L
        val oldLog = (0 until 60).map { index ->
            HeartTideLogEntry(
                at = now - 100_000L - index,
                kind = "drift",
                title = "old-$index",
            )
        }
        val previous = HeartTideState(
            seeded = true,
            settledAt = now - 60_000L,
            signals = HeartTideSignals(memoryCount = 1),
            log = oldLog,
        )

        val result = HeartTideEngine.settle(
            previous = previous,
            signals = HeartTideSignals(memoryCount = 2),
            now = now,
        )

        assertEquals(60, result.log.size)
        assertEquals("记住1件新事", result.log.first().title)
        assertEquals("old-58", result.log.last().title)
    }

    @Test
    fun `view factory exposes sixteen gauges and readable changes`() {
        val now = 2_000_000_000L
        val state = HeartTideState(
            seeded = true,
            settledAt = now,
            signals = HeartTideSignals(lastTalkAt = now - 60_000L),
            gauges = HeartTideGauges.Default,
            trends = mapOf("possess" to "落"),
            log = listOf(
                HeartTideLogEntry(
                    at = now,
                    kind = "visit",
                    title = "她来过",
                    changes = listOf(HeartTideLogChange("possess", -5)),
                ),
            ),
        )

        val view = HeartTideViewFactory.fromState(state)

        assertEquals(16, view.gauges.size)
        assertEquals("possess", view.gauges.first().key)
        assertEquals("落", view.gauges.first().trend)
        assertEquals(1, view.log.size)
        assertEquals("想她", view.log.first().changes.first().name)
        assertNotNull(view.mood)
        assertTrue(view.thoughts.isNotEmpty())
        assertTrue(view.thoughts.all { it.kind in setOf("flash", "lasting") && it.about.isNotBlank() })
        assertTrue(view.times.settled.isNotBlank())
        assertTrue(view.times.talked!!.isNotBlank())
    }
}
