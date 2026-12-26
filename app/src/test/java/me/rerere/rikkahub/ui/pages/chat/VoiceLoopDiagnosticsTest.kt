package me.rerere.rikkahub.ui.pages.chat

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #129 脱敏诊断：白名单字段、token 闸门、ring 容量与 JSONL 轮转。 */
class VoiceLoopDiagnosticsTest {
    private var now = 1_000L

    @Test
    fun `ring keeps the latest events with monotonic seq and injected clock`() {
        val diag = VoiceLoopDiagnostics(clock = { now }, capacity = 3)
        for (i in 1..5) {
            now = 1_000L + i
            diag.record(VoiceDiagKind.ERROR, code = "E$i")
        }
        val events = diag.events.value
        assertEquals(listOf(3L, 4L, 5L), events.map { it.seq })
        assertEquals(listOf(1_003L, 1_004L, 1_005L), events.map { it.atMs })
        assertEquals(listOf("E3", "E4", "E5"), events.map { it.code })

        diag.clear()
        assertTrue(diag.events.value.isEmpty())
        // seq keeps increasing after clear; only the in-memory ring is cleared.
        diag.record(VoiceDiagKind.CALL_END)
        assertEquals(6L, diag.events.value.single().seq)
    }

    @Test
    fun `gate snapshot fills only whitelisted diagnostic fields`() {
        var clock = 500L
        val gate = VoiceAudioGate { clock }
        gate.beginCall(focusRequired = false)
        gate.setRoute(VoiceOutputRoute.SPEAKER)
        gate.setAcoustic(
            captureSource = VoiceCaptureSource.VOICE_COMMUNICATION,
            echoCancelerSupported = true,
            echoCancelerActive = true,
            noiseSuppressorSupported = true,
            noiseSuppressorActive = false,
        )
        gate.setPlayerPlayback(true)
        clock = 520L

        val diag = VoiceLoopDiagnostics(clock = { 9_999L })
        val s = gate.state.value
        diag.record(
            VoiceDiagKind.CAPTURE_BLOCKED,
            phase = VoicePhase.Listening,
            gate = s,
            holds = s.holdReasons(clock),
            code = "PLAYBACK",
            count = 2,
            durationMs = 320L,
        )
        val e = diag.events.value.single()
        assertEquals(9_999L, e.atMs)
        assertEquals(VoicePhase.Listening, e.phase)
        assertEquals(VoiceOutputRoute.SPEAKER, e.route)
        assertEquals(VoiceCaptureSource.VOICE_COMMUNICATION, e.source)
        assertEquals(VoiceFocusState.NONE, e.focus)
        assertEquals(VoiceBargeInMode.HALF_DUPLEX, e.bargeIn)
        assertEquals(listOf(VoiceGateHold.PLAYBACK_ACTIVE, VoiceGateHold.ACOUSTIC_NOT_VERIFIED), e.holds)
        assertEquals("PLAYBACK", e.code)
        assertEquals(2, e.count)
        assertEquals(320L, e.durationMs)
        assertFalse(e.verified!!)
        assertTrue(e.aecSupported!!)
        assertTrue(e.aecActive!!)
        assertTrue(e.nsSupported!!)
        assertFalse(e.nsActive!!)

        val line = e.toJsonLine()
        assertTrue(line.startsWith("{\"schema\":1,\"seq\":1,\"atMs\":9999,\"kind\":\"CAPTURE_BLOCKED\""))
        assertTrue(line.contains("\"phase\":\"Listening\""))
        assertTrue(line.contains("\"holds\":\"PLAYBACK_ACTIVE+ACOUSTIC_NOT_VERIFIED\""))
        assertTrue(line.contains("\"durationMs\":320"))
        assertTrue(line.endsWith("}"))
        assertFalse(line.contains("\n"))
    }

    @Test
    fun `verifiedOverride wins over gate snapshot`() {
        val gate = VoiceAudioGate { 1L }
        gate.beginCall(false)
        gate.setRoute(VoiceOutputRoute.HEADSET)
        gate.setVerifiedRoutes(setOf(VoiceOutputRoute.HEADSET))
        val diag = VoiceLoopDiagnostics()
        diag.record(VoiceDiagKind.VERIFY_REVOKED, gate = gate.state.value, verifiedOverride = false)
        assertFalse(diag.events.value.single().verified!!)
    }

