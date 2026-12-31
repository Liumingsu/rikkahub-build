package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #129 通话音频门控的纯 JVM 单测：不依赖 Android，时钟由测试注入。
 * 覆盖：接通前/播放中/尾音期/后台/焦点中断/外放 AEC/耳机/路线级验证/半双工回退。
 */
class VoiceAudioGateTest {
    private var now = 1_000L
    private val gate = VoiceAudioGate { now }

    private fun state() = gate.state.value

    private fun holdNames(): List<VoiceGateHold> = state().holdReasons(now)

    @Test
    fun `capture is denied before the call starts and after it ends`() {
        assertFalse(state().captureAllowed(now))
        assertEquals(listOf(VoiceGateHold.CALL_INACTIVE), holdNames())

        gate.beginCall(focusRequired = false)
        assertTrue(state().callActive)
        assertTrue(state().captureAllowed(now))

        gate.endCall()
        assertFalse(state().captureAllowed(now))
        assertEquals(listOf(VoiceGateHold.CALL_INACTIVE), holdNames())
    }

    @Test
    fun `half-duplex blocks capture while playing and during the tail window`() {
        gate.beginCall(focusRequired = false)
        now = 1_000L
        gate.setPlayerPlayback(true)
        assertTrue(state().playbackActive)
        assertFalse(state().captureAllowed(now))
        assertEquals(
            listOf(
                VoiceGateHold.PLAYBACK_ACTIVE,
                VoiceGateHold.ACOUSTIC_NOT_VERIFIED,
                VoiceGateHold.ECHO_PATH_UNCONTROLLED,
            ),
            holdNames(),
        )

        now = 1_200L
        gate.setPlayerPlayback(false)
        assertEquals(1_200L + VoiceAudioGate.PLAYBACK_TAIL_MS, state().playbackTailUntilMs)
        assertFalse(state().captureAllowed(now))
        assertEquals(
            listOf(
                VoiceGateHold.PLAYBACK_TAIL,
                VoiceGateHold.ACOUSTIC_NOT_VERIFIED,
                VoiceGateHold.ECHO_PATH_UNCONTROLLED,
            ),
            holdNames(),
        )

        now = 1_200L + VoiceAudioGate.PLAYBACK_TAIL_MS - 1L
        assertFalse("tail must be honored up to the last millisecond", state().captureAllowed(now))
        now = 1_200L + VoiceAudioGate.PLAYBACK_TAIL_MS
        assertTrue("capture reopens when the tail expires", state().captureAllowed(now))
    }

    @Test
    fun `two playback owners never start the tail while the other is still active`() {
        gate.beginCall(focusRequired = false)
        now = 2_000L
        gate.setReplyPlayback(true)
        gate.setPlayerPlayback(true)

        // Reply finished, but the real TTS player is still producing audio: no tail yet.
        gate.setReplyPlayback(false)
        assertTrue(state().playbackActive)
        assertEquals(0L, state().playbackTailUntilMs)
        assertFalse(state().captureAllowed(now))

        // The last owner releases: only now does the tail begin.
        now = 2_300L
        gate.setPlayerPlayback(false)
        assertFalse(state().playbackActive)
        assertEquals(2_300L + VoiceAudioGate.PLAYBACK_TAIL_MS, state().playbackTailUntilMs)
        assertFalse(state().captureAllowed(now))

        // A new playback before the tail expires cancels the pending tail and blocks again.
        now = 2_400L
        gate.setPlayerPlayback(true)
        assertEquals(0L, state().playbackTailUntilMs)
        assertFalse(state().captureAllowed(now))
        assertFalse(state().captureAllowed(now + 10_000L))
    }

    @Test
    fun `playback updates are ignored before the call is active`() {
        gate.setReplyPlayback(true)
        gate.setPlayerPlayback(true)
        assertFalse(state().playbackActive)
        assertFalse(state().captureAllowed(now))
        assertEquals(0L, state().playbackTailUntilMs)
        // beginCall starts from a clean playback slate.
        gate.beginCall(focusRequired = false)
        assertFalse(state().playbackActive)
        assertTrue(state().captureAllowed(now))
    }

    @Test
    fun `beginCall resets call-scoped fields but keeps verified routes`() {
        gate.beginCall(focusRequired = false)
        gate.setVerifiedRoutes(setOf(VoiceOutputRoute.SPEAKER))
        gate.setRoute(VoiceOutputRoute.SPEAKER)
        gate.setPlayerPlayback(true)
        gate.endCall()

        gate.beginCall(focusRequired = false)
        assertEquals(setOf(VoiceOutputRoute.SPEAKER), state().verifiedRoutes)
        assertFalse(state().playbackActive)
        assertEquals(0L, state().playbackTailUntilMs)
        assertEquals(VoiceOutputRoute.UNKNOWN, state().route)
    }

