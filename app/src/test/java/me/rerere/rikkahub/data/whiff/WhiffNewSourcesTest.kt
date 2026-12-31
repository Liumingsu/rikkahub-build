package me.rerere.rikkahub.data.whiff

import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.repository.CloudMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiffNewSourcesTest {
    private fun continuityCandidate(
        id: Long,
        content: String,
        layer: String = "experience",
        summary: String = "",
        happenedAt: String = "2025-07-12",
        keywordScore: Double = 0.0,
        semanticScore: Double = 0.0,
    ) = WhiffContinuityCandidate(
        id = id,
        layer = layer,
        content = content,
        summary = summary,
        happenedAt = happenedAt,
        keywordScore = keywordScore,
        semanticScore = semanticScore,
    )

    private fun continuityHit(
        id: Long = 1,
        content: String,
        layer: String = "experience",
        date: String = "2025-07-12",
        summary: String = "",
    ) = WhiffContinuityHit(
        id = id,
        layer = layer,
        content = content,
        date = date,
        summary = summary,
    )

    private fun reunionHit(
        id: Long = 1,
        seq: Int = id.toInt(),
        archiveId: String = "archive-1",
        archiveTitle: String = "旧手机",
        role: String = "user",
        date: String = "2025-03-02 20:00",
        content: String,
    ) = WhiffReunionHit(
        archiveId = archiveId,
        archiveTitle = archiveTitle,
        messageId = id,
        seq = seq,
        role = role,
        date = date,
        content = content,
    )

    private fun archiveEntry(
        id: String,
        kind: String,
        text: String,
    ) = ArchiveEntry(
        id = id,
        sessionId = "old-session",
        kind = kind,
        text = text,
        at = 1_700_000_000_000L,
    )

    private fun cloudMemory(id: String, content: String) = CloudMemory(
        id = id,
        layer = "core",
        title = "",
        content = content,
        tags = emptyList(),
        at = 1_700_000_000_000L,
        importance = 3,
    )

    @Test
    fun `relevance tokens keep informative words and drop conversational filler`() {
        val tokens = WhiffRecallRanking.relevanceTokens("你还记得那年海边的风吗")
        assertTrue("海边" in tokens)
        assertFalse("你还" in tokens)
        assertFalse("记得" in tokens)
        assertEquals("海边", WhiffRecallRanking.searchKeywords("你还记得那年海边吗").first())
        assertTrue(WhiffRecallRanking.relevanceTokens("嗯").isEmpty())
    }

    @Test
    fun `continuity ranking keeps related memories drops unrelated and dedupes body`() {
        val candidates = listOf(
            continuityCandidate(
                id = 1,
                content = "去年夏天我们在海边捡了一下午贝壳，你说海水很凉。",
                summary = "海边的下午",
                keywordScore = 1.0,
                semanticScore = 0.62,
            ),
            continuityCandidate(
                id = 2,
                content = "今天中午吃了番茄炒蛋，还买了牛奶。",
                keywordScore = 5.0,
                semanticScore = 0.30,
            ),
            continuityCandidate(
                id = 3,
                content = "去年夏天我们在海边捡了一下午贝壳 你说海水很凉",
                keywordScore = 0.2,
            ),
            continuityCandidate(
                id = 6,
                content = "浪花打湿了裤脚，我们谁也没舍得先走。",
                semanticScore = 0.80,
            ),
        )

        val hits = WhiffRecallRanking.rankContinuity("你还记得那年海边吗", candidates, limit = 3)

        // 同一段正文只留 keyword 权重更高的 id=1；纯语义的 id=6 可以浮现，但排在词面命中之后。
        assertEquals(listOf(1L, 6L), hits.map { it.id })
        assertEquals("2025-07-12", hits.first().date)
        assertEquals("experience", hits.first().layer)
        assertEquals("海边的下午", hits.first().summary)
        assertTrue(hits.first().score > hits.last().score)
    }

    @Test
    fun `keyword score alone never surfaces an unrelated memory`() {
        val hits = WhiffRecallRanking.rankContinuity(
            query = "你还记得那年海边吗",
            candidates = listOf(
                continuityCandidate(id = 1, content = "今天中午吃了番茄炒蛋。", keywordScore = 99.0),
            ),
        )
        assertTrue(hits.isEmpty())
    }

    @Test
    fun `continuity semantic hit needs a high score`() {
        val hits = WhiffRecallRanking.rankContinuity(
            query = "心里有点乱",
            candidates = listOf(
                continuityCandidate(id = 10, content = "窗外的雨下了一整夜。", semanticScore = 0.90),
                continuityCandidate(id = 11, content = "明天要记得买牛奶。", semanticScore = 0.50),
            ),
        )
        assertEquals(listOf(10L), hits.map { it.id })
    }

    @Test
    fun `a single weak word is not enough to surface a memory`() {
        val hits = WhiffRecallRanking.rankContinuity(
            query = "你喜欢什么",
            candidates = listOf(
                continuityCandidate(id = 1, content = "我喜欢猫。"),
            ),
        )
        assertTrue(hits.isEmpty())
    }

    @Test
    fun `reunion ranking keeps matching old lines and excludes current recent and noise`() {
        val candidates = listOf(
            reunionHit(id = 1, role = "user", date = "2025-03-02 20:00", content = "那年我们在海边坐到天黑，你说不想回去。"),
            reunionHit(id = 2, role = "assistant", date = "2025-03-02 20:01", content = "记得，海边的风很大，你把围巾分了我一半。"),
            reunionHit(id = 3, role = "user", date = "2025-03-03 09:00", content = "今天中午吃什么好呢"),
            reunionHit(id = 4, role = "user", date = "2025-03-03 09:01", content = "你还记得海边吗"),
            reunionHit(id = 5, role = "user", date = "2025-03-03 09:02", content = "我们明天去海边吧"),
            reunionHit(id = 6, role = "user", date = "2025-03-03 09:03", content = "海边"),
            reunionHit(id = 7, role = "system", date = "2025-03-03 09:04", content = "海边系统提示"),
            reunionHit(id = 8, role = "user", date = "2025-03-02 20:00", content = "那年我们在海边坐到天黑 你说不想回去"),
        )

        val hits = WhiffRecallRanking.rankReunion(
            query = "你还记得海边吗",
            candidates = candidates,
            limit = 3,
            excludeTexts = listOf("你还记得海边吗", "我们明天去海边吧"),
        )

        assertEquals(listOf(2L, 1L), hits.map { it.messageId })
        assertTrue(hits.none { it.role != "user" && it.role != "assistant" })
        assertTrue(hits.none { it.content.contains("明天去海边") })
        assertTrue(hits.none { it.content.contains("吃什么") })
        assertTrue(hits.none { it.content.contains("系统提示") })
    }

    @Test
    fun `reunion already present in the request is not surfaced again`() {
        val oldLine = "记得，海边的风很大，你把围巾分了我一半。"
        val hits = WhiffRecallRanking.rankReunion(
            query = "你还记得海边吗",
            candidates = listOf(reunionHit(id = 2, role = "assistant", content = oldLine)),
            alreadyInContext = "system\n$oldLine\nuser\n今天天气不错",
        )
        assertTrue(hits.isEmpty())
    }

    @Test
    fun `continuity and reunion already in the request are not repeated with different punctuation`() {
        val memory = WhiffContinuityCandidate(
            id = 5L,
            layer = "experience",
            content = "去年冬天我们在海边捡到一只橘猫，后来把它带回了家。",
            happenedAt = "2025-12-01",
        )
        val reunion = WhiffReunionHit(
            archiveId = "archive-9",
            archiveTitle = "旧手机",
            messageId = 12L,
            seq = 3,
            role = "assistant",
            date = "2025-11-02 20:00",
            content = "你当时答应过，等雪停了就带我一起去看海。",
        )
        val alreadyInContext = "system\n去年冬天，我们在海边捡到一只橘猫，后来把它带回了家！\n" +
            "user\n你当时答应过，等雪停了就带我一起去看海~"
        val result = WhiffPlanner.formatBlockWithKeys(
            archive = emptyList(),
            memories = emptyList(),
            alreadyInContext = alreadyInContext,
            continuity = WhiffRecallRanking.rankContinuity("还记得海边橘猫看海吗", listOf(memory), 3),
            reunion = WhiffRecallRanking.rankReunion(
                "还记得海边橘猫看海吗",
                listOf(reunion),
                3,
                alreadyInContext = alreadyInContext,
            ),
        )
        assertEquals("", result.text)
    }

    @Test
    fun `every surfaced new-source item is explicitly tagged with whiff`() {
        val continuity = continuityHit(
            id = 1,
            content = "她怕冷，冬天总把手塞进你口袋。",
            layer = "deep",
            date = "2025-12-01",
            summary = "冬天的小动作",
        )
        val reunion = reunionHit(
            id = 7,
            seq = 2,
            archiveTitle = "旧手机",
            role = "assistant",
            date = "2024-11-03 21:05",
            content = "海边的风很大，你把围巾分了我一半。",
        )

        val formatted = WhiffPlanner.formatBlockWithKeys(
            archive = emptyList(),
            memories = emptyList(),
            continuity = listOf(continuity),
            reunion = listOf(reunion),
        )

        assertTrue(formatted.text.contains("本机记忆库里的事："))
        assertTrue(formatted.text.contains("重逢档案里的旧对话："))
        assertTrue(formatted.text.contains("（2025-12-01）[deep]【冬天的小动作】她怕冷，冬天总把手塞进你口袋。"))
        assertTrue(formatted.text.contains("（2024-11-03 21:05）《旧手机》你当时说：“海边的风很大，你把围巾分了我一半。”"))

        val bullets = formatted.text.lines().filter { it.trimStart().startsWith("- ") }
        assertEquals(2, bullets.size)
        assertTrue(bullets.all { it.startsWith("- [whiff] ") })

        // 仍然明确告诉模型：这些不是她这轮新说的话，要自然回应、不要当成新消息。
        assertTrue(formatted.text.contains("不是诉诉这轮新说的话"))
        assertTrue(formatted.text.contains("不是她这轮新发来的消息"))
        assertTrue(formatted.text.contains("自然地回应"))
        assertTrue(formatted.text.contains("不用写出 [whiff]"))

        assertEquals(
            setOf(
                WhiffRecallRanking.continuityCooldownKey(continuity),
                WhiffRecallRanking.continuityTextCooldownKey(continuity.content),
                WhiffRecallRanking.reunionCooldownKey(reunion),
                WhiffRecallRanking.reunionTextCooldownKey(reunion.content),
            ),
            formatted.usedKeys,
        )
    }

    @Test
    fun `the same body across continuity reunion archive and memory is printed once`() {
        val shared = "她最喜欢在晚饭后散步。"
        val continuity = continuityHit(id = 11, content = shared, layer = "experience", date = "2025-07-12")
        val reunion = reunionHit(id = 21, role = "user", content = shared)
        val archive = archiveEntry(id = "a1", kind = "user", text = shared)
        val memory = cloudMemory(id = "m1", content = shared)

        val formatted = WhiffPlanner.formatBlockWithKeys(
            archive = listOf(archive),
            memories = listOf(memory),
            continuity = listOf(continuity),
            reunion = listOf(reunion),
        )

        assertEquals(1, Regex(Regex.escape(shared)).findAll(formatted.text).count())
        assertTrue(formatted.text.contains("本机记忆库里的事："))
        assertFalse(formatted.text.contains("重逢档案里的旧对话："))
        assertFalse(formatted.text.contains("往昔说过的话："))
        assertFalse(formatted.text.contains("你记得的事："))
        assertEquals(
            setOf(
                WhiffRecallRanking.continuityCooldownKey(continuity),
                WhiffRecallRanking.continuityTextCooldownKey(shared),
            ),
            formatted.usedKeys,
        )
    }

    @Test
    fun `cooling filters use stable keys for new sources`() {
        val content = "她最喜欢在晚饭后散步。"
        val continuity = continuityHit(id = 11, content = content)
        val reunion = reunionHit(id = 21, seq = 5, archiveId = "archive-9", content = content)

        assertEquals("continuity:11", WhiffRecallRanking.continuityCooldownKey(continuity))
        assertEquals(
            WhiffRecallRanking.continuityCooldownKey(continuity),
            WhiffRecallRanking.continuityCooldownKey(continuity.copy(content = "改过的正文")),
        )
        assertEquals(
            WhiffRecallRanking.reunionCooldownKey(reunion),
            WhiffRecallRanking.reunionCooldownKey(reunion.copy()),
        )
        assertNotEquals(
            WhiffRecallRanking.reunionCooldownKey(reunion),
            WhiffRecallRanking.reunionCooldownKey(reunion.copy(content = "改过的正文")),
        )
        assertEquals(
            WhiffRecallRanking.reunionTextCooldownKey(content),
            WhiffRecallRanking.reunionTextCooldownKey("  $content  "),
        )
        assertNotEquals(
            WhiffRecallRanking.reunionCooldownKey(reunion),
            WhiffRecallRanking.reunionCooldownKey(reunion.copy(seq = 6)),
        )
        assertTrue(
            WhiffRecallRanking.filterCoolingContinuity(
                listOf(continuity),
                setOf(WhiffRecallRanking.continuityTextCooldownKey(content)),
            ).isEmpty()
        )
        assertTrue(
            WhiffRecallRanking.filterCoolingReunion(
                listOf(reunion),
                setOf(WhiffRecallRanking.reunionCooldownKey(reunion)),
            ).isEmpty()
        )
        assertEquals(
            listOf(continuity),
            WhiffRecallRanking.filterCoolingContinuity(listOf(continuity), setOf("unrelated-key")),
        )
        assertEquals(
            listOf(reunion),
            WhiffRecallRanking.filterCoolingReunion(listOf(reunion), setOf("unrelated-key")),
        )
    }

    @Test
    fun `cooling removes only the affected new-source item and does not mark it`() {
        val coolingContinuity = continuityHit(id = 1, content = "她最喜欢在晚饭后散步。")
        val visibleContinuity = continuityHit(id = 2, content = "她怕冷，冬天总把手塞进你口袋。")
        val coolingReunion = reunionHit(id = 3, role = "user", content = "那年我们在海边坐到天黑。")
        val visibleReunion = reunionHit(id = 4, role = "user", content = "海边的风很大，你把围巾分了我一半。")

        val formatted = WhiffPlanner.formatBlockWithKeys(
            archive = emptyList(),
            memories = emptyList(),
            coolingKeys = setOf(
                WhiffRecallRanking.continuityCooldownKey(coolingContinuity),
                WhiffRecallRanking.reunionTextCooldownKey(coolingReunion.content),
            ),
            continuity = listOf(coolingContinuity, visibleContinuity),
            reunion = listOf(coolingReunion, visibleReunion),
        )

        assertFalse(formatted.text.contains(coolingContinuity.content))
        assertFalse(formatted.text.contains(coolingReunion.content))
        assertTrue(formatted.text.contains(visibleContinuity.content))
        assertTrue(formatted.text.contains(visibleReunion.content))
        assertFalse(formatted.usedKeys.any { it.contains(":1") || it.contains(":3") })
        assertTrue(formatted.usedKeys.contains(WhiffRecallRanking.continuityCooldownKey(visibleContinuity)))
        assertTrue(formatted.usedKeys.contains(WhiffRecallRanking.continuityTextCooldownKey(visibleContinuity.content)))
        assertTrue(formatted.usedKeys.contains(WhiffRecallRanking.reunionCooldownKey(visibleReunion)))
        assertTrue(formatted.usedKeys.contains(WhiffRecallRanking.reunionTextCooldownKey(visibleReunion.content)))
    }

    @Test
    fun `block budget keeps the first item of each new source`() {
        val continuity = (0 until 10).map { i ->
            continuityHit(id = i.toLong() + 1, content = "连续记忆第${i}条：" + "海".repeat(200), date = "2025-07-12")
        }
        val reunion = (0 until 10).map { i ->
            reunionHit(id = i.toLong() + 1, role = "user", content = "重逢旧话第${i}条：" + "风".repeat(200), date = "2025-03-02 20:00")
        }

        val formatted = WhiffPlanner.formatBlockWithKeys(
            archive = emptyList(),
            memories = emptyList(),
            continuity = continuity,
            reunion = reunion,
        )

        assertTrue(formatted.text.length <= WhiffPlanner.MAX_BLOCK_CHARS)
        assertTrue(formatted.text.contains("本机记忆库里的事："))
        assertTrue(formatted.text.contains("重逢档案里的旧对话："))
        assertTrue(formatted.text.contains("连续记忆第0条："))
        assertTrue(formatted.text.contains("重逢旧话第0条："))
        assertTrue(formatted.text.lines().filter { it.trimStart().startsWith("- ") }.all { it.startsWith("- [whiff] ") })
    }

    @Test
    fun `long new-source texts are clipped and still tagged`() {
        val longContinuity = continuityHit(id = 1, content = "记".repeat(500), date = "2025-07-12")
        val longReunion = reunionHit(id = 2, role = "user", content = "旧".repeat(500), date = "2025-03-02 20:00")

        val formatted = WhiffPlanner.formatBlockWithKeys(
            archive = emptyList(),
            memories = emptyList(),
            continuity = listOf(longContinuity),
            reunion = listOf(longReunion),
        )

        assertTrue(formatted.text.contains("记".repeat(WhiffPlanner.MAX_CONTINUITY_TEXT_CHARS) + "…"))
        assertTrue(formatted.text.contains("旧".repeat(WhiffPlanner.MAX_REUNION_TEXT_CHARS) + "…"))
        assertFalse(formatted.text.contains("记".repeat(WhiffPlanner.MAX_CONTINUITY_TEXT_CHARS + 1)))
        assertFalse(formatted.text.contains("旧".repeat(WhiffPlanner.MAX_REUNION_TEXT_CHARS + 1)))
        assertTrue(formatted.text.lines().filter { it.trimStart().startsWith("- ") }.all { it.startsWith("- [whiff] ") })
    }
}
