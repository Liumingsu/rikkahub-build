package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.isEmptyUIMessage
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.context.LocalSettings

/** 用户头像（只画头像，名字显示在气泡上方） */
@Composable
fun ChatMessageUserAvatar(
    message: UIMessage,
    avatar: Avatar,
    nickname: String,
    modifier: Modifier = Modifier,
) {
    val settings = LocalSettings.current
    if (message.role == MessageRole.USER && !message.parts.isEmptyUIMessage() && settings.displaySetting.showUserAvatar) {
        UIAvatar(
            name = nickname,
            modifier = modifier.size(28.dp),
            value = avatar,
            loading = false,
        )
    }
}

/** 助手头像（只画头像，名字显示在气泡上方，模型名显示在气泡下方） */
@Composable
fun ChatMessageAssistantAvatar(
    message: UIMessage,
    loading: Boolean,
    model: Model?,
    assistant: Assistant?,
    modifier: Modifier = Modifier,
) {
    val settings = LocalSettings.current
    val showIcon = settings.displaySetting.showModelIcon
    val useAssistantAvatar = assistant?.useAssistantAvatar == true
    if (!showIcon) return
    if (message.role == MessageRole.ASSISTANT && (model != null || useAssistantAvatar)) {
        if (useAssistantAvatar && assistant != null) {
            UIAvatar(
                name = assistant.name,
                modifier = modifier.size(28.dp),
                value = assistant.avatar,
                loading = loading,
            )
        } else if (model != null) {
            AutoAIIcon(
                name = model.modelId,
                modifier = modifier.size(28.dp),
                loading = loading
            )
        }
    }
}
