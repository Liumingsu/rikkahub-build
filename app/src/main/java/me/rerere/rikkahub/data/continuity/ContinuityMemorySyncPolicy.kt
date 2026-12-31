package me.rerere.rikkahub.data.continuity

/**
 * 本机记忆 → 云端备份前的去重判定（纯逻辑，不依赖 Android）。
 *
 * 历史上迁移曾把一批「自我观察」笔记同时写成经历，导致云端出现同正文的 note + experience。
 * 只要本机还有 active 的自我观察笔记，同正文的 active 经历就不应该再被上传、认领或改写成云端经历；
 * 原来的笔记才是有效副本。这里只决定是否跳过上传，不会删除或修改本机任何一行。
 */
object ContinuityMemorySyncPolicy {
    /** 本机 active 自我观察笔记的归一化正文键（空白折叠、忽略大小写）。 */
    fun activeNoteKeys(notes: List<ContinuitySelfNoteEntry>): Set<String> =
        notes.asSequence()
            .filter { it.status == ContinuityStatus.ACTIVE }
            .map { ContinuityMemoryText.compareKey(it.content) }
            .filter { it.isNotEmpty() }
            .toHashSet()

    /**
     * 这条经历是否是现有 active 自我观察笔记的本机重复副本。
     *
     * DELETED 的记忆不参与跳过：它们仍要走删除云端副本的路径（且只会匹配经历层，不会误删笔记）。
     */
    fun isActiveDuplicateOfNote(
        memory: ContinuityMemoryEntry,
        activeNoteKeys: Set<String>,
    ): Boolean {
        if (memory.status != ContinuityStatus.ACTIVE) return false
        if (activeNoteKeys.isEmpty()) return false
        val key = ContinuityMemoryText.compareKey(memory.content)
        return key.isNotEmpty() && key in activeNoteKeys
    }
}
