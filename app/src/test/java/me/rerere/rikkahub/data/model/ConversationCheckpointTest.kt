package me.rerere.rikkahub.data.model

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.limitContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationCheckpointTest {
    @Test
    fun `context checkpoint is inserted after the anchor node without touching other nodes`() {
        val nodes = List(4) { UIMessage.user("message $it").toMessageNode() }
        val source = Conversation(assistantId = Uuid.random(), messageNodes = nodes)

        val result = source.insertContextCheckpoint(
            afterNodeId = nodes[1].id,
            summary = "summary",
            createdAt = nodes[1].currentMessage.createdAt,
        )!!

        assertEquals(nodes.subList(0, 2), result.messageNodes.subList(0, 2))
        assertEquals(nodes.subList(2, 4), result.messageNodes.subList(3, 5))
        val checkpoint = result.messageNodes[2].currentMessage
        assertTrue(checkpoint.isContextCheckpoint)
        // 新检查点是先生本人写的 assistant 消息，而不是 user/system，并落在被总结的最后一条消息的时间上
        assertEquals(MessageRole.ASSISTANT, checkpoint.role)
        assertEquals(nodes[1].currentMessage.createdAt, checkpoint.createdAt)
        assertEquals("summary", checkpoint.toText())
        // 只有检查点之后的消息会继续发送给模型
        assertEquals(result.currentMessages.subList(2, 5), result.currentMessages.limitContext(0))
    }

    @Test
    fun `context checkpoint is not inserted when the anchor node is gone`() {
        val source = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(UIMessage.user("message").toMessageNode()),
        )

        assertNull(source.insertContextCheckpoint(afterNodeId = Uuid.random(), summary = "summary"))
    }

    @Test
    fun `legacy user checkpoint still starts the context sent to the model`() {
        val legacyCheckpoint = UIMessage.user("old summary").copy(isContextCheckpoint = true)
        val source = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(
                UIMessage.user("before").toMessageNode(),
                legacyCheckpoint.toMessageNode(),
                UIMessage.assistant("reply").toMessageNode(),
            ),
        )

        val context = source.currentMessages.limitContext(0)
        assertNotNull(context)
        assertEquals(legacyCheckpoint.id, context.first().id)
        assertEquals(2, context.size)
    }
}
