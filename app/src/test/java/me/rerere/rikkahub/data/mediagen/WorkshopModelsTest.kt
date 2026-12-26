package me.rerere.rikkahub.data.mediagen

import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：任务模型的状态语义与幂等指纹。
 *
 * 重点：重试是否意味着可能再次扣费、任务是否在途、相同请求的内容指纹是否稳定。
 */
class WorkshopModelsTest {
    private fun request(
        prompt: String = "a cat",
        count: Int = 2,
        originConversationId: String? = "conv-1",
    ) = WorkshopRequest(
        kind = MediaKind.IMAGE,
        providerId = "provider",
        providerName = "Provider",
        modelUuid = "uuid",
        modelId = "model",
        modelName = "Model",
        prompt = prompt,
        count = count,
        originConversationId = originConversationId,
    )

    @Test
    fun `identical requests produce the same fingerprint even with prompt whitespace`() {
        assertEquals(
            request(prompt = "a cat").fingerprint(),
            request(prompt = "  a cat  ").fingerprint(),
        )
    }

    @Test
    fun `fingerprint changes with prompt count origin and assets`() {
        val base = request().fingerprint()

        assertNotEquals(base, request(prompt = "a dog").fingerprint())
        assertNotEquals(base, request(count = 3).fingerprint())
        assertNotEquals(base, request(originConversationId = "conv-2").fingerprint())
        assertNotEquals(base, request(originConversationId = null).fingerprint())

        val oneAsset = request().copy(
            assets = listOf(WorkshopAsset(path = "reference_images/角色/ref-001.png", role = ImageRole.REFERENCE)),
        ).fingerprint()
        val twoAssets = request().copy(
            assets = listOf(
                WorkshopAsset(path = "reference_images/角色/ref-001.png", role = ImageRole.REFERENCE),
                WorkshopAsset(path = "reference_images/角色/ref-002.png", role = ImageRole.REFERENCE),
            ),
        ).fingerprint()
        assertNotEquals(base, oneAsset)
        assertNotEquals(oneAsset, twoAssets)
    }

    @Test
    fun `fingerprint of video requests includes duration and audio`() {
        val base = WorkshopRequest(
            kind = MediaKind.VIDEO,
            providerId = "provider",
            providerName = "Provider",
            modelUuid = "uuid",
            modelId = "video-model",
            modelName = "VideoModel",
            prompt = "waves",
            durationSeconds = 5,
            generateAudio = false,
        ).fingerprint()

        val longer = base.let {
            WorkshopRequest(
                kind = MediaKind.VIDEO,
                providerId = "provider",
                providerName = "Provider",
                modelUuid = "uuid",
                modelId = "video-model",
                modelName = "VideoModel",
                prompt = "waves",
                durationSeconds = 10,
                generateAudio = false,
            ).fingerprint()
        }
        val audio = WorkshopRequest(
            kind = MediaKind.VIDEO,
            providerId = "provider",
            providerName = "Provider",
            modelUuid = "uuid",
            modelId = "video-model",
            modelName = "VideoModel",
            prompt = "waves",
            durationSeconds = 5,
            generateAudio = true,
        ).fingerprint()

        assertNotEquals(base, longer)
        assertNotEquals(base, audio)
    }

    @Test
    fun `task id is readable and request id is unique`() {
        assertEquals("mw-0-abcd", WorkshopIds.newTaskId(nowMillis = 0L, suffix = "abcd"))
        assertEquals("mw-10-xy", WorkshopIds.newTaskId(nowMillis = 36L, suffix = "xy"))

        val first = WorkshopIds.newRequestId()
        val second = WorkshopIds.newRequestId()
        assertTrue(first.startsWith("req-"))
        assertTrue(second.startsWith("req-"))
        assertNotEquals(first, second)
    }

