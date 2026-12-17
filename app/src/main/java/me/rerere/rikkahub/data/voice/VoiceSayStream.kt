package me.rerere.rikkahub.data.voice

/**
 * 〔说〕 行首标记协议的流式解析器（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 规则：
 * - 只有「行首」以〔说〕开头的行会进入语音，标记本身不朗读；
 * - 行内文本按句读切分，边生成边说（读到句末标点或够长就吐一句）；
 * - 其余文本（旁白、动作、代码等）只留在聊天界面，不朗读；
 * - 使用方按追加的增量文本调用 [feed]，生成结束时调用一次 [finish]。
 */
class VoiceSayStreamParser {
    private val pendingLine = StringBuilder()
    private var atLineStart = true
    private var lineSpeakable = false
    private val sentence = StringBuilder()
    private var finished = false

    /** 喂入新增的文本增量（必须是追加，不能回改已经喂过的内容）。返回本次可以立即朗读的句子。 */
    fun feed(delta: String): List<String> {
        if (delta.isEmpty() || finished) return emptyList()
        val out = ArrayList<String>()
        for (ch in delta) {
            when {
                atLineStart -> {
                    pendingLine.append(ch)
                    when {
                        ch == '\n' -> {
                            pendingLine.clear()
                            atLineStart = true
                        }
                        VOICE_SAY_MARKER.startsWith(pendingLine) -> {
                            if (pendingLine.length == VOICE_SAY_MARKER.length) {
                                lineSpeakable = true
                                atLineStart = false
                                pendingLine.clear()
                            }
                        }
                        else -> {
                            // 行首不是〔说〕：整行丢弃，等换行后看下一行
                            lineSpeakable = false
                            atLineStart = false
                            pendingLine.clear()
                        }
                    }
                }
                lineSpeakable -> {
                    if (ch == '\n') {
                        flushSentence(out)
                        atLineStart = true
                        lineSpeakable = false
                        pendingLine.clear()
                    } else {
                        appendChar(ch, out)
                    }
                }
                else -> {
                    if (ch == '\n') {
                        atLineStart = true
                        pendingLine.clear()
                    }
                }
            }
        }
        return out
    }

    /** 文本生成结束：把当前行留下的残句也吐出来。重复调用无副作用。 */
    fun finish(): List<String> {
        if (finished) return emptyList()
        finished = true
        val out = ArrayList<String>()
        if (lineSpeakable) flushSentence(out)
        atLineStart = true
        lineSpeakable = false
        pendingLine.clear()
        return out
    }

    private fun appendChar(ch: Char, out: MutableList<String>) {
        // 标记后紧跟的冒号/空格只是分隔，不朗读
        if (sentence.isEmpty() && ch in LEADING_SEPARATORS) return
        sentence.append(ch)
        if (ch in SENTENCE_ENDINGS) {
            flushSentence(out)
        } else if (sentence.length >= MAX_SENTENCE_CHARS) {
            // 没有句读的长句：在最近的停顿处断开，保证首句尽快出声
            val cut = sentence.indexOfLast { it in SOFT_BREAKS }
            if (cut > 0) {
                val head = sentence.substring(0, cut + 1).trim()
                val tail = sentence.substring(cut + 1)
                sentence.setLength(0)
                if (head.isNotEmpty()) out.add(head)
                sentence.append(tail)
            }
            if (sentence.length >= MAX_SENTENCE_CHARS) flushSentence(out)
        }
    }

    private fun flushSentence(out: MutableList<String>) {
        val text = sentence.toString().trim()
        sentence.setLength(0)
        if (text.isNotEmpty()) out.add(text)
    }

    companion object {
        /** 行首语音标记 */
        const val VOICE_SAY_MARKER = "〔说〕"

        private const val SENTENCE_ENDINGS = "。！？!?…"
        private const val SOFT_BREAKS = "，,、；;：: "
        private const val MAX_SENTENCE_CHARS = 120
        private const val LEADING_SEPARATORS = "：: \t"
    }
}
