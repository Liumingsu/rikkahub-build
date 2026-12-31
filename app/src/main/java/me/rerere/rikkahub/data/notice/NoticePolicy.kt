package me.rerere.rikkahub.data.notice

import kotlin.math.abs

/**
 * 通知合并 / 去重 / 清理 / 屏蔽的纯逻辑（不依赖 Android，方便 JVM 单测）。
 */
object NoticeMerger {
    /** 兼容旧记录：旧版没有 key，用 `包名|id|` 兜底。 */
    fun effectiveKey(post: NoticedPost): String {
        if (post.key.isNotBlank()) return post.key
        return NoticePolicy.notificationKey(post.packageName, post.id, null)
    }

    /**
     * 把新收到的通知并入现有列表（最新在前）：
     *
     * 1. **同一通知**（同 `包名|id|tag`）：原地更新为一条，取较新的 `postTime` 与本机 `updatedAt`，
     *    并移到最前；不会因为通知更新/重复回调而出现多条。
     * 2. **同内容重复**（同包名 + 同标题 + 同正文，且 postTime 相差 ≤ 60 秒，但 key 不同——
     *    部分应用每次重发都换 id）：合并到旧记录上，采用新 key / 新时间，仍只留一条。
     * 3. 其他情况：作为新记录放最前；最多保留 [NoticeLimits.MAX_STORED] 条（真正的保留时长 / 屏蔽
     *    由 [NoticePolicy.prune] 处理）。
     */
    fun merge(existing: List<NoticedPost>, incoming: NoticedPost): List<NoticedPost> {
        val normalized = incoming.copy(key = effectiveKey(incoming))
        val key = normalized.key

        val sameKeyIndex = existing.indexOfFirst { effectiveKey(it) == key }
        if (sameKeyIndex >= 0) {
            val old = existing[sameKeyIndex]
            val merged = normalized.copy(
                at = maxOf(old.at, normalized.at),
                updatedAt = maxOf(old.updatedAt, normalized.updatedAt, normalized.at, old.at),
            )
            return listOf(merged) + existing.filterIndexed { index, _ -> index != sameKeyIndex }
        }

        val duplicateIndex = existing.indexOfFirst { old ->
            old.packageName == normalized.packageName &&
                old.title == normalized.title &&
                old.text == normalized.text &&
                abs(old.at - normalized.at) <= NoticeLimits.CONTENT_DEDUPE_WINDOW_MS
        }
        if (duplicateIndex >= 0) {
            val old = existing[duplicateIndex]
            val merged = normalized.copy(
                at = maxOf(old.at, normalized.at),
                updatedAt = maxOf(old.updatedAt, normalized.updatedAt, normalized.at, old.at),
                appLabel = normalized.appLabel.ifBlank { old.appLabel },
            )
            return listOf(merged) + existing.filterIndexed { index, _ -> index != duplicateIndex }
        }

        return (listOf(normalized) + existing).take(NoticeLimits.MAX_STORED)
    }
}

/** 屏蔽 / 保留时长 / 应用匹配 / 入库对象的纯逻辑。 */
object NoticePolicy {
    /** 去重键：`小写包名|通知id|tag`。 */
    fun notificationKey(packageName: String, id: Int, tag: String?): String =
        "${packageName.trim().lowercase()}|$id|${tag.orEmpty().trim()}"

    /** 包名屏蔽列表归一化：去空白、转小写、去空串、去重。 */
    fun normalizePackages(packages: Collection<String>): Set<String> =
        packages.asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

    /** 应用是否被屏蔽（只按包名，大小写不敏感）。 */
    fun isBlocked(packageName: String, blockedPackages: Set<String>): Boolean =
        packageName.trim().lowercase() in normalizePackages(blockedPackages)

    /**
     * 应用过滤匹配：按包名或应用名，忽略大小写，完整或部分匹配。
     * null / 空白表示不过滤。
     */
    fun matchesApp(post: NoticedPost, app: String?): Boolean {
        val query = app?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return true
        val pkg = post.packageName.trim().lowercase()
        val label = post.appLabel.trim().lowercase()
        return pkg == query || label == query || pkg.contains(query) || label.contains(query)
    }

