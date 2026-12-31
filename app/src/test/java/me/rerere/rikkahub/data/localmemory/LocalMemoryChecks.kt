package me.rerere.rikkahub.data.localmemory

import kotlin.system.exitProcess

/**
 * 本机长期记忆纯逻辑自检（不依赖 Android / JUnit / 数据库）。
 *
 * 可用两种方式运行：
 * 1. JUnit：[LocalMemoryStoreLogicTest] 调用 [runAll]。
 * 2. 命令行：把 data/localmemory 下的纯 Kotlin 文件（排除 Android 存储/IO 文件）与本文件一起交给 kotlinc，
 *    运行 `me.rerere.rikkahub.data.localmemory.LocalMemoryChecksKt`。
 */
object LocalMemoryChecks {
    private var passed = 0
    private var failed = 0
    private val failures = ArrayList<String>()

    private fun check(name: String, block: () -> Unit) {
        try {
            block()
            passed++
            println("PASS  $name")
        } catch (t: Throwable) {
            failed++
            val message = "${t::class.simpleName}: ${t.message}"
            failures.add("$name -> $message")
            println("FAIL  $name -> $message")
        }
    }

    private fun expect(condition: Boolean, message: String) {
        if (!condition) throw AssertionError(message)
    }

    private fun expectError(error: LocalMemoryError, block: () -> Unit) {
        try {
            block()
        } catch (e: LocalMemoryException) {
            expect(e.error == error, "期望错误 $error，实际 ${e.error}")
            return
        }
        throw AssertionError("期望抛出 LocalMemoryException($error)，但没有抛出")
    }

    private fun entry(
        id: String,
        content: String,
        assistantId: String = "a1",
        summary: String = LocalMemoryText.deriveSummary(content),
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        pinnedAt: Long = 0L,
        important: Boolean = false,
        status: LocalMemoryStatus = LocalMemoryStatus.ACTIVE,
        updatedAt: Long = 0L,
        createdAt: Long = 0L,
        isPrivate: Boolean = false,
        sourceConversationId: String? = null,
        version: Int = 1,
        hitCount: Int = 0,
    ): LocalMemoryEntry = LocalMemoryEntry(
        id = id,
        assistantId = assistantId,
        content = content,
        summary = summary,
        tags = tags,
        pinned = pinned,
        important = important,
        version = version,
        status = status,
        source = LocalMemoryPolicy.SOURCE_MODEL,
        createdAt = createdAt,
        updatedAt = updatedAt,
        pinnedAt = pinnedAt,
        hitCount = hitCount,
        isPrivate = isPrivate,
        sourceConversationId = sourceConversationId,
    )

    private fun hit(entry: LocalMemoryEntry, matchedTerms: Int = 1, semantic: Double = 0.0): LocalMemoryHit =
        LocalMemoryHit(
            entry = entry,
            source = if (semantic > 0.0) LocalMemoryMatchSource.KEYWORD_AND_SEMANTIC else LocalMemoryMatchSource.KEYWORD,
            keywordScore = 1.0,
            matchedTerms = matchedTerms,
            semanticScore = semantic,
            fusedScore = 0.02,
        )

    private fun cp(value: String): Int = value.codePointCount(0, value.length)

    @JvmStatic
    fun main(args: Array<String>) {
        val result = runAll()
        if (result.isNotEmpty()) {
            println("FAILED (${result.size}):")
            result.forEach { println("  - $it") }
            exitProcess(1)
        }
    }

    fun runAll(): List<String> {
        passed = 0
        failed = 0
        failures.clear()
        checkText()
        checkMutations()
        checkPolicy()
        checkActions()
        checkKeyword()
        checkFusion()
        checkPlanner()
        println("SUMMARY passed=$passed failed=$failed")
        return failures.toList()
    }

    // ------------------------------------------------------------------ 文本

