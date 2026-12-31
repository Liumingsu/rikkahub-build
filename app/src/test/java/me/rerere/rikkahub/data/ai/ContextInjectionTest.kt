package me.rerere.rikkahub.data.ai

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextInjectionTest {
    @Test
    fun `ambient kind follows the synthetic tag, not label guessing`() {
        assertEquals(ContextLayerKind.AMBIENT_TIME, ContextInjection.ambientKind("<time_reminder>x</time_reminder>"))
        assertEquals(ContextLayerKind.AMBIENT_STATE, ContextInjection.ambientKind("<now_state>x</now_state>"))
        assertEquals(ContextLayerKind.AMBIENT_PLAYING, ContextInjection.ambientKind("<now_playing>x</now_playing>"))
        assertNull(ContextInjection.ambientKind("普通的一段话"))
    }

    @Test
    fun `empty layers do not create a synthetic message`() {
        assertNull(ContextInjection.buildMessage(emptyList()))
    }

    @Test
    fun `layers render in order with distinct labels and a clear synthetic header`() {
        val layers = listOf(
            ContextLayer(ContextLayerKind.AMBIENT_TIME, "<time_reminder>now</time_reminder>"),
            ContextLayer(ContextLayerKind.SELF_MEMORY, "自述底稿"),
            ContextLayer(ContextLayerKind.CLOUD_MEMORY, "云端条目"),
            ContextLayer(ContextLayerKind.WHIFF, "旧事碎片"),
        )
        val message = ContextInjection.buildMessage(layers)
        assertTrue(message != null && message.isSynthetic)
        val built = message!!
        assertEquals(MessageRole.USER, built.role)
        val text = built.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
        assertTrue(text.startsWith(ContextInjection.HEADER))
        val order = listOf("【时间提示】", "【我的压缩记忆】", "【云端长期记忆】", "【自动回想的旧事（whiff）】")
            .map { text.indexOf(it) }
        assertTrue(order.all { it >= 0 })
        assertEquals(order.sorted(), order)
        assertTrue(text.contains("可能记错时间、人物或上下文"))

        val sections = ContextInjection.toSections(layers)
        assertEquals(listOf("时间提示", "我的压缩记忆", "云端长期记忆", "自动回想的旧事（whiff）"), sections.map { it.label })
        assertFalse(sections.any { it.label == "先生一路走来的压缩总摘要" })
    }
}
