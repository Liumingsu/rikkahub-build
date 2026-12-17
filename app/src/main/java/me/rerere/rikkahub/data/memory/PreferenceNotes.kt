package me.rerere.rikkahub.data.memory

import me.rerere.rikkahub.data.model.MemoryFile

/**
 * 一条逐字喜好便签：关键词是从用户原话里抠出来的连续子串，不做同义改写。
 *
 * @param avoid true 表示不喜欢/雷区
 * @param sourcePath 这条关键词出自哪个记忆文件
 */
data class PreferenceNote(
    val keyword: String,
    val avoid: Boolean,
    val sourcePath: String,
)

/**
 * 从记忆正文里抠「喜欢 / 不喜欢」关键词，用于在聊天提示词和记忆库页面里以便签形式展示。
 *
 * 只认明确表达喜好或雷区的分句，不猜、不扩写；抽不出来就返回空列表。
 */
object PreferenceNotes {
    const val MAX_NOTES = 12
    private const val MAX_KEYWORD_CHARS = 16
    private const val MAX_CLAUSE_CHARS = 80

    private val avoidRegex = Regex("""(?:不喜欢|不爱|讨厌|厌恶|受不了|雷区|忌口|不能吃|不吃|不喝)(?:吃|喝|看|听|玩|穿|用)?(.+)""")
    private val likeRegex = Regex("""(?:(?<!可)喜欢|(?<!可)爱|偏爱|迷上了|习惯了)(?:吃|喝|看|听|玩|穿|用)?(.+)""")
    private val clauseSeparators = charArrayOf('，', ',', '。', '；', ';', '！', '!', '？', '?', '\n')
    private const val TRIM_CHARS = "的了吗呢啊吧呀：:「」\"' "
    private val KEYWORD_STOPWORDS = setOf("好", "上", "着", "过", "你", "我", "他", "她", "它", "这", "那")

    fun extract(files: List<MemoryFile>): List<PreferenceNote> {
        val notes = LinkedHashMap<String, PreferenceNote>()
        files.forEach { file ->
            file.displayBody.lineSequence().forEach { raw ->
                val line = raw.trim().removePrefix("- ").removePrefix("* ").trim()
                if (line.isEmpty()) return@forEach
                line.split(*clauseSeparators).forEach { clause ->
                    val text = clause.trim()
                    if (text.isEmpty() || text.length > MAX_CLAUSE_CHARS) return@forEach
                    val avoidMatch = avoidRegex.find(text)
                    val match = avoidMatch ?: likeRegex.find(text) ?: return@forEach
                    val keyword = match.groupValues[1].trim().trim { it in TRIM_CHARS }
                    if (keyword.isEmpty() || keyword.length > MAX_KEYWORD_CHARS) return@forEach
                    if ("你" in keyword || "吗" in keyword || keyword in KEYWORD_STOPWORDS) return@forEach
                    val key = "${if (avoidMatch != null) "avoid" else "like"}|$keyword"
                    if (key !in notes && notes.size < MAX_NOTES) {
                        notes[key] = PreferenceNote(
                            keyword = keyword,
                            avoid = avoidMatch != null,
                            sourcePath = file.path,
                        )
                    }
                }
            }
        }
        return notes.values.toList()
    }
}
