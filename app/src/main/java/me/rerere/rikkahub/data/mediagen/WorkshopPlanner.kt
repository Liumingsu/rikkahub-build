package me.rerere.rikkahub.data.mediagen

import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationCapabilities
import me.rerere.mediagen.provider.MediaGenerationParameter
import me.rerere.rikkahub.data.model.MediaCreationParams

/** 工坊/工具提交前的原始输入（还没校验、槽位还没解析）。 */
data class WorkshopPlanInput(
    val prompt: String = "",
    val count: Int? = null,
    val resolution: String? = null,
    val aspectRatio: String? = null,
    val durationSeconds: Int? = null,
    val generateAudio: Boolean? = null,
    val watermark: Boolean? = null,
    val seed: Long? = null,
    /** 参考图槽位名；可以是多个，同一槽位里的多张图都会带上。 */
    val references: List<String> = emptyList(),
    /** 视频首帧槽位名（槽位必须恰好 1 张图）。 */
    val firstFrame: String? = null,
    /** 视频尾帧槽位名（槽位必须恰好 1 张图）。 */
    val lastFrame: String? = null,
)

/** 校验并补齐默认值后的计划：只含后端能力支持、且必需项已补全的参数。 */
data class WorkshopPlan(
    val prompt: String,
    val count: Int = 1,
    val resolution: String? = null,
    val aspectRatio: String? = null,
    val durationSeconds: Int? = null,
    val generateAudio: Boolean? = null,
    val watermark: Boolean? = null,
    val seed: Long? = null,
    val references: List<String> = emptyList(),
    val firstFrame: String? = null,
    val lastFrame: String? = null,
)

sealed interface WorkshopPlanResult {
    data class Ok(val plan: WorkshopPlan) : WorkshopPlanResult
    data class Rejected(val code: String, val message: String) : WorkshopPlanResult
}

const val WORKSHOP_AUTO_DURATION = -1
const val WORKSHOP_MAX_VIDEO_SECONDS = 300

/**
 * 提交前校验：在申请（入队/创建草稿）之前，按 [MediaKind] 与后端 [MediaGenerationCapabilities] 逐项检查，
 * 能明确拒绝的绝不等到供应商报错，更不会等到扣费后才发现不支持。
 *
 * 纯函数，无 Android 依赖，JVM 可直接单测。
 */