    private fun checkText() = check("text: 码点安全截断/摘要/标签/正文校验") {
        val emoji = "😀"
        expect(cp(emoji) == 1 && emoji.length == 2, "emoji 应为 1 码点 2 UTF-16 单元")
        expect(LocalMemoryText.codepointLength("a😀b") == 3, "码点长度")

        expect(LocalMemoryText.takeCodePoints("abcdef", 3) == "abc", "简单截断")
        expect(LocalMemoryText.takeCodePoints("abc", 3) == "abc", "恰好等于上限不截断")
        expect(LocalMemoryText.takeCodePoints("abcdef", 3, "…") == "ab…", "带省略号截断")
        expect(LocalMemoryText.takeCodePoints("abcdef", 1, "…") == "…", "上限小于等于省略号")
        expect(LocalMemoryText.takeCodePoints("abcdef", 0) == "", "上限 0")
        expect(LocalMemoryText.takeCodePoints("abcdef", -1) == "", "负上限按 0")
        expect(LocalMemoryText.takeCodePoints("😀😀😀", 2) == "😀😀", "emoji 截断不切代理对")
        expect(LocalMemoryText.takeCodePoints("😀😀😀", 2, "…") == "😀…", "emoji + 省略号")

        expect(LocalMemoryText.collapseWhitespace("  a\t\n b\u3000c  ") == "a b c", "折叠空白")
        expect(LocalMemoryText.deriveSummary("x".repeat(80)) == "x".repeat(80), "80 码点不截断")
        val derived = LocalMemoryText.deriveSummary("x".repeat(81))
        expect(cp(derived) == 80 && derived.endsWith("…"), "81 码点摘要应为 79+…")
        expect(LocalMemoryText.deriveSummary("") == "", "空摘要")

        expect(LocalMemoryText.normalizeContent("  你好  ") == "你好", "正文去首尾空白")
        expectError(LocalMemoryError.INVALID_ARGUMENT) { LocalMemoryText.normalizeContent("   ") }
        expectError(LocalMemoryError.INVALID_ARGUMENT) { LocalMemoryText.normalizeContent("x".repeat(8001)) }
        expect(LocalMemoryText.normalizeContent("x".repeat(8000)).length == 8000, "8000 字允许")
        expect(LocalMemoryText.normalizeContent("😀".repeat(8000)).length == 16000, "emoji 按码点计 8000 允许")

        expect(LocalMemoryText.normalizeSummary(null) == "", "null 摘要")
        expect(LocalMemoryText.normalizeSummary("   ") == "", "空白摘要")
        expect(cp(LocalMemoryText.normalizeSummary("摘".repeat(500))) == 400, "摘要最长 400 码点")

        val tags = LocalMemoryText.normalizeTags(
            listOf(" #咖啡 ", "#Coffee", "coffee", "", "  ", "日常", "咖啡", "a".repeat(40)) + (1..20).map { "t$it" },
        )
        expect(tags.size == LocalMemoryLimits.MAX_TAGS, "标签最多 12 个，实际 ${tags.size}")
        expect(tags[0] == "咖啡" && tags[1] == "Coffee", "标签去 # 且大小写不敏感去重：$tags")
        expect(tags.none { it == "coffee" }, "重复标签应被去掉")
        expect(tags.any { cp(it) <= 24 }, "标签长度上限")
        expect(LocalMemoryText.splitTags("咖啡、日常 #猫,健身；健康").toSet() == setOf("咖啡", "日常", "猫", "健身", "健康"), "分割标签")

        expect(LocalMemoryText.normalizeQuery("  咖啡  ") == "咖啡", "查询去空白")
        expectError(LocalMemoryError.INVALID_ARGUMENT) { LocalMemoryText.normalizeQuery("  ") }
        expectError(LocalMemoryError.INVALID_ARGUMENT) { LocalMemoryText.normalizeId(" ") }
        expect(LocalMemoryText.normalizeId(" abc ") == "abc", "id 去空白")
    }

    // ------------------------------------------------------------------ 更新补丁

    private fun checkMutations() = check("mutations: 自动摘要/自定义摘要/状态校验") {
        val base = entry("m1", "旧正文内容", summary = "自定义摘要", tags = listOf("旧"), pinned = false, important = false)

        // 只改正文且摘要是自定义 → 摘要保持
        val custom = LocalMemoryMutations.applyPatch(base, LocalMemoryPatch(content = "新的正文"))
        expect(custom.content == "新的正文", "正文更新")
        expect(custom.summary == "自定义摘要", "自定义摘要不随正文自动变化")
        expect(custom.changed, "正文变化应 changed")

        // 自动摘要（等于旧正文派生）→ 跟随新正文
        val auto = entry("m2", "旧正文内容", summary = LocalMemoryText.deriveSummary("旧正文内容"))
        val autoOut = LocalMemoryMutations.applyPatch(auto, LocalMemoryPatch(content = "新的正文内容"))
        expect(autoOut.summary == LocalMemoryText.deriveSummary("新的正文内容"), "自动摘要跟随正文")

        // 清空摘要 → 按新正文重算
        val cleared = LocalMemoryMutations.applyPatch(base, LocalMemoryPatch(summary = "  ", content = "另一个正文"))
        expect(cleared.summary == LocalMemoryText.deriveSummary("另一个正文"), "空摘要重算")

        // 显式摘要
        val explicit = LocalMemoryMutations.applyPatch(base, LocalMemoryPatch(summary = " 新摘要 "))
        expect(explicit.summary == "新摘要", "显式摘要规范化")

        // 未变 → changed=false
        val same = LocalMemoryMutations.applyPatch(base, LocalMemoryPatch(content = "旧正文内容", tags = listOf("旧")))
        expect(!same.changed, "相同补丁不应 changed")

        // 状态 / 布尔字段
        val toggled = LocalMemoryMutations.applyPatch(
            base,
            LocalMemoryPatch(pinned = true, important = true, isPrivate = true, status = LocalMemoryStatus.PAUSED, tags = listOf("新", "#新")),
        )
        expect(toggled.pinned && toggled.important && toggled.isPrivate, "布尔字段更新")
        expect(toggled.status == LocalMemoryStatus.PAUSED, "暂停状态")
        expect(toggled.tags == listOf("新"), "标签去重后更新")

        expectError(LocalMemoryError.INVALID_ARGUMENT) {
            LocalMemoryMutations.applyPatch(base, LocalMemoryPatch(status = LocalMemoryStatus.DELETED))
        }
        expectError(LocalMemoryError.INVALID_ARGUMENT) {
            LocalMemoryMutations.applyPatch(base, LocalMemoryPatch(content = "   "))
        }
        val deleted = base.copy(status = LocalMemoryStatus.DELETED)
        expectError(LocalMemoryError.NOT_FOUND) {
            LocalMemoryMutations.applyPatch(deleted, LocalMemoryPatch(content = "新内容"))
        }
    }

    // ------------------------------------------------------------------ 权限

