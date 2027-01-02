package me.rerere.rikkahub.data.heartbeat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HeartbeatLoopPromptTest {
    @Test
    fun `heartbeat instruction uses normal tools instead of json`() {
        val instruction = HeartbeatLoopPlanner.buildHeartbeatInstruction(55)

        assertTrue(instruction.contains("工具"))
        assertTrue(instruction.contains("[sleep：Xmin]"))
        assertFalse(instruction.contains("\"speak\""))
    }

    @Test
    fun `user prompt is natural language and exposes the sleep marker`() {
        val prompt = HeartbeatLoopPlanner.buildUserPrompt(
            nowMs = 1_767_225_600_000L,
            silenceMinutes = 90,
            transcript = "最近在修心跳。",
            selfSummary = "我是一个会想起她的人。",
            recentBeats = "",
        )

        assertTrue(prompt.contains("使用工具"))
        assertTrue(prompt.contains("沉默也是这次心跳"))
        assertFalse(prompt.contains("请按约定的 JSON 回答"))
        assertEquals(90, HeartbeatLoopPlanner.extractSleepMarker("好呀\n[sleep：90min]"))
        assertEquals(720, HeartbeatLoopPlanner.clampMinutes(9999))
    }
}