object WorkshopPlanner {
    fun plan(
        kind: MediaKind,
        modelName: String,
        capabilities: MediaGenerationCapabilities?,
        defaults: MediaCreationParams,
        input: WorkshopPlanInput,
    ): WorkshopPlanResult {
        val label = kindLabel(kind)
        val displayModel = modelName.ifBlank { "当前模型" }
        if (capabilities == null) {
            return reject("kind_unsupported", "当前模型（$displayModel）不支持${label}生成，无法提交。请换一个支持${label}的模型。")
        }

        val prompt = input.prompt.trim()
        if (prompt.isEmpty()) {
            return reject(
                "prompt_empty",
                if (kind == MediaKind.IMAGE) "prompt 不能为空：请先描述想生成的画面；改图时写清楚要改什么。" else "prompt 不能为空：请先描述想生成的视频内容。",
            )
        }

        val refs = input.references.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val first = input.firstFrame?.trim()?.takeIf { it.isNotEmpty() }
        val last = input.lastFrame?.trim()?.takeIf { it.isNotEmpty() }
        for (name in refs + listOfNotNull(first, last)) {
            if (!ReferenceSlotStore.SLOT_NAME_REGEX.matches(name)) {
                return reject("slot_name_invalid", "参考图槽位名「$name」不合法：只能包含中文、字母、数字、下划线、连字符和中间的空格（1–24 个字符），不能包含路径符号。")
            }
        }

        if (kind == MediaKind.IMAGE && (first != null || last != null)) {
            return reject("role_unsupported", "图片生成不支持首帧/尾帧槽位（first_frame / last_frame）；改图请改用 references 参考图槽位。")
        }

        val supportsReferences = ImageRole.REFERENCE in capabilities.imageRoles
        if (refs.isNotEmpty() && !supportsReferences) {
            val detail = if (capabilities.imageRoles.isEmpty()) "不接受任何图片输入" else "不支持参考图/改图"
            return reject(
                "references_unsupported",
                "当前模型（$displayModel）$detail，无法使用参考图槽位（${refs.joinToString("、")}）。请换一个支持参考图/改图的模型，或去掉 references。",
            )
        }
        if (first != null && ImageRole.FIRST_FRAME !in capabilities.imageRoles) {
            return reject("first_frame_unsupported", "当前模型（$displayModel）不支持首帧图（first_frame）；请去掉 first_frame 或换模型。")
        }
        if (last != null && ImageRole.LAST_FRAME !in capabilities.imageRoles) {
            return reject("last_frame_unsupported", "当前模型（$displayModel）不支持尾帧图（last_frame）；请去掉 last_frame 或换模型。")
        }
        if (capabilities.framesExcludeReferences && refs.isNotEmpty() && (first != null || last != null)) {
            return reject("frames_mix_reference", "当前模型（$displayModel）不支持把首/尾帧和参考图放在同一个请求里，请二选一。")
        }

        // ---- 数量 ----
        val requestedCount = input.count
        if (requestedCount != null && requestedCount !in 1..4) {
            return reject("count_out_of_range", "生成数量需在 1–4 之间（现在是 $requestedCount）。")
        }
        val count: Int
        if (kind == MediaKind.VIDEO) {
            if (requestedCount != null && requestedCount != 1) {
                return reject("count_unsupported", "视频生成一次只能生成 1 条（count 现在是 $requestedCount）；请把 count 设为 1。")
            }
            count = 1
        } else if (MediaGenerationParameter.COUNT in capabilities.parameters) {
            count = requestedCount
                ?: if (MediaGenerationParameter.COUNT in capabilities.requiredParameters) {
                    defaults.count?.takeIf { it in 1..4 } ?: 1
                } else {
                    1
                }
        } else {
            if (requestedCount != null && requestedCount > 1) {
                return reject(
                    "count_unsupported",
                    "当前模型（$displayModel）一次只能生成 1 张，不支持一次生成 $requestedCount 张；请把 count 设为 1，或换一个支持多张的模型。",
                )
            }
            count = 1
        }

        // ---- 分辨率 ----
        val rawResolution = input.resolution?.trim()?.takeIf { it.isNotEmpty() }
        if (rawResolution != null && MediaGenerationParameter.RESOLUTION !in capabilities.parameters) {
            return reject("param_unsupported", "当前模型（$displayModel）不支持设置分辨率/尺寸（resolution=$rawResolution）；请去掉该参数，或换一个支持该参数的模型。")
        }
        val resolution = rawResolution ?: if (MediaGenerationParameter.RESOLUTION in capabilities.requiredParameters) defaults.resolution else null

        // ---- 宽高比 ----
        val rawAspect = input.aspectRatio?.trim()?.takeIf { it.isNotEmpty() }
        if (rawAspect != null && MediaGenerationParameter.ASPECT_RATIO !in capabilities.parameters) {
            return reject("param_unsupported", "当前模型（$displayModel）不支持设置宽高比（aspect_ratio=$rawAspect）；请去掉该参数，或换一个支持该参数的模型。")
        }
        val aspectRatio = rawAspect ?: if (MediaGenerationParameter.ASPECT_RATIO in capabilities.requiredParameters) defaults.aspectRatio else null

        // ---- 时长（仅视频） ----
        val rawDuration = input.durationSeconds
        var durationSeconds: Int? = null
        if (kind == MediaKind.IMAGE) {
            if (rawDuration != null) {
                return reject("param_unsupported", "图片生成不支持 duration_seconds（时长）；请去掉该参数。")
            }
        } else {
            if (rawDuration != null && MediaGenerationParameter.DURATION !in capabilities.parameters) {
                return reject("param_unsupported", "当前模型（$displayModel）不支持设置视频时长（duration_seconds=$rawDuration）；请去掉该参数。")
            }
            val candidate = rawDuration
                ?: if (MediaGenerationParameter.DURATION in capabilities.requiredParameters) defaults.durationSeconds else null
            if (candidate != null && candidate != WORKSHOP_AUTO_DURATION && candidate !in 1..WORKSHOP_MAX_VIDEO_SECONDS) {
                return reject(
                    "duration_out_of_range",
                    "duration_seconds 需在 1–$WORKSHOP_MAX_VIDEO_SECONDS 秒之间，或用 $WORKSHOP_AUTO_DURATION 表示交给模型决定（现在是 $candidate）。",
                )
            }
            if (candidate != null && candidate == WORKSHOP_AUTO_DURATION && MediaGenerationParameter.DURATION !in capabilities.parameters) {
                return reject("param_unsupported", "当前模型（$displayModel）不支持智能时长（duration_seconds=-1）；请去掉该参数。")
            }
            durationSeconds = candidate
        }

        // ---- 声音 / 水印 / 种子 ----
        val generateAudio: Boolean?
        if (input.generateAudio != null) {
            if (kind == MediaKind.IMAGE) {
                return reject("param_unsupported", "图片生成不支持 generate_audio（带声音）；请去掉该参数。")
            }
            if (MediaGenerationParameter.GENERATE_AUDIO !in capabilities.parameters) {
                return reject("param_unsupported", "当前模型（$displayModel）不支持声音开关（generate_audio）；请去掉该参数。")
            }
            generateAudio = input.generateAudio
        } else {
            generateAudio = if (kind == MediaKind.VIDEO && MediaGenerationParameter.GENERATE_AUDIO in capabilities.requiredParameters) defaults.generateAudio else null
        }

        val watermark: Boolean?
        if (input.watermark != null) {
            if (MediaGenerationParameter.WATERMARK !in capabilities.parameters) {
                return reject("param_unsupported", "当前模型（$displayModel）不支持水印开关（watermark）；请去掉该参数。")
            }
            watermark = input.watermark
        } else {
            watermark = if (MediaGenerationParameter.WATERMARK in capabilities.requiredParameters) defaults.watermark else null
        }

        val seed: Long?
        if (input.seed != null) {
            if (MediaGenerationParameter.SEED !in capabilities.parameters) {
                return reject("param_unsupported", "当前模型（$displayModel）不支持随机种子（seed）；请去掉该参数。")
            }
            if (input.seed < 0) {
                return reject("seed_invalid", "seed 不能为负数（现在是 ${input.seed}）。")
            }
            seed = input.seed
        } else {
            seed = if (MediaGenerationParameter.SEED in capabilities.requiredParameters) defaults.seed else null
        }

        return WorkshopPlanResult.Ok(
            WorkshopPlan(
                prompt = prompt,
                count = count,
                resolution = resolution?.takeIf(String::isNotBlank),
                aspectRatio = aspectRatio?.takeIf(String::isNotBlank),
                durationSeconds = durationSeconds,
                generateAudio = generateAudio,
                watermark = watermark,
                seed = seed,
                references = refs,
                firstFrame = first,
                lastFrame = last,
            ),
        )
    }

    fun kindLabel(kind: MediaKind): String = when (kind) {
        MediaKind.IMAGE -> "图片"
        MediaKind.VIDEO -> "视频"
    }

    private fun reject(code: String, message: String): WorkshopPlanResult.Rejected = WorkshopPlanResult.Rejected(code, message)
}

/** 计划 → 媒体层参数；视频。count 只对图片传递，视频一次 1 条。 */
fun WorkshopPlan.toMediaCreationParams(kind: MediaKind): MediaCreationParams = MediaCreationParams(
    count = if (kind == MediaKind.IMAGE) count else null,
    resolution = resolution,
    aspectRatio = aspectRatio,
    durationSeconds = durationSeconds,
    generateAudio = generateAudio,
    watermark = watermark,
    seed = seed,
)
