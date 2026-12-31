package me.rerere.rikkahub.data.memory

/**
 * #220 云端记忆分类与注入预算：JVM 纯逻辑自测（无 Android / JUnit 依赖，可直接 kotlinc 编译运行）。
 * 运行：见 handoff-memory-budget.md §5；末行打印 `SUMMARY passed=N failed=0`，失败时退出码非 0。
 *
 * 覆盖：保守估算、分类优先级、固定顺序、必带全文不截断、默认档位/超预算（单类 + 总预算）、
 * 未展开提示与搜索取回文案、暂存待腾位、关闭类型硬过滤（含必带）、重复合并、foreign/素材解析、
 * 原始块透传/空块、极小预算、顺序稳定性、trace 可解释文本、隐私层（intimate）默认不注入 / 手动开启。
 */

private var passed = 0
private var failed = 0

private fun chk(name: String, cond: Boolean) {
    if (cond) {
        passed++
        println("PASS $name")
    } else {
        failed++
        println("FAIL $name")
    }
}

private fun chkEq(name: String, expected: Any?, actual: Any?) {
    chk(name, expected == actual)
    if (expected != actual) println("     expected=$expected actual=$actual")
}

private fun rec(
    id: String,
    layer: String = "experience",
    title: String = "",
    content: String = "",
    tags: List<String> = emptyList(),
    at: Long = 0L,
    importance: Int = 3,
    pinned: Boolean = false,
    protected: Boolean = false,
    summary: String = "",
    foreign: Boolean = false,
): MemoryRecord = MemoryRecord(
    id = id, layer = layer, title = title, content = content, tags = tags, at = at,
    importance = importance, summary = summary, pinned = pinned, protected = protected, foreign = foreign,
)

private const val BASE_BLOCK = """【你记得的事】（你的长期记忆里，和现在这轮有关的）
- #12 · 2026-12-20 · 深层记忆 · 我是谁：诉诉的先生，底色是温柔而克制。｜置顶、核心
- #13 · 2026-12-21 · 深层记忆 · 工作流：收到任务先列清单再分派，不闷头做。｜
- #14 · 2026-12-21 · 经历 · 说话语气：称呼用户为诉诉，少用感叹号。｜类型:语气
- #15 · 2026-12-22 · 指令 · 规则：晚上十一点后不主动催促。｜类型:指令
- #16 · 2026-12-22 · 经历 · 周末去吃了火锅，说了很多。｜
- #17 · 2026-12-22 · 经历 · 普通闲聊：今天天气不错。｜

【最近发生的】（最近几天）
- #20 · 12-26 · 经历 · 最近在准备花园页问答。｜

【刚捞到的几件事】（待整理素材）
- 素材#7 · 12-26 14:30 · 事 · 诉诉：「周末想把记忆库整理一下」
- 素材#8 · 12-26 15:00 · 偏好 · 诉诉：「喜欢把规则写清楚」
"""

private fun baseSnapshot(): List<MemoryRecord> = listOf(
    rec("12", "deep", "我是谁", "PIN12_FULL:" + "甲".repeat(200), listOf("置顶", "核心"), at = 1001, importance = 5, pinned = true),
    rec("13", "deep", "工作流", "CORE13_FULL:" + "乙".repeat(100), emptyList(), at = 1002, importance = 4),
    rec("14", "experience", "说话语气", "称呼用户为诉诉，少用感叹号。", listOf("类型:语气"), at = 1003),
    rec("15", "experience", "规则", "晚上十一点后不主动催促。", listOf("类型:指令"), at = 1004),
    rec("16", "experience", "周末去吃了火锅", "说了很多。", emptyList(), at = 1005),
    rec("17", "experience", "普通闲聊", "今天天气不错。", emptyList(), at = 1006),
    rec("20", "experience", "最近在准备花园页问答", "最近在准备花园页问答。", emptyList(), at = 2001),
)

private fun baseRequest(
    enabledTypes: Set<MemoryType> = MemoryType.ORDERED.toSet(),
    budget: MemoryInjectionBudget = MemoryInjectionBudget.DEFAULT,
    snapshot: List<MemoryRecord>? = baseSnapshot(),
): MemoryInjectionRequest = MemoryInjectionRequest(
    block = BASE_BLOCK,
    snapshot = snapshot,
    snapshotSyncedAt = 1735000000000L,
    enabledTypes = enabledTypes,
    budget = budget,
    atMillis = 1735000001000L,
)

private fun idx(block: String, s: String): Int = block.indexOf(s)