    @Test
    fun `state groups drive cancel and terminal handling`() {
        assertTrue(WorkshopTaskState.AWAITING_CONFIRMATION.canCancel)
        assertTrue(WorkshopTaskState.QUEUED.isActive)
        assertTrue(WorkshopTaskState.QUEUED.canCancel)
        assertTrue(WorkshopTaskState.SUBMITTING.isActive)
        assertTrue(WorkshopTaskState.RUNNING.isActive)
        assertTrue(WorkshopTaskState.DOWNLOADING.isActive)
        assertFalse(WorkshopTaskState.AWAITING_CONFIRMATION.isActive)
        assertTrue(WorkshopTaskState.SUCCEEDED.isTerminal)
        assertTrue(WorkshopTaskState.FAILED.isTerminal)
        assertTrue(WorkshopTaskState.CANCELLED.isTerminal)
        assertFalse(WorkshopTaskState.SUCCEEDED.isActive)
        assertFalse(WorkshopTaskState.SUCCEEDED.canCancel)
        assertFalse(WorkshopTaskState.FAILED.canCancel)
    }

    @Test
    fun `failed task can retry and paid confirmation depends on remote progress`() {
        val freshFailure = WorkshopTask(id = "t1", state = WorkshopTaskState.FAILED, retryable = true)
        assertTrue(freshFailure.canRetry)
        assertTrue(freshFailure.retryNeedsPaidConfirmation)

        val withRemoteTask = freshFailure.copy(remoteTaskId = "remote-1")
        assertTrue(withRemoteTask.canRetry)
        assertFalse("有远程任务号时续查不会重复提交，不需要重新确认费用", withRemoteTask.retryNeedsPaidConfirmation)

        val withRemoteOutput = freshFailure.copy(
            remoteOutputs = listOf(WorkshopRemoteOutput(url = "https://example.test/a.png", mimeType = "image/png")),
        )
        assertTrue(withRemoteOutput.canRetry)
        assertFalse("已有远程产出时只需续下载，不需要重新确认费用", withRemoteOutput.retryNeedsPaidConfirmation)
    }

    @Test
    fun `non retryable or non failed tasks cannot retry`() {
        val nonRetryable = WorkshopTask(id = "t1", state = WorkshopTaskState.FAILED, retryable = false)
        val succeeded = WorkshopTask(id = "t2", state = WorkshopTaskState.SUCCEEDED, retryable = true)
        val cancelled = WorkshopTask(id = "t3", state = WorkshopTaskState.CANCELLED, retryable = true)

        assertFalse(nonRetryable.canRetry)
        assertFalse(succeeded.canRetry)
        assertFalse(cancelled.canRetry)
        assertFalse(succeeded.retryNeedsPaidConfirmation)
        assertFalse(cancelled.retryNeedsPaidConfirmation)
    }

    @Test
    fun `in flight window covers drafts and active tasks only`() {
        assertTrue(WorkshopTask(id = "d", state = WorkshopTaskState.AWAITING_CONFIRMATION).isInFlight)
        assertTrue(WorkshopTask(id = "q", state = WorkshopTaskState.QUEUED).isInFlight)
        assertTrue(WorkshopTask(id = "p", state = WorkshopTaskState.PREPARING).isInFlight)
        assertTrue(WorkshopTask(id = "s", state = WorkshopTaskState.SUBMITTING).isInFlight)
        assertTrue(WorkshopTask(id = "r", state = WorkshopTaskState.RUNNING).isInFlight)
        assertTrue(WorkshopTask(id = "d2", state = WorkshopTaskState.DOWNLOADING).isInFlight)
        assertFalse(WorkshopTask(id = "f", state = WorkshopTaskState.FAILED, retryable = true).isInFlight)
        assertFalse(WorkshopTask(id = "c", state = WorkshopTaskState.CANCELLED).isInFlight)
        assertFalse(WorkshopTask(id = "ok", state = WorkshopTaskState.SUCCEEDED).isInFlight)
    }

    @Test
    fun `state labels are user facing and distinct`() {
        val labels = WorkshopTaskState.entries.map { stateLabel(it) }
        assertEquals(WorkshopTaskState.entries.size, labels.toSet().size)
        assertTrue(labels.all { it.isNotBlank() })
        assertEquals("待确认", stateLabel(WorkshopTaskState.AWAITING_CONFIRMATION))
        assertEquals("已完成", stateLabel(WorkshopTaskState.SUCCEEDED))
    }
}
