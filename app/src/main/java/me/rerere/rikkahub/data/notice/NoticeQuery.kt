package me.rerere.rikkahub.data.notice

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** get_notifications 参数解析结果。 */
sealed interface NoticeQueryOutcome {
    data class Ok(val query: NoticeQuery) : NoticeQueryOutcome
    data class Error(val message: String) : NoticeQueryOutcome
}

private sealed interface RawScalar {
    object Absent : RawScalar
    object Invalid : RawScalar
    data class Text(val value: String) : RawScalar
}

private sealed interface ParsedTime {
    object Absent : ParsedTime
    object Invalid : ParsedTime
    data class Value(val ms: Long) : ParsedTime
}

/**
 * get_notifications 参数解析（纯逻辑，时间均按传入时区换算）：
 *
 * - `start_time` / `end_time`：毫秒时间戳、秒时间戳（10–11 位）、ISO 8601（带 Z / 偏移 / 本地时间）、
 *   仅日期（结束日期按当天 23:59:59.999）；别名 start/from、end/to 也接受；
 * - 不传 `start_time` → 今天 00:00；若传了更早的 `end_time`，则取 end 当天 00:00；
 * - 不传 `end_time` → 当前时间；`end_time` 超过当前时间时按当前时间算（`end_clamped_to_now=true`）；
 * - `app`：应用包名或应用名，忽略大小写，完整或部分匹配（别名 package_name/package）；
 * - `limit`：1–50 的整数，缺省 20；超出范围直接报参数错误，不静默截断。
 */
object NoticeQueryParser {
    private val START_KEYS = listOf("start_time", "start", "from_time", "from", "startTime")
    private val END_KEYS = listOf("end_time", "end", "to_time", "to", "endTime")
    private val APP_KEYS = listOf("app", "package_name", "package")
    private val LIMIT_KEYS = listOf("limit", "max_results", "maxResults")

    /** 2100-01-01T00:00:00Z；超过视为非法时间戳。 */
    private const val MAX_EPOCH_MS = 4_102_444_800_000L

    fun parse(args: JsonObject, now: Long, zone: ZoneId = ZoneId.systemDefault()): NoticeQueryOutcome {
        val limitResult = parseLimit(args)
        limitResult.second?.let { return NoticeQueryOutcome.Error(it) }
        val limit = limitResult.first ?: NoticeLimits.DEFAULT_LIMIT

        val app = when (val raw = args.scalar(APP_KEYS)) {
            RawScalar.Absent -> null
            RawScalar.Invalid -> return NoticeQueryOutcome.Error("app 必须是字符串（应用包名或应用名），不传表示不过滤")
            is RawScalar.Text -> raw.value.take(80).trim().takeIf { it.isNotEmpty() }
        }

        val startRaw = parseTimeScalar(args.scalar(START_KEYS), zone, endOfDay = false)
        if (startRaw is ParsedTime.Invalid) {
            return NoticeQueryOutcome.Error("start_time 无法解析；支持毫秒/秒时间戳、ISO 8601（如 2026-12-27T00:00:00+08:00）或日期（如 2026-12-27）")
        }
        val endRaw = parseTimeScalar(args.scalar(END_KEYS), zone, endOfDay = true)
        if (endRaw is ParsedTime.Invalid) {
            return NoticeQueryOutcome.Error("end_time 无法解析；支持毫秒/秒时间戳、ISO 8601（如 2026-12-27T00:00:00+08:00）或日期（如 2026-12-27）")
        }

        val providedStart = (startRaw as? ParsedTime.Value)?.ms
        val providedEnd = (endRaw as? ParsedTime.Value)?.ms
        if (providedStart != null && providedStart < 0L) {
            return NoticeQueryOutcome.Error("start_time 必须是不早于 1970-01-01 的时间")
        }
        if (providedEnd != null && providedEnd < 0L) {
            return NoticeQueryOutcome.Error("end_time 必须是不早于 1970-01-01 的时间")
        }

        val startOfToday = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val start = providedStart ?: run {
            if (providedEnd != null && providedEnd < startOfToday) {
                Instant.ofEpochMilli(providedEnd).atZone(zone).toLocalDate()
                    .atStartOfDay(zone).toInstant().toEpochMilli()
            } else {
                startOfToday
            }
        }
        val rawEnd = providedEnd ?: now
        val end = minOf(rawEnd, now)
        if (start > end) {
            return NoticeQueryOutcome.Error("start_time 不能晚于 end_time（end_time 超过当前时间时按当前时间计算）")
        }

        return NoticeQueryOutcome.Ok(
            NoticeQuery(
                startMs = start,
                endMs = end,
                app = app,
                limit = limit,
                startDefaulted = providedStart == null,
                endDefaulted = providedEnd == null,
                endClampedToNow = providedEnd != null && providedEnd > now,
            )
        )
    }