    /**
     * 清理不再保留的记录：
     * - 丢掉 `at <= 0` 的坏记录；
     * - 丢掉早于 `now - 保留时长` 的记录（保留时长取 [sanitizeRetentionHours]，最多 7 天）；
     * - 丢掉命中包名屏蔽列表的记录（无视大小写）；
     * - 按 key 去重（旧数据同一 key 多条只留最新），再按内容做 60 秒窗口去重；
     * - 按 `at` 倒序（同 `at` 时 `updatedAt` 新的在前），最多留 `maxStored` 条。
     */
    fun prune(
        posts: List<NoticedPost>,
        now: Long,
        retentionHours: Int,
        blockedPackages: Set<String>,
        maxStored: Int = NoticeLimits.MAX_STORED,
    ): List<NoticedPost> {
        if (maxStored <= 0) return emptyList()
        val retentionMs = sanitizeRetentionHours(retentionHours).toLong() * 3_600_000L
        val cutoff = now - retentionMs
        val blocked = normalizePackages(blockedPackages)

        val sorted = posts.asSequence()
            .filter { it.at > 0L && it.at >= cutoff }
            .filter { it.packageName.trim().lowercase() !in blocked }
            .sortedWith(
                compareByDescending<NoticedPost> { it.at }
                    .thenByDescending { it.updatedAt }
                    .thenBy { it.packageName }
                    .thenBy { it.key }
            )
            .toList()

        val byKey = LinkedHashMap<String, NoticedPost>()
        for (post in sorted) {
            val key = NoticeMerger.effectiveKey(post)
            if (!byKey.containsKey(key)) byKey[key] = post
        }

        val kept = ArrayList<NoticedPost>(minOf(byKey.size, maxStored))
        for (post in byKey.values) {
            val contentDuplicate = kept.any { prior ->
                prior.packageName == post.packageName &&
                    prior.title == post.title &&
                    prior.text == post.text &&
                    abs(prior.at - post.at) <= NoticeLimits.CONTENT_DEDUPE_WINDOW_MS
            }
            if (!contentDuplicate) kept.add(post)
            if (kept.size >= maxStored) break
        }
        return kept
    }

    /** 保留时长归一化，供 prune 与展示复用。 */
    fun sanitizeRetentionHours(hours: Int): Int = NoticeLimits.sanitizeRetentionHours(hours)
}

/**
 * 把系统通知的原始字段变成可入库的 [NoticedPost]：清洗、隐藏验证码、截断、生成 key。
 * 返回 null 表示空通知（标题与正文都为空）或包名为空，调用方应丢弃。
 */
object NoticePostFactory {
    fun build(
        packageName: String,
        appLabel: String,
        rawTitle: String,
        rawText: String,
        at: Long,
        id: Int,
        tag: String?,
        now: Long,
    ): NoticedPost? {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return null
        val prepared = NoticeSanitizer.prepare(rawTitle, rawText)
        if (prepared.title.isBlank() && prepared.text.isBlank()) return null
        val postAt = if (at > 0L) at else now
        val labelCapped = NoticeSanitizer.takeCodePoints(
            appLabel.trim().ifBlank { pkg },
            NoticeLimits.APP_LABEL_MAX,
        )
        return NoticedPost(
            packageName = pkg,
            appLabel = labelCapped.value.ifBlank { pkg },
            title = prepared.title,
            text = prepared.text,
            at = postAt,
            id = id,
            key = NoticePolicy.notificationKey(pkg, id, tag),
            updatedAt = maxOf(now, postAt),
            titleTruncated = prepared.titleTruncated,
            truncated = prepared.truncated,
            codeRedacted = prepared.codeRedacted,
        )
    }
}

/**
 * 「按会话限时免问」的审批策略（纯逻辑）。
 *
 * 默认每次 get_notifications 都走现有 Tool.needsApproval 审批；用户在本机显式打开
 * 「本会话限时免问」后，同一会话在有效期内可跳过审批。任何一次同意仍只对该会话、该时长有效；
 * 暂停 / 关闭采集 / 关闭免问 / 清空记录 / 撤回授权后立即失效（由 [NoticePrefs] 删除授权，见 handoff）。
 */
object NoticeApprovalPolicy {
    /**
     * 是否需要走聊天原生审批（needsApproval 返回 true）。
     * - 总开关没开 / 已暂停 / 免问没开 / 授权过期 → 一律要审批（执行时还会再判未授权）；
     * - 免问开着且本会话授权未过期（expiry > now）→ 跳过审批。
     */
    fun requiresApproval(
        collectionEnabled: Boolean,
        paused: Boolean,
        bypassEnabled: Boolean,
        grantExpiresAt: Long,
        now: Long,
    ): Boolean {
        if (!collectionEnabled || paused) return true
        if (!bypassEnabled) return true
        return grantExpiresAt <= now
    }

    /** 计算一次免问授权的到期时间：now + 归一化后的分钟数（1..60，默认 15）。 */
    fun grantExpiry(now: Long, minutes: Int): Long =
        now + NoticeLimits.sanitizeBypassMinutes(minutes) * 60_000L
}

/** 会话免问授权表的纯逻辑（读写持久化见 [NoticePrefs]）。 */
object NoticeGrants {
    /** 丢掉已过期 / 空会话的授权。 */
    fun prune(grants: Map<String, Long>, now: Long): Map<String, Long> =
        grants.filter { (conversationId, expiry) -> conversationId.isNotBlank() && expiry > now }

    /** 某会话当前有效的授权到期时间；没有/已过期返回 0。 */
    fun activeExpiry(grants: Map<String, Long>, conversationId: String, now: Long): Long {
        if (conversationId.isBlank()) return 0L
        return grants[conversationId]?.takeIf { it > now } ?: 0L
    }
}
