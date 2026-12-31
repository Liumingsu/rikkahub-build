package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import android.util.Base64
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationParameter
import me.rerere.rikkahub.data.mediagen.MediaWorkshop
import me.rerere.rikkahub.data.mediagen.PickedImage
import me.rerere.rikkahub.data.mediagen.ReferenceSlot
import me.rerere.rikkahub.data.mediagen.ReferenceSlotStore
import me.rerere.rikkahub.data.mediagen.TOOL_GENERATE_IMAGE
import me.rerere.rikkahub.data.mediagen.TOOL_GENERATE_VIDEO
import me.rerere.rikkahub.data.mediagen.TOOL_MEDIA_TASK
import me.rerere.rikkahub.data.mediagen.TOOL_SET_REFERENCE_IMAGE
import me.rerere.rikkahub.data.mediagen.WorkshopEnqueueResult
import me.rerere.rikkahub.data.mediagen.WorkshopPlanInput
import me.rerere.rikkahub.data.mediagen.WorkshopRetryResult
import me.rerere.rikkahub.data.mediagen.WorkshopTask
import me.rerere.rikkahub.data.mediagen.WorkshopTaskState
import me.rerere.rikkahub.data.mediagen.stateLabel

/**
 * 图像创作工坊的 AI 工具。
 *
 * 与旧 `generate_image`（同步生成、直接回图）不同，这里**不再同步生成**：
 * - [generate_image] / [generate_video] 只做校验并创建「待确认」草稿，不调用供应商、不扣费；
 * - 用户在「媒体创作 → 图像创作工坊 → 待确认」核对供应商/模型/数量/预估费用并点确认后，任务才入队；
 * - 队列由 WorkManager 单链串行执行，进度/取消/重试通过 [media_task] 查询与操作。
 *
 * 参考图槽位只存在应用私有目录（`<filesDir>/reference_images/<槽位名>/`）：
 * - [set_reference_image] 接受 `data:image/...;base64,...`、裸 base64、应用私有目录内的**相对路径**，
 *   或 `from_task`（复用已有任务产出）；
 * - 绝对路径、`file://`、`content://`、盘符路径、`..` 穿越一律拒绝（错误码 `path_outside_app_dir`）；
 * - 无参考图时做改图会明确报错（`reference_required`）。
 *
 * 付费边界：总开关（`paidToolsEnabled`）由用户在工坊里打开，默认**关闭**；关闭时以上生成工具不会暴露给 AI，
 * 即使被调用也会在提交前拒绝（`paid_disabled`）。费用未知时一律显示「未知（以供应商实际扣费为准）」，不显示为 0。
 *
 * 本文件仅做工具层解析与结果展示；校验/幂等/队列规则在 `data/mediagen/` 的纯逻辑中实现。
 */

/** 内置固定文案：AI 工具结果里必须明确告诉用户下一步去哪确认。 */
private const val PENDING_NEXT_STEP =
    "请告诉用户：打开「媒体创作 → 图像创作工坊 → 待确认」，核对供应商、模型、数量与预估费用后点「确认生成」，任务才会入队并提交给供应商；确认前不会提交，也不会扣费。不要声称图片/视频已经生成。"

private const val PENDING_TOOL_HINT = "重要：这是异步付费任务。调用后只会得到任务编号并进入「待确认」，不会立刻出图；必须等用户在「媒体创作 → 图像创作工坊 → 待确认」确认后才会入队并提交。调用成功后请告诉用户任务编号、供应商/模型、数量与预估费用（未知就直说是未知，不要说 0），并请用户去确认；不要声称已经生成或已经扣费，也不要反复调用等待。"

private const val SLOT_NOTE =
    "参考图只保存在应用私有目录（reference_images/<槽位名>/），不会自动上传；只有提交生成时，应用才会把参考图作为输入素材发送给所选供应商。"

private val DRIVE_PATH = Regex("^[A-Za-z]:[\\\\/].*")
private val BASE64_CHARS = Regex("^[A-Za-z0-9+/=\\s]+$")

// ---------------------------------------------------------------------------
// 构建入口
// ---------------------------------------------------------------------------

/**
 * 按当前设置与后端能力暴露工坊工具（供 `LocalTools` 接线使用）：
 * - 只有 `canRequestImage` 时才暴露 `generate_image`；只有 `canRequestVideo` 时才暴露 `generate_video`；
 * - 当前图像/视频模型不支持参考图时，对应工具描述里明确写「不支持参考图/改图」，并提示换模型；
 * - `set_reference_image` 与 `media_task` 始终暴露（只操作本地文件/任务账本，不收费）。
 *
 * 注意：是否暴露按**构建工具列表时**的设置快照判断；执行时会再次按当下设置校验（开关关闭、模型被删除都会拒绝并说明）。
 */
internal fun buildMediaWorkshopTools(
    context: Context,
    conversationId: String? = null,
    assistantName: String? = null,
): List<Tool> {
    val appContext = context.applicationContext
    val workshop = MediaWorkshop.get(appContext)
    val availability = runCatching { workshop.availability() }.getOrNull()
    val tools = ArrayList<Tool>(4)
    if (availability?.canRequestImage == true) {
        tools.add(buildGenerateImageWorkshopTool(appContext, conversationId, assistantName))
    }
    if (availability?.canRequestVideo == true) {
        tools.add(buildGenerateVideoWorkshopTool(appContext, conversationId, assistantName))
    }
    tools.add(buildSetReferenceImageTool(appContext))
    tools.add(buildMediaTaskTool(appContext))
    return tools
}