    @Test
    fun `unsafe tokens are dropped entirely and never reach the JSON line`() {
        assertNull(VoiceLoopEvent.safeToken(null))
        assertNull(VoiceLoopEvent.safeToken(""))
        assertNull(VoiceLoopEvent.safeToken("has space"))
        assertNull(VoiceLoopEvent.safeToken("line\nbreak"))
        assertNull(VoiceLoopEvent.safeToken("quote\"inject"))
        assertNull(VoiceLoopEvent.safeToken("中文转写"))
        assertNull(VoiceLoopEvent.safeToken("x".repeat(65)))
        assertNull(VoiceLoopEvent.safeToken("sk-secret/with+slash"))
        assertEquals("sk_live_abc123", VoiceLoopEvent.safeToken("sk_live_abc123"))
        assertEquals("A+B.C:D-E", VoiceLoopEvent.safeToken("A+B.C:D-E"))
        assertEquals("x".repeat(64), VoiceLoopEvent.safeToken("x".repeat(64)))

        val diag = VoiceLoopDiagnostics()
        // A caller that accidentally passes transcript-like text must not leak it.
        diag.record(
            VoiceDiagKind.ERROR,
            code = "my secret transcript 你好 \"password\"",
        )
        val e = diag.events.value.single()
        assertNull(e.code)
        val line = e.toJsonLine()
        assertFalse(line.contains("transcript"))
        assertFalse(line.contains("password"))
        assertFalse(line.contains("你好"))
        assertFalse(line.contains("\"code\""))
    }

    @Test
    fun `a failing sink never breaks recording`() {
        val diag = VoiceLoopDiagnostics()
        diag.setSink(object : VoiceDiagSink {
            override fun append(line: String) = throw IllegalStateException("disk full")
        })
        diag.record(VoiceDiagKind.CALL_BEGIN)
        assertEquals(1, diag.events.value.size)
        diag.record(VoiceDiagKind.CALL_END)
        assertEquals(2, diag.events.value.size)
    }

    @Test
    fun `jsonl file sink appends and rotates within its byte budget`() {
        val dir = Files.createTempDirectory("voice-diag-test").toFile()
        try {
            val file = File(dir, "nested/diag.jsonl")
            val diag = VoiceLoopDiagnostics(clock = { 42L })
            // Each line is ~50-55 bytes; a 60-byte budget rotates before every new line, so only the
            // previous event survives in .1 and only the newest one in the live file.
            diag.attachFileSink(file, maxBytes = 60L)
            diag.record(VoiceDiagKind.CALL_BEGIN)
            diag.record(VoiceDiagKind.CAPTURE_OPEN)
            diag.record(VoiceDiagKind.CAPTURE_OPENED)
            diag.record(VoiceDiagKind.CALL_END)

            val backup = File(dir, "nested/diag.jsonl.1")
            assertTrue(file.exists())
            assertTrue("older lines rotate to .1", backup.exists())
            assertTrue("current file stays inside the budget", file.length() <= 60L)
            assertTrue("rotated file stays inside the budget", backup.length() <= 60L)
            assertTrue(file.readText().endsWith("\n"))
            assertTrue(backup.readText().endsWith("\n"))
            val lines = (backup.readText() + file.readText()).trim().lines()
            assertEquals(2, lines.size)
            lines.forEach { line ->
                assertTrue(line.startsWith("{\"schema\":1,"))
                assertTrue(line.endsWith("}"))
            }
            // The newest event is in the live file; the previous one in the rotated backup.
            assertTrue(file.readText().contains("\"kind\":\"CALL_END\""))
            assertTrue(backup.readText().contains("\"kind\":\"CAPTURE_OPENED\""))

            diag.detachSink()
            val before = file.length()
            diag.record(VoiceDiagKind.ERROR)
            assertEquals("detached sink must not write", before, file.length())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `default limits match the documented privacy budget`() {
        assertEquals(240, VoiceLoopDiagnostics.DEFAULT_CAPACITY)
        assertEquals(64L * 1024L, VoiceLoopDiagnostics.MAX_FILE_BYTES)
        // A default-constructed recorder keeps at most DEFAULT_CAPACITY events after heavy use.
        val diag = VoiceLoopDiagnostics(clock = { 1L })
        repeat(VoiceLoopDiagnostics.DEFAULT_CAPACITY + 10) { diag.record(VoiceDiagKind.ERROR) }
        assertEquals(VoiceLoopDiagnostics.DEFAULT_CAPACITY, diag.events.value.size)
        assertEquals(250L, diag.events.value.last().seq)
    }
}
