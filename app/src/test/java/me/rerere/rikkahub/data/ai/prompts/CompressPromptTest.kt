package me.rerere.rikkahub.data.ai.prompts

import org.junit.Assert.assertTrue
import org.junit.Test

class CompressPromptTest {
    @Test
    fun `compression prompt asks the assistant to choose and keep the context in first person`() {
        val prompt = buildCompressPrompt(
            additionalPrompt = "",
            locale = "zh_CN",
            midTurn = false,
        )

        assertTrue(prompt.contains("先生"))
        assertTrue(prompt.contains("decide for yourself what truly matters"))
        assertTrue(prompt.contains("This summary will replace the conversation history"))
        assertTrue(prompt.contains("## Current State"))
        assertTrue(prompt.contains("「诉诉」"))
    }

    @Test
    fun `mid turn compression keeps the resume instructions after the summary structure`() {
        val prompt = buildCompressPrompt(
            additionalPrompt = "保留答应她的事",
            locale = "zh_CN",
            midTurn = true,
        )

        assertTrue(prompt.contains("This summary is being written in the middle"))
        assertTrue(prompt.contains("Additional instructions from user: 保留答应她的事"))
        assertTrue(prompt.indexOf("## Current State") < prompt.indexOf("This summary is being written in the middle"))
        assertTrue(prompt.indexOf("This summary is being written in the middle") < prompt.indexOf("Additional instructions from user"))
    }
}
