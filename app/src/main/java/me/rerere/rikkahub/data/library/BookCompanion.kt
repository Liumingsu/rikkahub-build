package me.rerere.rikkahub.data.library

import me.rerere.rikkahub.data.datastore.SettingsStore
import org.koin.core.context.GlobalContext

/** 取不到助手名时的兜底称呼（与界面旧文案一致）。 */
const val FALLBACK_COMPANION_NAME = "先生"

/**
 * 伙伴署名：取当前助手名；拿不到或为空时退回「先生」。
 * AI 批注 / 回复 / 发现的署名一律由宿主这里固定给出，不采用模型自己填的名字。
 */
fun companionName(): String {
    val fromSettings = runCatching {
        val store = GlobalContext.get().get<SettingsStore>()
        store.settingsFlow.value.assistants.firstOrNull()?.name
    }.getOrNull()?.trim().orEmpty()
    return fromSettings.ifBlank { FALLBACK_COMPANION_NAME }
}
