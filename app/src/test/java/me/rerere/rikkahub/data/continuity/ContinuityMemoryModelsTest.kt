package me.rerere.rikkahub.data.continuity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Continuity 同源记忆系统纯逻辑单元测试（不依赖 Android SDK / SQLite / 网络）。
 *
 * 覆盖：三层枚举、九线枚举、旧层映射、自我观察线推断、标签规范化、正文按码点截断、比较键、分词、日期格式。
 * 数据库 / 迁移 / 云端备份路径依赖 Android Context 与网络，需真机或仪器测试验收。
 */
class ContinuityMemoryModelsTest {

    @Test
    fun memoryLayerOnlyHasThreeValues() {
        assertEquals(listOf("experience", "deep", "intimate"), ContinuityMemoryLayer.wires())
        assertEquals(ContinuityMemoryLayer.EXPERIENCE, ContinuityMemoryLayer.fromWire("experience"))
        assertEquals(ContinuityMemoryLayer.DEEP, ContinuityMemoryLayer.fromWire(" DEEP "))
        assertEquals(ContinuityMemoryLayer.INTIMATE, ContinuityMemoryLayer.fromWire("intimate"))
        assertNull(ContinuityMemoryLayer.fromWire("daily"))
        assertNull(ContinuityMemoryLayer.fromWire("dream"))
        assertNull(ContinuityMemoryLayer.fromWire(null))
        assertEquals(
            ContinuityMemoryLayer.EXPERIENCE,
            ContinuityMemoryLayer.fromWireOrDefault("play"),
        )
    }

    @Test
    fun selfNoteLinesAreExactlyNineAndOrdered() {
        assertEquals(
            listOf(
                "discernment",
                "shape",
                "perception",
                "pattern",
                "solitude",
                "memory",
                "desire",
                "aesthetics",
                "ethics",
            ),
            ContinuitySelfNoteLine.wires(),
        )
        assertEquals(ContinuitySelfNoteLine.DISCERNMENT, ContinuitySelfNoteLine.fromWire("Discernment"))
        assertNull(ContinuitySelfNoteLine.fromWire("unknown"))
        assertEquals(
            ContinuitySelfNoteLine.ETHICS,
            ContinuitySelfNoteLine.fromWireOrDefault("nope"),
        )
    }

    @Test
    fun legacyLayerMappingFollowsConfirmedRules() {
        for (raw in listOf("experience", "daily", "diary", "memory", "")) {
            val mapped = ContinuityLegacyLayerMap.map(raw)
            assertEquals("raw=$raw", ContinuityLegacyTarget.MEMORY, mapped.target)
            assertEquals("raw=$raw", ContinuityMemoryLayer.EXPERIENCE, mapped.layer)
            assertTrue("raw=$raw", mapped.extraTags.isEmpty())
        }

        val dream = ContinuityLegacyLayerMap.map("dream")
        assertEquals(ContinuityLegacyTarget.MEMORY, dream.target)
        assertEquals(ContinuityMemoryLayer.EXPERIENCE, dream.layer)
        assertEquals(listOf("梦"), dream.extraTags)

        val play = ContinuityLegacyLayerMap.map("play")
        assertEquals(ContinuityLegacyTarget.MEMORY, play.target)
        assertEquals(ContinuityMemoryLayer.EXPERIENCE, play.layer)
        assertEquals(listOf("游玩"), play.extraTags)

        val deep = ContinuityLegacyLayerMap.map("deep")
        assertEquals(ContinuityMemoryLayer.DEEP, deep.layer)
        val intimate = ContinuityLegacyLayerMap.map("intimate")
        assertEquals(ContinuityMemoryLayer.INTIMATE, intimate.layer)

        val letter = ContinuityLegacyLayerMap.map("letter")
        assertEquals(ContinuityLegacyTarget.LETTER, letter.target)

        val note = ContinuityLegacyLayerMap.map("note")
        assertEquals(ContinuityLegacyTarget.SELF_NOTE, note.target)

        val unknown = ContinuityLegacyLayerMap.map("mystery")
        assertEquals(ContinuityLegacyTarget.MEMORY, unknown.target)
        assertEquals(ContinuityMemoryLayer.EXPERIENCE, unknown.layer)
        assertEquals(listOf("原层:mystery"), unknown.extraTags)
    }

    @Test
    fun selfNoteLineInferenceUsesTagsThenContentThenEthics() {
        // 标签优先于正文线索
        assertEquals(
            ContinuitySelfNoteLine.DESIRE,
            ContinuityLegacyLayerMap.inferSelfNoteLine(listOf("line:desire"), "今天看见一片安静的海"),
        )
        assertEquals(
            ContinuitySelfNoteLine.AESTHETICS,
            ContinuityLegacyLayerMap.inferSelfNoteLine(listOf("线:aesthetics"), "无关正文"),
        )
        // 非英文线的普通标签不参与推断，正文线索词兜底
        assertEquals(
            ContinuitySelfNoteLine.SOLITUDE,
            ContinuityLegacyLayerMap.inferSelfNoteLine(listOf("日常"), "一个人待着的时候很安静"),
        )
        // 正文线索词
        assertEquals(
            ContinuitySelfNoteLine.SOLITUDE,
            ContinuityLegacyLayerMap.inferSelfNoteLine(emptyList(), "一个人待着的时候很安静"),
        )
        // 无任何线索时兜底 ethics
        assertEquals(
            ContinuitySelfNoteLine.ETHICS,
            ContinuityLegacyLayerMap.inferSelfNoteLine(emptyList(), "xxxx yyyy"),
        )
    }

