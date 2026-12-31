package me.rerere.rikkahub.data.story

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryBookLoaderTest {
    @Test
    fun `parses the real manual book json`() {
        val file = StoryTestFixtures.requireRealBookFile()
        val book = StoryBookLoader.loadBookFile(file)

        assertEquals(2, book.version)
        assertEquals("bunengshuode-mimi", book.id)
        assertEquals("不能说的秘密", book.title)
        assertEquals(StoryBookType.MANUAL, book.type)
        assertTrue(book.isManual)
        assertEquals(2, book.players)
        assertEquals("两脚猫工作室", book.meta.author)
        assertEquals(2, book.guide.size)
        assertEquals(2, book.roles.size)
        assertEquals(10, book.props.size)
        assertEquals(6, book.acts.size)
        assertEquals(3, book.endings.size)
        assertNotNull(book.truth)
        assertEquals(4, book.truth!!.pages.size)
        assertEquals(0, book.clues.size)

        val shenzhi = book.findRole("shenzhi")
        assertNotNull(shenzhi)
        assertEquals("校服少年", shenzhi!!.name)
        assertEquals(13, shenzhi.book.size)
        val page1 = shenzhi.book.first { it.n == 1 }
        assertEquals("prologue", page1.act)
        assertTrue(page1.isPrivate)
        assertTrue(page1.text.contains("校服少年"))

        // pagesOfRole 支持按幕过滤，也支持全量
        assertEquals(13, book.pagesOfRole("shenzhi").size)
        assertEquals(2, book.pagesOfRole("shenzhi", "prologue").size)
        assertEquals(listOf(1, 2), book.pagesOfRole("shenzhi", "prologue").map { it.n })

        val dossier = book.findProp("dossier")
        assertNotNull(dossier)
        assertEquals("12.7案件卷宗", dossier!!.name)
        assertEquals("act1", dossier.release?.act)
        assertEquals("all", dossier.release?.to)
        assertEquals(8, dossier.pageTexts.size)
        assertTrue(dossier.pageTexts.first().text.contains("12.7案件卷宗"))

        val tunnel = book.findProp("tunnel-shenzhi")!!
        assertEquals("act4", tunnel.release?.act)
        assertEquals("shenzhi", tunnel.release?.to)

        val acts = book.orderedActs()
        assertEquals(
            listOf("prologue", "act1", "act2", "act3", "act4", "act5"),
            acts.map { it.id },
        )
        assertEquals("序幕 · 翻开你的手册", acts.first().title)
        val firstAct = book.findAct("prologue")!!
        assertEquals(3, firstAct.actions.size)
        assertEquals(1, firstAct.dm.size)
        val readAction = firstAct.actions.first()
        assertEquals("read", readAction.type)
        assertEquals("shenzhi", readAction.to)
        assertEquals(listOf(1, 2), readAction.pages)

        val endings = book.endings
        assertEquals(listOf("ruju", "xiangru", "xingmeng"), endings.map { it.id })
        assertEquals(3, endings.first().pages.size)
        assertTrue(endings.first().condition.contains("结局卡"))

        // 同目录加载
        val viaDir = StoryBookLoader.loadFromDirectory(file.parentFile)
        assertEquals(book.id, viaDir.id)
    }

    @Test
    fun `parses classic fields including private and clue answers`() {
        val book = StoryTestFixtures.classicBook()
        assertTrue(book.isClassic)
        assertEquals(2, book.roles.size)
        assertEquals("甲的私密设定：其实我是卧底。", book.findRole("r1")!!.privateText)
        assertEquals("乙的私密设定", book.findRole("r2")!!.privateText)
        assertEquals(2, book.roles.first().book.size)
        assertEquals("真相内容XYZ", book.truth!!.pages.single().text)
        assertEquals(1, book.clues.size)
        assertEquals("线索答案ABC", book.clues.single().answer)
        assertEquals(1, book.spots.size)
        assertEquals(1, book.votes.size)
        assertEquals("真正的凶手是甲", book.votes.single().answer)
        assertEquals(1, book.npcs.size)
        assertEquals("管家秘密XYZ", book.npcs.single().secret)
        assertEquals("恭敬而寡言", book.npcs.single().persona)
        assertEquals("r1", book.npcs.single().roleId)
        assertEquals(listOf("a1", "a2"), book.orderedActs().map { it.id })
        assertEquals(1, book.actionsOfAct("a1", "read").size)
    }

    @Test
    fun `missing optional fields fall back to defaults and unknown fields are ignored`() {
        val book = StoryTestFixtures.manualBook()
        assertEquals("manual-test", book.id)
        assertEquals(2, book.version)
        assertEquals(StoryBookType.MANUAL, book.type)
        assertEquals(1, book.roles.size)
        assertTrue(book.endings.isEmpty())
        assertTrue(book.clues.isEmpty())
        assertTrue(book.spots.isEmpty())
        assertTrue(book.votes.isEmpty())
        assertTrue(book.npcs.isEmpty())
        assertEquals(null, book.truth)
        assertEquals("", book.roles.single().privateText)
        assertFalse(book.roles.single().book.single().isPrivate)
        assertEquals(StoryMeta(), book.meta)
    }
}
