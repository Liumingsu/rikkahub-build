package me.rerere.rikkahub.data.anydoor

import kotlinx.coroutines.CancellationException
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import kotlin.uuid.Uuid

/**
 * 「任意门」的模型网关：拿当前聊天模型，把一句需求变成一份可离线打开的 HTML。
 * 所有失败都返回带中文原因的 Result.failure，不静默失败，也不把 API Key 写进任何地方。
 */
object AnyDoorGenerator {
    const val MAX_PROMPT_CHARS = 2000

    data class GeneratedApp(val html: String, val title: String)

    private val SYSTEM_PROMPT = """
        你是一个擅长做手机小页面的网页工程师。用户会用一句话说他想要什么小页面，你只输出一份完整的 HTML 文档：不要解释，不要 Markdown 代码块标记，不要输出 HTML 之外的任何文字。

        硬性要求：
        1. 必须是完整 HTML 文档，包含 <!DOCTYPE html>、<html>、<head>、<body>，界面文字用中文。
        2. 所有 CSS 写在 <style> 里，所有交互写在 <script> 里，全部内联。
        3. 不引用任何外部资源：不要外链 CSS/JS/字体/图片；不要用 fetch、XMLHttpRequest、WebSocket、EventSource、navigator.sendBeacon；不要 window.open 或跳转网址。需要图片时用 emoji、CSS 或内联 SVG。
        4. 适配手机竖屏，<head> 里加 <meta name="viewport" content="width=device-width, initial-scale=1">，按钮够大、一屏内尽量清楚。
        5. 可以用 localStorage 保存本页数据；不要收集或上传任何信息。
        6. 只做用户要的小功能，简单、能直接用；需求不清楚时按最常见的意思做最小版本。
    """.trimIndent()

    suspend fun generate(
        settings: Settings,
        providerManager: ProviderManager,
        userPrompt: String,
    ): Result<GeneratedApp> {
        val prompt = userPrompt.trim()
        if (prompt.isEmpty()) {
            return Result.failure(IllegalStateException("先写一句你想要什么样的小页面。"))
        }
        if (prompt.length > MAX_PROMPT_CHARS) {
            return Result.failure(IllegalStateException("需求描述太长了（最多 $MAX_PROMPT_CHARS 字），请精简一下。"))
        }

        val model = pickModel(settings)
            ?: return Result.failure(
                IllegalStateException("还没有可用的聊天模型：请先到「设置 → 模型」里添加供应商和模型，再回来试。")
            )
        val providerSetting = model.findProvider(settings.providers)
            ?: return Result.failure(
                IllegalStateException("找不到模型「${model.displayName.ifBlank { model.modelId }}」所属的供应商，请到「设置 → 模型」里检查一下。")
            )

        val raw = try {
            providerManager.getProviderByType(providerSetting)
                .generateText(
                    providerSetting = providerSetting,
                    messages = listOf(
                        UIMessage.system(SYSTEM_PROMPT),
                        UIMessage.user("请制作这个小页面：\n$prompt"),
                    ),
                    params = backgroundTextGenerationParams(
                        model = model,
                        sessionId = Uuid.random(),
                        reasoningLevel = ReasoningLevel.OFF,
                    ),
                )
                .message
                .toText()
                .trim()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            return Result.failure(
                IllegalStateException("生成失败（可能还没填 API Key、模型不可用、网络不通或请求被拒绝）：$reason", e)
            )
        }

        if (raw.isBlank()) {
            return Result.failure(IllegalStateException("模型没有返回内容，请稍后再试或换一个模型。"))
        }
        val extracted = AnyDoorHtml.extractFromModelOutput(raw)
            ?: return Result.failure(
                IllegalStateException("模型返回的内容里没有找到可用的网页（HTML），请再试一次或换一个模型。")
            )
        val preparedResult = AnyDoorHtml.prepare(extracted)
        if (preparedResult.isFailure) {
            return Result.failure(
                preparedResult.exceptionOrNull() ?: IllegalStateException("生成的小页面处理失败，请再试一次。")
            )
        }
        val prepared = preparedResult.getOrThrow()
        val title = AnyDoorStore.displayTitle(AnyDoorHtml.extractTitle(prepared) ?: "", prompt)
        return Result.success(GeneratedApp(html = prepared, title = title))
    }

    /**
     * 选模型：当前助手的聊天模型 → 全局默认聊天模型 → 任意一个已配置的模型。
     * assistants 为空时 getCurrentChatModel() 会抛异常，所以先判断。
     */
    private fun pickModel(settings: Settings): Model? {
        if (settings.assistants.isNotEmpty()) {
            runCatching { settings.getCurrentChatModel() }.getOrNull()?.let { return it }
        }
        settings.findModelById(settings.chatModelId)?.let { return it }
        return settings.providers.firstNotNullOfOrNull { provider -> provider.models.firstOrNull() }
    }
}