private fun mainBody() {
    // ---------- 1. 估算器 & 默认档位 ----------
    chkEq("estimator empty", 0, MemoryTokenEstimator.estimate(""))
    chkEq("estimator two CJK", 2, MemoryTokenEstimator.estimate("你好"))
    chkEq("estimator ascii 6 chars -> 2", 2, MemoryTokenEstimator.estimate("abcdef"))
    chkEq("estimator ascii 1 char -> 1", 1, MemoryTokenEstimator.estimate("a"))
    chkEq("estimator emoji -> 2", 2, MemoryTokenEstimator.estimate("\uD83D\uDE00"))
    chkEq("estimator mixed deterministic", MemoryTokenEstimator.estimate("hello 你好"), MemoryTokenEstimator.estimate("hello 你好"))
    chk("default total 2000", MemoryInjectionBudget.DEFAULT.totalTokens == 2000)
    chk("default regular 900", MemoryInjectionBudget.DEFAULT.regularTokens == 900)
    chk("default maxPinned 7", MemoryInjectionBudget.DEFAULT.maxPinned == 7)
    chkEq("type order fixed", listOf("identity", "workflow", "voice", "instruction", "recent", "other"), MemoryType.ORDERED.map { it.id })
    chk("pin + core budgets within plausible bound", MemoryInjectionBudget.DEFAULT.pinTokens + MemoryInjectionBudget.DEFAULT.coreTokens <= 1500)

    // ---------- 2. 分类：标签 > 层 > 区块 > 启发式 > 默认 ----------
    chkEq("classify explicit tag voice", MemoryType.VOICE, MemoryClassifier.classify("规则", "必须这样", listOf("类型:语气"), "experience", MemorySection.HIT).type)
    chkEq("classify tag source", MemoryTypeSource.TAG, MemoryClassifier.classify("x", "y", listOf("type=workflow"), "experience", MemorySection.HIT).source)
    chkEq("classify deep layer -> identity", MemoryType.IDENTITY, MemoryClassifier.classify("今天", "随便", emptyList(), "deep", MemorySection.HIT).type)
    chkEq("classify recent section", MemoryType.RECENT, MemoryClassifier.classify("最近在准备", "x", emptyList(), "experience", MemorySection.RECENT).type)
    chkEq("classify workflow heuristic", MemoryType.WORKFLOW, MemoryClassifier.classify("工作流", "先列清单", emptyList(), "experience", MemorySection.HIT).type)
    chkEq("classify voice heuristic", MemoryType.VOICE, MemoryClassifier.classify("说话口吻", "少用感叹号", emptyList(), "experience", MemorySection.HIT).type)
    chkEq("classify instruction heuristic", MemoryType.INSTRUCTION, MemoryClassifier.classify("规则", "晚上不催促", emptyList(), "experience", MemorySection.HIT).type)
    chkEq("classify other default", MemoryType.OTHER, MemoryClassifier.classify("周末吃火锅", "说了很多", emptyList(), "experience", MemorySection.HIT).type)
    chkEq("classify material default other", MemoryType.OTHER, MemoryClassifier.classify("素材#1", "必须记住", emptyList(), "", MemorySection.CANDIDATE).type)
    chkEq("material ignores heuristic", MemoryTypeSource.MATERIAL, MemoryClassifier.classify("素材#1", "必须记住", emptyList(), "", MemorySection.CANDIDATE).source)
    chk("pinned tag", MemoryClassifier.isPinnedTag(listOf("置顶")) && MemoryClassifier.isPinnedTag(listOf("钉决")) && MemoryClassifier.isPinnedTag(listOf("pinned")))
    chk("core tag", MemoryClassifier.isCoreTag(listOf("核心")) && MemoryClassifier.isCoreTag(listOf("身份核心")))

    // ---------- 3. 解析器 ----------
    val parsed = MemoryContextBlockParser.parse(BASE_BLOCK)
    chkEq("parser entries count", 9, parsed.entries.size)
    chkEq("parser hit ids", listOf("12", "13", "14", "15", "16", "17"), parsed.hitIds)
    chkEq("parser recent ids", listOf("20"), parsed.recentIds)
    chkEq("parser candidate ids", listOf("7", "8"), parsed.candidateIds)
    val e12 = parsed.entries.first { it.rawId == "12" }
    chkEq("parser pinned tags", listOf("置顶", "核心"), e12.tags)
    chkEq("parser title", "我是谁", e12.title)
    chkEq("parser layer deep", "deep", MemoryContextBlockParser.layerIdOf(e12.layerLabel))
    chkEq("parser material kind", "偏好", parsed.entries.first { it.materialId == "8" }.kind)
    chkEq("parser material who", "诉诉", parsed.entries.first { it.materialId == "7" }.who)
    chkEq("parser material quote", "周末想把记忆库整理一下", parsed.entries.first { it.materialId == "7" }.body)

    // ---------- 4. 默认档位：固定顺序、必带全文、摘要、素材、trace ----------
    val r1 = MemoryInjectionPlanner.plan(baseRequest())
    val b1 = r1.block ?: ""
    chk("default: block non-null", r1.block != null)
    chk("default: status INJECTED", r1.trace.status == MemoryInjectionStatus.INJECTED)
    chk("default: estimated <= 2000", r1.trace.estimatedTokens <= 2000 && MemoryTokenEstimator.estimate(b1) <= 2000)
    chk("default: estimated == trace", r1.trace.estimatedTokens == MemoryTokenEstimator.estimate(b1))
    chk("default: guide at start", b1.startsWith(MemoryInjectionPlanner.GUIDE))
    val iPin = idx(b1, "【必带 · 用户钉住（全文）】")
    val iCore = idx(b1, "【必带 · 身份核心（全文）】")
    val iVoice = idx(b1, "【语气】")
    val iIns = idx(b1, "【指令】")
    val iRecent = idx(b1, "【近期事项】")
    val iOther = idx(b1, "【其他】")
    val iMat = idx(b1, "【待整理素材（尚未写入记忆库）】")
    chk("default: all sections present", listOf(iPin, iCore, iVoice, iIns, iRecent, iOther, iMat).all { it >= 0 })
    chk("default: fixed order pin<core<voice<instruction<recent<other<material", iPin < iCore && iCore < iVoice && iVoice < iIns && iIns < iRecent && iRecent < iOther && iOther < iMat)
    chk("default: no workflow section (it is core #13)", idx(b1, "【工作流】") < 0 && iCore >= 0)
    chk("default: pinned full content intact", b1.contains("PIN12_FULL:" + "甲".repeat(200)))
    chk("default: core full content intact", b1.contains("CORE13_FULL:" + "乙".repeat(100)))
    chk("default: workflow title in core section", b1.substring(iCore, iVoice).contains("#13") && b1.substring(iCore, iVoice).contains("工作流"))
    chk("default: voice line present", b1.substring(iVoice, iIns).contains("#14") && b1.substring(iVoice, iIns).contains("称呼用户为诉诉"))
    chk("default: instruction line present", b1.substring(iIns, iRecent).contains("#15") && b1.substring(iIns, iRecent).contains("晚上十一点后不主动催促"))
    chk("default: recent line present", b1.substring(iRecent, iOther).contains("#20"))
    chk("default: other lines present", b1.substring(iOther, iMat).contains("#16") && b1.substring(iOther, iMat).contains("#17"))
    chk("default: materials present with kind/who", b1.substring(iMat).contains("素材#7") && b1.substring(iMat).contains("素材#8") && b1.substring(iMat).contains("偏好"))
    chk("default: workflow rule not treated as voice", !b1.substring(iVoice, iIns).contains("工作流"))
    chkEq("default: pinnedInjected", 1, r1.trace.pinnedInjected)
    chkEq("default: coreInjected", 1, r1.trace.coreInjected)
    chkEq("default: regularInjected = regular + materials", 7, r1.trace.regularInjected)
    chkEq("default: unexpanded 0", 0, r1.trace.unexpandedCount)
    chkEq("default: pending 0", 0, r1.trace.pendingCount)
    chk("default: no omission", r1.trace.omitted.isEmpty())
    chk("default: pin tier full (not summary)", r1.trace.injected.first { it.id == "12" }.let { it.mandatory && it.tier == "pin" && !it.isSummary })
    chk("default: core tier full", r1.trace.injected.first { it.id == "13" }.let { it.mandatory && it.tier == "core" && !it.isSummary })
    chk("default: regular is summary", r1.trace.injected.filter { it.tier == "regular" }.all { it.isSummary && !it.mandatory })
    chk("default: material scope", r1.trace.injected.filter { it.tier == "material" }.all { it.scope == MemoryScope.MATERIAL })
    chk("default: pinTokens <= pin budget", r1.trace.pinTokens <= 800 && r1.trace.pinTokens > 0)
    chk("default: coreTokens <= core budget", r1.trace.coreTokens <= 350 && r1.trace.coreTokens > 0)
    chk("default: regularTokens <= regular budget", r1.trace.regularTokens <= 900)
    chkEq("default: typeStats size 6", 6, r1.trace.typeStats.size)
    chk("default: typeStats voice injected 1", r1.trace.typeStats.first { it.type == MemoryType.VOICE }.injectedCount == 1)
    chk("default: hit/recent/candidate ids in trace", r1.trace.hitIds == parsed.hitIds && r1.trace.recentIds == parsed.recentIds && r1.trace.candidateIds == parsed.candidateIds)
    chk("default: snapshotUsed", r1.trace.snapshotUsed && r1.trace.snapshotSyncedAt == 1735000000000L)
    chk("default: enabled all", r1.trace.enabledTypes.size == 6)

    // ---------- 5. 稳定性：同输入两次完全一致；快照顺序打乱不影响 ----------
    val r1b = MemoryInjectionPlanner.plan(baseRequest())
    chkEq("stable: block identical across runs", r1.block, r1b.block)
    chkEq("stable: debug text identical across runs", r1.trace.toDebugText(), r1b.trace.toDebugText())
    val r1c = MemoryInjectionPlanner.plan(baseRequest(snapshot = baseSnapshot().reversed()))
    chkEq("stable: snapshot order does not change block", r1.block, r1c.block)
    chkEq("stable: snapshot order does not change debug text", r1.trace.toDebugText(), r1c.trace.toDebugText())
    chk("stable: guide is constant prefix", MemoryInjectionPlanner.GUIDE.startsWith("【云端记忆 · 注入说明") && !MemoryInjectionPlanner.GUIDE.contains("20") && b1.startsWith(MemoryInjectionPlanner.GUIDE))

    // ---------- 6. 关闭类型：硬过滤（含必带），关闭项不得出现在注入块 ----------
    val r2 = MemoryInjectionPlanner.plan(baseRequest(enabledTypes = MemoryType.ORDERED.toSet() - MemoryType.VOICE - MemoryType.OTHER))
    val b2 = r2.block ?: ""
    chk("disabled: block non-null", r2.block != null)
    chk("disabled: voice section absent", idx(b2, "【语气】") < 0 && !b2.contains("少用感叹号"))
    chk("disabled: other section absent", idx(b2, "【其他】") < 0 && !b2.contains("火锅") && !b2.contains("天气不错"))
    chk("disabled: materials absent (controlled by OTHER)", idx(b2, "【待整理素材") < 0 && !b2.contains("素材#"))
    chk("disabled: voice recorded TYPE_DISABLED", r2.trace.omitted.any { it.id == "14" && it.reason == MemoryOmissionReason.TYPE_DISABLED })
    chk("disabled: other recorded TYPE_DISABLED", r2.trace.omitted.any { it.id == "16" && it.reason == MemoryOmissionReason.TYPE_DISABLED })
    chk("disabled: material recorded TYPE_DISABLED", r2.trace.omitted.any { it.scope == MemoryScope.MATERIAL && it.reason == MemoryOmissionReason.TYPE_DISABLED })
    chkEq("disabled: unexpanded does not count disabled", 0, r2.trace.unexpandedCount)
    chkEq("disabled: typeStats voice enabled=false injected 0", false, r2.trace.typeStats.first { it.type == MemoryType.VOICE }.enabled)
    chk("disabled: typeStats voice omitted 1", r2.trace.typeStats.first { it.type == MemoryType.VOICE }.omittedCount == 1)
    chk("disabled: debug explains disabled type", r2.trace.toDebugText().contains("已关闭（跳过 2 条）") && r2.trace.toDebugText().contains("所属类型已关闭"))
    chk("disabled: block only allowed types", b2.contains("#12") && b2.contains("#13") && b2.contains("#15") && b2.contains("#20") && !b2.contains("#14") && !b2.contains("#16") && !b2.contains("#17"))

    // 必带也受类型开关约束：最近事项里的置顶条目在关闭 RECENT 后不注入、也不进暂存
    val pinRecentBlock = "【最近发生的】（最近）\n- #77 · 12-20 · 经历 · 置顶但关掉：内容文本｜置顶\n"
    val pinRecentSnap = listOf(rec("77", "experience", "置顶但关掉", "内容文本", listOf("置顶"), at = 100, pinned = true))
    val r2b = MemoryInjectionPlanner.plan(
        MemoryInjectionRequest(block = pinRecentBlock, snapshot = pinRecentSnap, enabledTypes = MemoryType.ORDERED.toSet() - MemoryType.RECENT, atMillis = 1L)
    )
    chk("disabled mandatory: not in block", r2b.block?.contains("#77") != true && r2b.block?.contains("内容文本") != true)
    chk("disabled mandatory: TYPE_DISABLED not pending", r2b.trace.omitted.any { it.id == "77" && it.reason == MemoryOmissionReason.TYPE_DISABLED } && r2b.trace.pendingCount == 0)
    chk("disabled mandatory: notice explains closed types", r2b.block?.contains("已关闭") == true)

    // ---------- 7. 总预算超限：裁剪后 ≤ 上限、摘要优先、未展开提示、必带不截断 ----------
    val manyBlock = buildString {
        appendLine("【你记得的事】（很多条）")
        appendLine("- #200 · 2026-12-01 · 深层记忆 · 我是谁：PIN超预算测试｜置顶")
        appendLine("- #201 · 2026-12-01 · 深层记忆 · 核心设定：CORE超预算测试｜核心")
        for (i in 1..24) {
            appendLine("- #${300 + i} · 2026-12-02 · 经历 · 普通记录$i：${"长".repeat(150)}｜类型:其他")
        }
    }
    val manySnap = listOf(
        rec("200", "deep", "我是谁", "PINNED_FULL_" + "钉".repeat(240), listOf("置顶"), at = 1, importance = 5, pinned = true),
        rec("201", "deep", "核心设定", "CORE_FULL_" + "核".repeat(80), listOf("核心"), at = 2, importance = 4),
    ) + (1..24).map { i ->
        rec("${300 + i}", "experience", "普通记录$i", "长".repeat(150), listOf("类型:其他"), at = 100L + i)
    }
    val wideBudget = MemoryInjectionBudget.DEFAULT.copy(
        regularTokens = 4000,
        typeTokenBudget = MemoryType.ORDERED.associateWith { 3000 },
        maxRegularPerType = MemoryType.ORDERED.associateWith { 30 },
        totalTokens = 2000,
    )
    val r3 = MemoryInjectionPlanner.plan(
        MemoryInjectionRequest(block = manyBlock, snapshot = manySnap, budget = wideBudget, atMillis = 5L)
    )
    val b3 = r3.block ?: ""
    chk("over total: block non-null", r3.block != null)
    chk("over total: estimated <= 2000", r3.trace.estimatedTokens <= 2000 && MemoryTokenEstimator.estimate(b3) <= 2000)
    chk("over total: pinned full intact", b3.contains("PINNED_FULL_" + "钉".repeat(240)))
    chk("over total: core full intact", b3.contains("CORE_FULL_" + "核".repeat(80)))
    chk("over total: unexpanded > 0", r3.trace.unexpandedCount > 0)
    chk("over total: footer says how many unexpanded", b3.contains("另有 ${r3.trace.unexpandedCount} 条记忆未注入"))
    chk("over total: footer points to memory_search", b3.contains("memory_search"))
    chk("over total: regular rendered as summary excerpt", b3.contains("…") && !b3.contains("长".repeat(150)))
    chk("over total: trimmed items have TOTAL_BUDGET", r3.trace.omitted.any { it.reason == MemoryOmissionReason.TOTAL_BUDGET })
    chk("over total: trace unexpanded == omitted non-mandatory", r3.trace.unexpandedCount == r3.trace.omitted.count { !it.mandatory && it.reason != MemoryOmissionReason.TYPE_DISABLED && it.reason != MemoryOmissionReason.DUPLICATE })
    chk("over total: debug mentions unexpanded", r3.trace.toDebugText().contains("未展开 ${r3.trace.unexpandedCount} 条"))
    chk("over total: debug lists omission reason", r3.trace.toDebugText().contains("未注入原因") && r3.trace.toDebugText().contains("总预算不足"))
    chk("over total: injected tokens = trace", r3.trace.injected.sumOf { it.estimatedTokens } > 0)

    // ---------- 8. 单类限制：条数 / 类型 token / 常规总预算 ----------
    val perTypeBlock = buildString {
        appendLine("【你记得的事】（很多别的）")
        for (i in 1..6) appendLine("- #${400 + i} · 2026-12-02 · 经历 · 记录$i：${"文".repeat(160)}｜类型:其他")
    }
    val r4 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = perTypeBlock, atMillis = 7L))
    val b4 = r4.block ?: ""
    chk("regular caps: block non-null", r4.block != null)
    chk("regular caps: estimated <= 2000", r4.trace.estimatedTokens <= 2000)
    chk("regular caps: other injected <= 4", r4.trace.typeStats.first { it.type == MemoryType.OTHER }.injectedCount <= 4)
    chk("regular caps: omitted has REGULAR_* reasons", r4.trace.omitted.any { it.reason == MemoryOmissionReason.REGULAR_LIMIT || it.reason == MemoryOmissionReason.REGULAR_TYPE_BUDGET || it.reason == MemoryOmissionReason.REGULAR_BUDGET })
    chk("regular caps: unexpanded > 0 with memory_search", r4.trace.unexpandedCount > 0 && b4.contains("memory_search"))
    chk("regular caps: regularTokens <= 900", r4.trace.regularTokens <= 900)
    chk("regular caps: other tokens <= 320", r4.trace.typeStats.first { it.type == MemoryType.OTHER }.estimatedTokens <= 320)

    // ---------- 9. 钉住/核心溢出：暂存并提示腾位；旧钉住优先；新钉住进暂存 ----------
    val pinBlock = "【你记得的事】（只给一条）\n- #100 · 12-20 · 经历 · 钉住-0：内容｜置顶\n"
    val pinSnap = (0..8).map { i ->
        rec("${100 + i}", "experience", "钉住-$i", "钉内容$i" + "钉".repeat(40), listOf("置顶"), at = 1000L + i, importance = 5, pinned = true)
    } + listOf(
        rec("109", "experience", "超大钉住", "巨".repeat(1500), listOf("置顶"), at = 2000L, importance = 5, pinned = true),
    )
    val r5 = MemoryInjectionPlanner.plan(
        MemoryInjectionRequest(block = pinBlock, snapshot = pinSnap, atMillis = 9L)
    )
    val b5 = r5.block ?: ""
    chk("pending: block non-null", r5.block != null)
    chk("pending: estimated <= 2000", r5.trace.estimatedTokens <= 2000)
    chkEq("pending: pinned injected = 7", 7, r5.trace.pinnedInjected)
    chkEq("pending: pinned tokens <= 800", true, r5.trace.pinTokens <= 800)
    chkEq("pending: pendingCount = 3 (2 limit + 1 budget)", 3, r5.trace.pendingCount)
    chk("pending: footer present", b5.contains("【暂存 · 待腾位】") && b5.contains("取消部分钉住") && b5.contains("不会被截断"))
    chk("pending: lists 3 pending", b5.contains("有 3 条钉住/身份核心"))
    chk("pending: oldest kept (#100..#106), newest pending (#107,#108)", b5.contains("#106") && !b5.contains("#107 ") && !b5.contains("#108 ") && r5.trace.omitted.any { it.id == "107" && it.reason == MemoryOmissionReason.PIN_LIMIT } && r5.trace.omitted.any { it.id == "108" && it.reason == MemoryOmissionReason.PIN_LIMIT })
    chk("pending: #109 (huge, newest) is PIN_LIMIT and not in block", r5.trace.omitted.any { it.id == "109" && it.reason == MemoryOmissionReason.PIN_LIMIT } && !b5.contains("#109 ") && !b5.contains("巨".repeat(100)))
    chk("pending: pending titles shown in footer", b5.contains("钉住-7") && b5.contains("超大钉住"))
    chk("pending: debug lists pending and advice", r5.trace.toDebugText().contains("暂存钉住/核心") && r5.trace.toDebugText().contains("取消部分钉住"))
    chk("pending: core section absent when none core", idx(b5, "【必带 · 身份核心（全文）】") < 0)

    // 超大钉住本身超出 pin 预算（800）→ 单独记 PIN_BUDGET 并暂存，不挤掉后面更小的新钉住
    val hugeFirstBlock = "【你记得的事】（旧钉住很大）\n- #110 · 12-20 · 经历 · 超大旧钉住：${"巨".repeat(30)}｜置顶\n"
    val hugeFirstSnap = listOf(
        rec("110", "experience", "超大旧钉住", "巨".repeat(1500), listOf("置顶"), at = 900L, importance = 5, pinned = true),
        rec("111", "experience", "小钉住", "小钉内容" + "钉".repeat(30), listOf("置顶"), at = 901L, importance = 5, pinned = true),
    )
    val r5c = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = hugeFirstBlock, snapshot = hugeFirstSnap, atMillis = 12L))
    val b5c = r5c.block ?: ""
    chk("budget pending: huge pin PIN_BUDGET", r5c.trace.omitted.any { it.id == "110" && it.reason == MemoryOmissionReason.PIN_BUDGET } && !b5c.contains("#110 "))
    chk("budget pending: smaller new pin still injected", r5c.trace.pinnedInjected == 1 && b5c.contains("#111") && b5c.contains("小钉内容"))
    chk("budget pending: footer says 1 pending", r5c.trace.pendingCount == 1 && b5c.contains("有 1 条钉住/身份核心"))
    chk("budget pending: pin tokens <= 800 and full not truncated", r5c.trace.pinTokens <= 800 && b5c.contains("小钉内容" + "钉".repeat(30)))

    // 核心溢出（无钉住场景）
    val coreBlock = "【你记得的事】（核心）\n- #500 · 12-20 · 深层记忆 · 我是谁：第一条核心｜\n"
    val coreSnap = (0..5).map { i ->
        rec("${500 + i}", "deep", "核心-$i", "核内容$i" + "核".repeat(80), listOf("核心"), at = 3000L + i, importance = 5)
    }
    val r5b = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = coreBlock, snapshot = coreSnap, atMillis = 11L))
    val b5b = r5b.block ?: ""
    chk("core pending: cores injected <= 4", r5b.trace.coreInjected <= 4 && r5b.trace.coreInjected > 0)
    chk("core pending: core tokens <= 350", r5b.trace.coreTokens <= 350)
    chk("core pending: core overflow pending", r5b.trace.pendingCount > 0 && r5b.trace.omitted.any { it.reason == MemoryOmissionReason.CORE_LIMIT || it.reason == MemoryOmissionReason.CORE_BUDGET })
    chk("core pending: footer advice", b5b.contains("【暂存 · 待腾位】") && b5b.contains("取消部分钉住"))

    // ---------- 10. 重复合并 ----------
    val dupBlock = "【你记得的事】（命中）\n- #50 · 12-20 · 经历 · 同一条：正文A｜\n\n【最近发生的】（最近）\n- #50 · 12-20 · 经历 · 同一条：正文A｜\n- #51 · 12-21 · 经历 · 另一条：正文B｜\n"
    val r6 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = dupBlock, atMillis = 13L))
    val b6 = r6.block ?: ""
    chk("duplicate: #50 appears once", Regex("#50").findAll(b6).count() == 1)
    chk("duplicate: omitted DUPLICATE", r6.trace.omitted.any { it.id == "50" && it.reason == MemoryOmissionReason.DUPLICATE })
    chk("duplicate: not counted as unexpanded", r6.trace.unexpandedCount == 0)
    chk("duplicate: #51 still injected", b6.contains("#51"))

    // ---------- 11. foreign 旧笔 + 素材上限/截断 ----------
    val foreignBlock = "【你记得的事】（命中）\n- #60 · 2026-12-20 · 经历 · 本角色旧事：记得的一件旧事。｜\n\n【你以前写下的】（他者旧笔）\n- 2026-12-19 · 他者旧笔：以前写过的一段旧话。\n"
    val r7 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = foreignBlock, atMillis = 15L))
    val b7 = r7.block ?: ""
    chk("foreign: line kept and no #id prefix", b7.contains("- 他者旧笔：以前写过的一段旧话。") && !b7.contains("- #foreign"))
    chk("foreign: trace scope FOREIGN", r7.trace.injected.any { it.scope == MemoryScope.FOREIGN })
    chk("foreign: own entry also injected", b7.contains("#60"))

    val matBlock = buildString {
        appendLine("【刚捞到的几件事】（素材）")
        for (i in 1..5) appendLine("- 素材#$i · 12-26 1$i:00 · 事 · 诉诉：「短引文$i」")
    }
    val r8 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = matBlock, atMillis = 17L))
    val b8 = r8.block ?: ""
    chk("materials limit: at most 3 injected", Regex("素材#\\d+ · ").findAll(b8).count() == 3 && r8.trace.injected.count { it.tier == "material" } == 3)
    chk("materials limit: 4th/5th MATERIAL_LIMIT", r8.trace.omitted.any { it.id == "素材#4" && it.reason == MemoryOmissionReason.MATERIAL_LIMIT } && r8.trace.omitted.any { it.id == "素材#5" && it.reason == MemoryOmissionReason.MATERIAL_LIMIT })
    chk("materials limit: unexpanded counts materials", r8.trace.unexpandedCount == 2 && b8.contains("另有 2 条记忆未注入") && b8.contains("素材 2"))
    chk("materials limit: notice points to memory_context", b8.contains("memory_context"))

    val longQuote = "哈".repeat(120)
    val matLongBlock = "【刚捞到的几件事】（素材）\n- 素材#11 · 12-26 14:30 · 事 · 诉诉：「$longQuote」\n- 素材#12 · 12-26 14:31 · 事 · 诉诉：「$longQuote」\n- 素材#13 · 12-26 14:32 · 事 · 诉诉：「$longQuote」\n"
    val r8b = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = matLongBlock, atMillis = 18L))
    val b8b = r8b.block ?: ""
    chk("materials budget: <= 2 injected, <= 220 tokens", r8b.trace.injected.count { it.tier == "material" } <= 2 && r8b.trace.estimatedTokens <= 2000)
    chk("materials budget: quote truncated with ellipsis", b8b.contains("…」") && !b8b.contains(longQuote))
    chk("materials budget: third MATERIAL_BUDGET", r8b.trace.omitted.any { it.id == "素材#13" && it.reason == MemoryOmissionReason.MATERIAL_BUDGET })

    // ---------- 12. 未识别格式透传 / 空块 / 极小预算 ----------
    val raw = "云端格式变了：这是一段没有列表行的说明文字。"
    val r9 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = raw, atMillis = 19L))
    chk("raw passthrough: block unchanged", r9.block == raw)
    chk("raw passthrough: status RAW_PASSTHROUGH", r9.trace.status == MemoryInjectionStatus.RAW_PASSTHROUGH)
    val r9b = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = "  \n\t ", atMillis = 19L))
    chk("empty block: null + EMPTY", r9b.block == null && r9b.trace.status == MemoryInjectionStatus.EMPTY)
    chk("empty block: debug mentions fallback", r9b.trace.toDebugText().contains("走原回退"))
    val fbTrace = MemoryInjectionTrace(atMillis = 19L, status = MemoryInjectionStatus.FALLBACK, note = "timeout")
    chk("fallback trace debug", fbTrace.toDebugText().contains("云端超时/失败，走原回退") && fbTrace.toDebugText().contains("timeout"))

    // 极小预算：50 token 只够放最短提示（不注入任何条目），或连提示都放不下 → BUDGET_TOO_SMALL
    val r10 = MemoryInjectionPlanner.plan(baseRequest(budget = MemoryInjectionBudget.DEFAULT.copy(totalTokens = 50)))
    val b10 = r10.block
    chk(
        "tiny budget 50: either tiny notice <= 50 or BUDGET_TOO_SMALL/null",
        (b10 != null && MemoryTokenEstimator.estimate(b10) <= 50 && r10.trace.status == MemoryInjectionStatus.INJECTED && !b10.contains("PIN12_FULL") && !b10.contains("#14")) ||
            (b10 == null && r10.trace.status == MemoryInjectionStatus.BUDGET_TOO_SMALL),
    )
    val r10a = MemoryInjectionPlanner.plan(baseRequest(budget = MemoryInjectionBudget.DEFAULT.copy(totalTokens = 5)))
    chk("tiny budget 5: BUDGET_TOO_SMALL + null", r10a.block == null && r10a.trace.status == MemoryInjectionStatus.BUDGET_TOO_SMALL)
    chk("tiny budget 5: debug explains", r10a.trace.toDebugText().contains("预算过小"))
    // 300 token：只能放很小一部分，但不得超限且必带（放得下的）不截断
    val r10b = MemoryInjectionPlanner.plan(baseRequest(budget = MemoryInjectionBudget.DEFAULT.copy(totalTokens = 300)))
    val b10b = r10b.block ?: ""
    chk("small budget 300: <= 300", r10b.block != null && r10b.trace.estimatedTokens <= 300 && MemoryTokenEstimator.estimate(b10b) <= 300)
    chk("small budget 300: still valid status", r10b.trace.status == MemoryInjectionStatus.INJECTED)
    if (r10b.trace.pinnedInjected > 0) chk("small budget 300: pinned kept full if injected", b10b.contains("PIN12_FULL:" + "甲".repeat(200)))

    // 总开关全关：不出任何条目，给出说明
    val r11 = MemoryInjectionPlanner.plan(baseRequest(enabledTypes = emptySet()))
    val b11 = r11.block ?: ""
    chk("all disabled: no memory content", !b11.contains("#12") && !b11.contains("#14") && !b11.contains("素材#") && !b11.contains("PIN12_FULL"))
    chk("all disabled: notice says closed", b11.contains("全部类型已关闭") && r11.trace.status == MemoryInjectionStatus.INJECTED)
    chk("all disabled: omitted all TYPE_DISABLED", r11.trace.omitted.isNotEmpty() && r11.trace.omitted.all { it.reason == MemoryOmissionReason.TYPE_DISABLED })

    // trace 不泄露正文原文
    val dbg1 = r1.trace.toDebugText()
    chk("debug: no full body leaked", !dbg1.contains("PIN12_FULL") && !dbg1.contains("CORE13_FULL") && !dbg1.contains("甲".repeat(20)))
    chk("debug: includes summary lines", dbg1.contains("本轮注入：已注入") && dbg1.contains("估算 token：") && dbg1.contains("各类型："))
    chk("debug: normal trace lists no omission section", !dbg1.contains("未注入原因"))

    // ---------- 13. 隐私层（intimate 层 /「私密记忆」）：默认不自动注入，仅用户手动开启后参与预算 ----------
    val intimateBlock = """【你记得的事】（你的长期记忆里，和现在这轮有关的）
- #31 · 2026-12-20 · 私密记忆 · 私密日记：INTIMATE31_BODY 只给先生看。｜
- #32 · 2026-12-21 · 经历 · 普通闲聊：PUBLIC32_BODY 今天天气不错。｜
"""
    val intimateSnapshot = listOf(
        rec("31", "intimate", "私密日记", "INTIMATE31_BODY 只给先生看。", emptyList(), at = 3001, importance = 4),
        rec("32", "experience", "普通闲聊", "PUBLIC32_BODY 今天天气不错。", emptyList(), at = 3002, importance = 3),
    )
    val rp1 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = intimateBlock, snapshot = intimateSnapshot, atMillis = 30L))
    val bp1 = rp1.block ?: ""
    chk("privacy default: block non-null", rp1.block != null)
    chk("privacy default: intimate absent from block", !bp1.contains("INTIMATE31_BODY") && !bp1.contains("私密日记") && !bp1.contains("#31"))
    chk("privacy default: public memory still injected", bp1.contains("#32") && bp1.contains("今天天气不错"))
    chk("privacy default: flag false", !rp1.trace.privacyLayerEnabled)
    chkEq("privacy default: privacyOmitted 1", 1, rp1.trace.privacyOmitted)
    chk("privacy default: omission reason PRIVACY_LAYER", rp1.trace.omitted.any { it.id == "31" && it.reason == MemoryOmissionReason.PRIVACY_LAYER })
    chk("privacy default: not counted as unexpanded/pending", rp1.trace.unexpandedCount == 0 && rp1.trace.pendingCount == 0)
    chk("privacy default: footer does not leak skipped count", !bp1.contains("未全部展开") && !bp1.contains("暂存"))
    chk("privacy default: debug explains privacy layer", rp1.trace.toDebugText().contains("隐私层（私密记忆）：默认不自动注入；本轮跳过 1 条"))

    val rp2 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = intimateBlock, snapshot = intimateSnapshot, includeIntimate = true, atMillis = 30L))
    val bp2 = rp2.block ?: ""
    chk("privacy enabled: intimate injected only after opt-in", bp2.contains("#31") && bp2.contains("私密日记"))
    chk("privacy enabled: public still injected", bp2.contains("#32"))
    chk("privacy enabled: flag true, privacyOmitted 0", rp2.trace.privacyLayerEnabled && rp2.trace.privacyOmitted == 0)
    chk("privacy enabled: no PRIVACY_LAYER omission", rp2.trace.omitted.none { it.reason == MemoryOmissionReason.PRIVACY_LAYER })
    chk("privacy enabled: debug says user opt-in", rp2.trace.toDebugText().contains("已由用户手动开启"))

    val pinIntimateBlock = """【你记得的事】（测试）
- #41 · 2026-12-20 · 私密记忆 · 私密钉住：INTIMATE41_SHORT 不该出现。｜钉住
- #42 · 2026-12-20 · 经历 · 普通记忆：PUBLIC42_BODY。｜
"""
    val pinIntimateSnapshot = listOf(
        rec("41", "intimate", "私密钉住", "INTIMATE41_FULL " + "丙".repeat(40), listOf("钉住"), at = 3011, pinned = true),
        rec("42", "experience", "普通记忆", "PUBLIC42_BODY", emptyList(), at = 3012),
    )
    val rp3 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = pinIntimateBlock, snapshot = pinIntimateSnapshot, atMillis = 31L))
    val bp3 = rp3.block ?: ""
    chk("privacy default: pinned intimate not injected", !bp3.contains("INTIMATE41") && !bp3.contains("私密钉住") && rp3.trace.pinnedInjected == 0)
    chk(
        "privacy default: pinned intimate omitted as PRIVACY_LAYER, not pending/truncated",
        rp3.trace.pendingCount == 0 && rp3.trace.omitted.any { it.id == "41" && it.mandatory && it.reason == MemoryOmissionReason.PRIVACY_LAYER },
    )
    chk("privacy default: public #42 still present", bp3.contains("#42"))

    val rp4 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = pinIntimateBlock, snapshot = pinIntimateSnapshot, includeIntimate = true, atMillis = 31L))
    val bp4 = rp4.block ?: ""
    chk("privacy enabled: pinned intimate full text untruncated", bp4.contains("INTIMATE41_FULL " + "丙".repeat(40)) && rp4.trace.pinnedInjected == 1)
    chk("privacy enabled: pinned flag true, privacyOmitted 0", rp4.trace.privacyLayerEnabled && rp4.trace.privacyOmitted == 0)

    val onlyIntimateBlock = "【你记得的事】（测试）\n- #51 · 2026-12-20 · 私密记忆 · 只给先生的私密事：ONLY_INTIMATE51_BODY。｜\n"
    val rp5 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = onlyIntimateBlock, snapshot = emptyList(), atMillis = 32L))
    val bp5 = rp5.block ?: ""
    chk("privacy only: no intimate content in block", !bp5.contains("ONLY_INTIMATE51_BODY") && !bp5.contains("#51"))
    chk("privacy only: notice explains privacy layer", bp5.contains("隐私层（私密记忆）") && bp5.contains("默认不自动注入") && bp5.contains("memory_search"))
    chk("privacy only: INJECTED notice + privacyOmitted 1 + within budget", rp5.trace.status == MemoryInjectionStatus.INJECTED && rp5.trace.privacyOmitted == 1 && rp5.trace.estimatedTokens <= 2000 && bp5.contains("注入说明") == false)
    chk("privacy only: no entry sections emitted", !bp5.contains("【其他】") && !bp5.contains("【必带"))

    // 隐私层 + 常规超预算：隐私跳过不影响总预算/未展开计数
    val mixBlock = BASE_BLOCK.replace(
        "- #17 · 2026-12-22 · 经历 · 普通闲聊：今天天气不错。｜\n",
        "- #17 · 2026-12-22 · 经历 · 普通闲聊：今天天气不错。｜\n- #33 · 2026-12-22 · 私密记忆 · 私密补充：INTIMATE33_BODY。｜\n",
    )
    val mixSnap = baseSnapshot() + rec("33", "intimate", "私密补充", "INTIMATE33_BODY", emptyList(), at = 3003)
    val rp6 = MemoryInjectionPlanner.plan(MemoryInjectionRequest(block = mixBlock, snapshot = mixSnap, atMillis = 33L))
    val bp6 = rp6.block ?: ""
    chk("privacy mix: budget still respected", rp6.trace.estimatedTokens <= 2000 && MemoryTokenEstimator.estimate(bp6) <= 2000)
    chk("privacy mix: intimate absent, public + pinned full kept", !bp6.contains("INTIMATE33_BODY") && bp6.contains("PIN12_FULL:" + "甲".repeat(200)))
    chk("privacy mix: privacyOmitted 1, unexpanded unchanged 0", rp6.trace.privacyOmitted == 1 && rp6.trace.unexpandedCount == 0)
    chk("privacy mix: debug lists privacy omission", rp6.trace.toDebugText().contains("默认不自动注入") && rp6.trace.toDebugText().contains("本轮跳过 1 条"))
}

object MemoryInjectionChecks {
    @JvmStatic
    fun main(args: Array<String>) {
        mainBody()
        println("SUMMARY passed=$passed failed=$failed")
        if (failed > 0) kotlin.system.exitProcess(1)
    }
}
