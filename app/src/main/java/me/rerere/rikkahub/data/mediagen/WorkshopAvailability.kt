package me.rerere.rikkahub.data.mediagen

import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationCapabilities
import me.rerere.mediagen.provider.capabilities
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.MediaCreationParams
import me.rerere.rikkahub.ui.pages.mediacreation.presets
import kotlin.uuid.Uuid

/** 工坊可选的一个「供应商 + 模型」；只收后端确实声明了对应能力的模型。 */
data class WorkshopModelOption(
    val providerId: String,
    val providerName: String,
    val modelUuid: String,
    val modelId: String,
    val modelName: String,
    val kind: MediaKind,
    val capabilities: MediaGenerationCapabilities,
    /** 接口必需但用户没填的参数的默认值（来自既有 MediaCreation presets）。 */
    val defaults: MediaCreationParams = MediaCreationParams(),
) {
    /** 选择器里用的稳定 key：`providerId|modelUuid`。 */
    val key: String get() = "$providerId|$modelUuid"

    /** 给模型看的展示名：供应商 / 模型。 */
    val label: String get() = "$providerName / $modelName"
}

/** 只收 `capabilities(kind) != null` 的模型，后端不支持的 kinds 不会出现在工坊里。 */
fun Settings.workshopModelOptions(): List<WorkshopModelOption> {
    val result = ArrayList<WorkshopModelOption>()
    mediaGenerationProviders.forEach { setting ->
        setting.models.forEach { model ->
            val capability = setting.capabilities(model.kind) ?: return@forEach
            result += WorkshopModelOption(
                providerId = setting.id.toString(),
                providerName = setting.name.ifBlank { "未命名供应商" },
                modelUuid = model.id.toString(),
                modelId = model.modelId,
                modelName = model.displayName.ifBlank { model.modelId },
                kind = model.kind,
                capabilities = capability,
                defaults = setting.presets(model.kind).defaults,
            )
        }
    }
    return result
}

fun List<WorkshopModelOption>.ofKind(kind: MediaKind): List<WorkshopModelOption> = filter { it.kind == kind }

fun parseVideoModelKey(key: String?): Pair<String, String>? {
    val raw = key?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val index = raw.indexOf('|')
    if (index <= 0 || index == raw.length - 1) return null
    return raw.substring(0, index) to raw.substring(index + 1)
}

data class WorkshopAiTargets(
    val image: WorkshopModelOption? = null,
    val imageUnavailableReason: String? = null,
    val video: WorkshopModelOption? = null,
    val videoUnavailableReason: String? = null,
)

/**
 * AI 侧的两个目标模型：
 * - 生图沿用系统现有的 `imageGenerationModelId`（设置 → 生图模型），避免出现第二套生图模型选择；
 * - 生视频用工坊自己的 `videoModelKey`（因为系统没有「AI 视频模型」这个既有设置），必须由用户显式选定。
 */
fun Settings.workshopAiTargets(state: WorkshopSettingsState): WorkshopAiTargets {
    val options = workshopModelOptions()
    val image = options.firstOrNull { it.kind == MediaKind.IMAGE && it.modelUuid == imageGenerationModelId.toString() }
    val imageReason = if (image != null) {
        null
    } else {
        "已选的生图模型（$imageGenerationModelId）不存在或不支持图片生成，请到 设置 → 生图模型 重新选择。"
    }
    val (video, videoReason) = run {
        val key = state.videoModelKey
        if (key.isNullOrBlank()) {
            null to "还没指定 AI 视频模型：请在 图像创作工坊 → AI 与费用 里选择一个视频模型。"
        } else {
            val parsed = parseVideoModelKey(key)
            val found = if (parsed == null) null else options.firstOrNull {
                it.kind == MediaKind.VIDEO && it.providerId == parsed.first && it.modelUuid == parsed.second
            }
            if (found != null) {
                found to null
            } else {
                null to "之前指定的 AI 视频模型已被删除或不再支持视频生成，请在 图像创作工坊 → AI 与费用 里重新选择。"
            }
        }
    }
    return WorkshopAiTargets(image = image, imageUnavailableReason = imageReason, video = video, videoUnavailableReason = videoReason)
}

/** 当前允许暴露给 AI 的工具清单与可用性说明（「明确暴露可用工具」的唯一事实来源）。 */
data class WorkshopAvailability(
    val paidToolsEnabled: Boolean,
    val paidSwitchNote: String?,
    val image: WorkshopModelOption?,
    val imageUnavailableReason: String?,
    val video: WorkshopModelOption?,
    val videoUnavailableReason: String?,
    val exposedTools: List<String>,
) {
    val canRequestImage: Boolean get() = paidToolsEnabled && image != null
    val canRequestVideo: Boolean get() = paidToolsEnabled && video != null
}

fun Settings.workshopAvailability(state: WorkshopSettingsState): WorkshopAvailability {
    val targets = workshopAiTargets(state)
    val tools = ArrayList<String>()
    // 参考图槽位管理与任务查询/取消不直接产生费用，始终可用；generate_video 仅在付费开关开 + 已选视频模型时暴露。
    tools += TOOL_SET_REFERENCE_IMAGE
    tools += TOOL_MEDIA_TASK
    if (state.paidToolsEnabled) {
        if (targets.image != null) tools += TOOL_GENERATE_IMAGE
        if (targets.video != null) tools += TOOL_GENERATE_VIDEO
    }
    return WorkshopAvailability(
        paidToolsEnabled = state.paidToolsEnabled,
        paidSwitchNote = if (state.paidToolsEnabled) null else "AI 付费生成已关闭：generate_image / generate_video 不会暴露给 AI；你仍可在工坊里手动提交（同样会先确认费用）。",
        image = targets.image,
        imageUnavailableReason = targets.imageUnavailableReason,
        video = targets.video,
        videoUnavailableReason = targets.videoUnavailableReason,
        exposedTools = tools,
    )
}

const val TOOL_GENERATE_IMAGE = "generate_image"
const val TOOL_GENERATE_VIDEO = "generate_video"
const val TOOL_SET_REFERENCE_IMAGE = "set_reference_image"
const val TOOL_MEDIA_TASK = "media_task"

/** 给模型/用户看的「当前暴露了哪些工具」说明文本。 */
fun WorkshopAvailability.describeExposed(): String = buildList {
    add("已向 AI 暴露的工具：${exposedTools.joinToString("、")}")
    if (!paidToolsEnabled) {
        add("AI 付费生成开关：关（generate_image / generate_video 不暴露；手动工坊仍可用）")
    } else {
        add("AI 付费生成开关：开")
        add(if (image != null) "生图模型：${image.label}" else "生图模型：不可用（${imageUnavailableReason ?: "未配置"}）")
        add(if (video != null) "生视频模型：${video.label}" else "生视频模型：不可用（${videoUnavailableReason ?: "未配置"}）")
    }
}.joinToString("\n")

/** 默认的图片模型选择：沿用现有设置；找不到时退回第一个可用图片模型（仅用于 UI 预选，不用于 AI 目标）。 */
fun Settings.defaultWorkshopImageOption(): WorkshopModelOption? {
    val options = workshopModelOptions().ofKind(MediaKind.IMAGE)
    return options.firstOrNull { it.modelUuid == imageGenerationModelId.toString() } ?: options.firstOrNull()
}