    private fun checkPolicy() = check("policy: 助手隔离/写入默认关/只读/跨助手/私密") {
        fun gate(
            action: LocalMemoryAction,
            current: String? = "a",
            target: String? = null,
            write: Boolean = false,
            cross: Boolean = false,
            readOnly: Boolean = true,
        ) = LocalMemoryPolicy.check(
            action = action,
            currentAssistantId = current,
            targetAssistantId = target,
            writeEnabled = write,
            crossAssistantReadEnabled = cross,
            sessionReadOnly = readOnly,
        )

        expect(gate(LocalMemoryAction.READ, current = null).error == LocalMemoryError.ASSISTANT_SCOPE_REQUIRED, "无助手读拒绝")
        expect(gate(LocalMemoryAction.STORE, current = " ").error == LocalMemoryError.ASSISTANT_SCOPE_REQUIRED, "空白助手写拒绝")

        // 写入默认关：即使会话可写、开关未开也拒绝
        expect(gate(LocalMemoryAction.STORE, write = false, readOnly = false).error == LocalMemoryError.LOCAL_MEMORY_DISABLED, "写开关默认关")
        expect(gate(LocalMemoryAction.UPDATE, write = false, readOnly = false).error == LocalMemoryError.LOCAL_MEMORY_DISABLED, "update 同样需开关")
        expect(gate(LocalMemoryAction.DELETE, write = false, readOnly = false).error == LocalMemoryError.LOCAL_MEMORY_DISABLED, "delete 同样需开关")
        expect(gate(LocalMemoryAction.RESTORE, write = false, readOnly = false).error == LocalMemoryError.LOCAL_MEMORY_DISABLED, "restore 同样需开关")

        // 只读会话拒绝写入（即使开关打开）
        expect(gate(LocalMemoryAction.STORE, write = true, readOnly = true).error == LocalMemoryError.READONLY_SESSION, "只读会话拒写")
        expect(gate(LocalMemoryAction.STORE, write = true, readOnly = false).allowed, "开关开启+可写会话允许")
        expect(gate(LocalMemoryAction.UPDATE, write = true, readOnly = false).allowed, "update 允许")
        expect(gate(LocalMemoryAction.DELETE, write = true, readOnly = false).allowed, "delete 允许")
        expect(gate(LocalMemoryAction.RESTORE, write = true, readOnly = false).allowed, "restore 允许")

        // 跨助手：写入永远拒绝；读默认拒绝，开关开启后才允许
        expect(gate(LocalMemoryAction.STORE, target = "b", write = true, readOnly = false).error == LocalMemoryError.CROSS_ASSISTANT_DENIED, "跨助手写拒绝")
        expect(
            gate(LocalMemoryAction.STORE, target = "b", write = true, readOnly = false, cross = true).error == LocalMemoryError.CROSS_ASSISTANT_DENIED,
            "跨助手写即使开了跨助手读也拒绝",
        )
        expect(gate(LocalMemoryAction.READ, target = "b").error == LocalMemoryError.CROSS_ASSISTANT_DENIED, "跨助手读默认拒绝")
        expect(gate(LocalMemoryAction.READ, target = "b", cross = true).allowed, "跨助手读开关开启后允许")
        expect(gate(LocalMemoryAction.READ, target = "b", write = true, readOnly = false).error == LocalMemoryError.CROSS_ASSISTANT_DENIED, "写开关不等于跨助手读开关")
        expect(gate(LocalMemoryAction.LIST, target = "b").error == LocalMemoryError.CROSS_ASSISTANT_DENIED, "list 跨助手默认拒绝")
        expect(gate(LocalMemoryAction.SEARCH, target = "b", cross = true).allowed, "search 跨助手允许")
        expect(gate(LocalMemoryAction.HISTORY, target = "b", cross = true).allowed, "history 跨助手允许")

        // 读自己永远允许（不受写开关/只读会话影响）
        expect(gate(LocalMemoryAction.READ, write = false, readOnly = true).allowed, "读自己默认允许")
        expect(gate(LocalMemoryAction.HISTORY, write = false, readOnly = true).allowed, "读自己的历史允许")
        expect(gate(LocalMemoryAction.SEARCH, write = false, readOnly = true).allowed, "搜索自己允许")
        expect(gate(LocalMemoryAction.LIST, write = false, readOnly = true).allowed, "列表自己允许")

        // target 为空/空白等价于当前助手
        expect(gate(LocalMemoryAction.STORE, target = "  ", write = true, readOnly = false).allowed, "空白 target 按当前助手")

        // 私密可见性
        val privateEntry = entry("p", "私密", isPrivate = true)
        val fromPrivateChat = entry("q", "来自私密会话", sourceConversationId = "conv-private")
        val normal = entry("n", "普通")
        expect(!LocalMemoryPolicy.isVisibleToModel(privateEntry, emptySet()), "私密条目不参与自动路径")
        expect(!LocalMemoryPolicy.isVisibleToModel(fromPrivateChat, setOf("conv-private")), "私密会话来源不参与自动路径")
        expect(LocalMemoryPolicy.isVisibleToModel(fromPrivateChat, emptySet()), "非私密会话集合下可见（普通会话）")
        expect(LocalMemoryPolicy.isVisibleToModel(normal, setOf("conv-private")), "普通条目可见")
        expect(LocalMemoryPolicy.isVisibleToModel(entry("r", "无来源"), emptySet()), "无来源会话可见")
    }