    /**
     * 解析单个时间文本；失败返回 null。纯函数。
     * @param endOfDay 仅对「只有日期」的输入生效：true → 当天 23:59:59.999，false → 当天 00:00:00.000。
     */
    fun parseTimeText(raw: String, zone: ZoneId, endOfDay: Boolean): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        text.toLongOrNull()?.let { number -> return epochFromNumber(number) }

        val candidates = buildList {
            add(text)
            if (' ' in text && 'T' !in text) add(text.replace(' ', 'T'))
        }
        for (candidate in candidates) {
            runCatching { Instant.parse(candidate) }.getOrNull()?.let { return it.toEpochMilli() }
            runCatching { OffsetDateTime.parse(candidate) }.getOrNull()?.let { return it.toInstant().toEpochMilli() }
            runCatching { ZonedDateTime.parse(candidate) }.getOrNull()?.let { return it.toInstant().toEpochMilli() }
            runCatching { LocalDateTime.parse(candidate) }.getOrNull()?.let { local ->
                return local.atZone(zone).toInstant().toEpochMilli()
            }
            runCatching { LocalDate.parse(candidate) }.getOrNull()?.let { date ->
                return if (endOfDay) {
                    date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1L
                } else {
                    date.atStartOfDay(zone).toInstant().toEpochMilli()
                }
            }
        }
        return null
    }

    /** 数字时间戳：10–11 位按秒、12 位及以上按毫秒；超出 1970–2100 返回 null。 */
    fun epochFromNumber(number: Long): Long? {
        if (number < 0L) return null
        val ms = when {
            number in 1_000_000_000L..99_999_999_999L -> number * 1000L
            number in 100_000_000_000L..MAX_EPOCH_MS -> number
            else -> return null
        }
        return if (ms in 1_000_000_000_000L..MAX_EPOCH_MS) ms else null
    }

    private fun parseLimit(args: JsonObject): Pair<Int?, String?> {
        val error = "limit 必须是 1–${NoticeLimits.MAX_LIMIT} 的整数"
        return when (val raw = args.scalar(LIMIT_KEYS)) {
            RawScalar.Absent -> NoticeLimits.DEFAULT_LIMIT to null
            RawScalar.Invalid -> null to error
            is RawScalar.Text -> {
                val value = raw.value.toIntOrNull()
                if (value == null || value !in 1..NoticeLimits.MAX_LIMIT) null to error else value to null
            }
        }
    }

    private fun parseTimeScalar(raw: RawScalar, zone: ZoneId, endOfDay: Boolean): ParsedTime = when (raw) {
        RawScalar.Absent -> ParsedTime.Absent
        RawScalar.Invalid -> ParsedTime.Invalid
        is RawScalar.Text -> {
            val ms = parseTimeText(raw.value, zone, endOfDay)
            if (ms == null) ParsedTime.Invalid else ParsedTime.Value(ms)
        }
    }

    private fun JsonObject.scalar(keys: List<String>): RawScalar {
        for (key in keys) {
            val element = this[key] ?: continue
            if (element is JsonNull) continue
            if (element !is JsonPrimitive) return RawScalar.Invalid
            if (element.isString) {
                val text = element.content.trim()
                if (text.isEmpty()) continue
                return RawScalar.Text(text)
            }
            if (element.booleanOrNull != null) return RawScalar.Invalid
            val text = element.content.trim()
            if (text.isEmpty()) continue
            return RawScalar.Text(text)
        }
        return RawScalar.Absent
    }
}

