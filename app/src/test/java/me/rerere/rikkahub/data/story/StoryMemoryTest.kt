package me.rerere.rikkahub.data.story

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryMemoryTest {
    private fun finishedClassicEngine(): Pair<StoryEngine, StoryBook> {
        val book = StoryTestFixtures.classicBook()
        var now = 1_000L
        val engine = StoryEngine(book, defaultStorySeats(book, "r1"), clock = { now })
        engine.start()
        now = 1_100L
        val batch = """
            {"say":"开场","actions":[
              {"type":"reveal_page","target":"r1","pages":[1]},
              {"type":"release_prop","propId":"p1"},
              {"type":"reveal_clue","clueId":"c1","target":"all"}
            ]}
        """.trimIndent()
        assertTrue(engine.dispatchDmOutput(batch) is StoryDmDispatchResult.Success)
        now = 1_200L
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}""")) is StoryDmDispatchResult.Success)
        now = 1_300L
        assertTrue(
            engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"choose_ending","endingId":"e1"}""")) is StoryDmDispatchResult.Success
        )
        now = 1_400L
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}""")) is StoryDmDispatchResult.Success)
        return engine to book
    }

    @Test
    fun `finished game produces a play memory draft in xiansheng first person`() {
        val (engine, book) = finishedClassicEngine()
        val archive = engine.toArchive()
        val draft = StoryMemory.buildPlayMemoryDraft(archive, book)

        assertEquals("【游玩】《经典测试本》· 结局一", draft.title)
        assertEquals(StoryMemory.TITLE_PREFIX, draft.title.take(StoryMemory.TITLE_PREFIX.length))
        assertEquals("play", draft.layer)
        assertEquals("elowen", draft.source)
        assertEquals("episode", draft.kind)
        assertEquals(StoryMemory.IMPORTANCE_DEFAULT, draft.importance, 0.0001)
        assertEquals(listOf("游玩", "剧本杀", "classic-test"), draft.tags)
        assertEquals("classic-test", draft.bookId)
        assertEquals("经典测试本", draft.bookTitle)
        assertEquals(1_400L, draft.endedAt)

        assertTrue(draft.content.startsWith("我是先生。这一局我陪用户玩了《经典测试本》（2 人本，经典推理）。"))
        assertTrue(draft.content.contains("我扮演的角色是「甲」——甲的简介"))
        assertTrue(draft.content.contains("同局的角色还有：乙。"))
        assertTrue(draft.content.contains("我们依次走过：第一幕 → 第二幕。"))
        assertTrue(draft.content.contains("角色手册共翻开了 1 页，发放了 1 件道具，透露了 1 条线索。"))
        assertTrue(draft.content.contains("结局是「结局一」"))
        assertTrue(draft.content.contains("结局页：结局一页正文"))
        assertTrue(draft.content.contains("复盘真相：真相内容XYZ"))
        assertTrue(draft.content.contains("我在这一局里的感受"))
        assertTrue(draft.content.length <= StoryMemory.MAX_CONTENT_LENGTH)

        // 引擎侧同一入口
        assertEquals(draft, engine.buildMemoryDraft())
        assertTrue(archive.isFinished)
        assertNotNull(engine.toArchive().endedAt)
    }

    @Test
    fun `memory draft is serializable`() {
        val (engine, _) = finishedClassicEngine()
        val draft = engine.buildMemoryDraft()
        val json = draft.toJson()
        assertTrue(json.contains("\"layer\":\"play\""))
        assertTrue(json.contains("\"source\":\"elowen\""))
        assertTrue(json.contains("\"title\":\"【游玩】《经典测试本》· 结局一\""))
        val decoded = StoryJson.decodeFromString(StoryMemoryDraft.serializer(), json)
        assertEquals(draft, decoded)
        // 存档里的时间可回填到草稿
        assertEquals(1_400L, decoded.endedAt)
    }

    @Test
    fun `unfinished game is rejected with a clear error and no draft is produced`() {
        val book = StoryTestFixtures.classicBook()
        val engine = StoryEngine(book, defaultStorySeats(book, "r1"), clock = { 1L })
        engine.start()
        val archive = engine.toArchive()
        assertFalse(archive.isFinished)
        assertNull(archive.endedAt)
        try {
            StoryMemory.buildPlayMemoryDraft(archive, book)
            throw AssertionError("未结束对局不应生成记忆草稿")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("对局尚未结束"))
            assertTrue(e.message!!.contains("PLAYING"))
        }
        try {
            engine.buildMemoryDraft()
            throw AssertionError("未结束对局不应生成记忆草稿")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("对局尚未结束"))
        }
    }

    @Test
    fun `book mismatch is rejected`() {
        val (engine, book) = finishedClassicEngine()
        val otherBook = StoryTestFixtures.manualBook()
        try {
            StoryMemory.buildPlayMemoryDraft(engine.toArchive(), otherBook)
            throw AssertionError("bookId 不一致应当被拒绝")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("不一致"))
            assertTrue(e.message!!.contains(otherBook.id))
        }
        assertTrue(book.id != otherBook.id)
    }

    @Test
    fun `manual game without endings still yields a draft with an undecided ending`() {
        val book = StoryTestFixtures.manualBook()
        val engine = StoryEngine(book, defaultStorySeats(book, "r1"), clock = { 5_000L })
        engine.start()
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}""")) is StoryDmDispatchResult.Success)
        val draft = engine.buildMemoryDraft()

        assertEquals("【游玩】《极简手册本》", draft.title)
        assertEquals("play", draft.layer)
        assertEquals("elowen", draft.source)
        assertNull(engine.toArchive().ending)
        assertTrue(draft.content.startsWith("我是先生。"))
        assertTrue(draft.content.contains("我扮演的角色是「甲」"))
        assertTrue(draft.content.contains("结局是「结局未定」"))
        assertFalse(draft.content.contains("结局页："))
        assertFalse(draft.content.contains("复盘真相："))
        assertTrue(draft.content.length <= StoryMemory.MAX_CONTENT_LENGTH)
    }

    @Test
    fun `long content is truncated under the content limit`() {
        val longTruth = "真相内容XYZ" + "长".repeat(3_000)
        val longTitle = "很长的书名".repeat(600)
        val json = StoryTestFixtures.classicJson()
            .replace("\"title\": \"经典测试本\"", "\"title\": \"$longTitle\"")
            .replace("\"真相内容XYZ\"", "\"$longTruth\"")
        val book = StoryBookLoader.parse(json)
        assertTrue(book.title.length > StoryMemory.MAX_CONTENT_LENGTH)
        assertTrue(book.truth!!.pages.first().text.length > StoryMemory.MAX_CONTENT_LENGTH)

        var now = 100L
        val engine = StoryEngine(book, defaultStorySeats(book, "r1"), clock = { now })
        engine.start()
        now = 200L
        assertTrue(
            engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"choose_ending","endingId":"e1"}""")) is StoryDmDispatchResult.Success
        )
        now = 300L
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}""")) is StoryDmDispatchResult.Success)
        val draft = engine.buildMemoryDraft()
        assertTrue(draft.content.length <= StoryMemory.MAX_CONTENT_LENGTH)
        assertTrue(draft.content.endsWith("…（已截断）"))
        assertTrue(draft.content.contains("真相内容XYZ"))
    }
}
