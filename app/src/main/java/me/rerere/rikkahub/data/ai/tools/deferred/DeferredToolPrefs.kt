package me.rerere.rikkahub.data.ai.tools.deferred

import android.content.Context
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid

/**
 * #068 按助手灰度开关与最近一次规模估算（独立 SharedPreferences，不写 Assistant 持久化模型）。
 *
 * 默认关闭：未写入 `enabled_<assistantId>` 的助手返回 false，工具装配原样放行，无行为损失。
 * 关闭时删除估算快照，避免设置页展示过期数字；索引与工具本身始终来自实时装配结果，不落盘。
 */
internal class DeferredToolPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        DEFERRED_PREFS_NAME,
        Context.MODE_PRIVATE,
    )
    private val json = Json { ignoreUnknownKeys = true }

    fun isDeferredToolsEnabled(assistantId: Uuid): Boolean = prefs.getBoolean(enabledKey(assistantId), false)

    /** 仅本助手键；开启/关闭后清除旧估算，需等下一轮装配重新记录。返回写入是否成功。 */
    fun setDeferredToolsEnabled(assistantId: Uuid, enabled: Boolean): Boolean {
        val editor = prefs.edit()
            .putBoolean(enabledKey(assistantId), enabled)
            .remove(estimateKey(assistantId))
        return editor.commit()
    }

    fun lastEstimate(assistantId: Uuid): DeferredToolEstimate? {
        val raw = prefs.getString(estimateKey(assistantId), null) ?: return null
        return try {
            json.decodeFromString<DeferredToolEstimate>(raw)
        } catch (_: Exception) {
            null
        }
    }

    fun saveLastEstimate(assistantId: Uuid, estimate: DeferredToolEstimate) {
        val raw = try {
            json.encodeToString(estimate)
        } catch (_: Exception) {
            return
        }
        prefs.edit().putString(estimateKey(assistantId), raw).apply()
    }

    fun clearEstimate(assistantId: Uuid) {
        prefs.edit().remove(estimateKey(assistantId)).apply()
    }

    private fun enabledKey(assistantId: Uuid): String = "enabled_${assistantId}"

    private fun estimateKey(assistantId: Uuid): String = "estimate_${assistantId}"
}