/**
 * 只读查询引擎（纯逻辑）：把 NoticeStore 的快照 + 当前策略（保留时长 / 屏蔽 / 清空时间）过滤成
 * 给模型的视图。所有限制都在这里再次执行，不依赖调用方自觉：
 *
 * - 只返回 `at` 落在 [startMs, endMs] 内的通知；
 * - 只返回保留时长内、未命中屏蔽列表、匹配应用过滤的通知；
 * - 曾被清空（clearedAt > 0）时，`at < clearedAt` 的旧通知一律不返回（清空后收到更新的旧通知也不复活）；
 * - 按 `at` 倒序（同时间 `updatedAt` 新的在前），最多 `limit` 条，`has_more` 标明还有更早的；
 * - 输出前再次隐藏疑似验证码、按输出上限截断并标 `truncated` / `title_truncated`。
 */
object NoticeQueryEngine {
    fun query(
        posts: List<NoticedPost>,
        query: NoticeQuery,
        now: Long,
        retentionHours: Int,
        blockedPackages: Set<String>,
        clearedAt: Long,
        zone: ZoneId,
    ): NoticeQueryResult {
        val effectiveClearedAt = clearedAt.takeIf { it > 0L }
        val retentionMs = NoticeLimits.sanitizeRetentionHours(retentionHours).toLong() * 3_600_000L
        val cutoff = now - retentionMs
        val blocked = NoticePolicy.normalizePackages(blockedPackages)
        val appQuery = query.app?.trim()?.takeIf { it.isNotEmpty() }
        val limit = query.limit.coerceIn(1, NoticeLimits.MAX_LIMIT)

        val matched = posts.asSequence()
            .filter { it.at in query.startMs..query.endMs }
            .filter { it.at >= cutoff }
            .filter { effectiveClearedAt == null || it.at >= effectiveClearedAt }
            .filter { it.packageName.trim().lowercase() !in blocked }
            .filter { NoticePolicy.matchesApp(it, appQuery) }
            .distinctBy { NoticeMerger.effectiveKey(it) }
            .sortedWith(
                compareByDescending<NoticedPost> { it.at }
                    .thenByDescending { it.updatedAt }
                    .thenBy { it.packageName }
                    .thenBy { it.key }
            )
            .toList()

        val page = matched.take(limit).map { toView(it, effectiveClearedAt) }
        return NoticeQueryResult(
            windowStart = query.startMs,
            windowEnd = query.endMs,
            startDefaulted = query.startDefaulted,
            endDefaulted = query.endDefaulted,
            endClampedToNow = query.endClampedToNow,
            app = appQuery,
            limit = limit,
            totalMatched = matched.size,
            items = page,
            hasMore = matched.size > page.size,
            cleared = effectiveClearedAt != null,
            clearedAt = effectiveClearedAt,
            clearedInRange = effectiveClearedAt != null && effectiveClearedAt in query.startMs..query.endMs,
        )
    }

    private fun toView(post: NoticedPost, clearedAt: Long?): NoticeView {
        val titleRedacted = NoticeSanitizer.redact(post.title)
        val bodyRedacted = NoticeSanitizer.redact(post.text)
        val titleCapped = NoticeSanitizer.takeCodePoints(titleRedacted.value, NoticeLimits.TITLE_OUTPUT_MAX)
        val bodyCapped = NoticeSanitizer.takeCodePoints(bodyRedacted.value, NoticeLimits.TEXT_OUTPUT_MAX)
        return NoticeView(
            packageName = post.packageName,
            appLabel = post.appLabel.ifBlank { post.packageName },
            title = titleCapped.value,
            titleTruncated = post.titleTruncated || titleCapped.truncated,
            body = bodyCapped.value,
            truncated = post.truncated || bodyCapped.truncated,
            textLength = NoticeSanitizer.codePointLength(bodyRedacted.value),
            at = post.at,
            afterClear = clearedAt != null && post.at >= clearedAt,
            codeRedacted = post.codeRedacted || titleRedacted.changed || bodyRedacted.changed,
        )
    }
}
