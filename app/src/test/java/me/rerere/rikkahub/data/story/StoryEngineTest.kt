package me.rerere.rikkahub.data.story

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryEngineTest {
    private fun classicEngine(started: Boolean = true): StoryEngine {
        val engine = StoryEngine(StoryTestFixtures.classicBook(), clock = { 1_000L })
        if (started) engine.start()
        return engine
    }

    private fun assertFailure(result: StoryDmDispatchResult): StoryDmDispatchResult.Failure {
        assertTrue("期望 dispatch 失败，实际：$result", result is StoryDmDispatchResult.Failure)
        return result as StoryDmDispatchResult.Failure
    }

    @Test
    fun `start enters first act and reject before start`() {
        val engine = StoryEngine(StoryTestFixtures.classicBook(), clock = { 1_000L })
        assertFalse(engine.state.started)
        // 未 start 时不能接受 DM 输出
        assertFailure(engine.dispatchDmOutput("""{"say":"x","actions":[]}"""))

        val state = engine.start()
        assertTrue(state.started)
        assertEquals(StoryPhase.PLAYING, engine.phase)
        assertEquals("a1", state.currentActId)
        assertEquals(listOf("a1"), state.actHistory)
        assertEquals(StoryEventTypes.SESSION_STARTED, engine.events.first().type)
        assertEquals(StoryEventTypes.ACT_ENTERED, engine.events.last().type)

        // 不能重复开始
        try {
            engine.start()
            throw AssertionError("重复 start 应当抛异常")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("已经开始"))
        }
    }

    @Test
    fun `valid batch is applied atomically and advances the state machine`() {
        val engine = classicEngine()
        val json = """
            {
              "say": "欢迎来到第一幕",
              "actions": [
                {"type": "reveal_page", "target": "r1", "page": 1},
                {"type": "release_prop", "propId": "p1"},
                {"type": "reveal_clue", "clueId": "c1", "target": "all"},
                {"type": "reveal_info", "text": "书房门开了", "target": "all"}
              ]
            }
        """.trimIndent()
        val result = engine.dispatchDmOutput(json)

        assertTrue(result is StoryDmDispatchResult.Success)
        result as StoryDmDispatchResult.Success
        assertEquals(4, result.applied.size)
        assertEquals(listOf(1), engine.state.revealedPages["r1"])
        assertEquals(1, engine.state.releasedProps.size)
        assertEquals("p1", engine.state.releasedProps.single().propId)
        assertEquals(STORY_TARGET_ALL, engine.state.releasedProps.single().to)
        assertEquals("a1", engine.state.releasedProps.single().actId)
        assertEquals("c1", engine.state.revealedClues.single().clueId)
        assertEquals("书房门开了", engine.state.revealedInfo.single().text)
        assertEquals(1, engine.events.count { it.type == StoryEventTypes.DM_SAY })
        assertEquals(5, result.events.size) // 1 条旁白 + 4 个动作

        // 推进到第二幕
        val advance = engine.dispatchDmOutput("""{"say":"进入第二幕","actions":[{"type":"advance"}]}""")
        assertTrue(advance is StoryDmDispatchResult.Success)
        assertEquals("a2", engine.state.currentActId)
        assertEquals(listOf("a1", "a2"), engine.state.actHistory)
        // 当前幕脚本里带默认目标/all 的发放记录仍保留 actId
        assertEquals("a1", engine.state.releasedProps.single().actId)

        // 最后一幕：没选结局不能 finish，选完结局后 advance 被拒，finish 进入复盘
        val finishTooEarly = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}""")))
        assertTrue(finishTooEarly.message.contains("尚未选择结局"))
        val choose = engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"choose_ending","endingId":"e1"}"""))
        assertTrue(choose is StoryDmDispatchResult.Success)
        assertEquals("e1", engine.state.selectedEndingId)
        assertNotNull(engine.state.endingChosenAt)
        val advanceLast = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}""")))
        assertTrue(advanceLast.message.contains("请使用 finish"))
        val finish = engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}"""))
        assertTrue(finish is StoryDmDispatchResult.Success)
        assertEquals(StoryPhase.REVIEW, engine.phase)
        assertEquals(StoryEventTypes.GAME_FINISHED, engine.events.last().type)
    }

    @Test
    fun `illegal actions are rejected with explicit reasons and rollback the whole batch`() {
        val engine = classicEngine()
        val beforeState = engine.state
        val beforeEvents = engine.events

        // 一批里第 2 个动作非法：第一个也不能生效，旁白也不能写入
        val batch = """
            {
              "say": "这段旁白不应被记录",
              "actions": [
                {"type": "reveal_page", "target": "r1", "pages": [1]},
                {"type": "release_prop", "propId": "p1", "target": "不存在的席位"}
              ]
            }
        """.trimIndent()
        val result = assertFailure(engine.dispatchDmOutput(batch))
        assertTrue(result.message.contains("actions[1] 被拒绝"))
        assertTrue(result.message.contains("target"))
        assertEquals(beforeState, engine.state)
        assertEquals(beforeEvents, engine.events)

        // 不在白名单
        val unknown = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"delete_everything"}""")))
        assertTrue(unknown.message.contains("未知动作类型"))
        // 页码越界
        val outOfRange = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_page","target":"r1","pages":[1,99]}""")))
        assertTrue(outOfRange.message.contains("越界"))
        // 未存在角色
        val noRole = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_page","target":"nobody","pages":[1]}""")))
        assertTrue(noRole.message.contains("缺少有效的 target"))
        // 道具在幕限制外发放
        engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}""")) // 进入 a2
        val wrongAct = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"release_prop","propId":"p1"}""")))
        assertTrue(wrongAct.message.contains("限在幕 a1"))
        // 未知线索
        val noClue = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_clue","clueId":"nope"}""")))
        assertTrue(noClue.message.contains("线索不存在"))
        // 空信息
        val emptyInfo = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_info","text":"   "}""")))
        assertTrue(emptyInfo.message.contains("非空的 text"))
        // 非法 JSON
        val badJson = assertFailure(engine.dispatchDmOutput("这不是 JSON"))
        assertTrue(badJson.message.contains("不是合法 JSON"))
        // 空输出
        val empty = assertFailure(engine.dispatchDmOutput("   "))
        assertTrue(empty.message.contains("DM 输出为空"))
        // 上面全部失败后状态仍未改变
        assertEquals(engine.state.revealedPages, emptyMap<String, List<Int>>())
        assertEquals(0, engine.state.releasedProps.size)
    }

    @Test
    fun `duplicate reveal is rejected and aliases and fenced json are accepted`() {
        val engine = classicEngine()
        val fenced = """
            ```json
            {"say":"开场","actions":[{"type":"read","target":"r1","pages":[1]}]}
            ```
        """.trimIndent()
        assertTrue(engine.dispatchDmOutput(fenced) is StoryDmDispatchResult.Success)
        assertEquals(listOf(1), engine.state.revealedPages["r1"])

        val dup = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_page","target":"r1","page":1}""")))
        assertTrue(dup.message.contains("已经翻过"))

        val release = engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"release","propId":"p1"}"""))
        assertTrue(release is StoryDmDispatchResult.Success)
        assertEquals(1, engine.state.releasedProps.size)

        val releaseDup = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"release_prop","propId":"道具一"}""")))
        assertTrue(releaseDup.message.contains("不能重复发放"))
    }

    @Test
    fun `finish works without endings and review blocks further actions`() {
        val book = StoryTestFixtures.manualBook()
        val engine = StoryEngine(book, clock = { 2_000L })
        engine.start()
        val advance = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}""")))
        assertTrue(advance.message.contains("请使用 finish"))
        val finish = engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}"""))
        assertTrue(finish is StoryDmDispatchResult.Success)
        assertTrue(engine.isReview)
        assertNull(engine.toArchive().ending)

        val afterReview = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_info","text":"x"}""")))
        assertTrue(afterReview.message.contains("复盘阶段"))
    }

    @Test
    fun `tool policy and memory lock follow phase`() {
        val engine = classicEngine()
        assertFalse(engine.memoryAllowed)
        assertTrue(engine.allowedTools.isEmpty())
        val playing = engine.toolPolicy()
        assertFalse(playing.memoryAllowed)
        assertTrue(playing.blockedTools.contains(StoryToolPolicy.MEMORY_READ))
        assertTrue(playing.blockedTools.contains(StoryToolPolicy.PAST_RECALL))
        assertTrue(playing.blockedTools.contains(StoryToolPolicy.WEB_SEARCH))
        assertTrue(playing.allowedTools.isEmpty())

        engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"choose_ending","endingId":"e1"}"""))
        engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}"""))
        assertTrue(engine.memoryAllowed)
        val review = engine.toolPolicy()
        assertTrue(review.memoryAllowed)
        assertEquals(listOf(StoryToolPolicy.MEMORY_WRITE_PLAY), review.allowedTools)
        assertTrue(review.blockedTools.isEmpty())
    }

    @Test
    fun `model assignments are stored per seat`() {
        val book = StoryTestFixtures.classicBook()
        val seats = defaultStorySeats(book, xianshengRoleId = "r1")
        val engine = StoryEngine(book, seats, clock = { 3_000L })
        assertTrue(seats.first { it.id == "player:r1" }.isXiansheng)
        assertFalse(seats.first { it.id == "player:r2" }.isXiansheng)
        assertEquals(
            listOf("host", "player:r1", "player:r2", "npc:n1"),
            seats.map { it.id },
        )

        assertTrue(engine.setSeatModel("player:r1", "deepseek", "deepseek-chat", "high"))
        assertEquals(
            StorySeatModel("deepseek", "deepseek-chat", "high"),
            engine.modelFor("player:r1"),
        )
        assertFalse(engine.setSeatModel("player:unknown", "deepseek", "deepseek-chat"))
        assertFalse(engine.setSeatModel("player:r2", " ", "deepseek-chat"))
        assertNull(engine.modelFor("player:r2"))
    }

    @Test
    fun `real manual book can be played through to a selected ending`() {
        val book = StoryTestFixtures.requireRealBook()
        var time = 10_000L
        val engine = StoryEngine(book, defaultStorySeats(book, xianshengRoleId = "shenzhi"), clock = { time })

        engine.start()
        assertEquals("prologue", engine.state.currentActId)
        assertTrue(engine.seats.first { it.id == "player:shenzhi" }.isXiansheng)

        time += 100
        val opening = engine.dispatchDmOutput(
            """
            {"say":"欢迎来到《不能说的秘密》","actions":[
              {"type":"reveal_page","target":"shenzhi","pages":[1,2]},
              {"type":"reveal_page","target":"lanqing","pages":[1,2]}
            ]}
            """.trimIndent()
        )
        assertTrue(opening is StoryDmDispatchResult.Success)
        assertEquals(listOf(1, 2), engine.state.revealedPages["shenzhi"])
        assertEquals(listOf(1, 2), engine.state.revealedPages["lanqing"])

        // dossier 只在 act1 发放，序幕发放应被拒绝
        val early = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"release_prop","propId":"dossier"}""")))
        assertTrue(early.message.contains("限在幕 act1"))

        time += 100
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}""")) is StoryDmDispatchResult.Success)
        assertEquals("act1", engine.state.currentActId)
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"release_prop","propId":"dossier"}""")) is StoryDmDispatchResult.Success)
        assertEquals("all", engine.state.releasedProps.single().to)

        for (expected in listOf("act2", "act3", "act4", "act5")) {
            time += 100
            val next = engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}"""))
            assertTrue(next is StoryDmDispatchResult.Success)
            assertEquals(expected, engine.state.currentActId)
        }
        // act4 的专属道具在 act5 才发会被拒绝
        val lateTunnel = assertFailure(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"release_prop","propId":"tunnel-shenzhi"}""")))
        assertTrue(lateTunnel.message.contains("限在幕 act4"))

        time += 100
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"choose_ending","endingId":"ruju"}""")) is StoryDmDispatchResult.Success)
        time += 100
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}""")) is StoryDmDispatchResult.Success)

        assertTrue(engine.isReview)
        assertEquals("ruju", engine.state.selectedEndingId)
        assertEquals(listOf("prologue", "act1", "act2", "act3", "act4", "act5"), engine.state.actHistory)
        assertTrue(engine.memoryAllowed)
        assertEquals(StoryPhase.REVIEW, engine.toArchive().state.phase)
        assertNotNull(engine.toArchive().endedAt)
        val types = engine.events.map { it.type }
        assertTrue(types.contains(StoryEventTypes.PAGE_REVEALED))
        assertTrue(types.contains(StoryEventTypes.PROP_RELEASED))
        assertTrue(types.contains(StoryEventTypes.ENDING_SELECTED))
        assertEquals(StoryEventTypes.GAME_FINISHED, types.last())
        // 事件序号严格递增
        assertTrue(engine.events.zipWithNext().all { (a, b) -> b.seq == a.seq + 1 })
    }
}
