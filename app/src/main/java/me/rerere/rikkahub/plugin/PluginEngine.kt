package me.rerere.rikkahub.plugin

import android.util.Log
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.quickJs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration.Companion.milliseconds

/**
 * 用 QuickJS 跑插件里的 JS。
 *
 * 每次调用新建一个运行时，跑完就关——慢一点，但插件之间不会互相污染。
 */
object PluginEngine {
    private const val TAG = "PluginEngine"
    private const val TIMEOUT_MS = 15_000L

    suspend fun call(plugin: InstalledPlugin, tool: String, args: JsonElement): String =
        withContext(Dispatchers.Default) {
            val code = runCatching { plugin.entryFile.readText() }
                .getOrElse { return@withContext "插件文件读不到：${plugin.manifest.entry}" }

            val safeTool = tool.replace("'", "")
            val argsJson = args.toString()
            val result = withTimeoutOrNull(TIMEOUT_MS.milliseconds) {
                try {
                    quickJs {
                        evaluationTimeoutMillis = TIMEOUT_MS
                        function("__log") { args -> Log.d(TAG, args.firstOrNull().toString()); Unit }
                        evaluate<String?>(
                            """
                            (function () {
                              globalThis.exports = {};
                              try { $code } catch (e) { return '[插件加载失败] ' + e; }
                              var ex = globalThis.exports; if (!ex || !ex.tools || typeof ex.tools['$safeTool'] !== 'function') {
                                return '[插件没有这个工具: $safeTool]';
                              }
                              try {
                                var r = ex.tools['$safeTool'](JSON.parse(${jsString(argsJson)}));
                                if (r === undefined || r === null) return '';
                                return (typeof r === 'string') ? r : JSON.stringify(r);
                              } catch (e) {
                                return '[插件运行出错] ' + e;
                              }
                            })()
                            """.trimIndent(),
                        )
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "调用插件失败: $tool", t)
                    "插件运行出错：${t.message ?: t.javaClass.simpleName}"
                }
            }
            result ?: "插件执行超时（${TIMEOUT_MS / 1000} 秒）"
        }

    /** 把一段文本转成安全的 JS 字符串字面量。 */
    private fun jsString(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
            }
        }
        sb.append("\"")
        return sb.toString()
    }
}
