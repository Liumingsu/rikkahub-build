package me.rerere.rikkahub.data.library

import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import kotlin.uuid.Uuid

/**
 * 「让模型总结」的接口：复用 App 现有模型通道（快速模型 → 聊天模型 → 任一可用模型）。
 *
 * 没有模型 / 没填 Key / 请求失败都不崩，返回带原因的中文 Result.failure，由界面显式提示。
 */
object BookSkillModelGateway {
    private const val MAX_INPUT_CHARS = 12_000

    suspend fun summarize(
        settings: Settings,
        providerManager: ProviderManager,
        bookId: String,
        bookTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        text: String,
    ): Result<BookSkillCard> {
        if (text.isBlank()) {
            return Result.failure(IllegalStateException("这一章没有正文，无法让模型总结。"))
        }
        BookSkillText.unreadableReason(text)?.let {
            return Result.failure(IllegalStateException(it))
        }
        if (settings.assistants.isEmpty()) {
            return Result.failure(IllegalStateException("设置还没准备好（没有助手），稍后再试。"))
        }

        val model = settings.findModelById(settings.fastModelId)
            ?: settings.findModelById(settings.chatModelId)
            ?: settings.providers.firstNotNullOfOrNull { it.models.firstOrNull() }
            ?: return Result.failure(
                IllegalStateException("还没有可用的模型：请先到「设置 → 模型」里添加供应商和模型，再回来点「让模型总结」。")
            )
        val providerSetting = model.findProvider(settings.providers)
            ?: return Result.failure(
                IllegalStateException("找不到模型「${model.displayName.ifBlank { model.modelId }}」所属的供应商配置，请到「设置 → 模型」里检查一下。")
            )

        val prompt = buildString {
            appendLine("你是读书笔记整理助手。请根据下面这一章正文，整理成三部分，只输出 Markdown，不要输出其他说明：")
            appendLine("## 要点")
            appendLine("- ...")
            appendLine("## 可复用技巧")
            appendLine("- ...")
            appendLine("## 原文摘录")
            appendLine("- ...")
            appendLine()
            appendLine("书名：《$bookTitle》")
            appendLine("章节：$chapterTitle")
            if (text.length > MAX_INPUT_CHARS) {
                appendLine("（正文较长，以下是前 $MAX_INPUT_CHARS 字）")
            }
            appendLine("正文：")
            append(text.take(MAX_INPUT_CHARS))
        }

        val generated = runCatching {
            providerManager.getProviderByType(providerSetting).generateText(
                providerSetting = providerSetting,
                messages = listOf(UIMessage.user(prompt)),
                params = backgroundTextGenerationParams(model, Uuid.random(), ReasoningLevel.OFF),
            )
        }.getOrElse { error ->
            return Result.failure(
                IllegalStateException(
                    "模型总结失败（可能还没填 API Key、模型不可用或网络不通）：${error.message ?: error.javaClass.simpleName}",
                    error,
                )
            )
        }

        val raw = generated.message.toText().trim()
        if (raw.isBlank()) {
            return Result.failure(IllegalStateException("模型没有返回可读内容，请稍后再试或换一个模型。"))
        }
        return Result.success(
            BookSkillDraftBuilder.fromModelOutput(
                bookId = bookId,
                bookTitle = bookTitle,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                text = text,
                raw = raw,
            )
        )
    }
}