internal fun buildGenerateImageWorkshopTool(
    context: Context,
    conversationId: String? = null,
    assistantName: String? = null,
): Tool {
    val appContext = context.applicationContext
    val workshop = MediaWorkshop.get(appContext)
    val option = runCatching { workshop.availability().image }.getOrNull()
    val supportsReferences = option?.capabilities?.let { ImageRole.REFERENCE in it.imageRoles } == true
    val capabilities = option?.capabilities
    val modelLabel = option?.label ?: "尚未选择可用的图像模型"
    val refText = when {
        option == null -> "当前没有可用的图像模型，调用会被拒绝；请先在「媒体创作 → 图像创作工坊」选择支持图像生成的供应商/模型。"
        supportsReferences -> "当前模型支持参考图/改图：可先用 set_reference_image 存图，再在 references 里填槽位名（改图用 mode=edit）。"
        else -> "当前模型不支持参考图/改图（imageRoles=${capabilities?.imageRoles?.joinToString(",") ?: "空"}）：不要传 references，也不要尝试改图；若用户想改某张图，请告诉用户换一个支持参考图/改图的模型。"
    }
    val countText = when {
        capabilities == null -> "1–4 张，默认 1。"
        MediaGenerationParameter.COUNT in capabilities.parameters -> "1–4 张，默认 1；最终回传供应商实际返回的全部图片（可能少于申请数量），结果里会说明。"
        else -> "当前模型不支持一次生成多张（没有 count 参数）：count 只能为 1；需要多张请分多次申请。"
    }
    return Tool(
        name = TOOL_GENERATE_IMAGE,
        description = buildString {
            append("在对话中创作图片（文生图 / 参考图 / 改图）。当用户明确想画图、生成图片、做插画/海报/壁纸，或要求照着某张图修改时使用；只是询问图片内容或要文字描述时不要调用。\n")
            append(PENDING_TOOL_HINT)
            append("\n当前图像模型：")
            append(modelLabel)
            append("。")
            append(refText)
            append("\n数量：")
            append(countText)
            append("\n参考图槽位：先用 set_reference_image（action=set, slot=槽位名, images=[\"data:image/png;base64,...\"] 或 from_task + task_id）把图片存入槽位，再把槽位名填进 references；没有参考图时不要用 mode=edit。")
            append("\n任务进度/取消/重试：用 media_task（action=status / list / cancel / retry），不要重复调用 generate_image 来「刷新」。")
        },
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("prompt", buildJsonObject {
                        put("type", "string")
                        put("description", "画面描述（中文或英文均可）。改图时写清楚要改什么、保留什么；描述越具体越好。")
                    })
                    put("count", buildJsonObject {
                        put("type", "integer")
                        put("description", "生成几张：1–4，默认 1。当前模型不支持多张时只能填 1。供应商实际返回几张都会全部回传。")
                    })
                    put("mode", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { listOf("auto", "generate", "edit").forEach { add(JsonPrimitive(it)) } })
                        put("description", "auto（默认）：带 references 即参考图/改图，不带即文生图；edit：改图，必须带 references，否则报错；generate：纯文生图，不允许带 references。")
                    })
                    put("references", buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                        put("description", "参考图槽位名列表（1–8 个，按顺序传），例如 [\"人物三视图\",\"场景图\"]；槽位需先用 set_reference_image 设置。当前模型不支持参考图时会直接被拒绝。")
                    })
                    put("resolution", buildJsonObject {
                        put("type", "string")
                        put("description", "分辨率/尺寸，例如 2K、1024x1024、1536x1024；仅在当前模型支持分辨率参数时有效，不确定就留空。")
                    })
                    put("aspect_ratio", buildJsonObject {
                        put("type", "string")
                        put("description", "宽高比，例如 16:9、1:1、9:16；仅在模型支持时有效，不确定就留空。")
                    })
                    put("watermark", buildJsonObject {
                        put("type", "boolean")
                        put("description", "是否加水印；仅在模型支持水印参数时有效，不确定就留空。")
                    })
                    put("seed", buildJsonObject {
                        put("type", "integer")
                        put("description", "随机种子（可复现出图）；仅在模型支持种子参数时有效，不确定就留空。")
                    })
                },
                required = listOf("prompt"),
            )
        },
        execute = { args -> executeGenerateImage(appContext, workshop, args, conversationId, assistantName) },
    )
}

internal fun buildGenerateVideoWorkshopTool(
    context: Context,
    conversationId: String? = null,
    assistantName: String? = null,
): Tool {
    val appContext = context.applicationContext
    val workshop = MediaWorkshop.get(appContext)
    val option = runCatching { workshop.availability().video }.getOrNull()
    val capabilities = option?.capabilities
    val modelLabel = option?.label ?: "尚未选择可用的视频模型"
    val refText = when {
        option == null -> "当前没有可用的视频模型，调用会被拒绝；请先在「媒体创作 → 图像创作工坊」选择支持视频生成的供应商/模型。"
        capabilities?.imageRoles?.isNotEmpty() == true -> {
            val roles = capabilities.imageRoles.joinToString(" / ") { it.name }
            "当前模型可接收图片输入（${roles}）：参考图用 references；首帧/尾帧用 first_frame / last_frame（均为槽位名，需先用 set_reference_image 存好）。" +
                if (capabilities.framesExcludeReferences) "注意：当前模型传入首帧/尾帧时不能同时带参考图（framesExcludeReferences=true）。" else ""
        }
        else -> "当前模型不接受任何图片输入（首帧/尾帧/参考图都不支持）：不要传 references / first_frame / last_frame；若用户想图生视频，请告诉用户换一个支持图片输入的模型。"
    }
    val durationText = when {
        capabilities?.let { MediaGenerationParameter.DURATION in it.parameters } == true ->
            "时长：duration_seconds 为 1–300 的整数；传 -1 表示交给模型自动决定；不确定就留空（若该模型要求必填，会使用默认值）。"
        else -> "当前模型不支持时长参数：不要传 duration_seconds（会被拒绝）；若模型必须输出固定时长，由供应商决定。"
    }
    val audioText = if (capabilities?.let { MediaGenerationParameter.GENERATE_AUDIO in it.parameters } == true) {
        "是否生成音频用 generate_audio（true/false，可选）。"
    } else {
        "当前模型不支持音频开关：不要传 generate_audio。"
    }
    return Tool(
        name = TOOL_GENERATE_VIDEO,
        description = buildString {
            append("在对话中创作视频（文生视频 / 图生视频 / 首尾帧 / 参考图视频）。当用户明确想生成视频、把图片做成动态视频、或需要首帧尾帧动画时使用。\n")
            append(PENDING_TOOL_HINT)
            append("\n当前视频模型：")
            append(modelLabel)
            append("。")
            append(refText)
            append("\n数量：视频一次只生成 1 条（不支持 count）。")
            append("\n")
            append(durationText)
            append(audioText)
            append("\n任务进度/取消/重试：用 media_task（action=status / list / cancel / retry），不要重复调用 generate_video 来「刷新」。")
        },
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("prompt", buildJsonObject {
                        put("type", "string")
                        put("description", "视频内容描述：主体、动作、镜头运动、场景与风格；描述越具体越好。")
                    })
                    put("duration_seconds", buildJsonObject {
                        put("type", "integer")
                        put("description", "视频时长（秒）：1–300 的整数，或 -1 表示自动；不确定就留空。当前模型不支持时长参数时不要传。")
                    })
                    put("references", buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                        put("description", "参考图槽位名列表（最多 8 个，按顺序传），需先用 set_reference_image 设置；当前模型不支持参考图时会直接被拒绝。")
                    })
                    put("first_frame", buildJsonObject {
                        put("type", "string")
                        put("description", "首帧槽位名（需先用 set_reference_image 设置）；当前模型不支持首帧时会直接被拒绝。")
                    })
                    put("last_frame", buildJsonObject {
                        put("type", "string")
                        put("description", "尾帧槽位名（需先用 set_reference_image 设置）；当前模型不支持尾帧时会直接被拒绝。")
                    })
                    put("resolution", buildJsonObject {
                        put("type", "string")
                        put("description", "分辨率，例如 720p、1080p；仅在模型支持时有效，不确定就留空。")
                    })
                    put("aspect_ratio", buildJsonObject {
                        put("type", "string")
                        put("description", "宽高比，例如 16:9、9:16、1:1；仅在模型支持时有效，不确定就留空。")
                    })
                    put("generate_audio", buildJsonObject {
                        put("type", "boolean")
                        put("description", "是否生成音频；仅在模型支持音频参数时有效，不确定就留空。")
                    })
                    put("watermark", buildJsonObject {
                        put("type", "boolean")
                        put("description", "是否加水印；仅在模型支持水印参数时有效，不确定就留空。")
                    })
                    put("seed", buildJsonObject {
                        put("type", "integer")
                        put("description", "随机种子；仅在模型支持种子参数时有效，不确定就留空。")
                    })
                },
                required = listOf("prompt"),
            )
        },
        execute = { args -> executeGenerateVideo(appContext, workshop, args, conversationId, assistantName) },
    )
}

