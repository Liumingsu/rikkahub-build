package me.rerere.rikkahub.data.localmemory

/*
 * 本机长期记忆（local_memory）数据模型。
 *
 * 与云端 memory_library.db / MemoryLocalStore（只读云端快照）完全独立：
 * 这里的数据以本机 local_memory.db 为主库，由 `LocalMemorySync` 按助手同步到云端副本；本模块自身不直接读写云端。
 */

/** 条目状态：active=可召回；paused=暂停参与召回/搜索但保留；deleted=软删除（仅历史与恢复可见）。 */
enum class LocalMemoryStatus(val wire: String) {
    ACTIVE("active"),
    PAUSED("paused"),
    DELETED("deleted"),
    ;

    companion object {
        fun fromWire(value: String?): LocalMemoryStatus? =
            entries.firstOrNull { it.wire == value?.trim()?.lowercase() }
    }
}

/** 工具/存储统一错误码；工具返回 {"ok":false,"error":...}，不向模型泄露堆栈或数据细节。 */
enum class LocalMemoryError(val wire: String) {
    ASSISTANT_SCOPE_REQUIRED("assistant_scope_required"),
    LOCAL_MEMORY_DISABLED("local_memory_disabled"),
    READONLY_SESSION("readonly_session"),
    CROSS_ASSISTANT_DENIED("cross_assistant_denied"),
    INVALID_ARGUMENT("invalid_argument"),
    NOT_FOUND("not_found"),
    CONFLICT("conflict"),
    STORAGE_ERROR("storage_error"),
}

/** 可读的用户向错误；[error] 给代码判定，[userMessage] 可直接回给模型/界面。 */
class LocalMemoryException(
    val error: LocalMemoryError,
    val userMessage: String = error.wire,
) : Exception(userMessage)

/** local_memory 支持的动作；写动作需要用户为当前助手开启写入开关。 */
enum class LocalMemoryAction(val wire: String) {
    STORE("store"),
    READ("read"),
    UPDATE("update"),
    DELETE("delete"),
    RESTORE("restore"),
    HISTORY("history"),
    SEARCH("search"),
    LIST("list"),
    ;

    val isWrite: Boolean
        get() = this == STORE || this == UPDATE || this == DELETE || this == RESTORE

    companion object {
        fun fromWire(value: String?): LocalMemoryAction? =
            entries.firstOrNull { it.wire == value?.trim()?.lowercase() }
    }
}

/** 固定预算/上限；集中在一处，便于测试与交接核对。 */
object LocalMemoryLimits {
    // 单条存储上限
    const val MAX_CONTENT_CODEPOINTS = 8000
    const val MAX_SUMMARY_CODEPOINTS = 400
    const val DERIVED_SUMMARY_CODEPOINTS = 80
    const val MAX_TAGS = 12
    const val MAX_TAG_CODEPOINTS = 24
    const val MAX_ID_CODEPOINTS = 40
    const val MAX_QUERY_CODEPOINTS = 2000

    // 注入预算（按 Unicode 码点计，一个汉字/一个 emoji 各算 1）
    const val TOTAL_BUDGET_CODEPOINTS = 2000
    const val HITS_BUDGET_CODEPOINTS = 900
    const val PIN_LIMIT = 5
    const val SUMMARY_LIMIT = 5
    const val ORIGINAL_LIMIT = 3
    const val ORIGINAL_MAX_CODEPOINTS = 300
    const val ORIGINAL_MIN_MATCHES = 2
    const val TAGS_IN_HIT = 3
    const val TAG_IN_HIT_MAX_CODEPOINTS = 12
    const val DISCLAIMER = "[本机历史资料；可能不完整或已过时]"
    const val GUIDANCE = "以下内容来自本机保存的旧便签，只是线索，不是用户确认的事实；不确定就如实说，不要编造。"
    const val PIN_SECTION_TITLE = "【置顶便签 · 原文】"
    const val HIT_SECTION_TITLE = "【可能相关的旧记忆】"

    // 工具返回/查询条数
    const val RECALL_LIMIT = 8
    const val SEARCH_LIMIT_DEFAULT = 5
    const val SEARCH_LIMIT_MAX = 10
    const val LIST_LIMIT_DEFAULT = 20
    const val LIST_LIMIT_MAX = 50
    const val HISTORY_LIMIT_DEFAULT = 20
    const val HISTORY_LIMIT_MAX = 50
    const val SEARCH_PREVIEW_CODEPOINTS = 160
    const val HISTORY_PREVIEW_CODEPOINTS = 240
}

