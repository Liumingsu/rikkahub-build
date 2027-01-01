package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * 哨兵规则与唤醒留痕（按助手 UUID 独立 JSON 与口令）。
 */
object SentinelStore {
    private const val FILE_NAME = "heartbeat/rules.json"
    private const val MAX_RECORDS = 50

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, FILE_NAME)

    @Synchronized
    fun load(context: Context, assistantId: Uuid): SentinelState {
        val f = file(context, assistantId)
        if (!f.exists()) return SentinelState()
        return runCatching {
            sentinelJson.decodeFromString<SentinelState>(f.readText())
        }.getOrElse { SentinelState() }
    }

    @Synchronized
    fun save(context: Context, assistantId: Uuid, state: SentinelState) {
        runCatching {
            file(context, assistantId).writeText(sentinelJson.encodeToString(state))
        }
    }

    @Synchronized
    fun update(context: Context, assistantId: Uuid, transform: (SentinelState) -> SentinelState) {
        save(context, assistantId, transform(load(context, assistantId)))
    }

    fun addRule(context: Context, assistantId: Uuid, rule: SentinelRule) {
        update(context, assistantId) { it.copy(rules = it.rules + rule) }
    }

    fun removeRule(context: Context, assistantId: Uuid, id: String) {
        update(context, assistantId) { s -> s.copy(rules = s.rules.filterNot { it.id == id || it.name == id }) }
    }

    fun setEnabled(context: Context, assistantId: Uuid, id: String, enabled: Boolean) {
        update(context, assistantId) { s ->
            s.copy(rules = s.rules.map { if (it.id == id || it.name == id) it.copy(enabled = enabled) else it })
        }
    }

    fun findRule(context: Context, assistantId: Uuid, key: String): SentinelRule? =
        load(context, assistantId).rules.firstOrNull { it.id == key || it.name == key }

    fun replaceRule(context: Context, assistantId: Uuid, rule: SentinelRule) {
        update(context, assistantId) { s ->
            s.copy(rules = s.rules.map { if (it.id == rule.id) rule else it })
        }
    }

    fun markFired(context: Context, assistantId: Uuid, rule: SentinelRule, text: String) {
        val now = System.currentTimeMillis()
        val day = dayKey(now)
        update(context, assistantId) { s ->
            val rules = s.rules.map { r ->
                if (r.id == rule.id) {
                    val counts = r.firedByDay.toMutableMap()
                    counts[day] = (counts[day] ?: 0) + 1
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

    fun recordSkips(context: Context, assistantId: Uuid, entries: List<Pair<String, String>>) {
        if (entries.isEmpty()) return
        val now = System.currentTimeMillis()
        update(context, assistantId) { s ->
            val records = entries.fold(s.recentSkips) { acc, (name, reason) ->
                (acc + SkipRecord(atMs = now, ruleName = name, reason = reason)).takeLast(30)
            }
            s.copy(recentSkips = records)
        }
    }

    fun recordWake(context: Context, assistantId: Uuid, ruleName: String, text: String) {
        val now = System.currentTimeMillis()
        update(context, assistantId) { s ->
            s.copy(recentWakes = (s.recentWakes + WakeRecord(atMs = now, ruleName = ruleName, text = text)).takeLast(MAX_RECORDS))
        }
    }

    /** 外部事件的口令，按助手独立生成与保存。 */
    fun ingressToken(context: Context, assistantId: Uuid): String {
        val prefs = context.applicationContext.getSharedPreferences("heartbeat_prefs_$assistantId", Context.MODE_PRIVATE)
        val existing = prefs.getString("ingress_token", null)
        if (!existing.isNullOrBlank()) return existing
        val token = java.util.UUID.randomUUID().toString().take(12)
        prefs.edit().putString("ingress_token", token).apply()
        return token
    }

    fun dayKey(ms: Long): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ms))
}