    private fun checkActions() = check("actions: 线名解析与写动作分类") {
        expect(LocalMemoryAction.fromWire(" STORE ") == LocalMemoryAction.STORE, "大小写/空白容错")
        expect(LocalMemoryAction.fromWire("read") == LocalMemoryAction.READ, "read")
        expect(LocalMemoryAction.fromWire("nope") == null, "未知动作")
        expect(LocalMemoryAction.fromWire(null) == null, "null 动作")
        expect(LocalMemoryAction.entries.filter { it.isWrite }.map { it.wire }.toSet() == setOf("store", "update", "delete", "restore"), "写动作集合")
        expect(LocalMemoryAction.entries.filterNot { it.isWrite }.map { it.wire }.toSet() == setOf("read", "history", "search", "list"), "读动作集合")
        expect(LocalMemoryStatus.fromWire("Active") == LocalMemoryStatus.ACTIVE, "状态解析")
        expect(LocalMemoryStatus.fromWire("bogus") == null, "未知状态")
    }

    // ------------------------------------------------------------------ 关键词

    private fun checkKeyword() = check("keyword: 分词/打分/回退命中") {
        val coffee = entry("k1", "每天早上喝一杯咖啡", summary = "早晨习惯", tags = listOf("咖啡"))
        val gym = entry("k2", "周末去健身", summary = "运动", tags = listOf("健身"))
        val allergy = entry("k3", "对芒果过敏", summary = "身体", tags = listOf("过敏", "健康"))

        val tokens = LocalMemoryKeyword.queryTokens("我喜欢喝咖啡")
        expect("咖啡" in tokens, "CJK 二元组应包含 咖啡：$tokens")
        expect("喜欢" in tokens, "CJK 二元组应包含 喜欢：$tokens")
        expect(LocalMemoryKeyword.queryTokens("什么").isEmpty(), "停用词 → 空")
        expect(LocalMemoryKeyword.queryTokens("的了吗").isEmpty(), "纯虚词 → 空")
        expect("我的" !in LocalMemoryKeyword.queryTokens("我的咖啡"), "双虚词二元组应过滤")
        expect(LocalMemoryKeyword.queryTokens("I love coffee").containsAll(listOf("love", "coffee")), "ASCII 单词")
        expect("the" !in LocalMemoryKeyword.queryTokens("the coffee"), "ASCII 停用词过滤")
        expect(LocalMemoryKeyword.queryTokens("咖啡咖啡").count { it == "咖啡" } == 1, "词项去重")

        val ranked = LocalMemoryKeyword.rank("咖啡", listOf(coffee, gym, allergy))
        expect(ranked.size == 1 && ranked[0].entry.id == "k1", "只命中咖啡条目：${ranked.map { it.entry.id }}")
        expect(ranked[0].matchedTerms == 1, "命中 1 个词项")
        expect(ranked[0].score > 0.0, "分数为正")

        val natural = LocalMemoryKeyword.rank("我每天早上喝咖啡", listOf(gym, coffee))
        expect(natural.firstOrNull()?.entry?.id == "k1", "自然句命中咖啡")

        expect(LocalMemoryKeyword.rank("猫咪", listOf(coffee, gym, allergy)).isEmpty(), "无关查询无命中")
        expect(LocalMemoryKeyword.rank("   ", listOf(coffee)).isEmpty(), "空白查询无命中")

        // 标签权重 > 仅正文/摘要命中
        val tagOnly = entry("t", "无关正文", tags = listOf("咖啡"))
        val contentOnly = entry("c", "这里讲咖啡但标签无关", tags = listOf("饮料"))
        val weighted = LocalMemoryKeyword.rank("咖啡", listOf(contentOnly, tagOnly))
        expect(weighted.first().entry.id == "t", "标签命中应排在内容命中前：${weighted.map { it.entry.id }}")

        // 命中多次
        val multi = entry("m", "咖啡、咖啡、还是咖啡；另外健身", tags = listOf("咖啡"))
        expect(LocalMemoryKeyword.matchedTerms("咖啡 健身", multi) == 2, "matchedTerms 应为 2")
        val multiRanked = LocalMemoryKeyword.rank("咖啡 健身", listOf(multi))
        expect(multiRanked.single().matchedTerms == 2, "rank 的 matchedTerms 应为 2")
        val single = entry("s", "只提到咖啡一次", tags = listOf("咖啡"))
        val multiHit = LocalMemoryKeyword.rank("咖啡 健身", listOf(single, multi))
        expect(multiHit.first().entry.id == "m", "命中两个词项应排在只命中一个之前")
        expect(multiHit.last().matchedTerms == 1, "单次命中 matchedTerms=1")

        // 重复出现加分但不无限
        val once = entry("o1", "咖啡", summary = "")
        val thrice = entry("o2", "咖啡 咖啡 咖啡 咖啡 咖啡", summary = "")
        val r = LocalMemoryKeyword.rank("咖啡", listOf(once, thrice))
        expect(r.first().entry.id == "o2", "高频词加分")
        expect(r.first().score - r.last().score == LocalMemoryKeyword.REPEAT_WEIGHT * 3, "重复加分封顶 3 次")

        // 摘要命中：无自定义摘要时以自动摘要（内容前 80 字）兜底命中远距离关键词
        val far = entry("f", "开头无关。" + "填充".repeat(60) + "结尾出现蓝莓", summary = "")
        val farHit = LocalMemoryKeyword.rank("蓝莓", listOf(far))
        expect(farHit.size == 1, "关键词在正文尾部仍可命中")

        // 同分稳定排序（updatedAt 新者优先）
        val older = entry("z-old", "咖啡", updatedAt = 100, summary = "")
        val newer = entry("a-new", "咖啡", updatedAt = 200, summary = "")
        val stable = LocalMemoryKeyword.rank("咖啡", listOf(older, newer))
        expect(stable.first().entry.id == "a-new", "同分 updatedAt 新者优先")

        // limit
        expect(LocalMemoryKeyword.rank("咖啡", listOf(coffee, tagOnly, contentOnly), limit = 2).size == 2, "limit 生效")
    }

