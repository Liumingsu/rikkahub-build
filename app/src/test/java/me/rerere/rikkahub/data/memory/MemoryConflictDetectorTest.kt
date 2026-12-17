package me.rerere.rikkahub.data.memory

import me.rerere.rikkahub.data.model.MemoryFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryConflictDetectorTest {
    private fun file(path: String, body: String, updatedAt: Long) =
        MemoryFile(path = path, content = body, updatedAt = updatedAt)

    @Test
    fun negationPairsConflict() {
        val conflicts = MemoryConflictDetector.detect(
            listOf(
                file("/topics/food.md", "- [stated] 喜欢猫", 1L),
                file("/topics/food.md", "- [stated] 不喜欢猫", 2L),
            )
        )
        assertEquals(1, conflicts.size)
        assertEquals("否定说法不一致", conflicts.first().reason)
        assertEquals("喜欢猫", conflicts.first().olderStatement)
        assertEquals("不喜欢猫", conflicts.first().newerStatement)
    }

    @Test
    fun oppositeLikesConflict() {
        val conflicts = MemoryConflictDetector.detect(
            listOf(
                file("/topics/food.md", "- [stated] 喜欢吃香菜", 1L),
                file("/topics/food.md", "- [stated] 讨厌吃香菜", 2L),
            )
        )
        assertEquals(1, conflicts.size)
        assertEquals("喜好相反", conflicts.first().reason)
    }

    @Test
    fun replacementStatementConflicts() {
        val conflicts = MemoryConflictDetector.detect(
            listOf(
                file("/profile.md", "- [stated] 住在北京", 1L),
                file("/profile.md", "- [stated] 搬到上海", 2L),
            )
        )
        assertEquals(1, conflicts.size)
        assertEquals("时间/替换说法不一致", conflicts.first().reason)
    }

    @Test
    fun differentTopicsDoNotConflict() {
        val conflicts = MemoryConflictDetector.detect(
            listOf(
                file("/topics/food.md", "- [stated] 喜欢猫", 1L),
                file("/topics/food.md", "- [stated] 喜欢狗", 2L),
            )
        )
        assertTrue(conflicts.isEmpty())
    }

    @Test
    fun unrelatedStatementsDoNotConflict() {
        val conflicts = MemoryConflictDetector.detect(
            listOf(
                file("/profile.md", "- [stated] 今天天气不错", 1L),
                file("/topics/food.md", "- [stated] 喜欢猫", 2L),
            )
        )
        assertTrue(conflicts.isEmpty())
    }

    @Test
    fun repeatedIdenticalStatementDoesNotConflict() {
        val conflicts = MemoryConflictDetector.detect(
            listOf(
                file("/topics/food.md", "- [stated] 不喜欢猫", 1L),
                file("/topics/food.md", "- [stated] 不喜欢猫", 2L),
            )
        )
        assertTrue(conflicts.isEmpty())
    }
}
