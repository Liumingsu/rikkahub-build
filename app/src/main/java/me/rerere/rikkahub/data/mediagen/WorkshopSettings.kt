package me.rerere.rikkahub.data.mediagen

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * 工坊自己的持久化设置（SharedPreferences `media_workshop`），不写进共享的 Settings 文件，避免与并行改动冲突。
 *
 * 默认值（重要，验收时按这个核对）：
 * - [paidToolsEnabled] = **false**：付费边界默认关闭，AI 看不到 generate_image / generate_video，也不能让老任务重新提交；
 * - [videoModelKey] = null：AI 生视频模型必须由用户显式挑选；
 * - [priceBook] = 空：所有费用预估默认「未知（以供应商实际扣费为准）」，不显示 0。
 */
data class WorkshopSettingsState(
    val paidToolsEnabled: Boolean = false,
    val videoModelKey: String? = null,
    val priceBook: WorkshopPriceBook = WorkshopPriceBook(),
)

class WorkshopSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()
    private val _state = MutableStateFlow(read())
    val state: StateFlow<WorkshopSettingsState> = _state.asStateFlow()

    fun snapshot(): WorkshopSettingsState = _state.value

    fun setPaidToolsEnabled(enabled: Boolean) {
        synchronized(lock) {
            prefs.edit().putBoolean(KEY_PAID_TOOLS_ENABLED, enabled).apply()
            _state.value = read()
        }
    }

    fun setVideoModelKey(key: String?) {
        synchronized(lock) {
            val normalized = key?.trim()?.takeIf(String::isNotEmpty)
            prefs.edit().apply {
                if (normalized == null) remove(KEY_VIDEO_MODEL_KEY) else putString(KEY_VIDEO_MODEL_KEY, normalized)
            }.apply()
            _state.value = read()
        }
    }

    fun setPriceBook(book: WorkshopPriceBook) {
        synchronized(lock) {
            prefs.edit().putString(KEY_PRICE_BOOK, json.encodeToString(WorkshopPriceBook.serializer(), book)).apply()
            _state.value = read()
        }
    }

    private fun read(): WorkshopSettingsState {
        val paid = prefs.getBoolean(KEY_PAID_TOOLS_ENABLED, false)
        val videoKey = prefs.getString(KEY_VIDEO_MODEL_KEY, null)?.takeIf(String::isNotBlank)
        val book = prefs.getString(KEY_PRICE_BOOK, null)
            ?.let { raw -> runCatching { json.decodeFromString(WorkshopPriceBook.serializer(), raw) }.getOrNull() }
            ?: WorkshopPriceBook()
        return WorkshopSettingsState(paidToolsEnabled = paid, videoModelKey = videoKey, priceBook = book)
    }

    companion object {
        const val PREFS_NAME = "media_workshop"
        const val KEY_PAID_TOOLS_ENABLED = "paid_tools_enabled"
        const val KEY_VIDEO_MODEL_KEY = "video_model_key"
        const val KEY_PRICE_BOOK = "price_book_json"
    }
}