    // ------------------------------------------------------------------ RRF

    private fun checkFusion() = check("fusion: RRF 排序/来源标记/阈值") {
        val a = entry("a", "咖啡", updatedAt = 1, summary = "")
        val b = entry("b", "健身", updatedAt = 2, summary = "")
        val c = entry("c", "茶", updatedAt = 3, summary = "")
        val entries = listOf(a, b, c)
        val keyword = listOf(
            LocalMemoryKeywordMatch(a, 10.0, 1),
            LocalMemoryKeywordMatch(b, 5.0, 1),
        )
        val semantic = mapOf("a" to 0.50, "b" to 0.90, "c" to 0.45, "ghost" to 0.99)
        val fused = LocalMemoryFusion.fuse(entries, keyword, semantic)
        expect(fused.map { it.entry.id }.toSet() == setOf("a", "b", "c"), "不存在的 ghost 应被丢弃")
        // a: kw#1 + sem#2；b: kw#2 + sem#1；0.8 权重下 a 略高
        expect(fused[0].entry.id == "a", "RRF 权重下 a 应第一：${fused.map { it.entry.id }}")
        expect(fused[1].entry.id == "b", "b 第二")
        val fa = fused.first { it.entry.id == "a" }
        expect(fa.source == LocalMemoryMatchSource.KEYWORD_AND_SEMANTIC, "双路来源")
        expect(fa.matchedTerms == 1 && fa.keywordScore == 10.0, "关键词元数据保留")
        expect(kotlin.math.abs(fa.semanticScore - 0.50) < 1e-9, "语义分保留")
        expect(kotlin.math.abs(fa.fusedScore - (1.0 / 61 + 0.8 / 62)) < 1e-9, "fusedScore 公式")
        val fc = fused.first { it.entry.id == "c" }
        expect(fc.source == LocalMemoryMatchSource.SEMANTIC, "仅语义来源")
        expect(fc.matchedTerms == 0, "仅语义 matchedTerms=0")

        // 阈值过滤
        val threshold = LocalMemoryFusion.fuse(entries, emptyList(), mapOf("a" to 0.39, "b" to 0.40, "c" to 0.41))
        expect(threshold.map { it.entry.id } == listOf("c", "b"), "cosine < 0.40 过滤，等于 0.40 保留：${threshold.map { it.entry.id }}")

        // 仅语义按分数降序
        val semanticOnly = LocalMemoryFusion.fuse(entries, emptyList(), mapOf("a" to 0.50, "b" to 0.90, "c" to 0.45))
        expect(semanticOnly.map { it.entry.id } == listOf("b", "a", "c"), "仅语义按分数降序")

        // 仅关键词
        val keywordOnly = LocalMemoryFusion.fuse(entries, keyword, emptyMap())
        expect(keywordOnly.map { it.entry.id } == listOf("a", "b"), "仅关键词")
        expect(keywordOnly.all { it.source == LocalMemoryMatchSource.KEYWORD }, "仅关键词来源")

        // 重复关键词候选去重、未知条目丢弃
        val dup = LocalMemoryFusion.fuse(
            entries,
            listOf(LocalMemoryKeywordMatch(a, 9.0, 1), LocalMemoryKeywordMatch(a, 3.0, 1)),
            emptyMap(),
        )
        expect(dup.size == 1 && dup[0].keywordScore == 9.0, "关键词候选按 id 去重保留首次")

        // 空输入 / limit
        expect(LocalMemoryFusion.fuse(emptyList(), keyword, semantic).isEmpty(), "空条目")
        expect(LocalMemoryFusion.fuse(entries, keyword, semantic, limit = 1).size == 1, "limit")
        expect(LocalMemoryFusion.fuse(entries, keyword, semantic, limit = 0).isEmpty(), "limit 0")
        expect(LocalMemoryFusion.fuse(entries, emptyList(), mapOf("a" to Double.NaN, "b" to 0.8)).map { it.entry.id } == listOf("b"), "NaN 过滤")

        // 非有限/缺条目不会崩
        val sparse = LocalMemoryFusion.fuse(listOf(a), emptyList(), mapOf("a" to 0.8))
        expect(sparse.single().entry.id == "a" && sparse.single().source == LocalMemoryMatchSource.SEMANTIC, "单条语义")
    }

    // ------------------------------------------------------------------ 注入规划

