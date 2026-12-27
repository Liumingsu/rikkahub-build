package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.voice.VoiceMicrophoneHandoff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #129 通话 > 语音唤醒的进程内麦克风归属约定（独立实例，不污染全局 shared）。 */
class VoiceMicrophoneHandoffTest {
    @Test
    fun `only one call token can own the microphone at a time`() {
        val h = VoiceMicrophoneHandoff()
        assertTrue(h.canWakeCapture())
        assertFalse(h.callOwnsMic())
        assertEquals(null, h.currentCallToken())

        assertTrue(h.acquireCall(1L))
        assertTrue(h.callOwnsMic())
        assertFalse("wake must not capture while a call owns the mic", h.canWakeCapture())
        assertEquals(1L, h.currentCallToken())

        // Same token is idempotent (e.g. re-entrant start path), another call is rejected.
        assertTrue(h.acquireCall(1L))
        assertFalse(h.acquireCall(2L))
        assertEquals(1L, h.currentCallToken())
        assertFalse(h.canWakeCapture())
    }

    @Test
    fun `release only clears the matching token`() {
        val h = VoiceMicrophoneHandoff()
        assertTrue(h.acquireCall(7L))
        h.releaseCall(8L)
        assertEquals(7L, h.currentCallToken())
        assertFalse(h.canWakeCapture())

        h.releaseCall(7L)
        assertFalse(h.callOwnsMic())
        assertTrue(h.canWakeCapture())
        assertEquals(null, h.currentCallToken())
        // Double release is harmless; the next call can acquire.
        h.releaseCall(7L)
        assertTrue(h.acquireCall(9L))
    }

    @Test
    fun `a new call can acquire after the previous owner releases and wake is allowed between calls`() {
        val h = VoiceMicrophoneHandoff()
        assertTrue(h.acquireCall(1L))
        h.releaseCall(1L)
        assertTrue(h.canWakeCapture())
        assertTrue(h.acquireCall(2L))
        assertFalse(h.canWakeCapture())
        h.releaseCall(1L) // stale release from the old owner
        assertEquals(2L, h.currentCallToken())
    }
}
