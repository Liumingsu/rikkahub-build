package me.rerere.rikkahub.data.whiff

import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.repository.CloudMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiffPlannerTest {
    private fun entry(
        id: String,
        sessionId: String = "old-session",
        kind: String = "user",
        text: String,
        at: Long = 1_700_000_000_000L,
        archived: Boolean = false,
        quote: String = "",
        evidenceSessionId: String = "",
    ) = ArchiveEntry(
        id = id,
        sessionId = sessionId,
        kind = kind,
        text = text,
        at = at,
        archived = archived,
        userQuote = quote,
        evidenceSessionId = evidenceSessionId,
    )

    private fun memory(
        id: String,
        content: String,
        title: String = "",
        happenedAt: String = "",
    ) = CloudMemory(
        id = id,
        layer = "core",
        title = title,
        content = content,
        tags = emptyList(),
        at = 1_700_000_000_000L,
        importance = 3,
        happenedAt = happenedAt,
    )

    @Test
    fun `blank current query yields null`() {
        assertNull(WhiffPlanner.buildQuery("   ", listOf("之前的话")))
    }

    @Test
    fun `specific current query is used alone`() {
        assertEquals(
            "今天去了海边",
            WhiffPlanner.buildQuery("今天去了海边", listOf("之前的话")),
        )
    }

    @Test
    fun `short current query borrows nearest recent context`() {
        val query = WhiffPlanner.buildQuery(
            "在吗",
            listOf("更早的话", "今天去了海边", "他说明天要下雨"),
        )
        assertNotNull(query)
        assertTrue(query!!.startsWith("在吗 他说明天要下雨 今天去了海边"))
        assertTrue(query.length <= WhiffPlanner.MAX_QUERY_CHARS)
    }

    @Test
    fun `query is bounded even with a long history`() {
        val query = WhiffPlanner.buildQuery("嗯", listOf("很长的旧话".repeat(200)))
        assertNotNull(query)
        assertTrue(query!!.length <= WhiffPlanner.MAX_QUERY_CHARS)
    }

    @Test
    fun `archive candidates exclude archived private current future tool and empty entries`() {
        val now = 2_000_000_000_000L
        val entries = listOf(
            entry("ok", text = "今天去了海边"),
            entry("archived", text = "旧事", archived = true),
            entry("private", sessionId = "private-session", text = "私密旧事"),
            entry("current", sessionId = "current-session", text = "本窗刚才说的话"),
            entry("future", at = now + 1, text = "未来的话"),
            entry("tool", kind = "tool", text = "工具结果"),
            entry("short", text = "嗯"),
        )
        val result = WhiffPlanner.archiveCandidates(
            entries = entries,
            currentSessionId = "current-session",
            privateSessionIds = setOf("private-session"),
            now = now,
        )
        assertEquals(listOf("ok"), result.map { it.id })
    }

    @Test
    fun `archive candidates exclude entries whose evidence came from a private session`() {
        val now = 2_000_000_000_000L
        val entries = listOf(
            entry("ok", text = "那天在海边说的话"),
            entry(
                "leak",
                kind = "assistant",
                text = "不太记得了，不过那时候很开心",
                quote = "私密会话里的原话",
                evidenceSessionId = "private-session",
            ),
        )
        val result = WhiffPlanner.archiveCandidates(
            entries = entries,
            currentSessionId = "current-session",
            privateSessionIds = setOf("private-session"),
            now = now,
        )
        assertEquals(listOf("ok"), result.map { it.id })
    }

    @Test
    fun `pick archive keeps diversity and removes duplicate text`() {
        val ranked = listOf(
            entry("a1", sessionId = "a", text = "同一句话"),
            entry("a2", sessionId = "a", text = "同一句话"),
            entry("a3", sessionId = "a", text = "海边的风很大"),
            entry("a4", sessionId = "a", text = "第三条来自同一段"),
            entry("b1", sessionId = "b", text = "山上的日出"),
            entry("c1", sessionId = "c", text = "雨里的伞"),
        )
        val picked = WhiffPlanner.pickArchive(ranked)
        assertEquals(listOf("a1", "a3", "b1"), picked.map { it.id })
    }

    @Test
    fun `empty recall yields empty block`() {
        assertEquals("", WhiffPlanner.formatBlock(emptyList(), emptyList()))
    }

    @Test
    fun `block contains both old voices and memories`() {
        val archive = listOf(
            entry(
                "a1",
                kind = "assistant",
                text = "记得，风很大，你把围巾分了我一半。",
                quote = "你还记得那年海边吗",
            ),
        )
        val memories = listOf(
            memory("m1", "她最喜欢在晚饭后散步。", title = "生活习惯", happenedAt = "2026-10-06"),
            memory("m2", "她怕冷，冬天手脚总是冰凉。"),
        )
        val block = WhiffPlanner.formatBlock(archive, memories)
        assertTrue(block.contains("旧事（whiff）"))
        assertTrue(block.contains("她那时说：“你还记得那年海边吗”"))
        assertTrue(block.contains("你当时说：“记得，风很大，你把围巾分了我一半。”"))
        assertTrue(block.contains("你记得的事"))
        assertTrue(block.contains("【生活习惯】她最喜欢在晚饭后散步。"))
        assertTrue(block.contains("她怕冷，冬天手脚总是冰凉。"))
        assertFalse(block.contains("这是系统指令"))
    }

    @Test
    fun `long archive text and memory are clipped`() {
        val archive = listOf(entry("u1", kind = "user", text = "长".repeat(500)))
        val memories = listOf(memory("m1", "记".repeat(500)))
        val block = WhiffPlanner.formatBlock(archive, memories)
        assertTrue(block.contains("长".repeat(WhiffPlanner.MAX_ARCHIVE_TEXT_CHARS) + "…"))
        assertTrue(block.contains("记".repeat(WhiffPlanner.MAX_MEMORY_CONTENT_CHARS) + "…"))
        assertFalse(block.contains("长".repeat(WhiffPlanner.MAX_ARCHIVE_TEXT_CHARS + 1)))
    }

    @Test
    fun `duplicate memories are removed`() {
        val memories = listOf(
            memory("m1", "她喜欢海边"),
            memory("m2", "她喜欢海边"),
            memory("m3", "她喜欢下雨天"),
        )
        assertEquals(listOf("m1", "m3"), WhiffPlanner.pickMemories(memories).map { it.id })
    }

    @Test
    fun `content already present in the request is not repeated`() {
        val archive = listOf(entry("u1", kind = "user", text = "你还记得那年海边的风吗"))
        val memories = listOf(memory("m1", "她最喜欢在晚饭后散步。"))
        val existing = "你还记得那年海边的风吗\n她最喜欢在晚饭后散步。"
        val block = WhiffPlanner.formatBlock(archive, memories, alreadyInContext = existing)
        assertEquals("", block)
        val partial = WhiffPlanner.formatBlock(archive, memories, alreadyInContext = "你还记得那年海边的风吗")
        assertTrue(partial.contains("你记得的事"))
        assertFalse(partial.contains("往昔说过的话"))
        assertTrue(partial.contains("她最喜欢在晚饭后散步。"))
    }

    @Test
    fun `a picked user line brings its immediate old reply`() {
        val picked = listOf(entry("u1", kind = "user", text = "你还记得那年海边吗", at = 1_000L))
        val candidates = picked + listOf(
            entry("a1", kind = "assistant", text = "记得，风很大。", at = 1_010L),
            entry("a2", kind = "assistant", text = "更晚的回复", at = 2_000L),
        )
        val expanded = WhiffPlanner.expandWithReplies(picked, candidates)
        assertEquals(listOf("u1", "a1"), expanded.map { it.id })
    }

    @Test
    fun `a cooling immediate reply is left out instead of substituted`() {
        val picked = listOf(entry("u1", kind = "user", text = "你还记得那年海边吗", at = 1_000L))
        val candidates = picked + listOf(
            entry("a1", kind = "assistant", text = "记得，风很大。", at = 1_010L),
            entry("a2", kind = "assistant", text = "更晚的回复", at = 2_000L),
        )
        val cooling = setOf(WhiffPlanner.archiveCooldownKey(candidates[1]))
        val expanded = WhiffPlanner.expandWithReplies(picked, candidates, cooling)
        assertEquals(listOf("u1"), expanded.map { it.id })
    }

    @Test
    fun `an immediate reply already printed earlier is not substituted either`() {
        val a1 = entry("a1", kind = "assistant", text = "记得，风很大。", at = 1_010L)
        val u1 = entry("u1", kind = "user", text = "你还记得那年海边吗", at = 1_000L)
        val a2 = entry("a2", kind = "assistant", text = "更晚的回复", at = 2_000L)
        val expanded = WhiffPlanner.expandWithReplies(listOf(a1, u1), listOf(u1, a1, a2))
        assertEquals(listOf("a1", "u1"), expanded.map { it.id })
    }

    @Test
    fun `a cooling old line is not repeated by a reply quote`() {
        val quote = "那年海边说的话很长很长"
        val archive = listOf(
            entry(
                "a1",
                kind = "assistant",
                text = "记得，风很大，你把围巾分了我一半。",
                quote = quote,
            ),
        )
        val cooling = setOf(WhiffPlanner.archiveTextCooldownKey(quote))
        val formatted = WhiffPlanner.formatBlockWithKeys(archive, emptyList(), coolingKeys = cooling)
        assertTrue(formatted.text.contains("你当时说：“记得，风很大，你把围巾分了我一半。”"))
        assertFalse(formatted.text.contains("她那时说"))
        assertFalse(formatted.usedKeys.contains(WhiffPlanner.archiveTextCooldownKey(quote)))
    }

    @Test
    fun `an old line is not printed twice as an entry and a reply quote`() {
        val archive = listOf(
            entry("u1", kind = "user", text = "你还记得那年海边吗"),
            entry(
                "a1",
                kind = "assistant",
                text = "记得，风很大，你把围巾分了我一半。",
                quote = "你还记得那年海边吗",
            ),
        )
        val block = WhiffPlanner.formatBlock(archive, emptyList())
        assertEquals(1, Regex("你还记得那年海边吗").findAll(block).count())
        assertTrue(block.contains("你当时说：“记得，风很大，你把围巾分了我一半。”"))
    }

    @Test
    fun `replies far outside the window or from another session are not attached`() {
        val picked = listOf(entry("u1", kind = "user", text = "那天后来呢", at = 1_000L))
        val candidates = picked + listOf(
            entry("far", kind = "assistant", text = "太晚了", at = 1_000L + 46 * 60 * 1000L),
            entry("other", sessionId = "other", kind = "assistant", text = "别段的话", at = 1_001L),
        )
        val expanded = WhiffPlanner.expandWithReplies(picked, candidates)
        assertEquals(listOf("u1"), expanded.map { it.id })
    }

    @Test
    fun `cooling archive entries and memories are skipped`() {
        val now = 2_000_000_000_000L
        val entries = listOf(
            entry("u1", text = "你还记得那年海边的风吗"),
            entry("u2", text = "那天后来下了很久的雨"),
        )
        val archiveCooling = setOf(WhiffPlanner.archiveCooldownKey(entries[0]))
        val remaining = WhiffPlanner.archiveCandidates(
            entries = entries,
            currentSessionId = "current-session",
            privateSessionIds = emptySet(),
            now = now,
            coolingKeys = archiveCooling,
        )
        assertEquals(listOf("u2"), remaining.map { it.id })

        val memories = listOf(
            memory("m1", "她最喜欢在晚饭后散步。"),
            memory("m2", "她怕冷，冬天手脚总是冰凉。"),
        )
        val memoryCooling = setOf(WhiffPlanner.memoryCooldownKey(memories[0]))
        assertEquals(
            listOf("m2"),
            WhiffPlanner.filterCoolingMemories(memories, memoryCooling).map { it.id },
        )
    }

    @Test
    fun `formatted block reports only keys actually written`() {
        val archive = listOf(entry("u1", kind = "user", text = "你还记得那年海边的风吗"))
        val memories = listOf(
            memory("m1", "她最喜欢在晚饭后散步。"),
            memory("m2", "她怕冷，冬天手脚总是冰凉。"),
        )
        val formatted = WhiffPlanner.formatBlockWithKeys(
            archive = archive,
            memories = memories,
            alreadyInContext = "你还记得那年海边的风吗",
        )
        assertFalse(formatted.text.contains("往昔说过的话"))
        assertTrue(formatted.text.contains("她怕冷，冬天手脚总是冰凉。"))
        assertEquals(
            setOf(
                WhiffPlanner.memoryCooldownKey(memories[0]),
                WhiffPlanner.memoryCooldownKey(memories[1]),
            ),
            formatted.usedKeys,
        )
    }
}
