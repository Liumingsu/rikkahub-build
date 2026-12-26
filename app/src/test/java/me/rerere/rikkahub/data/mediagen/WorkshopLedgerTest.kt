package me.rerere.rikkahub.data.mediagen

import kotlinx.coroutines.runBlocking
import me.rerere.mediagen.model.MediaKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 纯 JVM 单测：任务账本的落盘、重启恢复、幂等建单、终态 finishedAt 与裁剪策略。
 *
 * 账本承载「防重复扣费 / 应用重启恢复」的基础：任务编号、requestId、attempts、状态、远程任务号、产出路径都必须持久化。
 */
class WorkshopLedgerTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("mw-ledger-test-").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun task(
        id: String,
        state: WorkshopTaskState = WorkshopTaskState.QUEUED,
        createdAt: Long = 1_000L,
    ) = WorkshopTask(
        id = id,
        requestId = "req-$id",
        kind = MediaKind.IMAGE,
        providerId = "p",
        providerName = "Provider",
        modelUuid = "u",
        modelId = "m",
        modelName = "Model",
        prompt = "a cat",
        count = 2,
        state = state,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    @Test
    fun `create persists and lists newest first`() = runBlocking {
        val ledger = WorkshopLedger(root)

        val first = ledger.create(task("a", createdAt = 100))
        val second = ledger.create(task("b", createdAt = 200))

        assertNotNull(first)
        assertNotNull(second)
        assertEquals(listOf("b", "a"), ledger.tasks.value.map { it.id })
        assertTrue(File(root, WorkshopLedger.FILE_NAME).isFile)
        assertEquals(2, ledger.load().size)
    }

    @Test
    fun `create is idempotent on task id and request id is queryable`() = runBlocking {
        val ledger = WorkshopLedger(root)
        assertNotNull(ledger.create(task("a")))
        assertNull(ledger.create(task("a")))
        assertEquals(1, ledger.load().size)

        val found = ledger.findByRequestId("req-a")
        assertNotNull(found)
        assertEquals("a", found!!.id)
        assertNull(ledger.findByRequestId("req-missing"))
        assertNull(ledger.get("missing"))
    }

    @Test
    fun `update stores progress and sets finishedAt only at terminal state`() = runBlocking {
        val ledger = WorkshopLedger(root)
        ledger.create(task("a"))

        val running = ledger.update("a", now = 2_000L) {
            it.copy(state = WorkshopTaskState.RUNNING, progress = 40, remoteTaskId = "remote-1")
        }
        assertNotNull(running)
        assertEquals(WorkshopTaskState.RUNNING, running!!.state)
        assertEquals(40, running.progress)
        assertEquals("remote-1", running.remoteTaskId)
        assertEquals(2_000L, running.updatedAt)
        assertNull(running.finishedAt)

        val done = ledger.update("a", now = 3_000L) {
            it.copy(state = WorkshopTaskState.SUCCEEDED, progress = 100)
        }
        assertEquals(3_000L, done!!.finishedAt)
        assertEquals(3_000L, done.updatedAt)
        assertNull(ledger.update("missing", now = 4_000L) { it })
    }

    @Test
    fun `finishedAt is preserved when a terminal task is updated again`() = runBlocking {
        val ledger = WorkshopLedger(root)
        ledger.create(task("a", state = WorkshopTaskState.SUCCEEDED).copy(finishedAt = 1_500L))

        val updated = ledger.update("a", now = 5_000L) { it.copy(delivered = true) }

        assertEquals(1_500L, updated!!.finishedAt)
        assertEquals(5_000L, updated.updatedAt)
        assertTrue(updated.delivered)
    }

    @Test
    fun `ledger survives process restart`() = runBlocking {
        val first = WorkshopLedger(root)
        first.create(task("a"))
        first.update("a", now = 2_000L) {
            it.copy(
                state = WorkshopTaskState.SUBMITTING,
                attempts = 1,
                submittedAt = 2_000L,
                assets = listOf(WorkshopAsset(path = "reference_images/角色/ref-001.png")),
                referenceSlot = "角色",
                estimate = WorkshopCost(amount = 0.5, currency = "CNY", unit = "单价 × 1 张"),
                origin = "ai",
                originConversationId = "conv-1",
            )
        }

        val reopened = WorkshopLedger(root)
        val restored = reopened.load().single()

        assertEquals("a", restored.id)
        assertEquals(WorkshopTaskState.SUBMITTING, restored.state)
        assertEquals(1, restored.attempts)
        assertEquals(2_000L, restored.submittedAt)
        assertEquals(listOf("reference_images/角色/ref-001.png"), restored.assets.map { it.path })
        assertEquals("角色", restored.referenceSlot)
        assertEquals(0.5, restored.estimate.amount!!, 1e-9)
        assertEquals("ai", restored.origin)
        assertEquals("conv-1", restored.originConversationId)
        assertEquals(2, restored.count)
    }

    @Test
    fun `corrupt ledger is backed up and does not crash startup`() = runBlocking {
        File(root, WorkshopLedger.FILE_NAME).writeText("{ this is not json")

        val ledger = WorkshopLedger(root)
        val loaded = ledger.load()

        assertTrue(loaded.isEmpty())
        val backups = root.listFiles()?.filter { it.name.startsWith("${WorkshopLedger.FILE_NAME}.corrupt-") }.orEmpty()
        assertEquals(1, backups.size)
        assertTrue(backups.single().readText().contains("not json"))
    }

    @Test
    fun `remove only drops the record and reports existence`() = runBlocking {
        val ledger = WorkshopLedger(root)
        ledger.create(task("a"))
        val outputFile = File(root, "output.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        assertTrue(ledger.remove("a"))
        assertFalse(ledger.remove("a"))
        assertTrue(ledger.tasks.value.isEmpty())
        assertTrue("产出文件不应随记录删除", outputFile.isFile)
    }

    @Test
    fun `pruning keeps active tasks and drafts beyond the finished budget`() = runBlocking {
        val ledger = WorkshopLedger(root, maxFinishedTasks = 2)
        ledger.create(task("active-1", state = WorkshopTaskState.RUNNING, createdAt = 500))
        ledger.create(task("draft-1", state = WorkshopTaskState.AWAITING_CONFIRMATION, createdAt = 400))
        ledger.create(task("done-1", state = WorkshopTaskState.SUCCEEDED, createdAt = 300))
        ledger.create(task("done-2", state = WorkshopTaskState.FAILED, createdAt = 200))
        ledger.create(task("done-3", state = WorkshopTaskState.SUCCEEDED, createdAt = 100))

        val ids = ledger.tasks.value.map { it.id }.toSet()

        // done-3 最新、done-2 次之保留；done-1 被裁掉；活动任务与待确认草稿永远保留。
        assertEquals(setOf("active-1", "draft-1", "done-2", "done-3"), ids)
        assertEquals(4, ledger.load().size)
    }

    @Test
    fun `restored tasks keep newest first ordering`() = runBlocking {
        val first = WorkshopLedger(root)
        first.create(task("old", state = WorkshopTaskState.SUCCEEDED, createdAt = 100))
        first.create(task("new", state = WorkshopTaskState.FAILED, createdAt = 300))
        first.create(task("mid", state = WorkshopTaskState.CANCELLED, createdAt = 200))

        val reopened = WorkshopLedger(root)

        assertEquals(listOf("new", "mid", "old"), reopened.load().map { it.id })
    }
}