    @Test
    fun `background host cannot capture even when hands-free`() {
        grantVerifiedSpeakerHandsFree()
        assertTrue(state().captureAllowed(now))

        gate.setForeground(false)
        assertFalse(state().captureAllowed(now))
        assertTrue(holdNames().contains(VoiceGateHold.HOST_BACKGROUND))
        assertTrue(state().callActive)

        gate.setForeground(true)
        assertTrue(state().captureAllowed(now))
        assertFalse(holdNames().contains(VoiceGateHold.HOST_BACKGROUND))
    }

    @Test
    fun `focus is required when requested and blocks capture until granted`() {
        gate.beginCall(focusRequired = true)
        assertFalse(state().captureAllowed(now))
        assertTrue(holdNames().contains(VoiceGateHold.FOCUS_UNAVAILABLE))

        gate.onFocusEvent(VoiceFocusEvent.GRANTED)
        assertEquals(VoiceFocusState.HELD, state().focus)
        assertTrue(state().captureAllowed(now))

        gate.onFocusEvent(VoiceFocusEvent.TRANSIENT_LOSS)
        assertEquals(VoiceFocusState.TRANSIENT_PAUSE, state().focus)
        assertFalse(state().captureAllowed(now))
        assertTrue(holdNames().contains(VoiceGateHold.FOCUS_PAUSED))

        gate.onFocusEvent(VoiceFocusEvent.GAIN)
        assertEquals(VoiceFocusState.HELD, state().focus)
        assertTrue(state().captureAllowed(now))
    }

    @Test
    fun `permanent focus loss needs an explicit user resume and ignores late gain`() {
        gate.beginCall(focusRequired = true)
        gate.onFocusEvent(VoiceFocusEvent.GRANTED)
        gate.onFocusEvent(VoiceFocusEvent.PERMANENT_LOSS)
        assertEquals(VoiceFocusState.PERMANENT_LOST, state().focus)
        assertTrue(state().focusPermanentlyLost)
        assertFalse(state().captureAllowed(now))

        // A transient loss or a late GAIN/GRANTED must not resurrect the session.
        gate.onFocusEvent(VoiceFocusEvent.GAIN)
        gate.onFocusEvent(VoiceFocusEvent.GRANTED)
        gate.onFocusEvent(VoiceFocusEvent.TRANSIENT_LOSS)
        assertEquals(VoiceFocusState.PERMANENT_LOST, state().focus)
        assertFalse(state().captureAllowed(now))

        gate.onFocusEvent(VoiceFocusEvent.USER_RESUME_GRANTED)
        assertEquals(VoiceFocusState.HELD, state().focus)
        assertTrue(state().captureAllowed(now))
    }

    @Test
    fun `focus events are ignored before the call begins`() {
        gate.onFocusEvent(VoiceFocusEvent.PERMANENT_LOSS)
        assertEquals(VoiceFocusState.NONE, state().focus)
        gate.beginCall(focusRequired = true)
        assertEquals(VoiceFocusState.NONE, state().focus)
    }

    @Test
    fun `speaker route needs live AEC on the voice communication source plus local verification`() {
        gate.beginCall(focusRequired = false)
        gate.setRoute(VoiceOutputRoute.SPEAKER)
        // System claims support, but the effect is not active yet.
        gate.setAcoustic(
            captureSource = VoiceCaptureSource.VOICE_COMMUNICATION,
            echoCancelerSupported = true,
            echoCancelerActive = false,
            noiseSuppressorSupported = true,
            noiseSuppressorActive = false,
        )
        assertFalse(state().echoPathControlled)
        assertEquals(VoiceBargeInMode.HALF_DUPLEX, state().bargeInMode)
        assertFalse(state().handsFreeTestAvailable)

        // Noise suppression alone must never unlock hands-free.
        gate.setAcoustic(
            captureSource = VoiceCaptureSource.VOICE_COMMUNICATION,
            echoCancelerSupported = true,
            echoCancelerActive = false,
            noiseSuppressorSupported = true,
            noiseSuppressorActive = true,
        )
        assertFalse(state().echoPathControlled)
        assertEquals(VoiceBargeInMode.HALF_DUPLEX, state().bargeInMode)

        // AEC active on a non-VOICE_COMMUNICATION source is not trusted either.
        gate.setAcoustic(
            captureSource = VoiceCaptureSource.OTHER,
            echoCancelerSupported = true,
            echoCancelerActive = true,
            noiseSuppressorSupported = true,
            noiseSuppressorActive = true,
        )
        assertFalse(state().echoPathControlled)
        assertEquals(VoiceBargeInMode.HALF_DUPLEX, state().bargeInMode)

        // Proper source + active AEC: echo path controlled, but still not verified on this device.
        gate.setAcoustic(
            captureSource = VoiceCaptureSource.VOICE_COMMUNICATION,
            echoCancelerSupported = true,
            echoCancelerActive = true,
            noiseSuppressorSupported = true,
            noiseSuppressorActive = true,
        )
        assertTrue(state().echoPathControlled)
        assertEquals(VoiceBargeInMode.HALF_DUPLEX, state().bargeInMode)
        assertTrue(state().handsFreeTestAvailable)
        gate.setPlayerPlayback(true)
        assertFalse("unverified AEC must stay half-duplex during playback", state().captureAllowed(now))

        // Verified on this route: hands-free, capture is allowed even while the reply is playing.
        gate.setVerifiedRoutes(setOf(VoiceOutputRoute.SPEAKER))
        assertTrue(state().deviceVerified)
        assertEquals(VoiceBargeInMode.HANDS_FREE, state().bargeInMode)
        assertFalse(state().handsFreeTestAvailable)
        assertTrue(state().captureAllowed(now))
        assertTrue(holdNames().isEmpty())
        gate.setPlayerPlayback(false)
        assertEquals("hands-free does not need a tail window", 0L, state().playbackTailUntilMs)
    }

