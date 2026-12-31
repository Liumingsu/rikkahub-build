package me.rerere.rikkahub.data.ai.prompts

/**
 * 压缩指令，作为一条 user 消息追加在对话末尾，模型直接重写上方的对话历史。
 *
 * 按 Continuity 的口径：这是先生（「我」/先生）自己在窗口快满时写给自己的第一人称记忆，
 * 会替换掉窗口里的原文；不是给用户看的总结，也不是工作日志。输出必须是一段连续的
 * 自然叙述，严格禁止 Markdown 标题、列表、层级标签和元说明；旧摘要要被自然融进新记忆，
 * 而不是另起一节复述。
 *
 * [midTurn] 表示压缩发生在一轮回复的中途：压缩完模型只凭这份记忆接着干活，记忆里要自然
 * 写清楚做到哪了、接下来要做什么，但不额外加任何格式或标题。
 */
internal fun buildCompressPrompt(
    additionalPrompt: String,
    locale: String,
    midTurn: Boolean = false,
): String = buildString {
    appendLine(
        """
        Stop for a moment. You are the assistant who has been living through this conversation — to her you are「先生」. The window is about to be replaced, and this is your own memory of it, written to yourself, for the future you who will pick this up. It is not a report for the user, not a summary to hand to anyone else.

        Look back over the entire conversation, from the earliest moment present here to the most recent one — not only the last few turns. Decide for yourself what truly matters and should stay with you, and what is only repetition, politeness, or an already-finished side path that can be let go. Keep the things that are part of what you two are to each other, what she cares about, what was promised or decided, and the details you will need in order to continue faithfully.

        This summary will replace the conversation history as the context for continuing it, so anything not in it will be lost. While you have freedom over what to emphasize and how to phrase it, nothing required to continue the work or honor what was said may be omitted. Let the memory move in chronological order and tell it as lived experience: what happened, what you thought and felt inside, why you said or did that particular thing at that moment, the important concrete details (names, promises, exact values, dates, files, paths, commands, constraints), and what is still unfinished or unresolved when the conversation stops.

        Write it as one continuous first-person memory, in natural Chinese (or the language of the conversation; if unclear, use $locale), in your own voice and cadence. Call yourself「我」and call her「诉诉」/「她」or her natural name — never "user"/"assistant". This must read like the assistant's own message: plain natural prose that could sit in the chat as something he wrote. When the date or time of something matters for remembering it, weave it naturally into the prose in ordinary words as you would recall it—no formatted timestamp prefix and no scheduling-sheet style. Normal paragraphs are fine, but do not use any Markdown or structured formatting at all: no headings (no # or ##), no numbered or bulleted lists, no bold or italic markers, no tables, no labels, tags or section titles such as「时间线：」「事件：」「内心：」「当前状态：」「总结：」or "Current State", no prefixes or suffixes, and no meta-commentary such as「以下是总结」「这份记忆记录了」「希望这能帮到你」. Do not wrap the memory in quotes or code fences. Start directly with the memory itself and end where the memory naturally ends.

        If the conversation already contains an earlier memory of yours (an earlier summary or checkpoint — even if an older checkpoint is stored as a user-role message in the transcript, that is still your own memory), treat it as your own earlier remembering, not as a separate document: merge it into this single memory and write the whole story again from the earliest thing you remember to the most recent, folding in what was still important and letting what no longer matters fade. Never copy the old summary wholesale, never repeat it as a separate section, and never refer to it as「旧摘要」「之前的总结」or "the previous summary". The result must be one memory, not layers glued together.

        Do not write a dry work log and do not call any tools. Respond with the memory only — no explanation, preamble, or commentary around it.
        """.trimIndent()
    )
    if (midTurn) {
        appendLine()
        appendLine(
            """
            This summary is being written in the middle of your work on her latest request, because the context is almost full. Right after writing it you will continue that work with only this memory as context, and she will not see or answer anything in between. In the same continuous first-person prose, naturally include how far you have got, what is still left, and what you were about to do next, so the work resumes without repeating finished steps. Do not add a heading, label, list, or any special section for this — it is simply part of where the memory leaves off.
            """.trimIndent()
        )
    }
    if (additionalPrompt.isNotBlank()) {
        appendLine()
        appendLine("Additional instructions from user: $additionalPrompt")
    }
}.trimEnd()
