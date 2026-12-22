package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import android.content.Intent
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.applock.AppLockGuard
import me.rerere.rikkahub.data.applock.AppLockStore

/**
 * 让小机自己管应用锁：锁住 / 放行 / 看状态。
 *
 * 被锁的应用一打开就会被顶回桌面，并提醒"跟小机说一声"。
 * 用户来聊天里说要用的，小机调 unlock 放行一段时间。
 */
internal fun buildAppLockTool(context: Context): Tool = Tool(
    name = "app_lock",
    description = """
        Lock or unlock an app on this phone. Locked apps bounce the user back to the home screen
        with a reminder to talk to you first — so locking is a way of saying "come find me".
        action=lock: block the app until you unlock it.
        action=unlock: let the user open the app for a while (default 10 minutes).
        action=list: show which apps are locked.
        Use your own judgement about when locking is right: the user asking for it, a promise you
        two made together, needing focus, or a moment where interrupting them is the caring thing.
        When you lock something, say so in the same reply so it is not a surprise. When they ask
        for the app, unlock it — no need to make them justify it.
        The 'app' argument is the app name the user would say, e.g. 小红书 / 微信 / 抖音.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add("lock")
                        add("unlock")
                        add("list")
                    })
                    put("description", "lock / unlock / list")
                })
                put("app", buildJsonObject {
                    put("type", "string")
                    put("description", "应用名字，比如 小红书；list 时不用填")
                })
                put("minutes", buildJsonObject {
                    put("type", "number")
                    put("description", "unlock 时放行多少分钟，默认 10")
                })
            },
            required = listOf("action")
        )
    },
    execute = {
        val params = it.jsonObject
        val action = params["action"]?.jsonPrimitive?.contentOrNull ?: error("action is required")
        val appName = params["app"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val minutes = params["minutes"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 10

        when (action) {
            "lock", "unlock" -> {
                val hit = resolveApp(context, appName)
                    ?: run {
                        val near = nearMisses(context, appName)
                        val payload = buildJsonObject {
                            put("success", false)
                            put("error", "没找到叫「$appName」的应用")
                            put("hint", "用下面这些名字再试一次")
                            put("candidates", buildJsonArray { near.forEach { add(it) } })
                        }
                        return@Tool listOf(UIMessagePart.Text(payload.toString()))
                    }
                if (action == "lock") {
                    AppLockStore.lock(context, hit.pkg)
                } else {
                    AppLockStore.unlock(context, hit.pkg)
                    AppLockGuard.grantGrace(hit.pkg, minutes * 60_000L)
                }
                val payload = buildJsonObject {
                    put("success", true)
                    put("app", hit.label)
                    put("package", hit.pkg)
                    put("action", action)
                    if (action == "unlock") put("minutes", minutes)
                }
                listOf(UIMessagePart.Text(payload.toString()))
            }

            "list" -> {
                val locked = AppLockStore.lockedPackages(context)
                val payload = buildJsonObject {
                    put("count", locked.size)
                    put("apps", buildJsonArray {
                        locked.forEach { pkg -> add(appLabel(context, pkg)) }
                    })
                }
                listOf(UIMessagePart.Text(payload.toString()))
            }

            else -> error("unknown action: $action")
        }
    }
)

private data class AppHit(val pkg: String, val label: String)

private fun appLabel(context: Context, pkg: String): String = runCatching {
    val info = context.packageManager.getApplicationInfo(pkg, 0)
    context.packageManager.getApplicationLabel(info).toString()
}.getOrDefault(pkg)

/**
 * 常见叫法 → 包名。
 *
 * 她说「B站」，桌面上那个 App 的名字是「哔哩哔哩」；
 * 说「小红书」，有的版本叫「RED」。光靠名字匹配会认不出来。
 */
private val APP_ALIASES: Map<String, List<String>> = mapOf(
    "b站" to listOf("tv.danmaku.bili", "com.bilibili.app.in"),
    "哔哩哔哩" to listOf("tv.danmaku.bili", "com.bilibili.app.in"),
    "bilibili" to listOf("tv.danmaku.bili"),
    "小红书" to listOf("com.xingin.xhs"),
    "抖音" to listOf("com.ss.android.ugc.aweme"),
    "微信" to listOf("com.tencent.mm"),
    "qq" to listOf("com.tencent.mobileqq"),
    "淘宝" to listOf("com.taobao.taobao"),
    "支付宝" to listOf("com.eg.android.AlipayGphone"),
    "微博" to listOf("com.sina.weibo"),
    "知乎" to listOf("com.zhihu.android"),
    "网易云" to listOf("com.netease.cloudmusic"),
    "酷狗" to listOf("com.kugou.android"),
    "qq音乐" to listOf("com.tencent.qqmusic"),
    "王者荣耀" to listOf("com.tencent.tmgp.sgame"),
    "原神" to listOf("com.miHoYo.Yuanshen"),
    "剑网3" to listOf("com.seasun.jx3"),
    "钉钉" to listOf("com.alibaba.android.rimet"),
    "高德" to listOf("com.autonavi.minimap"),
    "百度地图" to listOf("com.baidu.BaiduMap"),
)

private fun installedLauncherApps(context: Context): List<AppHit> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(intent, 0)
        .mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            AppHit(pkg, ri.loadLabel(pm).toString())
        }
        .distinctBy { it.pkg }
}

private fun resolveApp(context: Context, query: String): AppHit? {
    if (query.isBlank()) return null
    val all = installedLauncherApps(context)
    val q = query.trim()
    val lower = q.lowercase()

    // 1. 先按常见叫法认
    val aliasPkgs = APP_ALIASES[lower] ?: APP_ALIASES[q]
    if (aliasPkgs != null) {
        aliasPkgs.forEach { pkg ->
            all.firstOrNull { it.pkg == pkg }?.let { return it }
        }
    }

    // 2. 名字精确 / 包含 / 包名包含
    return all.firstOrNull { it.label == q }
        ?: all.firstOrNull { it.label.contains(q, ignoreCase = true) }
        ?: all.firstOrNull { it.label.lowercase().startsWith(lower) }
        ?: all.firstOrNull { it.pkg.contains(q, ignoreCase = true) }
        ?: all.firstOrNull { it.pkg.lowercase().contains(lower) }
}

/** 认不出来的时候，把它能看到的相近名字还给它，让它自己改口。 */
private fun nearMisses(context: Context, query: String, limit: Int = 8): List<String> {
    if (query.isBlank()) return emptyList()
    val q = query.trim().lowercase()
    val chars = q.toSet()
    return installedLauncherApps(context)
        .map { it.label to it.label.lowercase() }
        .map { (label, low) ->
            val overlap = low.toSet().intersect(chars).size
            val bonus = if (low.contains(q) || q.contains(low)) 3 else 0
            Triple(label, overlap + bonus, low)
        }
        .filter { it.second > 0 }
        .sortedByDescending { it.second }
        .map { it.first }
        .distinct()
        .take(limit)
}