internal fun buildSetReferenceImageTool(context: Context): Tool {
    val appContext = context.applicationContext
    val workshop = MediaWorkshop.get(appContext)
    return Tool(
        name = TOOL_SET_REFERENCE_IMAGE,
        description = buildString {
            append("管理参考图槽位（改图 / 图生图 / 视频首尾帧的输入图片）。只接受以下来源，任何越界路径都会被拒绝（错误码 path_outside_app_dir）：\n")
            append("1) data URL：\"data:image/png;base64,<base64>\"（也支持 jpeg/webp/gif；单张 ≤ 20MB）；\n")
            append("2) 裸 base64 字符串（很长的一串 base64 字符）；\n")
            append("3) 应用私有目录内的相对路径（如 reference_images/槽位名/文件 或 media_workshop 下已生成的图片）；绝对路径、file://、content://、盘符路径、.. 穿越都会被拒绝；\n")
            append("4) from_task + task_id：把已有任务（图像任务）产出复制进槽位。\n")
            append("action：set（默认，替换槽位内容）/ add（追加，最多 8 张）/ list（列出全部槽位）/ clear（清空指定 slot，或不传 slot 清空全部）。\n")
            append("用户直接把图片作为附件发在对话里时，如果图片内容以 data:image/...;base64 形式出现在消息里，可用它来设置槽位；否则请先让用户把图片放进「图像创作工坊 → 参考图槽位」，或换用不支持参考图时所需的模型/方式。\n")
            append(SLOT_NOTE)
            append("\n设置好之后，在 generate_image 的 references（改图用 mode=edit）或 generate_video 的 references / first_frame / last_frame 里填槽位名即可。")
        },
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("action", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { listOf("set", "add", "list", "clear").forEach { add(JsonPrimitive(it)) } })
                        put("description", "set（默认，替换指定槽位）/ add（追加到指定槽位）/ list（列出槽位）/ clear（清空指定 slot，不传 slot 则清空全部）。")
                    })
                    put("slot", buildJsonObject {
                        put("type", "string")
                        put("description", "槽位名（1–24 个字符：中文、字母、数字、下划线、连字符、中间的空格；不能含路径符号）。set/add 必填；clear 可选；list 忽略。例如「人物三视图」。")
                    })
                    put("images", buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                        put("description", "set/add 时要存入的图片：data:image/...;base64 或裸 base64，或应用私有目录内的相对路径。单槽位最多 8 张、单张 ≤ 20MB。")
                    })
                    put("from_task", buildJsonObject {
                        put("type", "string")
                        put("description", "set/add 的可选来源：已有图像任务的编号（task_id），把该任务已落盘的图片产出复制进槽位。与 images 二选一。")
                    })
                    put("append", buildJsonObject {
                        put("type", "boolean")
                        put("description", "仅 action=set 时有效：true 表示追加而不是替换；action=add 总是追加。默认 false。")
                    })
                },
                required = emptyList(),
            )
        },
        execute = { args -> executeSetReferenceImage(appContext, workshop, args) },
    )
}

internal fun buildMediaTaskTool(context: Context): Tool {
    val appContext = context.applicationContext
    val workshop = MediaWorkshop.get(appContext)
    return Tool(
        name = TOOL_MEDIA_TASK,
        description = buildString {
            append("查询、列出、取消或重试图像/视频生成任务（任务属于「图像创作工坊」队列，串行执行）。\n")
            append("action：\n")
            append("- status（默认）：查看一个任务，需 task_id；返回状态、进度、供应商/模型、预估费用、产出文件、失败原因（code + 中文说明）与是否能重试等；\n")
            append("- list：列出最近任务（可传 limit 1–30，默认 8；可传 state 过滤，如 AWAITING_CONFIRMATION / QUEUED / RUNNING / SUCCEEDED / FAILED / CANCELLED）；\n")
            append("- cancel：取消未完成的任务（需 task_id）。排队中/准备中/提交前的任务会直接取消；已在提交或生成中的任务可能已被供应商受理并计费，取消只停止继续查询/下载，结果里会说明；\n")
            append("- retry：显式重试失败任务（需 task_id）。只有失败且可重试的任务才行：若供应商已受理（有 remoteTaskId）或有产物待下载，只会续查/续下载，**不会重复提交**；否则退回「待确认」，请用户核对费用后在工坊里再次确认（可能再次扣费）；\n")
            append("- remove：移除已结束或待确认的任务记录（不删除已落盘的图片/视频文件）。\n")
            append("查询与取消不收费；重试不会自动重复扣费。任务编号来自 generate_image / generate_video 的返回或工坊界面。")
        },
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("action", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { listOf("status", "list", "cancel", "retry", "remove").forEach { add(JsonPrimitive(it)) } })
                        put("description", "status（默认）/ list / cancel / retry / remove。")
                    })
                    put("task_id", buildJsonObject {
                        put("type", "string")
                        put("description", "任务编号（形如 mw-...）。status / cancel / retry / remove 必填。")
                    })
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put("description", "仅 list：最多返回多少条，1–30，默认 8。")
                    })
                    put("state", buildJsonObject {
                        put("type", "string")
                        put("description", "仅 list：按状态过滤，可用 AWAITING_CONFIRMATION / QUEUED / PREPARING / SUBMITTING / RUNNING / DOWNLOADING / SUCCEEDED / FAILED / CANCELLED。")
                    })
                },
                required = emptyList(),
            )
        },
        execute = { args -> executeMediaTask(appContext, workshop, args) },
    )
}

// ---------------------------------------------------------------------------
// execute：generate_image / generate_video
// ---------------------------------------------------------------------------

