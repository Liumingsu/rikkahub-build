package me.rerere.rikkahub.data.embedding

import java.io.BufferedReader

/**
 * 中文 BERT WordPiece 分词（bge-small-zh-v1.5 / vocab.txt 21128 行）。
 *
 * 纯 JVM 实现，不依赖 tokenizers 原生库：NFD 忽略 accents 的 BERT BasicTokenizer 简化版
 * （中文场景不做 NFD，只做控制字符清理 + 空白/中文/标点切分 + 最长匹配 WordPiece）。
 * 词表行号就是 token id；输出 [CLS] ... [SEP]，长度不超过 maxTokens。
 */
internal class BertWordPieceTokenizer private constructor(private val vocab: Map<String, Long>) {
    private val unknown: Long = vocab["[UNK]"] ?: error("词表缺少 [UNK]")
    private val cls: Long = vocab["[CLS]"] ?: error("词表缺少 [CLS]")
    private val sep: Long = vocab["[SEP]"] ?: error("词表缺少 [SEP]")

    fun encode(text: String, maxTokens: Int): LongArray {
        require(maxTokens >= 3) { "maxTokens 至少为 3" }
        val basic = preTokenize(text)
        val ids = ArrayList<Long>(minOf(maxTokens, 512))
        ids += cls
        outer@ for (token in basic) {
            val cp = token.codePoints().toArray()
            val pieces = ArrayList<Long>(cp.size)
            if (cp.size > MAX_INPUT_CHARS_PER_WORD) {
                pieces += unknown
            } else {
                var start = 0
                while (start < cp.size) {
                    var end = cp.size
                    var found: Long? = null
                    while (end > start) {
                        val candidate = (if (start > 0) "##" else "") + String(cp, start, end - start)
                        val id = vocab[candidate]
                        if (id != null) {
                            found = id
                            break
                        }
                        end--
                    }
                    if (found == null) {
                        pieces.clear()
                        pieces += unknown
                        break
                    }
                    pieces += found
                    start = end
                }
            }
            for (piece in pieces) {
                if (ids.size >= maxTokens - 1) break@outer
                ids += piece
            }
        }
        ids += sep
        return ids.toLongArray()
    }

    private fun preTokenize(text: String): List<String> {
        // BERT 的 clean_text：去掉 0 / U+FFFD / 控制字符与格式字符，空白统一成空格
        val cleaned = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val type = Character.getType(cp)
            when {
                cp == 0 || cp == 0xFFFD -> Unit
                cp == 9 || cp == 10 || cp == 13 || type == Character.SPACE_SEPARATOR.toInt() -> cleaned.append(' ')
                type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() -> Unit
                else -> cleaned.appendCodePoint(cp)
            }
        }
        val tokens = ArrayList<String>()
        val word = StringBuilder()
        fun flushWord() {
            if (word.isNotEmpty()) {
                tokens += word.toString()
                word.setLength(0)
            }
        }
        i = 0
        while (i < cleaned.length) {
            val cp = cleaned.codePointAt(i)
            i += Character.charCount(cp)
            when {
                Character.isWhitespace(cp) -> flushWord()
                isChinese(cp) || isPunctuation(cp) -> {
                    flushWord()
                    tokens += String(Character.toChars(cp))
                }
                else -> word.appendCodePoint(cp)
            }
        }
        flushWord()
        return tokens
    }

    companion object {
        private const val MAX_INPUT_CHARS_PER_WORD = 100

        private val CHINESE_RANGES = intArrayOf(
            0x4E00, 0x9FFF,
            0x3400, 0x4DBF,
            0x20000, 0x2A6DF,
            0x2A700, 0x2B73F,
            0x2B740, 0x2B81F,
            0x2B820, 0x2CEAF,
            0xF900, 0xFAFF,
            0x2F800, 0x2FA1F,
        )

        private fun isChinese(cp: Int): Boolean {
            var i = 0
            while (i < CHINESE_RANGES.size) {
                if (cp in CHINESE_RANGES[i]..CHINESE_RANGES[i + 1]) return true
                i += 2
            }
            return false
        }

        private fun isPunctuation(cp: Int): Boolean {
            if (cp in 33..47 || cp in 58..64 || cp in 91..96 || cp in 123..126) return true
            return when (Character.getType(cp).toByte()) {
                Character.CONNECTOR_PUNCTUATION,
                Character.DASH_PUNCTUATION,
                Character.START_PUNCTUATION,
                Character.END_PUNCTUATION,
                Character.INITIAL_QUOTE_PUNCTUATION,
                Character.FINAL_QUOTE_PUNCTUATION,
                Character.OTHER_PUNCTUATION -> true
                else -> false
            }
        }

        fun fromLines(lines: Sequence<String>): BertWordPieceTokenizer {
            val vocab = HashMap<String, Long>(22000)
            var index = 0L
            for (raw in lines) {
                vocab[raw.trimEnd('\r', '\n')] = index
                index++
            }
            return BertWordPieceTokenizer(vocab)
        }

        fun fromReader(reader: BufferedReader): BertWordPieceTokenizer =
            reader.use { r -> fromLines(generateSequence { r.readLine() }) }
    }
}
