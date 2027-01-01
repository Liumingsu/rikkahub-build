package me.rerere.rikkahub.ui.context

import androidx.compose.runtime.compositionLocalOf
import me.rerere.rikkahub.data.datastore.Settings

val LocalSettings = compositionLocalOf<Settings> {
    error("No SettingsStore provided")
}

/**
 * ELO-002 当前页面正在查看的助手 UUID。
 * 默认 Uuid.NIL（不属于任何真实助手），防止未接入身份条的页面误读他人数据。
 */
val LocalAssistantScopeId = compositionLocalOf<kotlin.uuid.Uuid> { kotlin.uuid.Uuid.NIL }