private suspend fun executeGenerateImage(
    context: Context,
    workshop: MediaWorkshop,
    args: JsonElement,
    conversationId: String?,
    assistantName: String?,
): List<UIMessagePart> {
    val obj = args as? JsonObject ?: JsonObject(emptyMap())
    val mode = (obj.str("mode") ?: "auto").lowercase()
    if (mode !in setOf("auto", "generate", "edit")) {
        return text(
            errorJson(
                "invalid_mode",
                "mode 只能是 auto / generate / edit，收到「${abbreviate(mode)}」。auto 会按是否带 references 自动判断；改图请用 edit + references。",
            ),
        )
    }
    val references = parseStringList(obj["references"] ?: obj["reference"] ?: obj["reference_images"])
    if (mode == "edit" && references.isEmpty()) {
        return text(
            errorJson(
                "reference_required",
                "mode=edit 需要参考图，但 references 为空。请先用 set_reference_image 把要改的图片存入槽位（slot=槽位名, images=[\"data:image/png;base64,...\"] 或 from_task + task_id），再在 references 里填槽位名；如果只是想文生图，请把 mode 改成 auto 或 generate。",
            ),
        )
    }
    if (mode == "generate" && references.isNotEmpty()) {
        return text(
            errorJson(
                "mode_conflict",
                "mode=generate 是纯文生图，不能同时带 references（${references.joinToString("、")}）。要参考/改图请把 mode 改成 auto 或 edit；文生图请去掉 references。",
            ),
        )
    }
    val badRef = references.firstOrNull { !ReferenceSlotStore.SLOT_NAME_REGEX.matches(it) }
    if (badRef != null) {
        return text(
            errorJson(
                "invalid_reference",
                "references 里的「${abbreviate(badRef, 40)}」不是合法的槽位名。请先用 set_reference_image 把图片存入槽位（接受 data:image base64、应用私有目录相对路径或 from_task），再把槽位名填进 references；槽位名只能含中文/字母/数字/下划线/连字符/中间空格，不能是 base64、URL 或路径。",
            ),
        )
    }
    val input = parseImageInput(obj, references)
    if (input is ParsedInput.Err) return text(errorJson(input.code, input.message))
    val plan = (input as ParsedInput.Ok).input
    return submitDraft(workshop, MediaKind.IMAGE, plan, conversationId, assistantName)
}

private suspend fun executeGenerateVideo(
    context: Context,
    workshop: MediaWorkshop,
    args: JsonElement,
    conversationId: String?,
    assistantName: String?,
): List<UIMessagePart> {
    val obj = args as? JsonObject ?: JsonObject(emptyMap())
    val references = parseStringList(obj["references"] ?: obj["reference"] ?: obj["reference_images"])
    val firstFrame = obj.str("first_frame") ?: obj.str("firstFrame") ?: obj.str("start_frame")
    val lastFrame = obj.str("last_frame") ?: obj.str("lastFrame") ?: obj.str("end_frame")
    for ((label, value) in listOf("first_frame" to firstFrame, "last_frame" to lastFrame, "references" to references.firstOrNull())) {
        if (value != null && !ReferenceSlotStore.SLOT_NAME_REGEX.matches(value)) {
            return text(
                errorJson(
                    "invalid_slot",
                    "$label 只接受参考图槽位名，收到「${abbreviate(value, 40)}」。请先用 set_reference_image（slot=槽位名, images=[data:image base64] 或 from_task + task_id）把图片存进槽位，再把槽位名填到 $label；不能直接传 base64、URL 或路径。",
                ),
            )
        }
    }
    if (obj.containsKey("count")) {
        val count = obj.num("count")
        if (count == null || count != 1.0) {
            return text(errorJson("count_unsupported", "视频生成一次只输出 1 条，不支持 count=${obj.str("count") ?: "?"}；请去掉 count（或填 1）。需要多条请分多次申请。"))
        }
    }
    val durationRaw = obj.str("duration_seconds") ?: obj.str("duration")
    val duration: Int? = when {
        durationRaw == null -> null
        durationRaw.equals("auto", ignoreCase = true) || durationRaw == "自动" -> -1
        else -> {
            val d = obj.num("duration_seconds") ?: obj.num("duration")
            if (d == null) {
                return text(errorJson("invalid_duration", "duration_seconds 需要是 1–300 的整数，或 -1 表示自动；收到「${abbreviate(durationRaw, 30)}」。不确定就留空。"))
            }
            d.toInt()
        }
    }
    val input = WorkshopPlanInput(
        prompt = obj.str("prompt").orEmpty(),
        count = 1,
        resolution = obj.str("resolution") ?: obj.str("size"),
        aspectRatio = obj.str("aspect_ratio") ?: obj.str("aspectRatio"),
        durationSeconds = duration,
        generateAudio = obj.bool("generate_audio") ?: obj.bool("generateAudio"),
        watermark = obj.bool("watermark"),
        seed = obj.long("seed"),
        references = references,
        firstFrame = firstFrame,
        lastFrame = lastFrame,
    )
    return submitDraft(workshop, MediaKind.VIDEO, input, conversationId, assistantName)
}

private fun parseImageInput(obj: JsonObject, references: List<String>): ParsedInput {
    val count = obj.num("count")?.toInt() ?: 1
    return ParsedInput.Ok(
        WorkshopPlanInput(
            prompt = obj.str("prompt").orEmpty(),
            count = count,
            resolution = obj.str("resolution") ?: obj.str("size"),
            aspectRatio = obj.str("aspect_ratio") ?: obj.str("aspectRatio"),
            durationSeconds = null,
            generateAudio = null,
            watermark = obj.bool("watermark"),
            seed = obj.long("seed"),
            references = references,
            firstFrame = null,
            lastFrame = null,
        ),
    )
}

private sealed interface ParsedInput {
    data class Ok(val input: WorkshopPlanInput) : ParsedInput
    data class Err(val code: String, val message: String) : ParsedInput
}

private suspend fun submitDraft(
    workshop: MediaWorkshop,
    kind: MediaKind,
    input: WorkshopPlanInput,
    conversationId: String?,
    assistantName: String?,
): List<UIMessagePart> {
    val result = try {
        workshop.requestFromAi(kind = kind, input = input, conversationId = conversationId)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        return text(
            errorJson(
                "internal_error",
                "申请${if (kind == MediaKind.VIDEO) "视频" else "图片"}任务失败：${e.message ?: e.javaClass.simpleName}。本次没有创建任务，也没有扣费；请稍后重试或让用户在工坊里手动创建。",
            ),
        )
    }
    return when (result) {
        is WorkshopEnqueueResult.Rejected -> text(errorJson(result.code, result.message))
        is WorkshopEnqueueResult.Created -> text(createdText(result, assistantName))
    }
}