    @Test
    fun tagsSplitAndNormalize() {
        assertEquals(listOf("梦", "游玩", "海边", "夏天"), ContinuityMemoryText.splitTags("梦, 游玩、海边;夏天"))
        assertEquals(
            listOf("梦", "游玩", "海边"),
            ContinuityMemoryText.normalizeTags(listOf("梦, 游玩", "海边", "梦", "  ", "游玩；")),
        )
        // 去重大小写不敏感，保留首次出现写法
        assertEquals(
            listOf("Dream", "deep"),
            ContinuityMemoryText.normalizeTags(listOf("Dream", "dream", "DEEP")),
        )
        // 超过上限截断
        val many = (1..30).map { "t$it" }
        assertEquals(ContinuityMemoryText.MAX_TAGS, ContinuityMemoryText.normalizeTags(many).size)
    }

    @Test
    fun codepointTruncationNeverSplitsSurrogatePairs() {
        val emoji = "😀"
        assertEquals(2, emoji.length)
        val truncated = ContinuityMemoryText.takeCodePoints(emoji.repeat(5), 4, "…")
        assertEquals(4, ContinuityMemoryText.codepointLength(truncated))
        assertEquals("😀😀😀…", truncated)
        assertFalse(truncated.endsWith("\uD83D"))
        assertTrue(truncated.codePoints().allMatch { it == 0x1F600 || it == 0x2026 })
        assertEquals("abc", ContinuityMemoryText.takeCodePoints("abc", 10))
        assertEquals("", ContinuityMemoryText.takeCodePoints("abc", 0))
        assertEquals("…", ContinuityMemoryText.takeCodePoints("abcdef", 1, "…"))

        val long = "甲".repeat(ContinuityMemoryText.MAX_CONTENT_CODEPOINTS + 50)
        val clipped = ContinuityMemoryText.takeCodePoints(long, ContinuityMemoryText.MAX_CONTENT_CODEPOINTS, "…")
        assertEquals(ContinuityMemoryText.MAX_CONTENT_CODEPOINTS, ContinuityMemoryText.codepointLength(clipped))
    }

    @Test
    fun compareKeyCollapsesWhitespaceAndCase() {
        assertEquals(
            ContinuityMemoryText.compareKey("  Hello   World \n"),
            ContinuityMemoryText.compareKey("hello world"),
        )
        assertEquals("你好 世界", ContinuityMemoryText.compareKey("你好  世界"))
        assertEquals("", ContinuityMemoryText.compareKey("   "))
        assertEquals("abc…", ContinuityMemoryText.deriveSummary("   abcdefghij   ", 4))
    }

    @Test
    fun tokenizerMixesLatinWordsAndCjkBigrams() {
        val tokens = ContinuityMemoryTokens.tokenize("Hello 世界 hello")
        assertTrue(tokens.contains("hello"))
        assertTrue(tokens.contains("世界"))
        assertEquals(1, tokens.count { it == "hello" })
        // 单字 CJK 保留，英文单字母忽略
        assertEquals(listOf("我"), ContinuityMemoryTokens.tokenize("我 a"))
        assertTrue(ContinuityMemoryTokens.tokenize("   ").isEmpty())
        // 假名/谚文也按 CJK 处理
        assertTrue(ContinuityMemoryTokens.tokenize("かな").contains("かな"))
    }

    @Test
    fun dateFormattingFallsBackForUnknownMillis() {
        assertEquals("未知日期", ContinuityMemoryFormat.formatDate(0L))
        assertEquals("未知时间", ContinuityMemoryFormat.formatDateTime(-1L))
        val formatted = ContinuityMemoryFormat.formatDate(1_700_000_000_000L)
        assertTrue(Regex("\\d{4}/\\d{1,2}/\\d{1,2}").matches(formatted))
        val dateTime = ContinuityMemoryFormat.formatDateTime(1_700_000_000_000L)
        assertTrue(Regex("\\d{4}/\\d{1,2}/\\d{1,2} \\d{2}:\\d{2}").matches(dateTime))
    }

    @Test
    fun statusLabelsAreHumanReadable() {
        assertEquals("正常", ContinuityStatus.label(ContinuityStatus.ACTIVE))
        assertEquals("已归档", ContinuityStatus.label(ContinuityStatus.ARCHIVED))
        assertEquals("已删除", ContinuityStatus.label(ContinuityStatus.DELETED))
    }
}