    @Test
    fun `verification is per current route and unknown routes are never verified`() {
        gate.beginCall(focusRequired = false)
        gate.setRoute(VoiceOutputRoute.SPEAKER)
        gate.setAcoustic(
            captureSource = VoiceCaptureSource.VOICE_COMMUNICATION,
            echoCancelerSupported = true,
            echoCancelerActive = true,
            noiseSuppressorSupported = false,
            noiseSuppressorActive = false,
        )
        gate.setVerifiedRoutes(setOf(VoiceOutputRoute.HEADSET))
        assertFalse("headset verification must not unlock the speaker", state().deviceVerified)
        assertEquals(VoiceBargeInMode.HALF_DUPLEX, state().bargeInMode)
        assertTrue(state().handsFreeTestAvailable)
        gate.setPlayerPlayback(true)
        assertFalse(state().captureAllowed(now))

        // Switching to a verified headset unlocks hands-free through physical isolation.
        gate.setRoute(VoiceOutputRoute.HEADSET)
        assertTrue(state().deviceVerified)
        assertTrue(state().echoPathControlled)
        assertEquals(VoiceBargeInMode.HANDS_FREE, state().bargeInMode)
        assertTrue(state().captureAllowed(now))

        // Unknown route drops the verification.
        gate.setRoute(VoiceOutputRoute.UNKNOWN)
        assertFalse(state().deviceVerified)
        assertEquals(VoiceBargeInMode.HALF_DUPLEX, state().bargeInMode)
        assertFalse(state().captureAllowed(now))
        assertFalse(state().handsFreeTestAvailable)
    }

    @Test
    fun `verifying speaker without a controlled echo path does not unlock hands-free`() {
        gate.beginCall(focusRequired = false)
        gate.setRoute(VoiceOutputRoute.SPEAKER)
        gate.setVerifiedRoutes(setOf(VoiceOutputRoute.SPEAKER))
        assertTrue(state().deviceVerified)
        assertFalse(state().echoPathControlled)
        assertEquals(VoiceBargeInMode.HALF_DUPLEX, state().bargeInMode)
        assertFalse(state().handsFreeTestAvailable)

        gate.setPlayerPlayback(true)
        assertFalse(state().captureAllowed(now))
        assertEquals(
            listOf(VoiceGateHold.PLAYBACK_ACTIVE, VoiceGateHold.ECHO_PATH_UNCONTROLLED),
            holdNames(),
        )
    }

    @Test
    fun `listening flag is diagnostic only and does not deadlock capture`() {
        gate.beginCall(focusRequired = false)
        gate.setListening(false)
        assertFalse(state().listening)
        assertTrue(state().captureAllowed(now))
        gate.setListening(true)
        assertTrue(state().listening)
        gate.endCall()
        assertFalse("endCall clears listening", state().listening)
    }

    @Test
    fun `acoustic snapshot is ignored when no call is active`() {
        gate.setAcoustic(
            captureSource = VoiceCaptureSource.VOICE_COMMUNICATION,
            echoCancelerSupported = true,
            echoCancelerActive = true,
            noiseSuppressorSupported = true,
            noiseSuppressorActive = true,
        )
        gate.setRoute(VoiceOutputRoute.HEADSET)
        assertEquals(VoiceCaptureSource.NONE, state().captureSource)
        assertFalse(state().echoCancelerActive)
        assertEquals(VoiceOutputRoute.UNKNOWN, state().route)
    }

    private fun grantVerifiedSpeakerHandsFree() {
        gate.beginCall(focusRequired = false)
        gate.setRoute(VoiceOutputRoute.SPEAKER)
        gate.setAcoustic(
            captureSource = VoiceCaptureSource.VOICE_COMMUNICATION,
            echoCancelerSupported = true,
            echoCancelerActive = true,
            noiseSuppressorSupported = true,
            noiseSuppressorActive = true,
        )
        gate.setVerifiedRoutes(setOf(VoiceOutputRoute.SPEAKER))
        assertEquals(VoiceBargeInMode.HANDS_FREE, state().bargeInMode)
    }
}
