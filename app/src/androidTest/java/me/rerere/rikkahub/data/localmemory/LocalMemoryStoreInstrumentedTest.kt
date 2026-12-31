package me.rerere.rikkahub.data.localmemory

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * 本机长期记忆存储层（Room 之外的独立 SQLite 库 `local_memory.db`）仪器测试。
 *
 * 运行：`./gradlew connectedGithubDebugAndroidTest --tests "me.rerere.rikkahub.data.localmemory.LocalMemoryStoreInstrumentedTest"`
 * 需要 Android 设备/模拟器（本环境无 SDK 与真机，故本文件**未编译、未运行**）。
 * 每个用例使用随机 assistant id，避免与真实数据或其他用例冲突；@After 清空本用例助手并复位开关。
 */
@RunWith(AndroidJUnit4::class)
class LocalMemoryStoreInstrumentedTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val assistantA = "it-store-a-${UUID.randomUUID()}"
    private val assistantB = "it-store-b-${UUID.randomUUID()}"
    private val actor = LocalMemoryPolicy.ACTOR_USER

    @Before
    fun setUp() {
        LocalMemoryPrefs.setRecallEnabled(context, false)
        LocalMemoryPrefs.setSemanticEnabled(context, true)
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, false)
        LocalMemoryPrefs.setWriteEnabled(context, assistantB, false)
        cleanup()
    }

    @After
    fun tearDown() {
        cleanup()
        LocalMemoryPrefs.setRecallEnabled(context, false)
        LocalMemoryPrefs.setSemanticEnabled(context, true)
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, false)
        LocalMemoryPrefs.setWriteEnabled(context, assistantB, false)
    }

    private fun cleanup() {
        LocalMemoryStore.purgeAssistant(context, assistantA)
        LocalMemoryStore.purgeAssistant(context, assistantB)
    }

    private fun draft(
        content: String,
        summary: String? = null,
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        important: Boolean = false,
        isPrivate: Boolean = false,
        sourceConversationId: String? = null,
    ) = LocalMemoryDraft(
        content = content,
        summary = summary,
        tags = tags,
        pinned = pinned,
        important = important,
        isPrivate = isPrivate,
        sourceConversationId = sourceConversationId,
    )

    @Test
    fun crud_versions_softDelete_restore_and_history() {
        val t0 = 1_700_000_000_000L
        val v1 = LocalMemoryStore.create(
            context = context,
            assistantId = assistantA,
            draft = draft("用户喜欢在周五下午整理花园。", tags = listOf("偏好", "花园"), sourceConversationId = "conv-1"),
            now = t0,
            actor = actor,
        )
        assertEquals(1, v1.version)
        assertEquals(LocalMemoryStatus.ACTIVE, v1.status)
        assertEquals(assistantA, v1.assistantId)
        assertEquals(listOf("偏好", "花园"), v1.tags)
        assertEquals("conv-1", v1.sourceConversationId)
        assertTrue("未给摘要时应自动派生非空摘要", v1.summary.isNotBlank())
        assertEquals(t0, v1.createdAt)
        assertEquals(t0, v1.updatedAt)

        // 乐观锁：旧版本号更新 → conflict
        val conflict = runCatching {
            LocalMemoryStore.update(context, assistantA, v1.id, LocalMemoryPatch(content = "旧版本号写入"), expectedVersion = 9, actor = actor)
        }.exceptionOrNull()
        assertTrue(conflict is LocalMemoryException)
        assertEquals(LocalMemoryError.CONFLICT, (conflict as LocalMemoryException).error)

        // 正常更新 → v2
        val v2 = LocalMemoryStore.update(
            context = context,
            assistantId = assistantA,
            id = v1.id,
            patch = LocalMemoryPatch(content = "用户喜欢在周六上午整理花园。", important = true),
            expectedVersion = 1,
            now = t0 + 1_000,
            actor = actor,
        )
        assertEquals(2, v2.version)
        assertEquals("用户喜欢在周六上午整理花园。", v2.content)
        assertTrue(v2.important)
        assertEquals(t0 + 1_000, v2.updatedAt)

        // 无变化更新不升版本、不写修订
        val same = LocalMemoryStore.update(
            context = context,
            assistantId = assistantA,
            id = v1.id,
            patch = LocalMemoryPatch(content = "用户喜欢在周六上午整理花园。"),
            expectedVersion = 2,
            now = t0 + 2_000,
            actor = actor,
        )
        assertEquals(2, same.version)
        assertEquals(2, LocalMemoryStore.revisions(context, assistantA, v1.id).size)

        // 软删 → v3，列表默认不返回，includeDeleted 返回
        val deleted = LocalMemoryStore.delete(context, assistantA, v1.id, expectedVersion = 2, now = t0 + 3_000, actor = actor)
        assertEquals(3, deleted.version)
        assertEquals(LocalMemoryStatus.DELETED, deleted.status)
        assertNotNull(deleted.deletedAt)
        assertTrue(LocalMemoryStore.list(context, assistantA).isEmpty())
        assertEquals(1, LocalMemoryStore.list(context, assistantA, includeDeleted = true).size)
        // find 仍可取到软删条目（供历史/恢复），状态为 deleted
        assertEquals(LocalMemoryStatus.DELETED, LocalMemoryStore.find(context, assistantA, v1.id)?.status)

        // 历史：3,2,1 新→旧
        val revisions = LocalMemoryStore.revisions(context, assistantA, v1.id)
        assertEquals(listOf(3, 2, 1), revisions.map { it.version })
        assertEquals(LocalMemoryPolicy.REVISION_DELETED, revisions[0].action)
        assertEquals(LocalMemoryPolicy.REVISION_UPDATED, revisions[1].action)
        assertEquals(LocalMemoryPolicy.REVISION_CREATED, revisions[2].action)
        assertEquals("用户喜欢在周五下午整理花园。", revisions[2].content)

        // 软删条目不可更新
        val updateDeleted = runCatching {
            LocalMemoryStore.update(context, assistantA, v1.id, LocalMemoryPatch(content = "不应成功"), actor = actor)
        }.exceptionOrNull()
        assertTrue(updateDeleted is LocalMemoryException)

        // 从 v1 恢复 → v4，内容回到初版
        val restored = LocalMemoryStore.restore(context, assistantA, v1.id, version = 1, now = t0 + 4_000, actor = actor)
        assertEquals(4, restored.version)
        assertEquals(LocalMemoryStatus.ACTIVE, restored.status)
        assertEquals(v1.content, restored.content)
        assertNull(restored.deletedAt)
        assertEquals(1, restored.restoredFromVersion)
        assertFalse(restored.important)

        // 未删除条目 restore → invalid_argument
        val invalidRestore = runCatching { LocalMemoryStore.restore(context, assistantA, v1.id) }.exceptionOrNull()
        assertTrue(invalidRestore is LocalMemoryException)
        assertEquals(LocalMemoryError.INVALID_ARGUMENT, (invalidRestore as LocalMemoryException).error)

        val afterRestore = LocalMemoryStore.revisions(context, assistantA, v1.id)
        assertEquals(4, afterRestore.first().version)
        assertEquals(LocalMemoryPolicy.REVISION_RESTORED, afterRestore.first().action)
        assertEquals(1, afterRestore.first().restoredFromVersion)

        // 再删一次（v5），并用删除快照的版本号恢复：应回退到它之前最近的非 deleted 版本（v4 = v1 内容）
        val deletedAgain = LocalMemoryStore.delete(context, assistantA, v1.id, now = t0 + 5_000, actor = actor)
        assertEquals(5, deletedAgain.version)
        val restoredFromDeletedSnapshot = LocalMemoryStore.restore(context, assistantA, v1.id, version = 5, now = t0 + 6_000, actor = actor)
        assertEquals(6, restoredFromDeletedSnapshot.version)
        assertEquals(LocalMemoryStatus.ACTIVE, restoredFromDeletedSnapshot.status)
        assertEquals(v1.content, restoredFromDeletedSnapshot.content)
        assertEquals(4, restoredFromDeletedSnapshot.restoredFromVersion)

        // 默认 restore（version=null）回到删除前最后一版
        LocalMemoryStore.delete(context, assistantA, v1.id, now = t0 + 7_000, actor = actor)
        val latestLive = LocalMemoryStore.restore(context, assistantA, v1.id, now = t0 + 8_000, actor = actor)
        assertEquals(v1.content, latestLive.content)
    }

    @Test
    fun assistant_isolation_and_purge_with_vectors() {
        val a = LocalMemoryStore.create(context, assistantA, draft("只属于助手 A 的记忆：红茶要少糖。"), actor = actor)
        val b = LocalMemoryStore.create(context, assistantB, draft("只属于助手 B 的记忆：咖啡不加奶。"), actor = actor)

        assertEquals(listOf(a.id), LocalMemoryStore.list(context, assistantA).map { it.id })
        assertEquals(listOf(b.id), LocalMemoryStore.list(context, assistantB).map { it.id })
        assertNull(LocalMemoryStore.find(context, assistantB, a.id))
        assertNull(LocalMemoryStore.find(context, assistantA, b.id))
        // 跨助手 update/delete/restore/revisions 都失败
        assertTrue(runCatching { LocalMemoryStore.update(context, assistantB, a.id, LocalMemoryPatch(content = "越权")) }.isFailure)
        assertTrue(runCatching { LocalMemoryStore.delete(context, assistantB, a.id) }.isFailure)
        assertTrue(runCatching { LocalMemoryStore.restore(context, assistantB, a.id) }.isFailure)
        assertTrue(LocalMemoryStore.revisions(context, assistantB, a.id).isEmpty())

        // 向量按助手隔离
        val model = "it-model"
        val va = FloatArray(LocalMemoryModel.DIM) { 0.01f * (it + 1) }
        val vb = FloatArray(LocalMemoryModel.DIM) { -0.02f }
        LocalMemoryStore.putVector(context, assistantA, a.id, a.version, model, LocalMemoryModel.DIM, va)
        LocalMemoryStore.putVector(context, assistantB, b.id, b.version, model, LocalMemoryModel.DIM, vb)
        val loadedA = LocalMemoryStore.vectors(context, assistantA, model, LocalMemoryModel.DIM)
        val loadedB = LocalMemoryStore.vectors(context, assistantB, model, LocalMemoryModel.DIM)
        assertEquals(setOf(a.id), loadedA.keys)
        assertEquals(setOf(b.id), loadedB.keys)
        assertEquals(a.version, loadedA[a.id]?.version)
        assertArrayEquals(va, loadedA[a.id]!!.values, 1e-6f)

        // 正文变化 → 旧向量删除；只改 important → 向量版本跟随
        LocalMemoryStore.update(context, assistantA, a.id, LocalMemoryPatch(important = true), actor = actor)
        val afterFlag = LocalMemoryStore.vectors(context, assistantA, model, LocalMemoryModel.DIM)
        assertEquals(a.version + 1, afterFlag[a.id]?.version)
        LocalMemoryStore.update(context, assistantA, a.id, LocalMemoryPatch(content = "只属于助手 A 的新正文"), actor = actor)
        assertTrue(LocalMemoryStore.vectors(context, assistantA, model, LocalMemoryModel.DIM).isEmpty())

        // 清空 A：A 的条目、历史、向量全删；B 不受影响
        LocalMemoryStore.putVector(context, assistantA, a.id, 3, model, LocalMemoryModel.DIM, va)
        val removed = LocalMemoryStore.purgeAssistant(context, assistantA)
        assertEquals(1, removed)
        assertTrue(LocalMemoryStore.list(context, assistantA, includeDeleted = true).isEmpty())
        assertTrue(LocalMemoryStore.revisions(context, assistantA, a.id).isEmpty())
        assertTrue(LocalMemoryStore.vectors(context, assistantA, model, LocalMemoryModel.DIM).isEmpty())
        assertEquals(listOf(b.id), LocalMemoryStore.list(context, assistantB).map { it.id })
        assertEquals(setOf(b.id), LocalMemoryStore.vectors(context, assistantB, model, LocalMemoryModel.DIM).keys)
    }

    @Test
    fun pinned_limit_enforced_on_create_update_and_restore() {
        val pinnedIds = (1..LocalMemoryLimits.PIN_LIMIT).map { i ->
            LocalMemoryStore.create(context, assistantA, draft("置顶记忆 $i：这是第 $i 条固定便签", pinned = true), actor = actor).id
        }
        assertEquals(LocalMemoryLimits.PIN_LIMIT, LocalMemoryStore.list(context, assistantA).count { it.pinned })

        // 第 6 条置顶新建 → invalid_argument
        val sixth = runCatching {
            LocalMemoryStore.create(context, assistantA, draft("第六条置顶应被拒绝", pinned = true), actor = actor)
        }.exceptionOrNull()
        assertTrue(sixth is LocalMemoryException)
        assertEquals(LocalMemoryError.INVALID_ARGUMENT, (sixth as LocalMemoryException).error)

        // 非置顶新建后改为 pinned → 同样拒绝，且原条目不变（仍不置顶、版本不变）
        val plain = LocalMemoryStore.create(context, assistantA, draft("普通记忆想变置顶"), actor = actor)
        val promote = runCatching {
            LocalMemoryStore.update(context, assistantA, plain.id, LocalMemoryPatch(pinned = true), expectedVersion = plain.version, actor = actor)
        }.exceptionOrNull()
        assertTrue(promote is LocalMemoryException)
        assertEquals(LocalMemoryError.INVALID_ARGUMENT, (promote as LocalMemoryException).error)
        val unchanged = LocalMemoryStore.find(context, assistantA, plain.id)
        assertEquals(plain.version, unchanged?.version)
        assertFalse(unchanged?.pinned ?: true)

        // 已置顶条目改正文不额外占位（仍允许）
        val edited = LocalMemoryStore.update(context, assistantA, pinnedIds.first(), LocalMemoryPatch(content = "置顶记忆 1：改过正文仍置顶"), actor = actor)
        assertTrue(edited.pinned)
        assertEquals(2, edited.version)

        // 取消一条置顶后，可再置顶一条
        LocalMemoryStore.update(context, assistantA, pinnedIds[1], LocalMemoryPatch(pinned = false), actor = actor)
        val promoted = LocalMemoryStore.update(context, assistantA, plain.id, LocalMemoryPatch(pinned = true), actor = actor)
        assertTrue(promoted.pinned)

        // 恢复置顶快照：若置顶位已满则降级为不置顶（不静默丢回忆）
        // 当前 active 置顶 = pinnedIds[0],[2],[3],[4],plain（共 5）。软删 pinnedIds[0] → active 置顶 4；
        // 再新建一条置顶补到 5；此时恢复 pinnedIds[0] 的置顶快照应被降级。
        val deletedPinned = LocalMemoryStore.delete(context, assistantA, pinnedIds[0], actor = actor)
        assertEquals(LocalMemoryStatus.DELETED, deletedPinned.status)
        val extra = LocalMemoryStore.create(context, assistantA, draft("补位置顶条目", pinned = true), actor = actor)
        assertTrue(extra.pinned)
        assertEquals(5, LocalMemoryStore.list(context, assistantA).count { it.pinned })
        val restoredPinned = LocalMemoryStore.restore(context, assistantA, pinnedIds[0], actor = actor)
        assertEquals(LocalMemoryStatus.ACTIVE, restoredPinned.status)
        assertFalse("置顶位已满时恢复置顶快照应降级为不置顶", restoredPinned.pinned)
        assertEquals(0L, restoredPinned.pinnedAt)
        assertEquals(LocalMemoryLimits.PIN_LIMIT, LocalMemoryStore.list(context, assistantA).count { it.pinned })
        // 取消一条置顶腾出空位后，软删一条仍为置顶的条目再恢复：应保留置顶
        LocalMemoryStore.update(context, assistantA, extra.id, LocalMemoryPatch(pinned = false), actor = actor)
        val deletedPinned2 = LocalMemoryStore.delete(context, assistantA, pinnedIds[2], actor = actor)
        assertEquals(LocalMemoryStatus.DELETED, deletedPinned2.status)
        val repinned = LocalMemoryStore.restore(context, assistantA, pinnedIds[2], actor = actor)
        assertTrue("置顶位有空余时恢复应保留置顶", repinned.pinned)
        assertTrue(repinned.pinnedAt > 0L)
    }

    @Test
    fun private_entries_are_flagged_and_hidden_from_model_views() {
        val secret = LocalMemoryStore.create(context, assistantA, draft("私密记忆：不要出现在模型列表里", isPrivate = true), actor = actor)
        val normal = LocalMemoryStore.create(context, assistantA, draft("普通记忆：可以出现在列表里"), actor = actor)

        // Store.list 是用户管理视图：用户能看到并管理私密条目（带 isPrivate 标记，页面显示「私密」徽章）。
        val listed = LocalMemoryStore.list(context, assistantA)
        assertEquals(setOf(secret.id, normal.id), listed.map { it.id }.toSet())
        assertTrue(listed.first { it.id == secret.id }.isPrivate)

        // 模型可见性：私密条目、以及来自私密会话的条目都不可见（工具 list/search、自动召回统一用此判定）。
        assertFalse(LocalMemoryPolicy.isVisibleToModel(secret, emptySet()))
        assertTrue(LocalMemoryPolicy.isVisibleToModel(normal, emptySet()))
        val fromPrivateConv = LocalMemoryStore.create(
            context = context,
            assistantId = assistantA,
            draft = draft("从私密会话保存的普通条目", sourceConversationId = "secret-chat"),
            actor = actor,
        )
        assertFalse(LocalMemoryPolicy.isVisibleToModel(fromPrivateConv, setOf("secret-chat")))
        assertTrue(LocalMemoryPolicy.isVisibleToModel(fromPrivateConv, setOf("other-chat")))

        // 显式按 id 仍可读到（工具 read 按已知 id 读取，不经过 list/search 的过滤）。
        assertEquals(secret.content, LocalMemoryStore.find(context, assistantA, secret.id)?.content)
        // 软删后 includeDeleted 列表仍可见（用户管理视图需要「显示已删除」找回）
        LocalMemoryStore.delete(context, assistantA, secret.id, actor = actor)
        assertTrue(LocalMemoryStore.list(context, assistantA, includeDeleted = true).any { it.id == secret.id })
    }

    @Test
    fun touchHits_increments_counters_without_version_bump() {
        val e = LocalMemoryStore.create(context, assistantA, draft("命中计数测试"), actor = actor)
        val at = 1_700_000_123_000L
        val changed = LocalMemoryStore.touchHits(context, assistantA, listOf(e.id, e.id, "not-exist"), now = at)
        assertEquals(1, changed)
        val after = LocalMemoryStore.find(context, assistantA, e.id)!!
        assertEquals(1, after.hitCount)
        assertEquals(at, after.lastHitAt)
        assertEquals(e.version, after.version) // 统计不升版本
        assertEquals(1, LocalMemoryStore.revisions(context, assistantA, e.id).size) // 不写修订
        // 其他助手拿不到计数
        assertEquals(0, LocalMemoryStore.touchHits(context, assistantB, listOf(e.id), now = at))
        // 空 ids 不出错
        assertEquals(0, LocalMemoryStore.touchHits(context, assistantA, emptyList()))
    }

    @Test
    fun prefs_defaults_and_per_assistant_write_gate() {
        // 复位后：自动回忆默认关、语义默认开、未对任何助手开写入
        LocalMemoryPrefs.setRecallEnabled(context, false)
        LocalMemoryPrefs.setSemanticEnabled(context, true)
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, false)
        LocalMemoryPrefs.setWriteEnabled(context, assistantB, false)
        val defaults = LocalMemoryPrefs.load(context)
        assertFalse(defaults.recallEnabled)
        assertTrue(defaults.semanticEnabled)
        assertFalse(defaults.canWrite(assistantA))
        assertFalse(defaults.canWrite(assistantB))
        assertFalse(defaults.canWrite("未知助手"))
        assertFalse(defaults.canWrite(null))
        assertFalse(defaults.canWrite("   "))

        // 按助手开关互不影响
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, true)
        val afterA = LocalMemoryPrefs.load(context)
        assertTrue(afterA.canWrite(assistantA))
        assertFalse(afterA.canWrite(assistantB))
        LocalMemoryPrefs.setWriteEnabled(context, assistantA, false)
        assertFalse(LocalMemoryPrefs.load(context).canWrite(assistantA))

        // 空白助手 id 不写入
        LocalMemoryPrefs.setWriteEnabled(context, "   ", true)
        val afterBlank = LocalMemoryPrefs.load(context)
        assertFalse(afterBlank.canWrite(""))
        assertFalse(afterBlank.canWrite("   "))

        // 自动回忆 / 语义开关持久化
        LocalMemoryPrefs.setRecallEnabled(context, true)
        LocalMemoryPrefs.setSemanticEnabled(context, false)
        val toggled = LocalMemoryPrefs.load(context)
        assertTrue(toggled.recallEnabled)
        assertFalse(toggled.semanticEnabled)
    }

    @Test
    fun store_normalizes_and_rejects_blank_or_too_long_content() {
        val blank = runCatching { LocalMemoryStore.create(context, assistantA, draft("   \n  "), actor = actor) }.exceptionOrNull()
        assertTrue(blank is LocalMemoryException)
        assertEquals(LocalMemoryError.INVALID_ARGUMENT, (blank as LocalMemoryException).error)

        val long = "字".repeat(LocalMemoryLimits.MAX_CONTENT_CODEPOINTS + 1)
        val tooLong = runCatching { LocalMemoryStore.create(context, assistantA, draft(long), actor = actor) }.exceptionOrNull()
        assertTrue(tooLong is LocalMemoryException)
        assertEquals(LocalMemoryError.INVALID_ARGUMENT, (tooLong as LocalMemoryException).error)

        // 超长但带首尾空白的正文：规范化后恰好 8000 码点应成功
        val exact = "  " + "字".repeat(LocalMemoryLimits.MAX_CONTENT_CODEPOINTS) + "  "
        val created = LocalMemoryStore.create(context, assistantA, draft(exact), actor = actor)
        assertEquals(LocalMemoryLimits.MAX_CONTENT_CODEPOINTS, LocalMemoryText.codepointLength(created.content))
        assertNotNull(LocalMemoryStore.find(context, assistantA, created.id))
    }
}
