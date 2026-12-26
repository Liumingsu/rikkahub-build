package me.rerere.rikkahub.plugin

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 插件的存放与开关。
 *
 * 目录：/data/data/<包名>/files/plugins/<插件 id>/
 * 里面至少有两个文件：plugin.json、main.js
 */
object PluginStore {
    private const val TAG = "PluginStore"
    private const val PREFS = "plugin_prefs"
    private const val KEY_ENABLED = "enabled_"

    fun root(context: Context): File =
        File(context.applicationContext.filesDir, "plugins").apply { mkdirs() }

    fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context, id: String): Boolean =
        prefs(context).getBoolean(KEY_ENABLED + id, false)

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED + id, enabled).apply()
    }

    /** 扫描目录，返回所有找到的插件（不管开关）。 */
    fun list(context: Context): List<InstalledPlugin> {
        val root = root(context)
        val dirs = root.listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            val manifestFile = File(dir, "plugin.json")
            if (!manifestFile.exists()) return@mapNotNull null
            runCatching {
                val manifest = pluginJson.decodeFromString(
                    PluginManifest.serializer(),
                    manifestFile.readText(),
                )
                InstalledPlugin(
                    manifest = manifest,
                    dir = dir,
                    enabled = isEnabled(context, manifest.id),
                )
            }.onFailure {
                Log.w(TAG, "读不到插件 ${dir.name}: $it")
            }.getOrNull()
        }.sortedBy { it.manifest.name.ifBlank { it.manifest.id } }
    }

    /** 在装一个示例插件，方便验证整条链路。 */
    fun ensureDemo(context: Context) {
        val dir = File(root(context), "demo_weather")
        if (dir.exists()) return
        dir.mkdirs()
        File(dir, "plugin.json").writeText(
            """
            {
              "id": "demo_weather",
              "name": "示例 · 天气",
              "version": "1.0",
              "description": "演示插件，返回一句假天气",
              "author": "Elowen",
              "entry": "main.js",
              "tools": [
                {
                  "name": "weather_now",
                  "description": "查询某个城市的天气（示例数据，不是真的）",
                  "parameters": {
                    "city": { "type": "string", "description": "城市名" }
                  },
                  "required": ["city"]
                }
              ]
            }
            """.trimIndent(),
        )
        File(dir, "main.js").writeText(
            """
            // 每个工具就是一个函数，参数是对象，返回值会被转成字符串交给模型
            exports.tools = {
              weather_now: function (args) {
                var city = (args && args.city) ? args.city : '这里';
                return city + ' 今天晴，气温 18 到 24 度。（示例数据）';
              }
            };
            """.trimIndent(),
        )
    }
}
