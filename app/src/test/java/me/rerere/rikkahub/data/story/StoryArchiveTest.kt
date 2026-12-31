package me.rerere.rikkahub.data.story

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryArchiveTest {
    private fun finishedClassicEngine(): Pair<StoryEngine, StoryBook> {
        val book = StoryTestFixtures.classicBook()
        var now = 1_000L
        val engine = StoryEngine(book, defaultStorySeats(book, xianshengRoleId = "r1"), clock = { now })
        engine.start()
        now = 1_050L
        assertTrue(engine.setSeatModel("player:r1", "deepseek", "deepseek-chat", "high"))
        now = 1_100L
        val batch = """
            {"say":"开场旁白","actions":[
              {"type":"reveal_page","target":"r1","pages":[1]},
              {"type":"release_prop","propId":"p1"},
              {"type":"reveal_info","text":"大家到齐了","target":"all"}
            ]}
        """.trimIndent()
        assertTrue(engine.dispatchDmOutput(batch) is StoryDmDispatchResult.Success)
        now = 1_200L
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}""")) is StoryDmDispatchResult.Success)
        now = 1_300L
        assertTrue(
            engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_clue","clueId":"c1","target":"all"}""")) is StoryDmDispatchResult.Success
        )
        now = 1_400L
        assertTrue(
            engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"choose_ending","endingId":"e1"}""")) is StoryDmDispatchResult.Success
        )
        now = 1_500L
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}""")) is StoryDmDispatchResult.Success)
        return engine to book
    }

    @Test
    fun `archive carries lineup acts events grants ending models and times and round-trips`() {
        val (engine, book) = finishedClassicEngine()
        val archive = engine.toArchive()

        assertEquals(STORY_ARCHIVE_SCHEMA_VERSION, archive.schemaVersion)
        assertEquals("classic-test", archive.bookId)
        assertEquals("经典测试本", archive.bookTitle)
        assertEquals("classic", archive.bookType)
        assertEquals(2, archive.bookVersion)
        assertEquals(2, archive.playerCount)
        // 选角
        assertEquals(4, archive.seats.size)
        assertEquals(listOf("host", "player:r1", "player:r2", "npc:n1"), archive.seats.map { it.id })
        // 幕次与发放
        assertEquals(listOf("a1", "a2"), archive.state.actHistory)
        assertEquals("a2", archive.state.currentActId)
        assertEquals(listOf(1), archive.state.revealedPages["r1"])
        assertEquals("p1", archive.state.releasedProps.single().propId)
        assertEquals("c1", archive.state.revealedClues.single().clueId)
        assertEquals("大家到齐了", archive.state.revealedInfo.single().text)
        // 结局与阶段
        assertEquals("e1", archive.state.selectedEndingId)
        assertEquals(1_400L, archive.state.endingChosenAt)
        assertNotNull(archive.ending)
        assertEquals("e1", archive.ending!!.id)
        assertEquals("结局一", archive.ending!!.name)
        assertEquals(1_400L, archive.ending!!.chosenAt)
        assertEquals(StoryPhase.REVIEW, archive.state.phase)
        assertTrue(archive.isFinished)
        // 事件日志完整
        val types = archive.events.map { it.type }
        assertTrue(types.contains(StoryEventTypes.SESSION_STARTED))
        assertTrue(types.contains(StoryEventTypes.ACT_ENTERED))
        assertTrue(types.contains(StoryEventTypes.DM_SAY))
        assertTrue(types.contains(StoryEventTypes.PAGE_REVEALED))
        assertTrue(types.contains(StoryEventTypes.PROP_RELEASED))
        assertTrue(types.contains(StoryEventTypes.INFO_REVEALED))
        assertTrue(types.contains(StoryEventTypes.CLUE_REVEALED))
        assertTrue(types.contains(StoryEventTypes.ENDING_SELECTED))
        assertEquals(StoryEventTypes.GAME_FINISHED, types.last())
        // 模型分配
        assertEquals(
            StorySeatModel("deepseek", "deepseek-chat", "high"),
            archive.modelAssignments["player:r1"],
        )
        // 时间
        assertEquals(1_000L, archive.startedAt)
        assertEquals(1_500L, archive.endedAt)
        assertEquals(1_500L, archive.updatedAt)

        // 存档文本往返
        val pretty = StoryArchiveCodec.encodePretty(archive)
        assertTrue(pretty.contains("\"schemaVersion\": 1"))
        assertTrue(pretty.contains("\"phase\": \"review\""))
        val decoded = StoryArchiveCodec.decode(pretty)
        assertEquals(archive, decoded)

        // 恢复后状态一致，且仍可生成记忆草稿
        val restored = StoryEngine.restore(book, decoded, clock = { 9_999L })
        assertEquals(archive.state, restored.state)
        assertEquals(archive.events, restored.events)
        assertEquals(archive.seats, restored.seats)
        assertEquals(archive.modelAssignments, restored.modelAssignments)
        assertEquals(archive, restored.toArchive())
        assertTrue(restored.memoryAllowed)
        assertEquals(book.id, restored.buildMemoryDraft().bookId)
        // 复盘阶段仍不接受 DM 动作
        assertTrue(restored.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}""")) is StoryDmDispatchResult.Failure)
    }

    @Test
    fun `archive tolerates unknown fields and rejects newer schema versions`() {
        val (engine, book) = finishedClassicEngine()
        val archive = engine.toArchive()
        val compact = StoryArchiveCodec.encode(archive)

        val withExtra = compact.dropLast(1) + ",\"futureField\":123}"
        assertEquals(archive, StoryArchiveCodec.decode(withExtra))

        val newer = compact.replace("\"schemaVersion\":1", "\"schemaVersion\":999")
        assertTrue(newer != compact)
        try {
            StoryArchiveCodec.decode(newer)
            throw AssertionError("更高版本存档应当被拒绝")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("存档版本 999"))
        }
        // 恢复时 bookId 不一致必须报错
        try {
            StoryEngine.restore(StoryTestFixtures.manualBook(), archive)
            throw AssertionError("bookId 不一致应当被拒绝")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("不一致"))
        }
        assertTrue(book.id == archive.bookId)
    }

    @Test
    fun `mid-game archive can be restored and continued in the same act`() {
        val book = StoryTestFixtures.classicBook()
        var now = 2_000L
        val engine = StoryEngine(book, defaultStorySeats(book, "r1"), clock = { now })
        engine.start()
        now = 2_100L
        assertTrue(
            engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_page","target":"r1","pages":[1],"say":"翻页"}""")) is
                StoryDmDispatchResult.Success
        )
        val archive = engine.toArchive()
        assertEquals(StoryPhase.PLAYING, archive.state.phase)

        val decoded = StoryArchiveCodec.decode(StoryArchiveCodec.encode(archive))
        val restoredNow = 3_000L
        val restored = StoryEngine.restore(book, decoded, clock = { restoredNow })
        assertEquals(StoryPhase.PLAYING, restored.phase)
        assertEquals("a1", restored.state.currentActId)
        assertEquals(listOf(1), restored.state.revealedPages["r1"])
        assertEquals(engine.events, restored.events)

        // 恢复后的首个事件 seq 应接续旧日志
        val next = restored.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_info","text":"恢复后继续","target":"all"}"""))
        assertTrue(next is StoryDmDispatchResult.Success)
        next as StoryDmDispatchResult.Success
        assertEquals(decoded.events.last().seq + 1, next.events.first().seq)
        assertEquals("恢复后继续", restored.state.revealedInfo.single().text)
        assertEquals(2_000L, restored.toArchive().startedAt)

        // 尚未结束不能生成记忆草稿，也不能恢复成别的书
        try {
            restored.buildMemoryDraft()
            throw AssertionError("未结束不应生成记忆草稿")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("尚未结束"))
        }
    }
}
