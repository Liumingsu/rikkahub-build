package me.rerere.rikkahub.plugin

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** plugin.json 的结构。 */
@Serializable
data class PluginManifest(
    val id: String,
    val name: String = "",
    val version: String = "1.0",
    val description: String = "",
    val author: String = "",
    val entry: String = "main.js",
    val tools: List<PluginToolSpec> = emptyList(),
)

/** 插件声明的一个工具。parameters 直接就是 JSON Schema 的 properties。 */
@Serializable
data class PluginToolSpec(
    val name: String,
    val description: String = "",
    val parameters: JsonObject? = null,
    val required: List<String> = emptyList(),
)

data class InstalledPlugin(
    val manifest: PluginManifest,
    val dir: File,
    val enabled: Boolean,
) {
    val entryFile: File get() = File(dir, manifest.entry)
}

internal val pluginJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}
