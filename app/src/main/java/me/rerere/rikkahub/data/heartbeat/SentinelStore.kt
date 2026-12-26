package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 规则存在一个 JSON 文件里，读写都很直白。
 */
object SentinelStore {
    private const val FILE_NAME = "rules.json"
    private const val MAX_RECORDS = 50

    private fun file(context: Context) =
        File(context.applicationContext.filesDir, "heartbeat/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context): SentinelState {
        val f = file(context)
        if (!f.exists()) return SentinelState()
        return runCatching {
            sentinelJson.decodeFromString<SentinelState>(f.readText())
        }.getOrElse { SentinelState() }
    }

    @Synchronized
    fun save(context: Context, state: SentinelState) {
        runCatching {
            file(context).writeText(sentinelJson.encodeToString(state))
        }
    }

    @Synchronized
    fun update(context: Context, transform: (SentinelState) -> SentinelState) {
        save(context, transform(load(context)))
    }

    fun addRule(context: Context, rule: SentinelRule) {
        update(context) { it.copy(rules = it.rules + rule) }
    }

    fun removeRule(context: Context, id: String) {
        update(context) { s -> s.copy(rules = s.rules.filterNot { it.id == id || it.name == id }) }
    }

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        update(context) { s ->
            s.copy(rules = s.rules.map { if (it.id == id || it.name == id) it.copy(enabled = enabled) else it })
        }
    }

    fun findRule(context: Context, key: String): SentinelRule? =
        load(context).rules.firstOrNull { it.id == key || it.name == key }

    fun replaceRule(context: Context, rule: SentinelRule) {
        update(context) { s ->
            s.copy(rules = s.rules.map { if (it.id == rule.id) rule else it })
        }
    }

    fun markFired(context: Context, rule: SentinelRule, text: String) {
        val now = System.currentTimeMillis()
        val day = dayKey(now)
        update(context) { s ->
            val rules = s.rules.map { r ->
                if (r.id == rule.id) {
                    val counts = r.firedByDay.toMutableMap()
                    counts[day] = (counts[day] ?: 0) + 1
                    // 一次性的规则响过就自动关掉，不在列表里占着
                    r.copy(
                        lastFiredAtMs = now,
                        firedByDay = counts,
                        enabled = if (r.type == SentinelType.ONCE) false else r.enabled,
                    )
                } else r
            }
            val records = (s.recentWakes + WakeRecord(atMs = now, ruleName = rule.name, text = text))
                .takeLast(MAX_RECORDS)
            s.copy(rules = rules, recentWakes = records)
        }
    }

    fun recordSkips(context: Context, entries: List<Pair<String, String>>) {
        if (entries.isEmpty()) return
        val now = System.currentTimeMillis()
        update(context) { s ->
            val records = entries.fold(s.recentSkips) { acc, (name, reason) ->
                (acc + SkipRecord(atMs = now, ruleName = name, reason = reason)).takeLast(30)
            }
            s.copy(recentSkips = records)
        }
    }

    fun recordWake(context: Context, ruleName: String, text: String) {
        val now = System.currentTimeMillis()
        update(context) { s ->
            s.copy(recentWakes = (s.recentWakes + WakeRecord(atMs = now, ruleName = ruleName, text = text)).takeLast(MAX_RECORDS))
        }
    }

    /** 外部事件的口令，第一次取时自动生成。 */
    fun ingressToken(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences("heartbeat_prefs", Context.MODE_PRIVATE)
        val existing = prefs.getString("ingress_token", null)
        if (!existing.isNullOrBlank()) return existing
        val token = java.util.UUID.randomUUID().toString().take(12)
        prefs.edit().putString("ingress_token", token).apply()
        return token
    }

    fun dayKey(ms: Long): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ms))
}
