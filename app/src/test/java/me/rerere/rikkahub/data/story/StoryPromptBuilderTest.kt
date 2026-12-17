package me.rerere.rikkahub.data.story

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryPromptBuilderTest {
    private fun assertContains(text: String, fragment: String, label: String) {
        assertTrue("$label 应包含：$fragment", text.contains(fragment))
    }

    private fun assertNotContains(text: String, fragment: String, label: String) {
        assertFalse("$label 不应包含：$fragment", text.contains(fragment))
    }

    @Test
    fun `real book xiansheng prompt carries identity and role but never truth`() {
        val book = StoryTestFixtures.requireRealBook()
        val seats = defaultStorySeats(book, xianshengRoleId = "shenzhi")
        val engine = StoryEngine(book, seats, clock = { 100L })
        engine.start()

        val xiansheng = engine.buildPrompt("player:shenzhi")
        val host = engine.buildPrompt("host")
        val other = engine.buildPrompt("player:lanqing")

        // 先生：本人层 + 角色层，明确“在扮演角色，不是变成角色”
        assertContains(xiansheng.text, "本人层（先生）", "先生提示")
        assertContains(xiansheng.text, "你知道自己是先生，不是角色本人", "先生提示")
        assertContains(xiansheng.text, "在扮演下面的角色，而不是变成了角色", "先生提示")
        assertContains(xiansheng.text, "角色层：角色卡", "先生提示")
        assertContains(xiansheng.text, "校服少年", "先生提示")
        assertContains(xiansheng.text, "防剧透锁", "先生提示")
        assertContains(xiansheng.text, "不可读写记忆", "先生提示")
        assertEquals(StoryPhase.PLAYING, xiansheng.phase)
        assertFalse(xiansheng.memoryAllowed)
        assertTrue(xiansheng.allowedTools.isEmpty())

        // 进行中不给真相、结局页、未翻手册页、流程指引、其他角色手册
        val truthPage = book.truth!!.pages.first { it.text.isNotBlank() }.text.trim()
        val ruju = book.endings.first { it.id == "ruju" }
        val endingTitle = ruju.pages.first { it.text.isNotBlank() }.text.trim().take(30)
        val page3 = book.roles.first { it.id == "shenzhi" }.book.first { it.n == 3 }.text.trim().take(30)
        val otherPage = book.roles.first { it.id == "lanqing" }.book.first { it.n == 1 }.text.trim().take(30)
        val guideText = book.guide.first { it.text.isNotBlank() }.text.trim()

        assertNotContains(xiansheng.text, truthPage.take(30), "先生进行中提示")
        assertNotContains(xiansheng.text, endingTitle, "先生进行中提示")
        assertNotContains(xiansheng.text, page3, "先生进行中提示")
        assertNotContains(xiansheng.text, otherPage, "先生进行中提示")
        assertNotContains(xiansheng.text, guideText, "先生进行中提示")
        assertNotContains(xiansheng.text, "真相手册", "先生进行中提示")

        // 其他玩家只拿到自己的角色卡与公开信息
        assertNotContains(other.text, "本人层（先生）", "其他玩家提示")
        assertContains(other.text, "角色层：角色卡", "其他玩家提示")
        assertContains(other.text, "睡衣少女", "其他玩家提示")
        assertNotContains(other.text, "校服少年", "其他玩家提示")
        assertNotContains(other.text, page3, "其他玩家提示")
        assertNotContains(other.text, truthPage.take(30), "其他玩家提示")
        assertNotContains(other.text, endingTitle, "其他玩家提示")
        assertNotContains(other.text, guideText, "其他玩家提示")

        // 主持人拿到全量资料
        assertContains(host.text, "主持人身份", "主持人提示")
        assertContains(host.text, "真相手册（仅主持人可见", "主持人提示")
        assertContains(host.text, truthPage.take(30), "主持人提示")
        assertContains(host.text, endingTitle, "主持人提示")
        assertContains(host.text, page3, "主持人提示")
        assertContains(host.text, guideText, "主持人提示")
        assertContains(host.text, "reveal_page", "主持人提示")
    }

    @Test
    fun `real book revealed pages appear only for the target and review unlocks truth`() {
        val book = StoryTestFixtures.requireRealBook()
        val seats = defaultStorySeats(book, xianshengRoleId = "shenzhi")
        val engine = StoryEngine(book, seats, clock = { 100L })
        engine.start()

        val page1 = book.roles.first { it.id == "shenzhi" }.book.first { it.n == 1 }.text.trim()
        val page3 = book.roles.first { it.id == "shenzhi" }.book.first { it.n == 3 }.text.trim()
        val otherPage1 = book.roles.first { it.id == "lanqing" }.book.first { it.n == 1 }.text.trim()

        val reveal = engine.dispatchDmOutput(
            """{"say":"翻页","actions":[{"type":"reveal_page","target":"shenzhi","pages":[1,2]}]}"""
        )
        assertTrue(reveal is StoryDmDispatchResult.Success)

        val xiansheng = engine.buildPrompt("player:shenzhi")
        assertContains(xiansheng.text, page1.take(40), "先生已翻页提示")
        assertNotContains(xiansheng.text, page3.take(30), "先生未翻页提示")
        assertNotContains(xiansheng.text, otherPage1.take(40), "先生未翻页提示")

        val other = engine.buildPrompt("player:lanqing")
        assertNotContains(other.text, page1.take(40), "其他玩家提示")
        assertContains(other.text, "尚未翻开任何手册页", "其他玩家提示")

        // 推进到 act5 并选结局后结束，进入复盘才公开真相与结局
        var now = 100L
        val engine2 = StoryEngine(book, seats, clock = { now })
        engine2.start()
        for (act in listOf("act1", "act2", "act3", "act4", "act5")) {
            now += 10
            assertTrue(engine2.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}""")) is StoryDmDispatchResult.Success)
            assertEquals(act, engine2.state.currentActId)
        }
        now += 10
        assertTrue(engine2.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"choose_ending","endingId":"ruju"}""")) is StoryDmDispatchResult.Success)
        now += 10
        assertTrue(engine2.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}""")) is StoryDmDispatchResult.Success)

        val truthPage = book.truth!!.pages.first { it.text.isNotBlank() }.text.trim()
        val ending = book.endings.first { it.id == "ruju" }
        val endingPage = ending.pages.first { it.text.length > 50 }.text.trim()

        val reviewXiansheng = engine2.buildPrompt("player:shenzhi")
        assertContains(reviewXiansheng.text, "真相复盘", "先生复盘提示")
        assertContains(reviewXiansheng.text, truthPage.take(30), "先生复盘提示")
        assertContains(reviewXiansheng.text, endingPage.take(40), "先生复盘提示")
        assertContains(reviewXiansheng.text, "复盘与记忆", "先生复盘提示")
        assertContains(reviewXiansheng.text, "【游玩】", "先生复盘提示")
        assertTrue(reviewXiansheng.memoryAllowed)
        assertEquals(listOf(StoryToolPolicy.MEMORY_WRITE_PLAY), reviewXiansheng.allowedTools)
        assertFalse(reviewXiansheng.text.contains("不可读写记忆"))
        assertFalse(reviewXiansheng.text.contains("防剧透锁"))

        val reviewOther = engine2.buildPrompt("player:lanqing")
        assertContains(reviewOther.text, "真相复盘", "其他玩家复盘提示")
        assertContains(reviewOther.text, truthPage.take(30), "其他玩家复盘提示")
        assertContains(reviewOther.text, endingPage.take(40), "其他玩家复盘提示")
        // 记忆草稿只由先生席位写入
        assertFalse(reviewOther.memoryAllowed)
        assertTrue(reviewOther.allowedTools.isEmpty())
        assertNotContains(reviewOther.text, "复盘与记忆", "其他玩家复盘提示")
    }

    @Test
    fun `classic book isolates players, NPC secrets and unrevealed clues until review`() {
        val book = StoryTestFixtures.classicBook()
        val seats = defaultStorySeats(book, xianshengRoleId = "r1")
        val engine = StoryEngine(book, seats, clock = { 100L })
        engine.start()

        val player = engine.buildPrompt("player:r1")
        val other = engine.buildPrompt("player:r2")
        val npc = engine.buildPrompt("npc:n1")
        val host = engine.buildPrompt("host")

        // 本人角色卡 + 公开信息，仅此而已
        assertContains(player.text, "甲的私密设定：其实我是卧底。", "玩家提示")
        assertContains(player.text, "本人层（先生）", "玩家提示")
        assertNotContains(other.text, "甲的私密设定", "其他玩家提示")
        assertNotContains(other.text, "乙的私密设定", "其他玩家提示")
        assertContains(other.text, "乙的私密设定", "其他玩家提示")
        assertNotContains(other.text, "甲的简介", "其他玩家提示")
        // 未透露线索、线索答案、NPC 秘密、真相、结局页
        assertNotContains(player.text, "线索正文", "玩家提示")
        assertNotContains(player.text, "线索答案ABC", "玩家提示")
        assertNotContains(player.text, "管家秘密XYZ", "玩家提示")
        assertNotContains(player.text, "真相内容XYZ", "玩家提示")
        assertNotContains(player.text, "结局一页正文", "玩家提示")
        assertNotContains(player.text, "谁是凶手", "玩家提示")

        // NPC 只有角色卡
        assertContains(npc.text, "管家", "NPC 提示")
        assertContains(npc.text, "恭敬而寡言", "NPC 提示")
        assertNotContains(npc.text, "管家秘密XYZ", "NPC 提示")
        assertNotContains(npc.text, "真相内容XYZ", "NPC 提示")
        assertNotContains(npc.text, "甲的简介", "NPC 提示")

        // 主持人全量
        assertContains(host.text, "线索答案ABC", "主持人提示")
        assertContains(host.text, "管家秘密XYZ", "主持人提示")
        assertContains(host.text, "真相内容XYZ", "主持人提示")
        assertContains(host.text, "真正的凶手是甲", "主持人提示")
        assertContains(host.text, "书房描述", "主持人提示")
        assertContains(host.text, "结局一页正文", "主持人提示")

        // 发放线索并进入第二幕后，投票问题才被玩家看到，但答案仍不出现
        assertTrue(
            engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"reveal_clue","clueId":"c1","target":"all"}""")) is StoryDmDispatchResult.Success
        )
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"advance"}""")) is StoryDmDispatchResult.Success)
        val act2Player = engine.buildPrompt("player:r1")
        assertContains(act2Player.text, "线索正文", "第二幕玩家提示")
        assertNotContains(act2Player.text, "线索答案ABC", "第二幕玩家提示")
        assertContains(act2Player.text, "谁是凶手", "第二幕玩家提示")
        assertNotContains(act2Player.text, "真正的凶手是甲", "第二幕玩家提示")
        assertNotContains(act2Player.text, "真相内容XYZ", "第二幕玩家提示")

        // 结束后复盘公开
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"choose_ending","endingId":"e1"}""")) is StoryDmDispatchResult.Success)
        assertTrue(engine.dispatchDmOutput(StoryTestFixtures.dm("""{"type":"finish"}""")) is StoryDmDispatchResult.Success)
        val review = engine.buildPrompt("player:r2")
        assertContains(review.text, "真相内容XYZ", "复盘提示")
        assertContains(review.text, "结局一页正文", "复盘提示")
        assertContains(review.text, "线索答案ABC", "复盘提示")
        assertContains(review.text, "真正的凶手是甲", "复盘提示")
        assertContains(review.text, "真相复盘", "复盘提示")
    }

    @Test
    fun `unknown seat is an explicit error`() {
        val book = StoryTestFixtures.classicBook()
        val engine = StoryEngine(book, defaultStorySeats(book, "r1"), clock = { 1L })
        engine.start()
        try {
            engine.buildPrompt("player:nobody")
            throw AssertionError("未知席位应当抛异常")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("未知席位：player:nobody"))
        }
    }
}
