package me.rerere.rikkahub.data.ai.prompts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompressPromptTest {
    @Test
    fun `compression prompt asks for one continuous first person memory without formatting`() {
        val prompt = buildCompressPrompt(
            additionalPrompt = "",
            locale = "zh_CN",
            midTurn = false,
        )

        assertTrue(prompt.contains("先生"))
        assertTrue(prompt.contains("decide for yourself what truly matters"))
        assertTrue(prompt.contains("This summary will replace the conversation history"))
        assertTrue(prompt.contains("「诉诉」"))
        // 必须一次回看整段上下文，而不是只压最近几轮
        assertTrue(prompt.contains("from the earliest moment present here to the most recent one"))
        assertTrue(prompt.contains("not only the last few turns"))
        // 必须按时间顺序写清事件、内心想法、说话原因、重要细节和未完事项
        assertTrue(prompt.contains("in chronological order"))
        assertTrue(prompt.contains("what you thought and felt inside"))
        assertTrue(prompt.contains("why you said or did that particular thing"))
        assertTrue(prompt.contains("important concrete details"))
        assertTrue(prompt.contains("still unfinished or unresolved"))
        // 旧摘要自然融入同一份记忆
        assertTrue(prompt.contains("earlier memory of yours"))
        assertTrue(prompt.contains("merge it into this single memory"))
        assertTrue(prompt.contains("never refer to it as"))
        // 明确禁止 Markdown 标题/列表/标签/元说明/前后缀
        assertTrue(prompt.contains("no headings"))
        assertTrue(prompt.contains("no numbered or bulleted lists"))
        assertTrue(prompt.contains("no labels, tags or section titles"))
        assertTrue(prompt.contains("no prefixes or suffixes"))
        assertTrue(prompt.contains("no meta-commentary"))
        assertTrue(prompt.contains("「以下是总结」"))
        // 旧模板的标题格式不再作为输出要求
        assertFalse(prompt.contains("## Current State」 heading"))
        assertFalse(prompt.contains("under a 「## Current State」"))
    }

    @Test
    fun `mid turn compression keeps resume instructions in prose without extra formatting`() {
        val prompt = buildCompressPrompt(
            additionalPrompt = "保留答应她的事",
            locale = "zh_CN",
            midTurn = true,
        )

        assertTrue(prompt.contains("This summary is being written in the middle"))
        assertTrue(prompt.contains("Additional instructions from user: 保留答应她的事"))
        val midTurnStart = prompt.indexOf("This summary is being written in the middle")
        assertTrue(prompt.indexOf("Additional instructions from user") > midTurnStart)
        // 中途压缩不追加标题、列表或特殊段落，只要求写清做到哪、下一步做什么
        assertTrue(prompt.contains("naturally include how far you have got"))
        assertTrue(prompt.contains("Do not add a heading, label, list, or any special section"))
        assertFalse(prompt.contains("## Current State"))
        assertTrue(prompt.indexOf("no headings") < midTurnStart)
    }
}
