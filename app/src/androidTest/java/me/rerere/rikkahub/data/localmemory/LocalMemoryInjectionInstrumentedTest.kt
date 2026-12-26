package me.rerere.rikkahub.data.localmemory

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * 自动召回注入的端到端仪器测试（真实 SQLite + SharedPreferences + 关键词召回）。
 *
 * 覆盖（对应 213 文档的注入验收）：
 * - 默认关闭：不读库、不注入、不累计命中；
 * - 置顶固定全文优先（即使超过「短原文」阈值也注入全文），顺序稳定；
 * - 普通命中：重要/短原文带原文，长原文只给摘要；
 * - 每条内容带「本机历史资料；可能不完整或已过时」声明与“只是线索、不是已确认事实”引导；
 * - 私密条目、私密会话来源、暂停条目、其他助手条目、私密会话本身都不注入；
 * - 知悉跨助手隔离；空 query / 未绑定助手不注入；
 * - 命中计数只累加非置顶的选中条目，且不升版本。
 *
 * 说明：语义模型未安装，setUp 关闭 semantic 走关键词回退；语义召回/融合的纯逻辑由 JVM 单测覆盖。
 */
@RunWith(AndroidJUnit4::class)
class LocalMemoryInjectionInstrumentedTest {
    private lateinit var context: Context
    private lateinit var assistantA: String
    private lateinit var assistantB: String
    private lateinit var assistantC: String