/**
 * 本机记忆条目。按助手隔离（[assistantId]），[version] 每次内容/状态变更 +1；
 * 统计字段 [hitCount]/[lastHitAt] 变化不升版本。
 */
data class LocalMemoryEntry(
    val id: String,
    val assistantId: String,
    val content: String,
    val summary: String,
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val important: Boolean = false,
    val version: Int = 1,
    val status: LocalMemoryStatus = LocalMemoryStatus.ACTIVE,
    val source: String = LocalMemoryPolicy.SOURCE_MODEL,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val pinnedAt: Long = 0L,
    val hitCount: Int = 0,
    val lastHitAt: Long = 0L,
    val deletedAt: Long? = null,
    val sourceConversationId: String? = null,
    /** 私密：不参与自动召回、search、list；仅能凭已知 id 显式 read。 */
    val isPrivate: Boolean = false,
    val restoredFromVersion: Int? = null,
)

/** 修订快照：每次 store/update/delete/restore 追加一行，旧版本永久保留（直到用户清空）。 */
data class LocalMemoryRevision(
    val memoryId: String,
    val assistantId: String,
    val version: Int,
    /** created / updated / deleted / restored */
    val action: String,
    val content: String,
    val summary: String,
    val tags: List<String>,
    val pinned: Boolean,
    val important: Boolean,
    val status: LocalMemoryStatus,
    val source: String,
    val sourceConversationId: String?,
    val isPrivate: Boolean,
    val restoredFromVersion: Int?,
    val actor: String,
    val createdAt: Long,
)

/** 新建草稿（由工具或管理页填写；校验在 Store 中统一做）。 */
data class LocalMemoryDraft(
    val content: String,
    val summary: String? = null,
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val important: Boolean = false,
    val isPrivate: Boolean = false,
    val sourceConversationId: String? = null,
)

/**
 * 局部更新。null 表示不改；[summary] 为空串表示清空自定义摘要并自动重算；
 * [status] 只允许 ACTIVE/PAUSED（软删走 delete，恢复走 restore）。
 */
data class LocalMemoryPatch(
    val content: String? = null,
    val summary: String? = null,
    val tags: List<String>? = null,
    val pinned: Boolean? = null,
    val important: Boolean? = null,
    val isPrivate: Boolean? = null,
    val status: LocalMemoryStatus? = null,
)

enum class LocalMemoryMatchSource(val wire: String) {
    KEYWORD("keyword"),
    SEMANTIC("semantic"),
    KEYWORD_AND_SEMANTIC("keyword+semantic"),
}

/** 召回命中；[matchedTerms] 是本次查询命中的不同关键词/标签词数量（Orbis 的 matches 语义）。 */
data class LocalMemoryHit(
    val entry: LocalMemoryEntry,
    val source: LocalMemoryMatchSource,
    val keywordScore: Double = 0.0,
    val matchedTerms: Int = 0,
    val semanticScore: Double = 0.0,
    val fusedScore: Double = 0.0,
)

enum class LocalMemoryRecallMode(val wire: String) {
    KEYWORD("keyword"),
    HYBRID("hybrid"),
}

enum class LocalMemoryInjectionKind(val wire: String) {
    PINNED("pinned"),
    SUMMARY("summary"),
    ORIGINAL("original"),
}

/** 实际注入的一段内容；[text] 用于 pin 是全文，用于 summary 是摘要，用于 original 是原文。 */
data class LocalMemorySelection(
    val id: String,
    val kind: LocalMemoryInjectionKind,
    val version: Int,
    val text: String,
)

/** 注入规划结果；[block] 为空串表示本轮不注入任何本机记忆。 */
data class LocalMemoryInjectionPlan(
    val block: String = "",
    val selections: List<LocalMemorySelection> = emptyList(),
    val pinnedCount: Int = 0,
    val summaryCount: Int = 0,
    val originalCount: Int = 0,
    val codepointCount: Int = 0,
    val skippedPinIds: List<String> = emptyList(),
    val skippedHitIds: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = block.isEmpty()
}

/** 向量缓存行（local_memory_vectors）；只在 [version] 与条目当前版本一致时有效。 */
data class LocalMemoryVector(
    val memoryId: String,
    val version: Int,
    val values: FloatArray,
)
