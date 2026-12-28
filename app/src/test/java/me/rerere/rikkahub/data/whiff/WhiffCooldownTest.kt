package me.rerere.rikkahub.data.whiff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiffCooldownTest {
    @Test
    fun `keys stay on cooldown for six hours then expire`() {
        val now = 1_000L
        val raw = WhiffCooldown.merged(null, listOf("archive:u1", "cloud:hash"), now)
        assertEquals(
            setOf("archive:u1", "cloud:hash"),
            WhiffCooldown.active(raw, now + WhiffCooldown.HOLD_MS - 1),
        )
        assertTrue(WhiffCooldown.active(raw, now + WhiffCooldown.HOLD_MS).isEmpty())
    }

    @Test
    fun `malformed future and expired lines are ignored`() {
        val now = 10_000_000L
        val raw = listOf(
            "not-a-line",
            "bad\tkey",
            "${now - WhiffCooldown.HOLD_MS}\ttoo-old",
            "${now + 120_000L}\tclock-skew",
            "${now - 1_000L}\tok",
        ).joinToString("\n")
        assertEquals(setOf("ok"), WhiffCooldown.active(raw, now))
    }

    @Test
    fun `new keys are capped and the oldest are dropped first`() {
        val now = 1_000L
        val keys = (1..WhiffCooldown.MAX_ENTRIES + 20).map { "k:$it" }
        val raw = WhiffCooldown.merged(null, keys, now)
        val active = WhiffCooldown.active(raw, now)
        assertEquals(WhiffCooldown.MAX_ENTRIES, active.size)
        assertFalse(active.contains("k:1"))
        assertTrue(active.contains("k:${WhiffCooldown.MAX_ENTRIES + 20}"))
    }

    @Test
    fun `showing a key again refreshes its cooldown`() {
        val first = 1_000L
        val second = first + 3L * 60 * 60 * 1000
        val raw1 = WhiffCooldown.merged(null, listOf("archive:u1"), first)
        val raw2 = WhiffCooldown.merged(raw1, listOf("archive:u1"), second)
        assertTrue(WhiffCooldown.active(raw2, first + WhiffCooldown.HOLD_MS).contains("archive:u1"))
        assertTrue(WhiffCooldown.active(raw2, second + WhiffCooldown.HOLD_MS).isEmpty())
    }
}
