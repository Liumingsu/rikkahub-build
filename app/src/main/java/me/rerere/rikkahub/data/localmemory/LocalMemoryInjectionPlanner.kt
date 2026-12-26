package me.rerere.rikkahub.data.localmemory

/**
 * 注入规划（纯函数，无 IO）：
 *
 * 1. 只考虑当前助手的 ACTIVE 条目；私密条目与来自私密会话的条目不参与。
 * 2. 置顶：按 pinnedAt 升序（再按 createdAt、id）固定顺序，带全文；最多 [LocalMemoryLimits.PIN_LIMIT] 条；
 *    总预算放不下就跳过该条（不截断），继续尝试后面的置顶（便于排查）。
 * 3. 普通命中：按召回顺序，优先摘要；只有「短原文（≤300 码点）且（important 或 matchedTerms ≥ 2）」
 *    才带原文（对齐 Orbis `useOriginal`）；原文最多 [LocalMemoryLimits.ORIGINAL_LIMIT] 条，
 *    摘要最多 [LocalMemoryLimits.SUMMARY_LIMIT] 条。已置顶的条目不会在命中区重复出现。
 * 4. 预算：命中区 ≤ [LocalMemoryLimits.HITS_BUDGET_CODEPOINTS]，整块 ≤ [LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS]；
 *    以 Unicode 码点计。逐条 try-fit，放不下就跳过，不截断条内文本。
 * 5. 每条注入都带「本机历史资料；可能不完整或已过时」声明与“只是线索、不是已确认事实”的引导，
 *    调用方必须把它作为独立的参考段落，不得并入系统规则或冒充用户消息。
 */
object LocalMemoryInjectionPlanner {
    private fun cp(value: String): Int = value.codePointCount(0, value.length)

    private fun section(title: String, lines: List<String>): String =
        if (lines.isEmpty()) "" else title + "\n" + lines.joinToString("\n")

    private fun compose(base: String, pinSection: String, hitSection: String): String =
        listOf(base, pinSection, hitSection).filter { it.isNotEmpty() }.joinToString("\n")

    private fun tagSuffix(entry: LocalMemoryEntry): String {
        val tags = entry.tags
            .filter { it.isNotBlank() }
            .take(LocalMemoryLimits.TAGS_IN_HIT)
            .map { LocalMemoryText.takeCodePoints(it, LocalMemoryLimits.TAG_IN_HIT_MAX_CODEPOINTS, "…") }
        return if (tags.isEmpty()) "" else "（标签：${tags.joinToString("、")}）"
    }

    fun plan(
        entries: List<LocalMemoryEntry>,
        hits: List<LocalMemoryHit>,
        privateChatIds: Set<String> = emptySet(),
    ): LocalMemoryInjectionPlan {
        val base = LocalMemoryLimits.DISCLAIMER + "\n" + LocalMemoryLimits.GUIDANCE
        val eligible = entries.filter {
            it.status == LocalMemoryStatus.ACTIVE && LocalMemoryPolicy.isVisibleToModel(it, privateChatIds)
        }
        val eligibleById = eligible.associateBy { it.id }
        val selections = ArrayList<LocalMemorySelection>()

        // ---- 置顶（全文，固定顺序） ----
        val pinnedCandidates = eligible
            .filter { it.pinned }
            .sortedWith(compareBy<LocalMemoryEntry> { it.pinnedAt }.thenBy { it.createdAt }.thenBy { it.id })
        val pinLines = ArrayList<String>()
        val skippedPins = ArrayList<String>()
        var pinnedCount = 0
        for (entry in pinnedCandidates) {
            if (pinnedCount >= LocalMemoryLimits.PIN_LIMIT) {
                skippedPins.add(entry.id)
                continue
            }
            val text = entry.content.trim()
            if (text.isEmpty()) {
                skippedPins.add(entry.id)
                continue
            }
            val line = "- [${entry.id}] $text"
            val trialPins = section(LocalMemoryLimits.PIN_SECTION_TITLE, pinLines + line)
            if (cp(compose(base, trialPins, "")) > LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS) {
                skippedPins.add(entry.id)
                continue
            }
            pinLines.add(line)
            pinnedCount++
            selections.add(LocalMemorySelection(entry.id, LocalMemoryInjectionKind.PINNED, entry.version, text))
        }
        val pinSection = section(LocalMemoryLimits.PIN_SECTION_TITLE, pinLines)

        // ---- 召回命中（摘要优先，原文受限） ----
        val hitLines = ArrayList<String>()
        val skippedHits = ArrayList<String>()
        val seenIds = HashSet<String>()
        var summaryCount = 0
        var originalCount = 0

        fun fits(candidateLine: String): Boolean {
            val trialHits = section(LocalMemoryLimits.HIT_SECTION_TITLE, hitLines + candidateLine)
            if (cp(trialHits) > LocalMemoryLimits.HITS_BUDGET_CODEPOINTS) return false
            return cp(compose(base, pinSection, trialHits)) <= LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS
        }

        for (hit in hits) {
            val id = hit.entry.id
            if (!seenIds.add(id)) continue
            val entry = eligibleById[id] ?: continue
            if (entry.pinned) continue
            val content = entry.content.trim()
            if (content.isEmpty()) {
                skippedHits.add(id)
                continue
            }
            val suffix = tagSuffix(entry)
            val shortEnough = cp(content) <= LocalMemoryLimits.ORIGINAL_MAX_CODEPOINTS
            val wantsOriginal = shortEnough &&
                (entry.important || hit.matchedTerms >= LocalMemoryLimits.ORIGINAL_MIN_MATCHES)
            if (wantsOriginal && originalCount < LocalMemoryLimits.ORIGINAL_LIMIT) {
                val line = "- [$id] 原文：$content$suffix"
                if (fits(line)) {
                    hitLines.add(line)
                    originalCount++
                    selections.add(LocalMemorySelection(id, LocalMemoryInjectionKind.ORIGINAL, entry.version, content))
                    continue
                }
            }
            if (summaryCount >= LocalMemoryLimits.SUMMARY_LIMIT) {
                skippedHits.add(id)
                continue
            }
            val summarySource = entry.summary.ifBlank { LocalMemoryText.deriveSummary(entry.content) }
            val summaryText = LocalMemoryText
                .takeCodePoints(summarySource, LocalMemoryLimits.MAX_SUMMARY_CODEPOINTS, "…")
                .trim()
            if (summaryText.isEmpty()) {
                skippedHits.add(id)
                continue
            }
            val line = "- [$id] 摘要：$summaryText$suffix"
            if (fits(line)) {
                hitLines.add(line)
                summaryCount++
                selections.add(LocalMemorySelection(id, LocalMemoryInjectionKind.SUMMARY, entry.version, summaryText))
            } else {
                skippedHits.add(id)
            }
        }

        if (selections.isEmpty()) {
            // 没有可注入内容时输出空计划（不输出只有声明/空标题的块），但保留 skipped 便于排查
            return LocalMemoryInjectionPlan(skippedPinIds = skippedPins, skippedHitIds = skippedHits)
        }
        val hitSection = section(LocalMemoryLimits.HIT_SECTION_TITLE, hitLines)
        val block = compose(base, pinSection, hitSection)
        return LocalMemoryInjectionPlan(
            block = block,
            selections = selections,
            pinnedCount = pinnedCount,
            summaryCount = summaryCount,
            originalCount = originalCount,
            codepointCount = cp(block),
            skippedPinIds = skippedPins,
            skippedHitIds = skippedHits,
        )
    }
}