    private val baseTime = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        assistantA = "it-inj-a-${UUID.randomUUID()}"
        assistantB = "it-inj-b-${UUID.randomUUID()}"
        assistantC = "it-inj-c-${UUID.randomUUID()}"
        LocalMemoryPrefs.setRecallEnabled(context, false)
        LocalMemoryPrefs.setSemanticEnabled(context, false)
        for (scope in listOf(assistantA, assistantB, assistantC)) {
            LocalMemoryPrefs.setWriteEnabled(context, scope, false)
            LocalMemoryStore.purgeAssistant(context, scope)
        }
    }

    @After
    fun tearDown() {
        for (scope in listOf(assistantA, assistantB, assistantC)) {
            LocalMemoryPrefs.setWriteEnabled(context, scope, false)
            LocalMemoryStore.purgeAssistant(context, scope)
        }
        LocalMemoryPrefs.setRecallEnabled(context, false)
        LocalMemoryPrefs.setSemanticEnabled(context, true)
    }

    @Test
    fun recall_off_by_default_returns_empty_plan_and_does_not_count_hits() = runBlocking {
        val pinned = createPinned(assistantA)
        val important = createImportant(assistantA)

        assertFalse("自动回忆默认关闭", LocalMemoryPrefs.load(context).recallEnabled)
        val plan = LocalMemoryInjection.plan(
            context = context,
            assistantId = assistantA,
            conversationId = "conv-1",
            query = "乌龙茶",
            now = baseTime + 100,
            privateChatIds = setOf("private-conv"),
        )
        assertTrue(plan.isEmpty)
        assertEquals("", plan.block)
        assertTrue(plan.selections.isEmpty())
        assertEquals(0, plan.codepointCount)
        assertEquals("", LocalMemoryInjection.buildBlock(context, assistantA, "conv-1", "乌龙茶"))

        val pinnedAfter = LocalMemoryStore.find(context, assistantA, pinned.id)!!
        val importantAfter = LocalMemoryStore.find(context, assistantA, important.id)!!
        assertEquals("关闭时不累计命中", 0, pinnedAfter.hitCount)
        assertEquals("关闭时不累计命中", 0, importantAfter.hitCount)
        assertEquals("命中计数不升版本", 1, importantAfter.version)
    }

    @Test
    fun plan_has_disclaimer_pinned_first_original_for_important_summary_for_long_and_counts_hits() = runBlocking {
        val pinned = createPinned(assistantA) // 长文本 + 置顶
        val important = createImportant(assistantA) // 短文本 + important
        val longNormal = createLongNormal(assistantA) // 长文本 + 普通
        val secret = createPrivate(assistantA)
        val paused = createPaused(assistantA)
        val fromPrivateConv = createFromPrivateConversation(assistantA)
        val otherAssistant = LocalMemoryStore.create(
            context = context,
            assistantId = assistantB,
            draft = LocalMemoryDraft(content = "B 助手专属：乌龙茶属于 B。"),
            now = baseTime + 10,
            actor = "instrumented-test",
        )

        LocalMemoryPrefs.setRecallEnabled(context, true)
        val plan = LocalMemoryInjection.plan(
            context = context,
            assistantId = assistantA,
            conversationId = "conv-1",
            query = "乌龙茶",
            now = baseTime + 100,
            privateChatIds = setOf("private-conv"),
        )

        assertFalse("开启且有关联条目时应生成注入块", plan.isEmpty)
        val block = plan.block
        val disclaimer = LocalMemoryLimits.DISCLAIMER
        val guidance = LocalMemoryLimits.GUIDANCE
        val pinTitle = LocalMemoryLimits.PIN_SECTION_TITLE
        val hitTitle = LocalMemoryLimits.HIT_SECTION_TITLE

        // 声明与引导
        assertTrue(block.startsWith(disclaimer))
        assertTrue(block.contains(guidance))
        assertTrue(block.contains("可能不完整或已过时"))
        assertTrue(block.contains("不要编造"))

        // 置顶：长文本也注入全文，且在最前
        assertTrue(block.contains(pinTitle))
        assertTrue("- [${pinned.id}] ${pinned.content}" in block)
        assertTrue(block.contains(hitTitle))
        assertTrue("置顶应在命中区之前", block.indexOf(pinTitle) < block.indexOf(hitTitle))
        assertTrue(block.indexOf(pinned.id) < block.indexOf(hitTitle))

        // 重要 + 短原文 → 原文
        assertTrue(block.contains("- [${important.id}] 原文：${important.content}"))
        // 长原文（普通）→ 只给摘要，不带全文
        assertTrue(block.contains("- [${longNormal.id}] 摘要："))
        assertFalse("长原文不应被整段注入", block.contains("行程待定。".repeat(20)))

        // 私密 / 暂停 / 来自私密会话 / 其他助手都不注入
        assertFalse("私密条目不注入", block.contains("暗号青瓷"))
        assertFalse("私密条目的 id 不应出现", block.contains("- [${secret.id}]"))
        assertFalse("暂停条目不注入", block.contains("只在周末喝"))
        assertFalse(block.contains("- [${paused.id}]"))
        assertFalse("私密会话来源的条目不注入", block.contains("来自私密会话的乌龙茶记录"))
        assertFalse(block.contains("- [${fromPrivateConv.id}]"))
        assertFalse("其他助手的条目不注入", block.contains("乌龙茶属于 B"))
        assertFalse(block.contains("- [${otherAssistant.id}]"))

        // 选择与计数
        assertEquals(1, plan.pinnedCount)
        assertEquals(1, plan.originalCount)
        assertEquals(1, plan.summaryCount)
        val kinds = plan.selections.associate { it.id to it.kind }
        assertEquals(LocalMemoryInjectionKind.PINNED, kinds[pinned.id])
        assertEquals(LocalMemoryInjectionKind.ORIGINAL, kinds[important.id])
        assertEquals(LocalMemoryInjectionKind.SUMMARY, kinds[longNormal.id])
        assertFalse(plan.selections.any { it.id == secret.id || it.id == paused.id || it.id == fromPrivateConv.id })
        assertEquals(block.codePointCount(0, block.length), plan.codepointCount)
        assertTrue(plan.codepointCount <= LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS)

        // 命中计数：非置顶命中 +1；置顶不累计；不升版本
        val importantAfter = LocalMemoryStore.find(context, assistantA, important.id)!!
        val longAfter = LocalMemoryStore.find(context, assistantA, longNormal.id)!!
        val pinnedAfter = LocalMemoryStore.find(context, assistantA, pinned.id)!!
        assertEquals(1, importantAfter.hitCount)
        assertEquals(baseTime + 100, importantAfter.lastHitAt)
        assertEquals(1, longAfter.hitCount)
        assertEquals("置顶每轮固定注入，不累计命中", 0, pinnedAfter.hitCount)
        assertEquals(1, importantAfter.version)
        assertEquals(1, longAfter.version)

        // 第二次召回：命中次数继续累计（用于「命中多次才带原文」的升级判断）
        val second = LocalMemoryInjection.plan(
            context = context,
            assistantId = assistantA,
            conversationId = "conv-2",
            query = "乌龙茶",
            now = baseTime + 200,
            privateChatIds = setOf("private-conv"),
        )
        assertFalse(second.isEmpty)
        assertEquals(2, LocalMemoryStore.find(context, assistantA, important.id)!!.hitCount)
        assertEquals(2, LocalMemoryStore.find(context, assistantA, longNormal.id)!!.hitCount)
        assertEquals(0, LocalMemoryStore.find(context, assistantA, pinned.id)!!.hitCount)

        // 不相关查询：没有命中区，但置顶仍固定注入
        val unrelated = LocalMemoryInjection.plan(
            context = context,
            assistantId = assistantA,
            conversationId = "conv-1",
            query = "量子力学与火箭推进",
            now = baseTime + 300,
            privateChatIds = setOf("private-conv"),
        )
        assertFalse(unrelated.isEmpty)
        assertTrue(unrelated.block.contains("- [${pinned.id}] ${pinned.content}"))
        assertFalse(unrelated.block.contains(hitTitle))
        assertEquals(listOf(pinned.id), unrelated.selections.map { it.id })
        assertEquals(LocalMemoryInjectionKind.PINNED, unrelated.selections.single().kind)
        assertEquals("不相关的可召回条目不计命中", 2, LocalMemoryStore.find(context, assistantA, important.id)!!.hitCount)

        // buildBlock 与 plan.block 一致
        val built = LocalMemoryInjection.buildBlock(
            context = context,
            assistantId = assistantA,
            conversationId = "conv-1",
            query = "乌龙茶",
            now = baseTime + 400,
        )
        assertTrue(built.startsWith(disclaimer))
        assertTrue(built.contains("- [${pinned.id}] ${pinned.content}"))
        assertTrue(LocalMemoryStore.find(context, assistantA, important.id)!!.hitCount >= 3)
    }

    @Test
    fun private_conversation_blank_query_unbound_assistant_and_other_assistant_never_inject() = runBlocking {
        val pinned = createPinned(assistantA)
        val important = createImportant(assistantA)
        val fromPrivateConv = createFromPrivateConversation(assistantA)
        val otherAssistantEntry = LocalMemoryStore.create(
            context = context,
            assistantId = assistantB,
            draft = LocalMemoryDraft(content = "B 助手专属：乌龙茶属于 B。"),
            now = baseTime + 10,
            actor = "instrumented-test",
        )
        val assistantCNoEntries = assistantC
        LocalMemoryPrefs.setRecallEnabled(context, true)

        // 1) 私密会话本身不注入（即使该助手有置顶与命中条目）
        val privateConvPlan = LocalMemoryInjection.plan(
            context = context,
            assistantId = assistantA,
            conversationId = "private-conv",
            query = "乌龙茶",
            now = baseTime + 100,
            privateChatIds = setOf("private-conv"),
        )
        assertTrue(privateConvPlan.isEmpty)
        assertEquals(0, LocalMemoryStore.find(context, assistantA, important.id)!!.hitCount)

        // 2) 空白 query / 未绑定助手 → 不注入、不计命中
        for (q in listOf(null, "", "   ", "\n\t")) {
            val p = LocalMemoryInjection.plan(
                context = context,
                assistantId = assistantA,
                conversationId = "conv-1",
                query = q,
                now = baseTime + 110,
                privateChatIds = emptySet(),
            )
            assertTrue("空查询不注入", p.isEmpty)
        }
        for (scope in listOf(null, "", "   ")) {
            val p = LocalMemoryInjection.plan(
                context = context,
                assistantId = scope,
                conversationId = "conv-1",
                query = "乌龙茶",
                now = baseTime + 120,
                privateChatIds = emptySet(),
            )
            assertTrue("未绑定助手不注入", p.isEmpty)
        }
        assertEquals(0, LocalMemoryStore.find(context, assistantA, important.id)!!.hitCount)

        // 3) 其他助手：只注入 B 自己的条目；拿不到 A 的任何内容；A 的命中不计数
        val planB = LocalMemoryInjection.plan(
            context = context,
            assistantId = assistantB,
            conversationId = "conv-b",
            query = "乌龙茶",
            now = baseTime + 200,
            privateChatIds = emptySet(),
        )
        assertFalse(planB.isEmpty)
        assertTrue(planB.block.contains("- [${otherAssistantEntry.id}] 原文：B 助手专属：乌龙茶属于 B。"))
        assertFalse(planB.block.contains("不加糖"))
        assertFalse(planB.block.contains(pinned.content))
        assertFalse(planB.block.contains("来自私密会话"))
        assertEquals(0, LocalMemoryStore.find(context, assistantA, important.id)!!.hitCount)
        assertEquals(0, LocalMemoryStore.find(context, assistantA, pinned.id)!!.hitCount)

        // 4) 无条目的助手 → 空计划
        val planC = LocalMemoryInjection.plan(
            context = context,
            assistantId = assistantCNoEntries,
            conversationId = "conv-c",
            query = "乌龙茶",
            now = baseTime + 300,
            privateChatIds = emptySet(),
        )
        assertTrue(planC.isEmpty)

        // 5) 私密会话集合为空时，来自「private-conv」的条目恢复可注入；私密条目仍不注入
        val planOpen = LocalMemoryInjection.plan(
            context = context,
            assistantId = assistantA,
            conversationId = "conv-1",
            query = "乌龙茶",
            now = baseTime + 400,
            privateChatIds = emptySet(),
        )
        assertFalse(planOpen.isEmpty)
        assertTrue(planOpen.block.contains("- [${fromPrivateConv.id}] 原文：来自私密会话的乌龙茶记录。"))
        assertFalse(planOpen.block.contains("暗号青瓷"))
    }

    // ------------------------------------------------------------------
    // fixtures
    // ------------------------------------------------------------------

    private fun createPinned(scope: String): LocalMemoryEntry {
        val content = "置顶约定：" + "互相提醒喝水，".repeat(60) // 426 码点，远超「短原文」阈值，验证置顶仍给全文
        return LocalMemoryStore.create(
            context = context,
            assistantId = scope,
            draft = LocalMemoryDraft(content = content, pinned = true, important = true),
            now = baseTime + 1,
            actor = "instrumented-test",
        )
    }

    private fun createImportant(scope: String): LocalMemoryEntry =
        LocalMemoryStore.create(
            context = context,
            assistantId = scope,
            draft = LocalMemoryDraft(
                content = "用户喜欢喝乌龙茶，不加糖。",
                tags = listOf("偏好", "饮品"),
                important = true,
            ),
            now = baseTime + 2,
            actor = "instrumented-test",
        )

    private fun createLongNormal(scope: String): LocalMemoryEntry =
        LocalMemoryStore.create(
            context = context,
            assistantId = scope,
            draft = LocalMemoryDraft(content = "旅行计划：下个月去杭州，想喝乌龙茶和龙井。" + "行程待定。".repeat(80)),
            now = baseTime + 3,
            actor = "instrumented-test",
        )

    private fun createPrivate(scope: String): LocalMemoryEntry =
        LocalMemoryStore.create(
            context = context,
            assistantId = scope,
            draft = LocalMemoryDraft(content = "私密记忆：乌龙茶暗号青瓷。", isPrivate = true),
            now = baseTime + 4,
            actor = "instrumented-test",
        )

    private fun createPaused(scope: String): LocalMemoryEntry {
        val created = LocalMemoryStore.create(
            context = context,
            assistantId = scope,
            draft = LocalMemoryDraft(content = "暂停记忆：乌龙茶只在周末喝。"),
            now = baseTime + 5,
            actor = "instrumented-test",
        )
        return LocalMemoryStore.update(
            context = context,
            assistantId = scope,
            id = created.id,
            patch = LocalMemoryPatch(status = LocalMemoryStatus.PAUSED),
            now = baseTime + 6,
            actor = "instrumented-test",
        )
    }

    private fun createFromPrivateConversation(scope: String): LocalMemoryEntry =
        LocalMemoryStore.create(
            context = context,
            assistantId = scope,
            draft = LocalMemoryDraft(
                content = "来自私密会话的乌龙茶记录。",
                sourceConversationId = "private-conv",
            ),
            now = baseTime + 7,
            actor = "instrumented-test",
        )
}
