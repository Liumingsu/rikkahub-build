package me.rerere.rikkahub.data.localmemory

/** [LocalMemoryMutations.applyPatch] 的结果：规范化后的完整目标状态 + 是否真的有变化。 */
data class LocalMemoryPatchOutcome(
    val content: String,
    val summary: String,
    val tags: List<String>,
    val pinned: Boolean,
    val important: Boolean,
    val isPrivate: Boolean,
    val status: LocalMemoryStatus,
    val changed: Boolean,
)

/**
 * 纯函数：把局部补丁应用到当前条目，不触碰数据库/时钟。
 *
 * 摘要规则：
 * - patch.summary == null：不改摘要；但如果当前摘要是自动摘要（空或等于旧正文的自动摘要）
 *   且本次改了正文，则跟随新正文重算；当前自定义摘要保持不变。
 * - patch.summary 为空白：清空自定义摘要，按目标正文自动重算。
 * - patch.summary 非空：规范化后作为自定义摘要（最长 400 码点）。
 */
object LocalMemoryMutations {
    fun applyPatch(current: LocalMemoryEntry, patch: LocalMemoryPatch): LocalMemoryPatchOutcome {
        if (current.status == LocalMemoryStatus.DELETED) {
            throw LocalMemoryException(LocalMemoryError.NOT_FOUND, "条目已删除，请先 restore 再修改")
        }
        val newContent = if (patch.content != null) {
            LocalMemoryText.normalizeContent(patch.content)
        } else {
            current.content
        }
        val newSummary = when {
            patch.summary == null -> {
                val auto = LocalMemoryText.deriveSummary(current.content)
                val currentIsAuto = current.summary.isBlank() || current.summary == auto
                if (patch.content != null && currentIsAuto) LocalMemoryText.deriveSummary(newContent) else current.summary
            }
            patch.summary.isBlank() -> LocalMemoryText.deriveSummary(newContent)
            else -> LocalMemoryText.normalizeSummary(patch.summary)
        }
        val newTags = if (patch.tags != null) LocalMemoryText.normalizeTags(patch.tags) else current.tags
        val newPinned = patch.pinned ?: current.pinned
        val newImportant = patch.important ?: current.important
        val newPrivate = patch.isPrivate ?: current.isPrivate
        val newStatus = patch.status ?: current.status
        if (newStatus != LocalMemoryStatus.ACTIVE && newStatus != LocalMemoryStatus.PAUSED) {
            throw LocalMemoryException(
                LocalMemoryError.INVALID_ARGUMENT,
                "status 只能是 active 或 paused；删除请用 delete，恢复请用 restore",
            )
        }
        val changed = newContent != current.content ||
            newSummary != current.summary ||
            newTags != current.tags ||
            newPinned != current.pinned ||
            newImportant != current.important ||
            newPrivate != current.isPrivate ||
            newStatus != current.status
        return LocalMemoryPatchOutcome(
            content = newContent,
            summary = newSummary,
            tags = newTags,
            pinned = newPinned,
            important = newImportant,
            isPrivate = newPrivate,
            status = newStatus,
            changed = changed,
        )
    }
}