private fun createdText(result: WorkshopEnqueueResult.Created, assistantName: String?): String {
    val task = result.task
    val kindLabel = if (task.kind == MediaKind.VIDEO) "视频" else "图片"
    val awaiting = task.state == WorkshopTaskState.AWAITING_CONFIRMATION
    val message = when {
        result.deduplicated && awaiting ->
            "已存在相同的待确认任务 ${task.id}，没有重复创建（避免重复扣费）。它还没有提交给供应商；请用户去「媒体创作 → 图像创作工坊 → 待确认」核对后确认。"
        result.deduplicated ->
            "相同的${kindLabel}任务 ${task.id} 已在处理中（当前：${stateLabel(task.state)}），没有重复创建/提交，避免重复扣费。请用 media_task(action=status, task_id=\"${task.id}\") 查看进度，不要重复调用生成工具。"
        awaiting ->
            "已创建${kindLabel}任务草稿 ${task.id}，状态：待确认。本次调用还没有提交给供应商，也没有扣费；只有用户在「媒体创作 → 图像创作工坊 → 待确认」核对供应商、模型、数量与预估费用并点「确认生成」后，任务才会入队执行。"
        else ->
            "已创建${kindLabel}任务 ${task.id}，当前状态：${stateLabel(task.state)}。"
    }
    return buildJsonObject {
        put("ok", true)
        put("action", "draft_created")
        put("task_id", task.id)
        put("kind", task.kind.name.lowercase())
        put("state", task.state.name)
        put("state_label", stateLabel(task.state))
        put("deduplicated", result.deduplicated)
        put("provider", task.providerName)
        put("model", task.modelName)
        put("count_requested", task.count)
        if (task.durationSeconds != null) put("duration_seconds", task.durationSeconds)
        put("estimate", task.estimate.display())
        put("estimate_amount", task.estimate.amount)
        put("estimate_unknown", !task.estimate.isKnown)
        if (task.assets.isNotEmpty()) {
            put("assets", buildJsonArray {
                task.assets.forEach { asset ->
                    add(buildJsonObject {
                        put("role", asset.role.name)
                        put("slot", slotOfAssetPath(asset.path))
                    })
                }
            })
        }
        assistantName?.takeIf { it.isNotBlank() }?.let { put("origin_assistant", it) }
        put("message", message)
        put("next_step", if (awaiting) PENDING_NEXT_STEP else "请用 media_task(action=status, task_id=\"${task.id}\") 查看进度；不要重复提交同一请求。")
        if (!task.estimate.isKnown) {
            put("cost_warning", "预估费用未知：不要向用户显示为 0 或「免费」；请说「预估费用未知，以供应商实际扣费为准」，最终以供应商账单为准。")
        }
    }.toString()
}

private fun slotOfAssetPath(path: String): String {
    val normalized = path.replace('\\', '/')
    val prefix = ReferenceSlotStore.ROOT_DIR + "/"
    val rest = if (normalized.startsWith(prefix)) normalized.removePrefix(prefix) else normalized
    return rest.substringBeforeLast('/', missingDelimiterValue = rest)
}

// ---------------------------------------------------------------------------
// execute：set_reference_image
// ---------------------------------------------------------------------------

private suspend fun executeSetReferenceImage(
    context: Context,
    workshop: MediaWorkshop,
    args: JsonElement,
): List<UIMessagePart> {
    val obj = args as? JsonObject ?: JsonObject(emptyMap())
    val action = (obj.str("action") ?: "set").lowercase()
    return when (action) {
        "list" -> listSlotsText(workshop)
        "clear" -> {
            val name = obj.str("slot") ?: obj.str("name") ?: obj.str("target")
            if (name != null) {
                workshop.slotStore.validateSlotName(name)?.let { msg ->
                    return text(errorJson("slot_name_invalid", msg))
                }
                val cleared = try {
                    workshop.clearSlot(name)
                } catch (e: Exception) {
                    return text(errorJson("clear_failed", "清空参考图槽位「$name」失败：${e.message ?: e.javaClass.simpleName}。"))
                }
                text(
                    buildJsonObject {
                        put("ok", true)
                        put("action", "clear")
                        put("slot", name)
                        put("cleared", cleared)
                        put("message", if (cleared > 0) "已清空参考图槽位「$name」（删除 $cleared 张参考图）。" else "参考图槽位「$name」不存在或本来就是空的。")
                    }.toString(),
                )
            } else {
                val cleared = try {
                    workshop.clearAllSlots()
                } catch (e: Exception) {
                    return text(errorJson("clear_failed", "清空全部参考图槽位失败：${e.message ?: e.javaClass.simpleName}。"))
                }
                text(
                    buildJsonObject {
                        put("ok", true)
                        put("action", "clear_all")
                        put("cleared", cleared)
                        put("message", "已清空全部参考图槽位（删除 $cleared 张参考图）。")
                    }.toString(),
                )
            }
        }
        "set", "add", "replace" -> {
            val slot = obj.str("slot") ?: obj.str("name") ?: obj.str("target")
            if (slot == null) {
                return text(errorJson("slot_required", "缺少 slot（槽位名）。例如：set_reference_image(action=\"set\", slot=\"人物三视图\", images=[\"data:image/png;base64,...\"])。可用 action=\"list\" 查看已有槽位。"))
            }
            workshop.slotStore.validateSlotName(slot)?.let { msg ->
                return text(errorJson("slot_name_invalid", "$msg。槽位名不能包含 / \\ .. 等路径符号；请换一个名字。"))
            }
            val append = action == "add" || obj.bool("append") == true
            val fromTask = obj.str("from_task") ?: obj.str("task_id") ?: obj.str("task")
            val slots = if (fromTask != null) {
                val imported = workshop.importSlotFromTask(fromTask, slot, append)
                imported.getOrElse { e ->
                    return text(errorJson("from_task_failed", "无法从任务「${abbreviate(fromTask, 40)}」导入参考图：${e.message ?: "该任务没有可用的图片产出"}。请确认任务编号属于一个已完成的图像任务（建议用 action=\"list\" 查看槽位）；本次没有修改槽位「$slot」。"))
                }
            } else {
                val raws = parseStringList(obj["images"] ?: obj["image"] ?: obj["image_base64"] ?: obj["paths"])
                if (raws.isEmpty()) {
                    return text(
                        errorJson(
                            "images_required",
                            "没有收到图片。请在 images 里传 data:image/png;base64,...（或裸 base64、应用私有目录相对路径），或者用 from_task + task_id 复用已有图像任务的产出；如果用户是把图片作为附件发来的，请确认消息里能读到 data:image base64 数据，或请用户在「图像创作工坊 → 参考图槽位」手动设置。",
                        ),
                    )
                }
                val picked = ArrayList<PickedImage>(raws.size)
                for (raw in raws) {
                    val decoded = decodeSlotImage(workshop, raw)
                    if (decoded is SlotImageResult.Err) {
                        return text(errorJson(decoded.code, "第 ${picked.size + 1} 张图片无效：${decoded.message}（本次没有修改槽位「$slot」）"))
                    }
                    picked.add((decoded as SlotImageResult.Ok).picked)
                }
                try {
                    workshop.setSlot(slot, picked, append)
                } catch (e: IllegalArgumentException) {
                    return text(errorJson("slot_rejected", "槽位「$slot」未能保存：${e.message ?: "参数不合法"}。参考图单槽位最多 ${ReferenceSlotStore.MAX_FILES_PER_SLOT} 张、单张 ≤ ${ReferenceSlotStore.MAX_FILE_BYTES / 1024 / 1024}MB、最多 ${ReferenceSlotStore.MAX_SLOTS} 个槽位；可先 action=\"clear\" 清空旧图或换一个槽位名。"))
                } catch (e: Exception) {
                    return text(errorJson("slot_save_failed", "保存参考图槽位「$slot」失败：${e.message ?: e.javaClass.simpleName}。本次未确认写入成功。"))
                }
            }
            val countText = if (append) "（追加）" else "（替换）"
            text(
                buildJsonObject {
                    put("ok", true)
                    put("action", if (append) "add" else "set")
                    put("slot", slots.name)
                    put("count", slots.files.size)
                    put("images", buildJsonArray { slots.files.forEach { add(JsonPrimitive(it)) } })
                    put("total_bytes", slots.totalBytes)
                    put("message", "参考图槽位「${slots.name}」已保存 $countText，共 ${slots.files.size} 张。接下来在 generate_image 的 references 里填「${slots.name}」（改图请用 mode=edit + references）或 generate_video 的 references / first_frame / last_frame 里填它。")
                    put("next_step", "如需改图请调用 generate_image(mode=\"edit\", references=[\"${slots.name}\"], prompt=\"...\")；普通参考图用 mode=\"auto\" 或省略 mode。")
                    put("note", SLOT_NOTE)
                }.toString(),
            )
        }
        else -> text(errorJson("unknown_action", "未知的 action「${abbreviate(action, 30)}」。可用：set（默认，替换槽位）、add（追加）、list、clear。"))
    }
}