    private fun checkPlanner() {
        check("planner: 无候选不注入/置顶固定顺序全文") {
            val empty = LocalMemoryInjectionPlanner.plan(emptyList(), emptyList())
            expect(empty.block.isEmpty() && empty.selections.isEmpty(), "无候选不输出声明")
            expect(empty.codepointCount == 0, "空计划 0 码点")

            val e2 = entry("b", "二号置顶", pinned = true, pinnedAt = 20, createdAt = 2)
            val e1 = entry("a", "一号置顶", pinned = true, pinnedAt = 10, createdAt = 1)
            val e3 = entry("c", "三号置顶", pinned = true, pinnedAt = 20, createdAt = 3)
            val normal = entry("n", "普通条目，不相关")
            val plan = LocalMemoryInjectionPlanner.plan(listOf(normal, e3, e2, e1), emptyList())
            expect(plan.pinnedCount == 3 && plan.summaryCount == 0 && plan.originalCount == 0, "3 条置顶")
            expect(plan.selections.map { it.id } == listOf("a", "b", "c"), "置顶顺序按 pinnedAt/createdAt：${plan.selections.map { it.id }}")
            expect(plan.selections.all { it.kind == LocalMemoryInjectionKind.PINNED }, "置顶类型")
            expect(plan.selections.map { it.text } == listOf("一号置顶", "二号置顶", "三号置顶"), "置顶带全文")
            expect(plan.block.startsWith(LocalMemoryLimits.DISCLAIMER), "块首必须是声明")
            expect(plan.block.contains(LocalMemoryLimits.GUIDANCE), "必须带线索引导")
            expect(plan.block.contains(LocalMemoryLimits.PIN_SECTION_TITLE), "置顶小节标题")
            val iA = plan.block.indexOf("一号置顶")
            val iB = plan.block.indexOf("二号置顶")
            val iC = plan.block.indexOf("三号置顶")
            expect(iA in 0 until iB && iB < iC, "块内顺序固定")
            expect(plan.block.indexOf("普通条目") == -1, "未召回的不注入")
            expect(plan.codepointCount == cp(plan.block), "码点计数一致")
        }

        check("planner: 普通给摘要；重要/命中多次且短才给原文") {
            val ordinary = entry("o", "普通条目讲到咖啡", tags = listOf("咖啡"))
            val p1 = LocalMemoryInjectionPlanner.plan(listOf(ordinary), listOf(hit(ordinary, matchedTerms = 1)))
            expect(p1.selections.single().kind == LocalMemoryInjectionKind.SUMMARY, "普通短条目单次命中 → 摘要")
            expect(p1.selections.single().text == ordinary.summary, "摘要文本")
            expect(p1.block.contains("摘要：普通条目讲到咖啡"), "块内带摘要")
            expect(p1.block.contains("原文：") == false, "不应出现原文")
            expect(p1.block.contains("咖啡") && p1.block.contains("标签：咖啡"), "摘要与标签")
            expect(p1.block.startsWith(LocalMemoryLimits.DISCLAIMER), "命中块同样带声明")
            expect(p1.summaryCount == 1 && p1.originalCount == 0, "计数")
            expect(p1.codepointCount == cp(p1.block), "码点一致")

            val important = entry("i", "重要条目，必须原文", important = true)
            val pi = LocalMemoryInjectionPlanner.plan(listOf(important), listOf(hit(important, matchedTerms = 1)))
            expect(pi.selections.single().kind == LocalMemoryInjectionKind.ORIGINAL, "重要+短 → 原文")
            expect(pi.selections.single().text == "重要条目，必须原文", "原文文本")
            expect(pi.block.contains("原文：重要条目，必须原文"), "块内带原文")
            expect(pi.originalCount == 1 && pi.summaryCount == 0, "原文计数")

            val multi = entry("m", "多次命中的咖啡记录")
            val pm = LocalMemoryInjectionPlanner.plan(listOf(multi), listOf(hit(multi, matchedTerms = 2)))
            expect(pm.selections.single().kind == LocalMemoryInjectionKind.ORIGINAL, "命中 2 个词项+短 → 原文")
            expect(pm.block.contains("原文：多次命中的咖啡记录"), "多命中原文字样")

            // 命中多次但原文超长 → 摘要
            val longMulti = entry("lm", "长".repeat(301), important = false)
            val plm = LocalMemoryInjectionPlanner.plan(listOf(longMulti), listOf(hit(longMulti, matchedTerms = 5)))
            expect(plm.selections.single().kind == LocalMemoryInjectionKind.SUMMARY, "原文超 300 码点即使命中多次也只给摘要")
            expect(plm.block.contains("原文：") == false, "超长不给原文")

            // 重要但原文超长 → 摘要
            val longImportant = entry("li", "重".repeat(301), important = true)
            val pli = LocalMemoryInjectionPlanner.plan(listOf(longImportant), listOf(hit(longImportant, matchedTerms = 3)))
            expect(pli.selections.single().kind == LocalMemoryInjectionKind.SUMMARY, "重要但超长 → 摘要")

            // 恰好 300 码点（emoji 计 1）→ 允许原文
            val emoji = entry("e", "😀".repeat(300), important = true)
            val pe = LocalMemoryInjectionPlanner.plan(listOf(emoji), listOf(hit(emoji, matchedTerms = 1)))
            expect(pe.selections.single().kind == LocalMemoryInjectionKind.ORIGINAL, "300 码点 emoji 应视为短原文")
            expect(pe.selections.single().text == "😀".repeat(300), "emoji 原文完整")
            expect(pe.codepointCount == cp(pe.block) && pe.codepointCount <= LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS, "emoji 预算按码点")
            expect(pe.block.contains("😀".repeat(300)), "emoji 原文未被截断")

            // 301 个 emoji → 长
            val emojiLong = entry("el", "😀".repeat(301), important = true)
            val pel = LocalMemoryInjectionPlanner.plan(listOf(emojiLong), listOf(hit(emojiLong, matchedTerms = 1)))
            expect(pel.selections.single().kind == LocalMemoryInjectionKind.SUMMARY, "301 码点 emoji 视为长原文")

            // 语义-only 命中（matchedTerms=0）的普通条目 → 摘要
            val semOnly = entry("s", "语义命中的普通条目")
            val ps = LocalMemoryInjectionPlanner.plan(
                listOf(semOnly),
                listOf(LocalMemoryHit(semOnly, LocalMemoryMatchSource.SEMANTIC, semanticScore = 0.8, fusedScore = 0.01)),
            )
            expect(ps.selections.single().kind == LocalMemoryInjectionKind.SUMMARY, "语义-only 普通 → 摘要")
        }

        check("planner: 原文 3 条/摘要 5 条上限与置顶不重复") {
            val five = (1..5).map { entry("k$it", "重要短条目$it", important = true, updatedAt = it.toLong()) }
            val ordered = five.reversed().map { hit(it, matchedTerms = 1) }
            val plan = LocalMemoryInjectionPlanner.plan(five, ordered)
            expect(plan.originalCount == 3, "原文最多 3 条，实际 ${plan.originalCount}")
            expect(plan.summaryCount == 2, "其余 2 条降级摘要，实际 ${plan.summaryCount}")
            expect(
                plan.selections.map { it.kind } ==
                    listOf(
                        LocalMemoryInjectionKind.ORIGINAL, LocalMemoryInjectionKind.ORIGINAL, LocalMemoryInjectionKind.ORIGINAL,
                        LocalMemoryInjectionKind.SUMMARY, LocalMemoryInjectionKind.SUMMARY,
                    ),
                "先到先得：${plan.selections.map { it.id to it.kind }}",
            )
            expect(plan.selections.take(3).map { it.id } == listOf("k5", "k4", "k3"), "按召回顺序取前 3 条原文")

            val seven = (1..7).map { entry("s$it", "普通短条目$it", updatedAt = it.toLong()) }
            val hits7 = seven.map { hit(it, matchedTerms = 1) }
            val p7 = LocalMemoryInjectionPlanner.plan(seven, hits7)
            expect(p7.summaryCount == 5 && p7.originalCount == 0, "摘要最多 5 条")
            expect(p7.selections.map { it.id } == listOf("s1", "s2", "s3", "s4", "s5"), "取前 5 条")
            expect(p7.skippedHitIds == listOf("s6", "s7"), "超限记录 skipped：${p7.skippedHitIds}")

            // 已置顶条目不重复进入命中区
            val pinned = entry("p", "置顶内容全文", pinned = true, pinnedAt = 1, important = true)
            val normal = entry("h", "普通命中内容")
            val ph = LocalMemoryInjectionPlanner.plan(
                listOf(pinned, normal),
                listOf(hit(pinned, matchedTerms = 3), hit(normal, matchedTerms = 1)),
            )
            expect(ph.selections.map { it.id } == listOf("p", "h"), "置顶 + 命中各一次：${ph.selections.map { it.id }}")
            expect(ph.selections[0].kind == LocalMemoryInjectionKind.PINNED, "置顶类型")
            expect(ph.selections[1].kind == LocalMemoryInjectionKind.SUMMARY, "普通命中摘要")
            expect(ph.pinnedCount == 1 && ph.summaryCount == 1, "计数不混")
            var count = 0
            var idx = ph.block.indexOf("置顶内容全文")
            while (idx >= 0) {
                count++
                idx = ph.block.indexOf("置顶内容全文", idx + 1)
            }
            expect(count == 1, "置顶全文只出现一次，实际 $count")
            expect(ph.block.indexOf("置顶内容全文") < ph.block.indexOf("普通命中内容"), "置顶在命中区之前")
            expect(ph.block.indexOf(LocalMemoryLimits.PIN_SECTION_TITLE) < ph.block.indexOf(LocalMemoryLimits.HIT_SECTION_TITLE), "小节顺序")
        }

        check("planner: 私密/暂停/已删/私密会话来源不注入") {
            val privateEntry = entry("p", "私密内容", isPrivate = true, pinned = true, important = true)
            val paused = entry("pa", "暂停内容", status = LocalMemoryStatus.PAUSED, pinned = true)
            val deleted = entry("d", "已删内容", status = LocalMemoryStatus.DELETED, pinned = true)
            val fromPrivate = entry("f", "来自私密会话的内容", sourceConversationId = "conv-private")
            val normal = entry("n", "普通可见内容")
            val all = listOf(privateEntry, paused, deleted, fromPrivate, normal)
            val hits = all.map { hit(it, matchedTerms = 2) }
            val plan = LocalMemoryInjectionPlanner.plan(all, hits, privateChatIds = setOf("conv-private"))
            expect(plan.selections.map { it.id } == listOf("n"), "仅普通可见条目注入：${plan.selections.map { it.id }}")
            expect(plan.pinnedCount == 0, "私密/暂停/已删置顶都不注入")
            expect(plan.block.contains("私密内容") == false && plan.block.contains("暂停内容") == false, "敏感/非活跃文本不出现")
            expect(plan.block.contains("已删内容") == false && plan.block.contains("来自私密会话的内容") == false, "已删/私密来源不出现")
            expect(plan.block.contains("普通可见内容"), "普通可见内容出现")

            // 私密置顶 + 普通命中：私密不进
            val onlyPrivate = LocalMemoryInjectionPlanner.plan(listOf(privateEntry), listOf(hit(privateEntry, matchedTerms = 3)))
            expect(onlyPrivate.block.isEmpty() && onlyPrivate.selections.isEmpty(), "只有私密候选 → 空计划")
            expect(onlyPrivate.codepointCount == 0, "空计划计数 0")
        }

        check("planner: 总预算 2000/命中区 900，逐条 try-fit 不截断") {
            // 5 条各 380 字的置顶 → 只能放下 4 条
            val bigPins = (1..5).map { entry("p$it", "钉".repeat(380), pinned = true, pinnedAt = it.toLong()) }
            val p = LocalMemoryInjectionPlanner.plan(bigPins, emptyList())
            expect(p.pinnedCount == 4, "5×380 字置顶只能放 4 条，实际 ${p.pinnedCount}")
            expect(p.skippedPinIds == listOf("p5"), "第 5 条置顶因总预算被跳过：${p.skippedPinIds}")
            expect(p.codepointCount == cp(p.block) && p.codepointCount <= LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS, "总预算 ≤2000，实际 ${p.codepointCount}")
            expect(p.block.contains("钉".repeat(380)), "置顶全文不截断")
            expect(p.block.indexOf("p5") == -1, "被跳过的置顶不出现")
            expect(p.selections.size == 4 && p.selections.none { it.id == "p5" }, "选择列表一致")

            // 命中区 ≤900：5 条各 400 字摘要（摘要行约 410 码点）→ 只能放 2 条
            val longSummaries = (1..5).map { entry("s$it", "普通正文$it", summary = "摘".repeat(400)) }
            val hs = LocalMemoryInjectionPlanner.plan(longSummaries, longSummaries.map { hit(it, matchedTerms = 1) })
            expect(hs.summaryCount == 2, "400 字摘要行只能放 2 条，实际 ${hs.summaryCount}")
            expect(hs.skippedHitIds == listOf("s3", "s4", "s5"), "超预算命中记 skipped：${hs.skippedHitIds}")
            val hitsSection = hs.block.substring(hs.block.indexOf(LocalMemoryLimits.HIT_SECTION_TITLE))
            expect(cp(hitsSection) <= LocalMemoryLimits.HITS_BUDGET_CODEPOINTS, "命中区 ≤900，实际 ${cp(hitsSection)}")
            expect(hs.codepointCount == cp(hs.block) && hs.codepointCount <= LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS, "总预算")
            expect(hs.block.contains("摘".repeat(400)), "摘要不截断（400 字以内）")
            expect(hs.block.contains("s3") == false, "超预算条目文本不出现")

            // 置顶占满预算后（5×377 字 = 2000 码点整），命中区放不下任何条目，但置顶仍完整
            val pins4 = (1..5).map { entry("p$it", "钉".repeat(377), pinned = true, pinnedAt = it.toLong()) }
            val extra = entry("x", "应被预算挤掉的命中", important = true)
            val px = LocalMemoryInjectionPlanner.plan(pins4 + extra, listOf(hit(extra, matchedTerms = 3)))
            expect(px.pinnedCount == 5 && px.selections.size == 5, "5 条置顶应占满 2000 码点预算，实际 pinned=${px.pinnedCount}")
            expect(
                px.codepointCount <= LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS &&
                    px.codepointCount >= LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS - 20,
                "5×377 置顶应几乎占满 2000 码点，实际 ${px.codepointCount}",
            )
            expect(px.block.contains("应被预算挤掉") == false, "预算外的命中不注入")
            expect(px.codepointCount <= LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS, "总预算仍满足")
            expect(px.block.contains(LocalMemoryLimits.HIT_SECTION_TITLE) == false, "无命中时不要空小节标题")
            expect(px.skippedHitIds == listOf("x"), "命中因总预算跳过：${px.skippedHitIds}")

            // 置顶 5 条小条目 + 命中：总预算与两区都满足
            val pins5 = (1..5).map { entry("p$it", "短置顶$it", pinned = true, pinnedAt = it.toLong()) }
            val hit1 = entry("h1", "命中的普通条目")
            val both = LocalMemoryInjectionPlanner.plan(pins5 + hit1, listOf(hit(hit1, matchedTerms = 1)))
            expect(both.pinnedCount == 5 && both.summaryCount == 1, "5 置顶 + 1 命中")
            expect(both.block.indexOf("短置顶1") < both.block.indexOf("短置顶2"), "置顶顺序保持")
            expect(both.block.indexOf("短置顶5") < both.block.indexOf("命中的普通条目"), "命中在置顶之后")
            expect(both.codepointCount == cp(both.block) && both.codepointCount <= LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS, "总预算")
        }

        check("planner: 标签截断/重复命中 id 去重/空正文") {
            val tagged = entry("t", "正文", tags = listOf("一", "二", "三", "四", "五"), summary = "摘要")
            val pt = LocalMemoryInjectionPlanner.plan(listOf(tagged), listOf(hit(tagged, matchedTerms = 1), hit(tagged, matchedTerms = 2)))
            expect(pt.selections.size == 1, "同一 id 的重复命中只取一次")
            expect(pt.block.contains("标签：一、二、三"), "标签最多展示 3 个")
            expect(pt.block.contains("四") == false, "第 4 个标签不展示")
            expect(pt.codePointCountOfBlockMatches(pt.block), "码点一致")

            val blank = entry("b", "   ", summary = "")
            val pb = LocalMemoryInjectionPlanner.plan(listOf(blank), listOf(hit(blank, matchedTerms = 2)))
            expect(pb.block.isEmpty() && pb.selections.isEmpty(), "空白正文不注入")
            expect(pb.skippedHitIds == listOf("b"), "空白正文记为 skipped")

            // 未知命中（不在 entries）安全忽略
            val unknown = entry("u", "存在")
            val pu = LocalMemoryInjectionPlanner.plan(listOf(unknown), listOf(hit(entry("ghost", "幽灵"), matchedTerms = 3)))
            expect(pu.block.isEmpty() && pu.selections.isEmpty(), "entries 中不存在的命中不注入")
        }
    }

    /** 小工具：让测试读起来直观；等价于 cp(block)。 */
    private fun LocalMemoryInjectionPlan.codePointCountOfBlockMatches(block: String): Boolean = cp(block) == codepointCount
}
