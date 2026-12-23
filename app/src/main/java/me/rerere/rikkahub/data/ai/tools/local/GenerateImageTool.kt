package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import android.util.Base64
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.ImageGenSize
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mediagen.model.MediaGenerationOutput
import me.rerere.mediagen.model.MediaGenerationRequest
import me.rerere.mediagen.model.MediaGenerationStatus
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationManager
import me.rerere.mediagen.provider.MediaGenerationParameter
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.mediagen.provider.capabilities
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findImageGenerationModel
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koin.core.context.GlobalContext

/**
 * 生图工具：让主对话能直接画图，不用切到「媒体创作」。
 *
 * 用的是设置里「模型设置 → 生图模型」选的那个模型。
 */
internal fun buildGenerateImageTool(
    context: Context,
    settingsStore: SettingsStore,
): Tool = Tool(
    name = "generate_image",
    description = """
        当诉诉明确想要一张图片时使用：画一张、生成图片、来张插画、做张壁纸、画个表情包。
        不要因为聊天里出现了「图」这个字就调用；如果她在问图片内容是什么，那是看图，不是画图。
        调用前先把她的描述整理成具体的画面描述（主体、场景、风格、光线、构图），不要原话照搬。
        一次最多两张。生成结果会直接显示在对话里，你不用把描述再复述一遍。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("prompt", buildJsonObject {
                    put("type", "string")
                    put("description", "画面描述，越具体越好：主体、场景、风格、光线")
                })
                put("count", buildJsonObject {
                    put("type", "integer")
                    put("description", "画几张，1 到 2，默认 1")
                })
                put("size", buildJsonObject {
                    put("type", "string")
                    put("description", "尺寸，例如 1024x1024。不确定就留空")
                })
            },
            required = listOf("prompt"),
        )
    },
    execute = { args ->
        val obj = args.jsonObject
        val prompt = obj["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val count = (obj["count"]?.jsonPrimitive?.intOrNull ?: 1).coerceIn(1, 2)
        val sizeArg = obj["size"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        if (prompt.isEmpty()) {
            listOf(UIMessagePart.Text("prompt 不能为空：要先说清楚想画什么。"))
        } else {
            runCatching {
                val settings = settingsStore.awaitLoaded()
                val dir = File(context.filesDir, "generated").apply { mkdirs() }
                val parts = mutableListOf<UIMessagePart>()
                val selectedMedia = settings.findImageGenerationModel(settings.imageGenerationModelId)
                val modelName = if (selectedMedia != null) {
                    val (setting, model) = selectedMedia
                    val provider = GlobalContext.get().get<MediaGenerationManager>()
                    val capabilities = setting.capabilities(MediaKind.IMAGE)
                        ?: error("${setting.name} 不支持图片生成。")
                    val request = MediaGenerationRequest(
                        prompt = prompt,
                        count = count.takeIf {
                            MediaGenerationParameter.COUNT in capabilities.parameters
                        },
                        resolution = sizeArg.takeIf {
                            it.isNotBlank() && MediaGenerationParameter.RESOLUTION in capabilities.parameters
                        },
                    )
                    val task = withTimeout(10 * 60 * 1000L) {
                        provider.generate(setting, model, request).last()
                    }
                    if (task.status != MediaGenerationStatus.SUCCEEDED) {
                        error(task.error?.message ?: "生图任务失败（${task.status}）。")
                    }
                    if (task.outputs.isEmpty()) {
                        error("模型没有返回图片。")
                    }
                    task.outputs.forEachIndexed { index, item ->
                        val ext = when {
                            item.mimeType.contains("jpeg") || item.mimeType.contains("jpg") -> "jpg"
                            item.mimeType.contains("webp") -> "webp"
                            item.mimeType.contains("gif") -> "gif"
                            else -> "png"
                        }
                        val file = File(dir, "gen-${System.currentTimeMillis()}-$index.$ext")
                        saveMediaOutput(setting, item, file)
                        parts.add(UIMessagePart.Image(url = file.toURI().toString()))
                    }
                    model.displayName.ifBlank { model.modelId }
                } else {
                    val model = settings.findModelById(settings.imageGenerationModelId)
                        ?: error("还没有选生图模型。请到 设置 → 模型设置 → 生图模型 里选一个。")
                    val provider = model.findProvider(settings.providers)
                        ?: error("生图模型对应的服务商不在了，请重新选一个生图模型。")
                    val providerManager = GlobalContext.get().get<ProviderManager>()
                    val items = providerManager.getProviderByType(provider)
                        .generateImage(
                            provider,
                            ImageGenerationParams(
                                model = model,
                                prompt = prompt,
                                numOfImages = count,
                                size = sizeArg.ifBlank { ImageGenSize.AUTO.value },
                                customHeaders = model.customHeaders,
                                customBody = model.customBodies,
                            )
                        )
                        .toList()
                    if (items.isEmpty()) {
                        error("模型没有返回图片。")
                    }
                    items.forEachIndexed { index, item ->
                        val ext = if (item.mimeType.contains("jpeg")) "jpg" else "png"
                        val file = File(dir, "gen-${System.currentTimeMillis()}-$index.$ext")
                        file.writeBytes(Base64.decode(item.data, Base64.DEFAULT))
                        parts.add(UIMessagePart.Image(url = file.toURI().toString()))
                    }
                    model.displayName
                }
                parts.add(
                    UIMessagePart.Text(
                        "画好了，共 ${parts.count { it is UIMessagePart.Image }} 张，用的是 $modelName。"
                    )
                )
                parts
            }.getOrElse { e ->
                listOf(
                    UIMessagePart.Text(
                        "生图没成功：" + (e.message ?: "未知错误")
                    )
                )
            }
        }
    },
)

private suspend fun saveMediaOutput(
    setting: MediaGenerationProviderSetting,
    output: MediaGenerationOutput,
    target: File,
) {
    val data = output.data
    if (data != null) {
        withContext(Dispatchers.IO) { target.writeBytes(data) }
        return
    }
    val url = output.url ?: error("模型没有返回图片。")
    val client = GlobalContext.get().get<OkHttpClient>()
    val request = Request.Builder()
        .url(url)
        .headers(setting.downloadHeaders(url).toHeaders())
        .build()
    withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "下载生成图片失败（HTTP ${response.code}）。" }
            response.body?.byteStream()?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: error("下载生成图片失败：响应为空。")
        }
    }
}