private suspend fun listSlotsText(workshop: MediaWorkshop): List<UIMessagePart> {
    val slots = try {
        workshop.listSlots()
    } catch (e: Exception) {
        return text(errorJson("list_failed", "读取参考图槽位失败：${e.message ?: e.javaClass.simpleName}。"))
    }
    return text(
        buildJsonObject {
            put("ok", true)
            put("action", "list")
            put("count", slots.size)
            put("slots", buildJsonArray { slots.forEach { add(slotJson(it)) } })
            put(
                "message",
                if (slots.isEmpty()) "当前没有参考图槽位。可用 set_reference_image(action=\"set\", slot=\"槽位名\", images=[\"data:image/png;base64,...\"]) 新建。"
                else "共 ${slots.size} 个参考图槽位；在 generate_image / generate_video 的 references（视频首尾帧用 first_frame / last_frame）里填槽位名即可使用。",
            )
            put("note", SLOT_NOTE)
        }.toString(),
    )
}

private fun slotJson(slot: ReferenceSlot): JsonObject = buildJsonObject {
    put("slot", slot.name)
    put("count", slot.files.size)
    put("files", buildJsonArray { slot.files.forEach { add(JsonPrimitive(it)) } })
    put("total_bytes", slot.totalBytes)
    put("updated_at_ms", slot.updatedAt)
}

private sealed interface SlotImageResult {
    data class Ok(val picked: PickedImage) : SlotImageResult
    data class Err(val code: String, val message: String) : SlotImageResult
}

