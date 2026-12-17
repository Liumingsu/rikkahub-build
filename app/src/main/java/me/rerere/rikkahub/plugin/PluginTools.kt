package me.rerere.rikkahub.plugin

import android.content.Context
import kotlinx.serialization.json.buildJsonObject
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart

/**
 * 把已启用的插件里的工具，包装成小机能用的 Tool。
 */
fun buildPluginTools(context: Context): List<Tool> {
    val plugins = PluginStore.list(context).filter { it.enabled }
    return plugins.flatMap { plugin ->
        plugin.manifest.tools.map { spec ->
            Tool(
                name = "plugin_${plugin.manifest.id}_${spec.name}",
                description = spec.description.ifBlank { spec.name },
                parameters = {
                    InputSchema.Obj(
                        properties = spec.parameters ?: buildJsonObject { },
                        required = spec.required,
                    )
                },
                execute = { args ->
                    val out = PluginEngine.call(plugin, spec.name, args)
                    listOf(UIMessagePart.Text(out))
                },
            )
        }
    }
}
