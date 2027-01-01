package me.rerere.rikkahub.data.model

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone
import kotlin.uuid.Uuid

/**
 * 对话合并的纯计算规则：按北京时间自然日、目标日冲突整天跳过、多来源同日冲突跳过，
 * 只取当前分支、不复制压缩检查点/通知/临时消息，且原对话不变。
 */
class ConversationMergeTest {
    private fun msg(
        year: Int = 2027,
        month: Int = 1,
        day: Int,
        hour: Int = 12,
        minute: Int = 0,
        text: String,
        role: MessageRole = MessageRole.USER,
        checkpoint: Boolean = false,
        synthetic: Boolean = false,
    ) = UIMessage(
        role = role,
        parts = listOf(UIMessagePart.Text(text)),
        createdAt = LocalDateTime(year, month, day, hour, minute),
        isContextCheckpoint = checkpoint,
        isSynthetic = synthetic,
    )

    private fun conversation(
        vararg messages: UIMessage,
        id: Uuid = Uuid.random(),
        assistantId: Uuid = Uuid.random(),
    ) = Conversation(
        id = id,
        assistantId = assistantId,
        title = "对话",
        messageNodes = messages.map { it.toMessageNode() },
    )

    private fun textOf(message: UIMessage): String =
        message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }

    @Test
    fun `blank days from sources are merged in date order without touching inputs`() {
        val targetDay = msg(day = 1, text = "target day 1")
        val sourceDay3 = msg(day = 3, text = "source day 3")
        val sourceDay2 = msg(day = 2, text = "source day 2")
        val target = conversation(targetDay)
        val source = conversation(sourceDay3, sourceDay2)
        val targetBefore = target.currentMessages.map { it.id }
        val sourceBefore = source.currentMessages.map { it.id }

        val plan = ConversationMergePlanner.plan(target, listOf(source))

        assertEquals(listOf(LocalDate(2027, 1, 2), LocalDate(2027, 1, 3)), plan.eligibleDates)
        assertEquals(listOf("target day 1", "source day 2", "source day 3"), plan.mergedMessages.map(::textOf))
        assertEquals(2, plan.eligibleMessageCount)
        assertEquals(targetBefore, target.currentMessages.map { it.id })
        assertEquals(sourceBefore, source.currentMessages.map { it.id })
    }

    @Test
    fun `target real message on a day skips that whole day from every source`() {
        val targetDay2 = msg(day = 2, hour = 8, text = "target day 2")
        val sourceDay2a = msg(day = 2, hour = 9, text = "source day 2 morning")
        val sourceDay2b = msg(day = 2, hour = 10, text = "source day 2 noon")
        val sourceDay3 = msg(day = 3, text = "source day 3")
        val target = conversation(targetDay2)
        val source = conversation(sourceDay2a, sourceDay2b, sourceDay3)

        val plan = ConversationMergePlanner.plan(target, listOf(source))

        assertEquals(listOf(LocalDate(2027, 1, 2)), plan.targetConflictDays)
        assertEquals(listOf(LocalDate(2027, 1, 3)), plan.eligibleDates)
        assertEquals(listOf("target day 2", "source day 3"), plan.mergedMessages.map(::textOf))
    }

    @Test
    fun `two selected sources with the same day skip that day instead of picking one`() {
        val targetDay = msg(day = 1, text = "target day 1")
        val sourceADay2 = msg(day = 2, text = "source A day 2")
        val sourceBDay2 = msg(day = 2, text = "source B day 2")
        val sourceADay3 = msg(day = 3, text = "source A day 3")
        val target = conversation(targetDay)
        val sourceA = conversation(sourceADay2, sourceADay3)
        val sourceB = conversation(sourceBDay2)

        val plan = ConversationMergePlanner.plan(target, listOf(sourceA, sourceB))

        assertEquals(listOf(LocalDate(2027, 1, 2)), plan.sourceConflictDays)
        assertEquals(listOf(LocalDate(2027, 1, 3)), plan.eligibleDates)
        assertEquals(listOf("target day 1", "source A day 3"), plan.mergedMessages.map(::textOf))
    }

    @Test
    fun `only the selected branch is considered`() {
        val old = msg(day = 2, text = "old branch")
        val selected = msg(day = 2, text = "selected branch")
        val source = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(MessageNode(messages = listOf(old, selected), selectIndex = 1)),
        )
        val target = conversation(msg(day = 1, text = "target"))

        val plan = ConversationMergePlanner.plan(target, listOf(source))

        assertEquals(listOf("target", "selected branch"), plan.mergedMessages.map(::textOf))
        assertFalse(plan.mergedMessages.any { textOf(it) == "old branch" })
    }

    @Test
    fun `checkpoints notices system and synthetic messages neither count nor get copied`() {
        val checkpoint = msg(day = 2, text = "old summary", checkpoint = true)
        val notice = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Notice(title = "提醒", text = "notice text")),
            createdAt = LocalDateTime(2027, 1, 2, 12, 0),
        )
        val system = msg(day = 2, text = "system", role = MessageRole.SYSTEM)
        val synthetic = msg(day = 2, text = "synthetic", synthetic = true)
        val sourceDay2 = msg(day = 2, text = "source day 2")
        val target = conversation(msg(day = 1, text = "target"), checkpoint, notice, system, synthetic)
        val source = conversation(sourceDay2)

        val plan = ConversationMergePlanner.plan(target, listOf(source))

        assertTrue(LocalDate(2027, 1, 2) in plan.eligibleDates)
        assertEquals(listOf("target", "source day 2"), plan.mergedMessages.map(::textOf))
    }

    @Test
    fun `day boundaries are evaluated in Asia Shanghai time`() {
        val previous = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            // UTC 1 月 1 日 16:30 是北京时间 1 月 2 日 00:30。
            val sourceLateUtc = msg(day = 1, hour = 16, minute = 30, text = "source late utc")
            val targetBeijingDay2 = msg(day = 2, hour = 0, minute = 30, text = "target day 2")
            val target = conversation(targetBeijingDay2)
            val source = conversation(sourceLateUtc)

            val plan = ConversationMergePlanner.plan(target, listOf(source))

            assertTrue(LocalDate(2027, 1, 2) in plan.targetConflictDays)
            assertFalse(LocalDate(2027, 1, 2) in plan.eligibleDates)
            assertEquals(listOf("target day 2"), plan.mergedMessages.map(::textOf))
        } finally {
            TimeZone.setDefault(previous)
        }
    }
}