private fun decodeSlotImage(workshop: MediaWorkshop, raw: String): SlotImageResult {
    val value = raw.trim()
    if (value.isEmpty()) return SlotImageResult.Err("invalid_image", "图片内容为空。")
    val bytes: ByteArray = when {
        value.startsWith("data:", ignoreCase = true) -> {
            val comma = value.indexOf(',')
            val meta = if (comma > 0) value.substring(0, comma).lowercase() else ""
            if (comma <= 0 || !meta.startsWith("data:image/") || !meta.contains(";base64")) {
                return SlotImageResult.Err("invalid_image", "data URL 只支持 data:image/<png|jpeg|webp|gif>;base64,<数据> 形式。")
            }
            try {
                Base64.decode(value.substring(comma + 1), Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                return SlotImageResult.Err("invalid_image", "图片 base64 解码失败（${e.message ?: "格式错误"}）。")
            }
        }
        value.startsWith("base64:", ignoreCase = true) -> {
            try {
                Base64.decode(value.substring(7).trim(), Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                return SlotImageResult.Err("invalid_image", "图片 base64 解码失败（${e.message ?: "格式错误"}）。")
            }
        }
        looksLikeBase64(value) -> {
            try {
                Base64.decode(value, Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                return SlotImageResult.Err("invalid_image", "图片 base64 解码失败（${e.message ?: "格式错误"}）。")
            }
        }
        else -> {
            if (isUnsafePath(value)) {
                return SlotImageResult.Err(
                    "path_outside_app_dir",
                    "参考图只能来自应用私有目录内的相对路径（如 reference_images/<槽位名>/<文件>）、data:image base64 或 from_task；拒绝绝对路径或越界路径：${abbreviate(value, 60)}。请改用 data URL 传入图片。",
                )
            }
            val file = try {
                workshop.slotStore.resolvePrivateFile(value)
            } catch (e: IllegalArgumentException) {
                return SlotImageResult.Err("path_outside_app_dir", "拒绝越界路径：${e.message ?: abbreviate(value, 60)}。只允许应用私有目录内的相对路径。")
            }
            if (!file.isFile) {
                return SlotImageResult.Err("file_not_found", "找不到应用私有目录内的文件：${abbreviate(value, 60)}。请先用 data URL 上传图片，或使用 from_task。")
            }
            if (file.length() <= 0L || file.length() > ReferenceSlotStore.MAX_FILE_BYTES) {
                return SlotImageResult.Err("image_too_large", "图片大小超出限制（需大于 0 字节且不超过 ${ReferenceSlotStore.MAX_FILE_BYTES / 1024 / 1024}MB）：${abbreviate(value, 60)}。")
            }
            try {
                file.readBytes()
            } catch (e: Exception) {
                return SlotImageResult.Err("file_read_failed", "读取文件失败：${e.message ?: abbreviate(value, 60)}")
            }
        }
    }
    if (bytes.isEmpty()) return SlotImageResult.Err("invalid_image", "图片内容为空。")
    if (bytes.size > ReferenceSlotStore.MAX_FILE_BYTES) {
        return SlotImageResult.Err("image_too_large", "图片超过 ${ReferenceSlotStore.MAX_FILE_BYTES / 1024 / 1024}MB 上限（${bytes.size / 1024 / 1024}MB）。请压缩后再试。")
    }
    val extension = ReferenceSlotStore.detectImageExtension(bytes)
        ?: return SlotImageResult.Err("invalid_image", "图片字节无法识别：仅支持 PNG / JPEG / WebP / GIF。")
    return SlotImageResult.Ok(PickedImage(bytes = bytes, extension = extension))
}

private fun looksLikeBase64(value: String): Boolean {
    val compact = value.filterNot { it.isWhitespace() }
    return compact.length >= 64 && compact.length % 4 == 0 && BASE64_CHARS.matches(compact)
}

private fun isUnsafePath(value: String): Boolean {
    val lower = value.lowercase()
    return value.startsWith("/") ||
        value.startsWith("\\") ||
        DRIVE_PATH.matches(value) ||
        lower.startsWith("file:") ||
        lower.startsWith("content:") ||
        lower.startsWith("http:") ||
        lower.startsWith("https:") ||
        value.contains("..") ||
        value.contains('\\') ||
        value.contains('\u0000')
}

// ---------------------------------------------------------------------------
// execute：media_task
// ---------------------------------------------------------------------------

private suspend fun executeMediaTask(
    context: Context,
    workshop: MediaWorkshop,
    args: JsonElement,
): List<UIMessagePart> {
    val obj = args as? JsonObject ?: JsonObject(emptyMap())
    val action = (obj.str("action") ?: "status").lowercase()
    val taskId = obj.str("task_id") ?: obj.str("id") ?: obj.str("task")
    return when (action) {
        "status", "progress", "get" -> {
            if (taskId == null) {
                return text(errorJson("task_id_required", "缺少 task_id。可用 media_task(action=\"list\") 查看最近任务，或从 generate_image / generate_video 的返回里拿任务编号。"))
            }
            val task = workshop.task(taskId)
                ?: return text(errorJson("task_not_found", "找不到任务「${abbreviate(taskId, 40)}」。可用 media_task(action=\"list\") 查看最近任务编号；任务可能已被移除。"))
            text(taskSummary(task).toString())
        }
        "list" -> {
            val limitRaw = obj.num("limit")
            val limit = (limitRaw?.toInt() ?: 8).coerceIn(1, 30)
            val filterRaw = obj.str("state")
            val filter: WorkshopTaskState? = if (filterRaw == null) {
                null
            } else {
                WorkshopTaskState.entries.firstOrNull { it.name.equals(filterRaw, ignoreCase = true) || stateLabel(it) == filterRaw }
                    ?: return text(errorJson("invalid_state", "未知的状态筛选「${abbreviate(filterRaw, 30)}」。可用值：${WorkshopTaskState.entries.joinToString(" / ") { it.name }}。"))
            }
            val all = workshop.ledger.tasks.value
            val filtered = all.filter { filter == null || it.state == filter }
            val items = filtered.sortedByDescending { it.createdAt }.take(limit)
            text(
                buildJsonObject {
                    put("ok", true)
                    put("action", "list")
                    put("total", all.size)
                    put("matched", filtered.size)
                    put("returned", items.size)
                    put("tasks", buildJsonArray { items.forEach { add(taskSummary(it)) } })
                }.toString(),
            )
        }
        "cancel" -> {
            if (taskId == null) {
                return text(errorJson("task_id_required", "缺少 task_id。可用 media_task(action=\"list\") 查看最近任务编号。"))
            }
            val before = workshop.task(taskId)
                ?: return text(errorJson("task_not_found", "找不到任务「${abbreviate(taskId, 40)}」。"))
            if (!before.state.canCancel) {
                return text(
                    errorJson(
                        "not_cancellable",
                        "任务 $taskId 当前为「${stateLabel(before.state)}」，不能取消（只有未完成的任务可以取消）。" +
                            if (before.state.isTerminal) "可用 media_task(action=\"status\") 查看结果；失败且可重试时可用 action=\"retry\"。" else "",
                    ),
                )
            }
            val ok = try {
                workshop.cancel(taskId)
            } catch (e: Exception) {
                return text(errorJson("cancel_failed", "取消任务 $taskId 失败：${e.message ?: e.javaClass.simpleName}。请稍后重试或让用户在工坊里取消。"))
            }
            val after = workshop.task(taskId) ?: before
            if (!ok) {
                return text(errorJson("cancel_failed", "任务 $taskId 未能取消（状态可能已变化，当前：${stateLabel(after.state)}）。请用 action=\"status\" 查看最新状态。"))
            }
            text(
                buildJsonObject {
                    put("ok", true)
                    put("action", "cancel")
                    put("task_id", taskId)
                    put("state", after.state.name)
                    put("state_label", stateLabel(after.state))
                    put("message", "已取消任务 $taskId。")
                    after.note?.let { put("note", it) }
                    if (before.state == WorkshopTaskState.RUNNING || before.state == WorkshopTaskState.SUBMITTING || before.state == WorkshopTaskState.DOWNLOADING) {
                        put("warning", "任务在取消前可能已被供应商受理：若已开始生成，供应商仍可能计费；应用只会停止继续等待/下载。")
                    }
                    put("next_step", "告诉用户任务已取消；如仍想要结果，需要重新申请并在工坊里确认（可能再次扣费）。")
                }.toString(),
            )
        }
        "retry" -> {
            if (taskId == null) {
                return text(errorJson("task_id_required", "缺少 task_id。可用 media_task(action=\"list\", state=\"FAILED\") 查看失败任务编号。"))
            }
            val before = workshop.task(taskId)
                ?: return text(errorJson("task_not_found", "找不到任务「${abbreviate(taskId, 40)}」。"))
            when (val result = try {
                workshop.retry(taskId)
            } catch (e: Exception) {
                return text(errorJson("retry_failed", "重试任务 $taskId 失败：${e.message ?: e.javaClass.simpleName}。请稍后重试或让用户在工坊里操作。"))
            }) {
                is WorkshopRetryResult.Rejected -> text(errorJson("retry_rejected", result.message))
                is WorkshopRetryResult.Resumed -> {
                    val task = result.task
                    text(
                        buildJsonObject {
                            put("ok", true)
                            put("action", "retry")
                            put("mode", "resumed")
                            put("task_id", task.id)
                            put("state", task.state.name)
                            put("state_label", stateLabel(task.state))
                            put("message", if (!task.remoteTaskId.isNullOrBlank()) "已重试任务 ${task.id}：供应商已受理（任务号 ${task.remoteTaskId}），本次只继续查询原任务，不会重复提交或重复扣费。" else "已重试任务 ${task.id}：产物已在供应商侧生成，本次只重新下载，不会重复提交或重复扣费。")
                            put("next_step", "任务已回到队列，请稍后用 media_task(action=\"status\", task_id=\"${task.id}\") 查看进度；不要重新调用生成工具。")
                        }.toString(),
                    )
                }
                is WorkshopRetryResult.NeedsConfirmation -> {
                    val task = result.task
                    text(
                        buildJsonObject {
                            put("ok", true)
                            put("action", "retry")
                            put("mode", "needs_confirmation")
                            put("task_id", task.id)
                            put("state", task.state.name)
                            put("state_label", stateLabel(task.state))
                            put("estimate", task.estimate.display())
                            put("estimate_amount", task.estimate.amount)
                            put("estimate_unknown", !task.estimate.isKnown)
                            put("message", "失败发生在提交给供应商之前（或被供应商拒绝），任务 ${task.id} 已退回「待确认」，还没有重新提交，也没有扣费；重新提交可能再次扣费，需要用户确认。")
                            put("next_step", PENDING_NEXT_STEP)
                            if (!task.estimate.isKnown) put("cost_warning", "预估费用未知：不要向用户显示为 0 或「免费」；请说「预估费用未知，以供应商实际扣费为准」。")
                        }.toString(),
                    )
                }
            }
        }
        "remove" -> {
            if (taskId == null) {
                return text(errorJson("task_id_required", "缺少 task_id。可用 media_task(action=\"list\") 查看最近任务编号。"))
            }
            val before = workshop.task(taskId)
                ?: return text(errorJson("task_not_found", "找不到任务「${abbreviate(taskId, 40)}」。"))
            if (before.state.isActive) {
                return text(errorJson("not_removable", "任务 $taskId 当前为「${stateLabel(before.state)}」，仍在处理中，不能移除。可先用 action=\"cancel\" 取消，或等它结束。"))
            }
            val removed = try {
                workshop.remove(taskId)
            } catch (e: Exception) {
                return text(errorJson("remove_failed", "移除任务 $taskId 失败：${e.message ?: e.javaClass.simpleName}。"))
            }
            if (removed) {
                text(buildJsonObject { put("ok", true); put("action", "remove"); put("task_id", taskId); put("message", "已移除任务 $taskId 的记录（已落盘的图片/视频文件和参考图槽位不受影响）。") }.toString())
            } else {
                text(errorJson("remove_failed", "任务 $taskId 当前无法移除（可能状态刚变化）；请先用 action=\"status\" 查看。"))
            }
        }
        else -> text(errorJson("unknown_action", "未知的 action「${abbreviate(action, 30)}」。可用：status（默认）/ list / cancel / retry / remove。"))
    }
}

private fun taskSummary(task: WorkshopTask): JsonObject = buildJsonObject {
    put("ok", true)
    put("task_id", task.id)
    put("kind", task.kind.name.lowercase())
    put("state", task.state.name)
    put("state_label", stateLabel(task.state))
    put("progress", task.progress)
    put("provider", task.providerName)
    put("model", task.modelName)
    put("prompt", task.prompt)
    put("count_requested", task.count)
    put("outputs_count", task.outputs.size)
    task.resolution?.let { put("resolution", it) }
    task.aspectRatio?.let { put("aspect_ratio", it) }
    task.durationSeconds?.let { put("duration_seconds", it) }
    put("estimate", task.estimate.display())
    put("estimate_amount", task.estimate.amount)
    put("estimate_unknown", !task.estimate.isKnown)
    put("delivered", task.delivered)
    put("origin", task.origin)
    put("created_at_ms", task.createdAt)
    put("updated_at_ms", task.updatedAt)
    task.remoteTaskId?.let { put("remote_task_id", it) }
    task.attempts.takeIf { it > 0 }?.let { put("attempts", it) }
    task.errorCode?.let { put("error_code", it) }
    task.error?.let { put("error", it) }
    task.note?.let { put("note", it) }
    put("retryable", task.canRetry)
    task.remoteTaskId?.takeIf { it.isNotBlank() }?.let { put("retry_mode", "continue_query") }
    if (task.remoteOutputs.isNotEmpty() && task.remoteTaskId.isNullOrBlank()) put("retry_mode", "resume_download")
    put("can_cancel", task.state.canCancel)
    if (task.assets.isNotEmpty()) {
        put("assets", buildJsonArray {
            task.assets.forEach { asset ->
                add(buildJsonObject {
                    put("role", asset.role.name)
                    put("slot", slotOfAssetPath(asset.path))
                })
            }
        })
    }
    if (task.outputs.isNotEmpty()) {
        put("outputs", buildJsonArray {
            task.outputs.forEach { output ->
                add(buildJsonObject {
                    put("path", output.path)
                    put("mime_type", output.mimeType)
                    put("is_video", output.isVideo)
                    output.posterPath?.let { put("poster_path", it) }
                    output.durationSeconds?.let { put("duration_seconds", it) }
                })
            }
        })
    }
    when (task.state) {
        WorkshopTaskState.AWAITING_CONFIRMATION -> {
            put("next_step", PENDING_NEXT_STEP)
            if (!task.estimate.isKnown) put("cost_warning", "预估费用未知：不要向用户显示为 0 或「免费」；请说「预估费用未知，以供应商实际扣费为准」。")
        }
        WorkshopTaskState.FAILED -> {
            put(
                "next_step",
                if (task.canRetry) "向用户说明失败原因（error / error_code）。可显式调用 media_task(action=\"retry\", task_id=\"${task.id}\") 重试：若供应商已受理则只续查/续下载，不会重复扣费；若需要重新提交，会退回「待确认」并要求用户再次确认。不要自动重复提交。"
                else "向用户说明失败原因（error / error_code）；该失败不支持重试，可取消后重新创建（重新提交可能再次扣费，需要用户确认）。",
            )
        }
        WorkshopTaskState.SUCCEEDED -> {
            put(
                "next_step",
                if (task.origin == "ai" && task.originConversationId != null && !task.delivered) "产物已全部落盘，回传正在/即将完成（delivered=false）；请告诉用户可在「图像创作工坊」查看原图，不要声称文件丢失。"
                else "产物已全部落盘；AI 发起的任务已回传到原会话（若 delivered=false 且原会话仍在，会自动重试回传）。用户可在「图像创作工坊」查看/保存/发送到会话。",
            )
        }
        WorkshopTaskState.CANCELLED -> put("next_step", "任务已取消；如果仍想要结果，需要重新申请并在工坊里确认（可能再次扣费）。")
        else -> put("next_step", "任务仍在队列中/生成中，请稍后用 action=\"status\" 查看；不要重复调用生成工具。")
    }
}

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------

private fun text(value: String): List<UIMessagePart> = listOf(UIMessagePart.Text(value))

private fun errorJson(code: String, message: String, note: String = "本次没有创建任务，也没有扣费。"): String =
    buildJsonObject {
        put("ok", false)
        put("code", code)
        put("message", message)
        if (note.isNotBlank()) put("note", note)
    }.toString()

private fun JsonObject.str(key: String): String? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    return primitive.content.trim().takeIf { it.isNotEmpty() }
}

private fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim()?.toDoubleOrNull()

private fun JsonObject.long(key: String): Long? = num(key)?.toLong()

private fun JsonObject.bool(key: String): Boolean? = when (val raw = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim()?.lowercase()) {
    "true", "1", "yes" -> true
    "false", "0", "no" -> false
    else -> null
}

private fun parseStringList(element: JsonElement?): List<String> = when (element) {
    null, is JsonNull -> emptyList()
    is JsonArray -> element.mapNotNull { item ->
        (item as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim()?.takeIf { it.isNotEmpty() }
    }
    is JsonPrimitive -> element.content.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() }
    else -> emptyList()
}

private fun abbreviate(value: String, max: Int = 80): String {
    val oneLine = value.replace('\n', ' ').replace('\r', ' ').trim()
    return if (oneLine.length <= max) oneLine else oneLine.take(max) + "…"
}
