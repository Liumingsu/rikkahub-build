package me.rerere.rikkahub.ui.pages.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.rerere.asr.ASRController
import me.rerere.asr.ASRState
import me.rerere.asr.ASRStatus
import me.rerere.asr.ASRVoiceTurn
import me.rerere.rikkahub.data.voice.VoiceMicrophoneHandoff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #129: drives the real [VoiceSessionController] loop with an in-memory recorder to prove the call-level
 * gate actually closes/reopens capture (not just that the pure state machine says so).
 *
 * Uses no Android classes and no audio bridge: focus is injected through the gateway events a bridge would
 * emit, so this covers controller wiring only. Real AEC/audio-focus behaviour remains a device acceptance item.
 */
class VoiceSessionGateIntegrationTest {
    private class FakeAsr : ASRController {
        override val state = MutableStateFlow(ASRState())
        var disposed = false
        override fun start(onTranscriptChange: (String) -> Unit) {
            state.value = ASRState(status = ASRStatus.Listening)
        }

        override fun pauseCapture() {}
        override fun stop() {}
        override fun dispose() { disposed = true }
        fun begin() { state.value = state.value.copy(voiceTurn = ASRVoiceTurn("a")) }
    }

    private class Rig {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val asrs = mutableListOf<FakeAsr>()
        val handoff = VoiceMicrophoneHandoff()
        val voice = VoiceSessionController(
            scope = scope,
            getString = { it.toString() },
            enqueueMessage = { CompletableDeferred() },
            handoff = handoff,
        )

        fun start() = voice.start(
            createAsr = { FakeAsr().also { asrs.add(it) } },
            speak = null,
            stopSpeaking = {},
        )

        suspend fun recorder(after: FakeAsr? = null): FakeAsr {
            awaitCondition {
                asrs.lastOrNull()?.let { it !== after && !it.disposed && it.state.value.status == ASRStatus.Listening } == true
            }
            return asrs.last()
        }

        fun close() {
            voice.stop()
            scope.cancel()
        }
    }

    @Test fun `capture stays closed before foreground and opens once host resumes`() = runBlocking<Unit> {
        val rig = Rig()
        try {
            rig.start()
            // Wrapper semantics: ON_STOP arrives before the delayed runner has created any recorder.
            rig.voice.setHostForeground(false)
            delay(350)
            assertTrue("no recorder while host is in background", rig.asrs.isEmpty())
            assertEquals(VoicePhase.Connecting, rig.voice.state.value.phase)
            assertEquals(VoiceGateHold.HOST_BACKGROUND, rig.voice.audioGate.state.value.holdReasons(rig.voice.audioGate.now()).first())
            assertFalse(rig.voice.audioGate.state.value.captureAllowed(rig.voice.audioGate.now()))

            rig.voice.setHostForeground(true)
            val first = rig.recorder()
            awaitCondition { rig.voice.state.value.phase == VoicePhase.Listening && rig.voice.audioGate.state.value.listening }
            assertFalse(first.disposed)
            assertEquals(1, rig.asrs.size)
        } finally { rig.close() }
    }

    @Test fun `background closes an active recorder, blocks reopen and foreground reopens a fresh one`() = runBlocking<Unit> {
        val rig = Rig()
        try {
            rig.start()
            val first = rig.recorder()
            awaitCondition { rig.voice.audioGate.state.value.listening }

            rig.voice.setHostForeground(false)
            awaitCondition { first.disposed }
            delay(200)
            assertEquals("background must not immediately reopen a recorder", 1, rig.asrs.size)
            assertEquals(VoicePhase.Connecting, rig.voice.state.value.phase)
            assertFalse(rig.voice.audioGate.state.value.listening)

            rig.voice.setHostForeground(true)
            val second = rig.recorder(first)
            awaitCondition { rig.voice.state.value.phase == VoicePhase.Listening && rig.voice.audioGate.state.value.listening }
            assertTrue(first !== second)
            assertFalse(second.disposed)
            assertEquals(2, rig.asrs.size)
        } finally { rig.close() }
    }

    @Test fun `focus loss closes capture, blocks reopen and only explicit resume reopens`() = runBlocking<Unit> {
        val rig = Rig()
        try {
            rig.start()
            val first = rig.recorder()
            awaitCondition { rig.voice.audioGate.state.value.listening }

            // What the bridge reports when another app takes audio focus for good. The gate collector in the
            // controller turns this state change into a wake-up; no tap or external signal is needed.
            rig.voice.audioGate.onFocusEvent(VoiceFocusEvent.PERMANENT_LOSS)
            awaitCondition { first.disposed }
            awaitCondition {
                rig.voice.state.value.phase == VoicePhase.Connecting &&
                    rig.voice.state.value.audioFocusPaused && rig.voice.state.value.audioFocusPermanent
            }
            delay(200)
            assertEquals("focus loss must not reopen a recorder", 1, rig.asrs.size)
            assertFalse(rig.voice.audioGate.state.value.captureAllowed(rig.voice.audioGate.now()))

            // A late/automatic GAIN from the system must not revive a permanently lost focus.
            rig.voice.audioGate.onFocusEvent(VoiceFocusEvent.GAIN)
            assertEquals(VoiceFocusState.PERMANENT_LOST, rig.voice.audioGate.state.value.focus)

            // Only the explicit user resume path reopens capture (no bridge -> controller confirms directly).
            rig.voice.resumeAudio()
            assertEquals(VoiceFocusState.HELD, rig.voice.audioGate.state.value.focus)
            val second = rig.recorder(first)
            awaitCondition {
                rig.voice.state.value.phase == VoicePhase.Listening &&
                    !rig.voice.state.value.audioFocusPaused &&
                    !rig.voice.state.value.audioFocusPermanent &&
                    rig.voice.audioGate.state.value.listening
            }
            assertFalse(second.disposed)
            assertEquals(2, rig.asrs.size)
        } finally { rig.close() }
    }

    @Test fun `stop releases gate and microphone ownership`() = runBlocking<Unit> {
        val rig = Rig()
        try {
            rig.start()
            val first = rig.recorder()
            awaitCondition { rig.voice.audioGate.state.value.listening }
            rig.voice.stop()
            awaitCondition { first.disposed }
            assertEquals(VoicePhase.Off, rig.voice.state.value.phase)
            assertFalse(rig.voice.audioGate.state.value.callActive)
            assertFalse(rig.voice.audioGate.state.value.captureAllowed(rig.voice.audioGate.now()))
            assertTrue(rig.handoff.canWakeCapture())
            assertEquals(1, rig.asrs.size)
        } finally { rig.close() }
    }

    companion object {
        private suspend fun awaitCondition(predicate: () -> Boolean) {
            withTimeout(3000) { while (!predicate()) delay(1) }
        }
    }
}
