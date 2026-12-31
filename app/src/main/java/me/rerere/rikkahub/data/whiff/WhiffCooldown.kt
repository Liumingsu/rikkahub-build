package me.rerere.rikkahub.data.whiff

/**
 * whiff 跨轮冷却的纯编解码：只记「key + 出现时间」，不保存正文。
 *
 * 同一个 key 在 [HOLD_MS] 内不再次浮上来；过期和超出上限的记录在下次写入时顺手清掉。
 * key 由 [WhiffPlanner] 生成，往昔用条目 id，云端记忆用正文的短哈希，不含原文。
 */
internal object WhiffCooldown {
    const val HOLD_MS: Long = 6L * 60L * 60L * 1000L
    const val MAX_ENTRIES: Int = 600
    private const val FUTURE_SKEW_MS: Long = 60_000L

    fun active(raw: String?, now: Long): Set<String> = decode(raw, now).keys

    fun merged(raw: String?, keys: Collection<String>, now: Long): String {
        val entries = decode(raw, now).toMutableMap()
        for (key in keys) {
            if (key.isEmpty() || '\t' in key || '\n' in key || '\r' in key) continue
            entries.remove(key)
            entries[key] = now
        }
        if (entries.isEmpty()) return ""
        return entries.entries
            .sortedBy { it.value }
            .takeLast(MAX_ENTRIES)
            .joinToString("\n") { "${it.value}\t${it.key}" }
    }

    private fun decode(raw: String?, now: Long): LinkedHashMap<String, Long> {
        val out = LinkedHashMap<String, Long>()
        if (raw.isNullOrEmpty()) return out
        for (line in raw.lineSequence()) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val at = line.substring(0, tab).toLongOrNull() ?: continue
            val key = line.substring(tab + 1)
            if (key.isEmpty()) continue
            if (at > now + FUTURE_SKEW_MS) continue
            if (now - at >= HOLD_MS) continue
            val previous = out[key]
            if (previous == null || at > previous) out[key] = at
        }
        return out
    }
}
