package me.rerere.rikkahub.data.voice

/**
 * 通话中把一条助手消息的流式文本喂给 [VoiceSayStreamParser]，再把切出来的句子交给 TTS。
 *
 * 语义：
 * - 流式：同一消息的 [onAssistantText] 反复调用时只解析新增的文本，边生成边说；
 * - 打断 [interrupt]：只停播音，本条消息余下的句子不再朗读；聊天生成完全不受影响；
 * - 重念 [reroll]：重播上一句已朗读的话，不改动聊天记录；
 * - 新消息开始时自动恢复朗读。
 *
 * 说明：本类不持有任何聊天或网络对象，只依赖注入的 speak/stop 回调。
 */
class VoiceCallSpeaker(
    private val speak: (text: String, flush: Boolean) -> Unit,
    private val stop: () -> Unit,
    private val onSaid: (String) -> Unit = {},
) {
    private var parser = VoiceSayStreamParser()
    private var messageId: String? = null
    private var lastFullText = ""
    private var lastSentence = ""
    private var spokenInMessage = false
    private var interrupted = false

    fun onAssistantText(messageId: String, fullText: String, done: Boolean) {
        if (messageId != this.messageId) {
            this.messageId = messageId
            parser = VoiceSayStreamParser()
            lastFullText = ""
            lastSentence = ""
            spokenInMessage = false
            interrupted = false
        }
        if (interrupted) {
            lastFullText = fullText
            return
        }
        val delta = when {
            fullText == lastFullText -> ""
            fullText.startsWith(lastFullText) -> fullText.substring(lastFullText.length)
            else -> {
                // 文本被改写/回退：从头重新解析（可能重复一小段，但不会漏读）
                stop()
                parser = VoiceSayStreamParser()
                lastFullText = ""
                fullText
            }
        }
        lastFullText = fullText
        emit(parser.feed(delta))
        if (done) emit(parser.finish())
    }

    /** 打断：停播音，本条消息余下文本不再朗读；聊天生成不受影响。 */
    fun interrupt() {
        interrupted = true
        stop()
    }

    /** 重念上一句已朗读的话（不改动聊天记录）。 */
    fun reroll() {
        val sentence = lastSentence
        if (sentence.isBlank()) return
        stop()
        interrupted = false
        onSaid(sentence)
        speak(sentence, true)
        spokenInMessage = true
    }

    /** 离开通话界面 / 会话结束时调用。 */
    fun reset() {
        stop()
        parser = VoiceSayStreamParser()
        messageId = null
        lastFullText = ""
        lastSentence = ""
        spokenInMessage = false
        interrupted = false
    }

    private fun emit(sentences: List<String>) {
        for (raw in sentences) {
            val sentence = raw.trim()
            if (sentence.isEmpty()) continue
            lastSentence = sentence
            // 每条消息的第一句清掉上一段的队列，后续句子追加，避免一句一清空导致的顿挫
            val flush = !spokenInMessage
            spokenInMessage = true
            onSaid(sentence)
            speak(sentence, flush)
        }
    }
}
