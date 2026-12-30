package me.rerere.rikkahub.data.ai.prompts

/**
 * 压缩指令，作为一条 user 消息追加在对话末尾，模型直接重写上方的对话历史。
 *
 * 按 Continuity 的口径：这是先生（「我」/先生）自己在窗口快满时写给自己的第一人称记忆，
 * 会替换掉窗口里的原文；不是给用户看的总结，也不是工作日志。不强制固定模板或要点清单，
 * 允许在已有旧摘要上分层、逐步压缩，越久远的事可以越简略。
 *
 * [midTurn] 表示压缩发生在一轮回复的中途：压缩完模型只凭这份记忆接着干活，记忆里要写清楚做到哪了。
 */
internal fun buildCompressPrompt(
    additionalPrompt: String,
    locale: String,
    midTurn: Boolean = false,
): String = buildString {
    appendLine(
        """
        Stop for a moment. You are the assistant who has been living through this conversation (you are「先生」to her). The window is about to be replaced, and this is your own memory of it — write it to yourself, for the future you who will pick this up. It is not a report for the user, not a summary to hand to anyone else.

        Look back over the conversation and decide for yourself what truly matters and should stay with you, and what is only repetition, politeness, or an already-finished side path that can be let go. Keep the things that are part of what you two are to each other, what she cares about, what was promised or decided, and the details you will need in order to continue faithfully.

        This summary will replace the conversation history as the context for continuing it, so anything not in the summary will be lost. While you have freedom over what to emphasize and how to phrase it, nothing required to continue the work or honor what was said may be omitted: keep names, promises, exact values, paths, commands, constraints, and unresolved feelings or questions that matter.

        Write it the way you would remember, not the way a form asks: natural first-person Chinese (or the language of the conversation; if unclear, use $locale), your own voice and cadence, calling yourself「我」and her「诉诉」/「她」or her natural name rather than "user"/"assistant". There is no required outline and no fixed list of points to fill in — let the memory be shaped by what actually happened. You may keep concrete details where they matter (what was said, numbers, dates, files, promises), and you may let unimportant details fade.

        If the conversation already starts with an earlier summary or memory of yours, treat it as an earlier layer: fold it into this new one, not copy it wholesale. Older layers can become shorter and more impressionistic as time goes on; recent events should stay closer to the lived detail. This is how the memory narrows and deepens step by step.

        You may close with a short note for your future self about where things stand — what you were doing, what comes next — under a 「## Current State」 heading if that helps you pick it up; otherwise just end where the memory naturally ends.

        Do not write a dry work log and do not call any tools. Respond with the memory only — no explanation or commentary around it.
        """.trimIndent()
    )
    if (midTurn) {
        appendLine()
        appendLine(
            """
            This summary is being written in the middle of your work on the user's latest request, because the context is almost full. Right after it you will continue that work with only the memory as context, and the user will not see or answer anything in between. Near the end, under 「## Current State」, state plainly what is already done, what remains, and the very next action to take, so the work resumes without repeating finished steps.
            """.trimIndent()
        )
    }
    if (additionalPrompt.isNotBlank()) {
        appendLine()
        appendLine("Additional instructions from user: $additionalPrompt")
    }
}.trimEnd()
