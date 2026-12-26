package me.rerere.rikkahub.data.memory

/**
 * 记忆类型 / 钉住 / 核心的显式优先分类器（纯逻辑）。
 *
 * 判定优先级（越高越优先，trace 会记录依据）：
 * 1. 显式标签覆盖：`类型:工作流` / `类型：工作流` / `type=voice`（值可为中文标签或英文 id）。
 *    也接受不带前缀的精确标签：「身份」「工作流」「语气」「指令」「近期事项」等，以及常见别名。
 * 2. 记忆层：`deep`（深层记忆）→ 身份；同时 deep 层天然是「身份核心」（另见 [isCore]）。
 * 3. 云端区块：`【最近发生的】` → 近期事项。
 * 4. 标题/正文强关键词启发式（见下，宁缺勿滥；判错时用 `类型:xxx` 标签覆盖）：
 *    - 工作流：工作流 / 工作流程 / 操作步骤 / 执行步骤 / SOP / 流程： / 流程:
 *    - 语气：语气 / 口吻 / 说话方式 / 说话风格 / 表达方式 / 称呼方式 / 自称
 *    - 指令：指令 / 规则 / 禁忌 / 约定： / 约定: / 必须 / 务必 / 一定要 / 禁止 / 不许 / 记住： / 记住:
 *    - 身份：身份 / 我是谁 / 你是谁 / 底色 / 核心设定
 * 5. 其余 → 其他（`candidate` 素材固定为其他 + 素材作用域，不走启发式）。
 *
 *  slugs：`pinned`/`protected`/标签「置顶」「钉住」「钉决」→ 用户钉住；
 *   deep 层或标签「核心」「身份核心」「core」「identity-core」「钉死」→ 身份核心。
 */
object MemoryClassifier {
    private val PREFIX_RE = Regex("^(?:类型|type)\\s*[:：=]\\s*(.+)$", RegexOption.IGNORE_CASE)

    private val BARE_TYPE_TAGS: Map<String, MemoryType> = buildMap {
        fun add(type: MemoryType, vararg names: String) {
            names.forEach { put(it.lowercase(), type) }
        }
        add(MemoryType.IDENTITY, "身份", "identity", "自我", "身份定位")
        add(MemoryType.WORKFLOW, "工作流", "workflow", "流程", "sop", "工作流程")
        add(MemoryType.VOICE, "语气", "voice", "口吻", "说话风格", "说话方式", "表达方式")
        add(MemoryType.INSTRUCTION, "指令", "instruction", "用户指令", "规则", "约定", "禁忌")
        add(MemoryType.RECENT, "近期事项", "近期", "recent", "近况")
        add(MemoryType.OTHER, "其他", "other", "杂项")
    }

    private val PIN_TAGS = setOf("置顶", "钉住", "钉决", "pinned", "pin", "钉死")
    private val CORE_TAGS = setOf("核心", "身份核心", "core", "identity-core", "底色")

    private val WORKFLOW_WORDS = listOf(
        "工作流", "工作流程", "操作步骤", "执行步骤", "流程：", "流程:", "SOP", "标准流程",
    )
    private val VOICE_WORDS = listOf(
        "语气", "口吻", "说话方式", "说话风格", "表达方式", "称呼方式", "自称",
    )
    private val INSTRUCTION_WORDS = listOf(
        "指令", "规则", "禁忌", "约定：", "约定:", "必须", "务必", "一定要", "禁止", "不许", "记住：", "记住:",
    )
    private val IDENTITY_WORDS = listOf(
        "身份", "我是谁", "你是谁", "底色", "核心设定",
    )

    data class Classification(val type: MemoryType, val source: MemoryTypeSource)

    private fun normalizeTags(tags: List<String>): List<String> =
        tags.asSequence().map { it.trim().removePrefix("#").trim() }.filter { it.isNotEmpty() }.toList()

    /** 显式类型标签（带前缀优先，其次精确标签/别名）。 */
    fun explicitType(tags: List<String>): MemoryType? {
        val normalized = normalizeTags(tags)
        for (tag in normalized) {
            val m = PREFIX_RE.matchEntire(tag) ?: continue
            val value = m.groupValues[1].trim()
            MemoryType.fromId(value)?.let { return it }
        }
        for (tag in normalized) {
            BARE_TYPE_TAGS[tag.lowercase()]?.let { return it }
        }
        return null
    }

    fun isPinnedTag(tags: List<String>): Boolean {
        val normalized = normalizeTags(tags).map { it.lowercase() }
        return normalized.any { it in PIN_TAGS || it == "置顶" }
    }

    fun isCoreTag(tags: List<String>): Boolean {
        val normalized = normalizeTags(tags).map { it.lowercase() }
        return normalized.any { it in CORE_TAGS || it == "身份核心" }
    }

    private fun hit(text: String, words: List<String>): Boolean = words.any { text.contains(it, ignoreCase = true) }

    /**
     * @param title 标题（空则不看标题）
     * @param content 正文（用于启发式；deep/区块/标签已先行决定时不会再用它）
     */
    fun classify(
        title: String,
        content: String,
        tags: List<String>,
        layer: String,
        section: MemorySection,
    ): Classification {
        explicitType(tags)?.let { return Classification(it, MemoryTypeSource.TAG) }
        if (section == MemorySection.CANDIDATE) {
            return Classification(MemoryType.OTHER, MemoryTypeSource.MATERIAL)
        }
        if (layer.equals("deep", ignoreCase = true)) {
            return Classification(MemoryType.IDENTITY, MemoryTypeSource.LAYER)
        }
        if (section == MemorySection.RECENT) {
            return Classification(MemoryType.RECENT, MemoryTypeSource.SECTION)
        }
        // 启发式：先看标题（信号更强），再看正文；先工作流/语气/指令，最后身份，避免「身份 + 语气」被笼统归为身份。
        val titleTrim = title.trim()
        val body = content.trim()
        for ((text, isTitle) in listOf(titleTrim to true, body to false)) {
            if (text.isEmpty()) continue
            when {
                hit(text, WORKFLOW_WORDS) -> return Classification(MemoryType.WORKFLOW, MemoryTypeSource.HEURISTIC)
                hit(text, VOICE_WORDS) -> return Classification(MemoryType.VOICE, MemoryTypeSource.HEURISTIC)
                hit(text, INSTRUCTION_WORDS) -> return Classification(MemoryType.INSTRUCTION, MemoryTypeSource.HEURISTIC)
                hit(text, IDENTITY_WORDS) -> return Classification(MemoryType.IDENTITY, MemoryTypeSource.HEURISTIC)
            }
            // 标题命中后继续看正文；正文没命中则落到默认其他
            if (!isTitle) break
        }
        return Classification(MemoryType.OTHER, MemoryTypeSource.DEFAULT)
    }
}
