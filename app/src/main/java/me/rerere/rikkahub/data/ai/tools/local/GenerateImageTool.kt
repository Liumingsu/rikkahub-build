package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import me.rerere.ai.core.Tool
import me.rerere.rikkahub.data.datastore.SettingsStore

/**
 * 兼容包装（旧签名保留）：`LocalTools` 仍调用 `buildGenerateImageTool(context, settingsStore)`。
 *
 * 实际实现已迁移到「图像创作工坊」工具集，见 [buildMediaWorkshopTools]（MediaWorkshopTools.kt）：
 * - `generate_image` 不再同步生成，而是校验后创建「待确认」草稿；用户确认后才入队，由 WorkManager 单链串行执行；
 * - 支持参考图槽位与改图（`set_reference_image` + `references` / `mode=edit`）；
 * - 新增 `generate_video`（同走任务队列）与 `media_task`（状态/进度/取消/显式重试）；
 * - 付费总开关关闭时不暴露生成工具，执行时也会在提交前拒绝；预估费用未知时显示「未知」，不显示为 0。
 *
 * 新接线请用 `buildMediaWorkshopTools(context, conversationId, assistantName)` 替换旧单工具注册，
 * 这样能按后端能力与付费开关决定暴露哪些工具（见 handoff 的「lead 接线」）。
 */
@Suppress("UNUSED_PARAMETER")
internal fun buildGenerateImageTool(context: Context, settingsStore: SettingsStore): Tool =
    buildGenerateImageWorkshopTool(context.applicationContext, conversationId = null, assistantName = null)
