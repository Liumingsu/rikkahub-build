package me.rerere.rikkahub.data.astro

import java.time.LocalDate
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentChatModel

/**
 * 「让模型写今天的星盘」：复用 App 现有模型通道（当前聊天模型 → 快速模型 → 任一可用模型）。
 * 没有模型 / 没填 Key / 请求失败 / 返回格式不对都不崩，返回带中文原因的 Result.failure 或 null，
 * 由页面落回本地模板兜底。不依赖任何外部星盘或 MCP 服务。
 */
object AstroModelGateway {
    private const val MAX_TEXT = 160

    suspend fun generate(
        settings: Settings,
        providerManager: ProviderManager,
        date: LocalDate,
        profile: AstroProfile,
        local: AstroFortune,
    ): Result<AstroFortune> {
        if (settings.assistants.isEmpty()) {
            return Result.failure(IllegalStateException("设置还没准备好（没有助手），稍后再试。"))
        }
        val zodiac = profile.effectiveZodiac()
        val zodiacName = zodiac?.name ?: "通用"
        val model = settings.getCurrentChatModel()
            ?: settings.findModelById(settings.fastModelId)
            ?: settings.providers.firstNotNullOfOrNull { it.models.firstOrNull() }
            ?: return Result.failure(
                IllegalStateException("还没有可用的模型：请先到「设置 → 模型」里添加供应商和模型，再回来点「让模型写」。")
            )
        val providerSetting = model.findProvider(settings.providers)
            ?: return Result.failure(
                IllegalStateException("找不到模型「${model.displayName.ifBlank { model.modelId }}」所属的供应商配置，请到「设置 → 模型」里检查一下。")
            )

        val prompt = buildPrompt(date, zodiacName, local)
        val generated = runCatching {
            providerManager.getProviderByType(providerSetting).generateText(
                providerSetting = providerSetting,
                messages = listOf(UIMessage.user(prompt)),
                params = backgroundTextGenerationParams(model, Uuid.random(), ReasoningLevel.OFF),
            )
        }.getOrElse { error ->
            return Result.failure(
                IllegalStateException(
                    "模型请求失败（可能还没填 API Key、模型不可用或网络不通）：${error.message ?: error.javaClass.simpleName}",
                    error,
                )
            )
        }
        val raw = generated.message.toText().trim()
        if (raw.isBlank()) {
            return Result.failure(IllegalStateException("模型没有返回可读内容，请稍后再试或换一个模型。"))
        }
        val parsed = parseFortune(raw, date, local, zodiac?.id.orEmpty())
            ?: return Result.failure(IllegalStateException("模型的回答格式不像运势卡，换一个模型再试试。"))
        return Result.success(parsed)
    }

    /**
     * 让模型只输出一个 JSON 对象；五个维度名固定，方便解析和逐项回落本地模板。
     * 只发送日期和星座名，不发送具体生日，避免把生日原文交给模型服务。
     */
    fun buildPrompt(
        date: LocalDate,
        zodiacName: String,
        local: AstroFortune,
    ): String = buildString {
        appendLine("你是写「今日星盘」的助手。请根据日期、星座写一份今天的好运卡片。")
        appendLine("只输出一个 JSON 对象，不要输出解释，也不要用代码块。格式如下：")
        appendLine(
            """{"one_liner":"一句话总结（30 字内）","dimensions":[{"name":"整体运势","score":4,"text":"..."},{"name":"感情","score":3,"text":"..."},{"name":"事业/学业","score":4,"text":"..."},{"name":"财运","score":3,"text":"..."},{"name":"健康","score":4,"text":"..."}],"lucky_color":"颜色","lucky_number":7,"lucky_item":"小物件"}"""
        )
        appendLine("要求：五个维度的 name 必须与示例完全一致；score 是 1 到 5 的整数；每个 text 不超过 80 字；")
        appendLine("语气温柔积极，不吓人，不做医疗诊断，不给投资建议；lucky_number 是 1 到 99 的整数。")
        appendLine("日期：$date")
        appendLine("星座：$zodiacName")
        appendLine("下面是本地模板供参考，可以改写，不必照抄：")
        appendLine("一句话：${local.oneLiner}")
        local.dimensions.forEach { appendLine("${it.name}：${it.text}") }
        appendLine("幸运色：${local.luckyColor}；幸运数字：${local.luckyNumber}；幸运物：${local.luckyItem}")
    }

    /**
     * 宽容地解析模型输出：允许前后有废话或 Markdown 代码块，只取第一个 { 到最后一个 }。
     * 固定五个维度：模型给的同名维度替换文案，缺的保留本地兜底；一句话和幸运三件套同样逐项回落。
     * 既没有一句话、又没对上 3 个维度时判为格式失败（返回 null）。
     */
    internal fun parseFortune(
        raw: String,
        date: LocalDate,
        local: AstroFortune,
        zodiacId: String,
    ): AstroFortune? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching {
            Json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject
        }.getOrNull() ?: return null

        val oneLiner = obj.stringOrNull("one_liner").orEmpty().trim().take(MAX_TEXT)

        val modelItems = runCatching {
            obj["dimensions"]?.jsonArray?.mapNotNull { element ->
                val item = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
                val name = item.stringOrNull("name").orEmpty().trim()
                val text = item.stringOrNull("text").orEmpty().trim()
                if (name.isBlank() || text.isBlank()) return@mapNotNull null
                val score = runCatching { item["score"]?.jsonPrimitive?.intOrNull }.getOrNull()
                    ?.coerceIn(1, 5) ?: 3
                AstroDimension(name = name.take(12), score = score, text = text.take(MAX_TEXT))
            } ?: emptyList()
        }.getOrNull().orEmpty()

        val byName = modelItems.associateBy { it.name }
        val matched = local.dimensions.count { byName.containsKey(it.name) }
        if (oneLiner.isBlank() && matched < 3) return null

        val dimensions = local.dimensions.map { localDim -> byName[localDim.name] ?: localDim }
        val luckyColor = obj.stringOrNull("lucky_color")?.trim()
            ?.take(12)?.takeIf { it.isNotBlank() } ?: local.luckyColor
        val luckyNumber = runCatching { obj["lucky_number"]?.jsonPrimitive?.intOrNull }.getOrNull()
            ?.takeIf { it in 1..99 } ?: local.luckyNumber
        val luckyItem = obj.stringOrNull("lucky_item")?.trim()
            ?.take(20)?.takeIf { it.isNotBlank() } ?: local.luckyItem

        return AstroFortune(
            date = date.toString(),
            zodiacId = zodiacId,
            oneLiner = oneLiner.ifBlank { local.oneLiner },
            dimensions = dimensions,
            luckyColor = luckyColor,
            luckyNumber = luckyNumber,
            luckyItem = luckyItem,
            source = AstroFortune.SOURCE_MODEL,
            generatedAt = System.currentTimeMillis(),
        )
    }

    /** 模型偶尔会把字段写成对象/数组而不是文字；取不到就当没给，绝不抛异常。 */
    private fun JsonObject.stringOrNull(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
}
