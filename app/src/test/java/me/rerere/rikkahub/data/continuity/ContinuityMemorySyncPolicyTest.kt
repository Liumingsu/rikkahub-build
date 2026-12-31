package me.rerere.rikkahub.data.continuity

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同步前去重判定（纯 JVM）：防止已被清理的云端「笔记 = 经历」重复副本再次被上传。
 */
class ContinuityMemorySyncPolicyTest {
    private fun note(
        id: Long,
        content: String,
        status: String = ContinuityStatus.ACTIVE,
    ) = ContinuitySelfNoteEntry(
        id = id,
        character = "JIAREN",
        line = ContinuitySelfNoteLine.ETHICS,
        content = content,
        status = status,
    )

    private fun memory(
        id: Long,
        content: String,
        status: String = ContinuityStatus.ACTIVE,
    ) = ContinuityMemoryEntry(
        id = id,
        character = "JIAREN",
        layer = ContinuityMemoryLayer.EXPERIENCE,
        content = content,
        status = status,
    )

    @Test
    fun activeMemoryWithSameContentAsActiveNoteIsDuplicate() {
        val keys = ContinuityMemorySyncPolicy.activeNoteKeys(listOf(note(1, "今天的风很轻。")))
        assertTrue(
            ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(memory(2, "今天的风很轻。"), keys),
        )
    }

    @Test
    fun duplicateDetectionUsesNormalizedContentKey() {
        val keys = ContinuityMemorySyncPolicy.activeNoteKeys(
            listOf(note(1, "  Hello   World \n")),
        )
        assertTrue(
            ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(
                memory(2, "hello world"),
                keys,
            ),
        )
        assertFalse(
            ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(
                memory(2, "hello world!"),
                keys,
            ),
        )
    }

    @Test
    fun deletedOrArchivedNoteDoesNotSuppressMemory() {
        val deleted = ContinuityMemorySyncPolicy.activeNoteKeys(
            listOf(note(1, "同一句", status = ContinuityStatus.DELETED)),
        )
        val archived = ContinuityMemorySyncPolicy.activeNoteKeys(
            listOf(note(2, "同一句", status = ContinuityStatus.ARCHIVED)),
        )
        assertFalse(
            ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(memory(3, "同一句"), deleted),
        )
        assertFalse(
            ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(memory(3, "同一句"), archived),
        )
    }

    @Test
    fun deletedMemoryIsNotSkippedSoCloudDuplicateCanBeRemoved() {
        val keys = ContinuityMemorySyncPolicy.activeNoteKeys(listOf(note(1, "同一句")))
        assertFalse(
            ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(
                memory(2, "同一句", status = ContinuityStatus.DELETED),
                keys,
            ),
        )
    }

    @Test
    fun differentContentAndBlankContentAreNotDuplicates() {
        val keys = ContinuityMemorySyncPolicy.activeNoteKeys(
            listOf(note(1, "第一句"), note(2, "第二句")),
        )
        assertFalse(
            ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(memory(3, "第三句"), keys),
        )
        assertFalse(
            ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(memory(4, "   "), keys),
        )
        assertFalse(
            ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(
                memory(5, "第一句"),
                emptySet(),
            ),
        )
    }
}
