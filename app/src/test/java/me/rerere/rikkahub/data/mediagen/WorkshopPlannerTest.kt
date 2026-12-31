package me.rerere.rikkahub.data.mediagen

import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationCapabilities
import me.rerere.mediagen.provider.MediaGenerationParameter
import me.rerere.rikkahub.data.model.MediaCreationParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：提交前的数量 / 能力 / 参考图 / 时长校验。
 *
 * 这些规则保证「后端不支持的能力在请求前就被拒绝」，不会等到供应商报错甚至扣费后才发现。
 * 注意：本仓库没有 Kotlin 编译环境时这些测试只是源码，需要在有 Android SDK/JDK 的机器上 `./gradlew :app:testGithubDebugUnitTest` 执行。
 */
class WorkshopPlannerTest {
    private val defaults = MediaCreationParams()

    private fun imageCaps(
        parameters: Set<MediaGenerationParameter> = setOf(
            MediaGenerationParameter.COUNT,
            MediaGenerationParameter.RESOLUTION,
            MediaGenerationParameter.ASPECT_RATIO,
        ),
        imageRoles: Set<ImageRole> = setOf(ImageRole.REFERENCE),
    ) = MediaGenerationCapabilities(
        parameters = parameters,
        imageRoles = imageRoles,
        requiresPrompt = true,
    )

    private fun videoCaps(
        parameters: Set<MediaGenerationParameter> = setOf(
            MediaGenerationParameter.DURATION,
            MediaGenerationParameter.RESOLUTION,
            MediaGenerationParameter.ASPECT_RATIO,
            MediaGenerationParameter.GENERATE_AUDIO,
        ),
        imageRoles: Set<ImageRole> = setOf(ImageRole.FIRST_FRAME, ImageRole.LAST_FRAME),
        framesExcludeReferences: Boolean = true,
    ) = MediaGenerationCapabilities(
        parameters = parameters,
        imageRoles = imageRoles,
        framesExcludeReferences = framesExcludeReferences,
        requiresPrompt = true,
    )

    private fun planImage(
        input: WorkshopPlanInput,
        caps: MediaGenerationCapabilities = imageCaps(),
    ) = WorkshopPlanner.plan(MediaKind.IMAGE, "Seedream", caps, defaults, input)

    private fun planVideo(
        input: WorkshopPlanInput,
        caps: MediaGenerationCapabilities = videoCaps(),
    ) = WorkshopPlanner.plan(MediaKind.VIDEO, "Sora", caps, defaults, input)

    private fun assertRejected(result: WorkshopPlanResult, code: String): String {
        assertTrue("expected Rejected($code) but was $result", result is WorkshopPlanResult.Rejected)
        val rejected = result as WorkshopPlanResult.Rejected
        assertEquals(code, rejected.code)
        assertTrue("rejection message must be non-empty", rejected.message.isNotBlank())
        return rejected.message
    }

    @Test
    fun `model without capabilities is rejected before any request`() {
        val result = planImage(WorkshopPlanInput(prompt = "a cat"), caps = null)

        val message = assertRejected(result, "kind_unsupported")
        assertTrue(message, message.contains("不支持"))
        assertTrue(message, message.contains("Seedream"))
    }

    @Test
    fun `blank prompt is rejected`() {
        val message = assertRejected(planImage(WorkshopPlanInput(prompt = "   ")), "prompt_empty")
        assertTrue(message, message.contains("prompt 不能为空"))
    }

    @Test
    fun `image count must stay within one to four`() {
        assertRejected(planImage(WorkshopPlanInput(prompt = "cat", count = 0)), "count_out_of_range")
        assertRejected(planImage(WorkshopPlanInput(prompt = "cat", count = 5)), "count_out_of_range")
        assertRejected(planImage(WorkshopPlanInput(prompt = "cat", count = -1)), "count_out_of_range")
    }

    @Test
    fun `image count is passed through when backend supports count`() {
        val result = planImage(WorkshopPlanInput(prompt = "cat", count = 4))

        assertTrue(result is WorkshopPlanResult.Ok)
        assertEquals(4, (result as WorkshopPlanResult.Ok).plan.count)
    }

    @Test
    fun `image count defaults to one when omitted`() {
        val result = planImage(WorkshopPlanInput(prompt = "cat"))

        assertTrue(result is WorkshopPlanResult.Ok)
        assertEquals(1, (result as WorkshopPlanResult.Ok).plan.count)
    }

    @Test
    fun `multi image request is rejected when backend lacks count parameter`() {
        val caps = imageCaps(parameters = setOf(MediaGenerationParameter.RESOLUTION))
        val message = assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", count = 3), caps = caps),
            "count_unsupported",
        )
        assertTrue(message, message.contains("一次只能生成 1 张"))
    }

    @Test
    fun `single image request still works when backend lacks count parameter`() {
        val caps = imageCaps(parameters = emptySet())
        val result = planImage(WorkshopPlanInput(prompt = "cat", count = 1), caps = caps)

        assertTrue(result is WorkshopPlanResult.Ok)
        assertEquals(1, (result as WorkshopPlanResult.Ok).plan.count)
    }

    @Test
    fun `references are rejected when backend supports no image input`() {
        val caps = imageCaps(imageRoles = emptySet())

        val message = assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", references = listOf("角色")), caps = caps),
            "references_unsupported",
        )
        assertTrue(message, message.contains("不接受任何图片输入"))
        assertTrue(message, message.contains("角色"))
    }

    @Test
    fun `references are rejected when backend only accepts frame images`() {
        val caps = imageCaps(imageRoles = setOf(ImageRole.FIRST_FRAME, ImageRole.LAST_FRAME))

        val message = assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", references = listOf("角色")), caps = caps),
            "references_unsupported",
        )
        assertTrue(message, message.contains("不支持参考图/改图"))
    }

    @Test
    fun `references are accepted and de-duplicated when backend supports reference role`() {
        val result = planImage(
            WorkshopPlanInput(
                prompt = "  把背景换成雪景  ",
                references = listOf(" 角色 ", "角色"),
            ),
        )

        assertTrue(result is WorkshopPlanResult.Ok)
        val plan = (result as WorkshopPlanResult.Ok).plan
        assertEquals("把背景换成雪景", plan.prompt)
        assertEquals(listOf("角色"), plan.references)
    }

    @Test
    fun `path-like slot names are rejected before slot lookup`() {
        val message = assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", references = listOf("../secret"))),
            "slot_name_invalid",
        )
        assertTrue(message, message.contains("槽位名"))
        assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", references = listOf("a/b"))),
            "slot_name_invalid",
        )
    }

    @Test
    fun `image generation refuses frame slots`() {
        val message = assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", firstFrame = "首帧")),
            "role_unsupported",
        )
        assertTrue(message, message.contains("first_frame"))
    }

    @Test
    fun `video count is always one`() {
        assertRejected(planVideo(WorkshopPlanInput(prompt = "waves", count = 2)), "count_unsupported")
        val result = planVideo(WorkshopPlanInput(prompt = "waves", count = 1))
        assertTrue(result is WorkshopPlanResult.Ok)
        assertEquals(1, (result as WorkshopPlanResult.Ok).plan.count)
    }

    @Test
    fun `video duration accepts auto marker and bounded seconds`() {
        val auto = planVideo(WorkshopPlanInput(prompt = "waves", durationSeconds = WORKSHOP_AUTO_DURATION))
        val max = planVideo(WorkshopPlanInput(prompt = "waves", durationSeconds = WORKSHOP_MAX_VIDEO_SECONDS))
        val tooLong = planVideo(WorkshopPlanInput(prompt = "waves", durationSeconds = WORKSHOP_MAX_VIDEO_SECONDS + 1))
        val zero = planVideo(WorkshopPlanInput(prompt = "waves", durationSeconds = 0))

        assertTrue(auto is WorkshopPlanResult.Ok)
        assertEquals(-1, (auto as WorkshopPlanResult.Ok).plan.durationSeconds)
        assertTrue(max is WorkshopPlanResult.Ok)
        assertEquals(300, (max as WorkshopPlanResult.Ok).plan.durationSeconds)
        assertRejected(tooLong, "duration_out_of_range")
        assertRejected(zero, "duration_out_of_range")
    }

    @Test
    fun `video duration is rejected when backend lacks duration parameter`() {
        val caps = videoCaps(parameters = setOf(MediaGenerationParameter.RESOLUTION))

        val message = assertRejected(
            planVideo(WorkshopPlanInput(prompt = "waves", durationSeconds = 5), caps = caps),
            "param_unsupported",
        )
        assertTrue(message, message.contains("duration_seconds"))
        assertRejected(
            planVideo(WorkshopPlanInput(prompt = "waves", durationSeconds = WORKSHOP_AUTO_DURATION), caps = caps),
            "param_unsupported",
        )
    }

    @Test
    fun `image generation refuses duration parameter`() {
        val message = assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", durationSeconds = 5)),
            "param_unsupported",
        )
        assertTrue(message, message.contains("duration_seconds"))
    }

    @Test
    fun `unsupported resolution and aspect ratio are rejected early`() {
        val caps = imageCaps(parameters = emptySet())
        val withResolution = planImage(
            WorkshopPlanInput(prompt = "cat", resolution = "2K"),
            caps = caps,
        )
        val withAspect = planImage(
            WorkshopPlanInput(prompt = "cat", aspectRatio = "16:9"),
            caps = caps,
        )

        val resolutionMessage = assertRejected(withResolution, "param_unsupported")
        assertTrue(resolutionMessage, resolutionMessage.contains("2K"))
        val aspectMessage = assertRejected(withAspect, "param_unsupported")
        assertTrue(aspectMessage, aspectMessage.contains("16:9"))
    }

    @Test
    fun `video first frame requires first frame role and exactly one image is enforced by slots`() {
        val allowed = planVideo(
            WorkshopPlanInput(prompt = "waves", firstFrame = "首帧"),
            caps = videoCaps(imageRoles = setOf(ImageRole.FIRST_FRAME)),
        )
        assertTrue(allowed is WorkshopPlanResult.Ok)
        assertEquals("首帧", (allowed as WorkshopPlanResult.Ok).plan.firstFrame)

        val noFirst = planVideo(
            WorkshopPlanInput(prompt = "waves", firstFrame = "首帧"),
            caps = videoCaps(imageRoles = setOf(ImageRole.LAST_FRAME)),
        )
        val message = assertRejected(noFirst, "first_frame_unsupported")
        assertTrue(message, message.contains("首帧"))
    }

    @Test
    fun `video last frame requires last frame role`() {
        val result = planVideo(
            WorkshopPlanInput(prompt = "waves", lastFrame = "尾帧"),
            caps = videoCaps(imageRoles = setOf(ImageRole.LAST_FRAME)),
        )
        assertTrue(result is WorkshopPlanResult.Ok)
        assertEquals("尾帧", (result as WorkshopPlanResult.Ok).plan.lastFrame)

        val noLast = planVideo(
            WorkshopPlanInput(prompt = "waves", lastFrame = "尾帧"),
            caps = videoCaps(imageRoles = setOf(ImageRole.FIRST_FRAME)),
        )
        assertRejected(noLast, "last_frame_unsupported")
    }

    @Test
    fun `frames and references cannot be mixed when backend forbids it`() {
        val caps = videoCaps(
            imageRoles = setOf(ImageRole.REFERENCE, ImageRole.FIRST_FRAME),
            framesExcludeReferences = true,
        )

        val message = assertRejected(
            planVideo(
                WorkshopPlanInput(prompt = "waves", references = listOf("角色"), firstFrame = "首帧"),
                caps = caps,
            ),
            "frames_mix_reference",
        )
        assertTrue(message, message.contains("二选一"))
    }

    @Test
    fun `frames and references can be mixed when backend allows it`() {
        val caps = videoCaps(
            imageRoles = setOf(ImageRole.REFERENCE, ImageRole.FIRST_FRAME),
            framesExcludeReferences = false,
        )
        val result = planVideo(
            WorkshopPlanInput(prompt = "waves", references = listOf("角色"), firstFrame = "首帧"),
            caps = caps,
        )

        assertTrue(result is WorkshopPlanResult.Ok)
        val plan = (result as WorkshopPlanResult.Ok).plan
        assertEquals(listOf("角色"), plan.references)
        assertEquals("首帧", plan.firstFrame)
    }

    @Test
    fun `audio switch is rejected for images and when backend lacks audio`() {
        assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", generateAudio = true)),
            "param_unsupported",
        )

        val caps = videoCaps(parameters = setOf(MediaGenerationParameter.DURATION))
        assertRejected(
            planVideo(WorkshopPlanInput(prompt = "waves", generateAudio = false), caps = caps),
            "param_unsupported",
        )
    }

    @Test
    fun `audio switch is accepted for video when backend supports it`() {
        val result = planVideo(WorkshopPlanInput(prompt = "waves", generateAudio = true))

        assertTrue(result is WorkshopPlanResult.Ok)
        assertEquals(true, (result as WorkshopPlanResult.Ok).plan.generateAudio)
    }

    @Test
    fun `seed rejects negative values and unsupported backends`() {
        assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", seed = -1)),
            "param_unsupported",
        )

        val caps = imageCaps(parameters = setOf(MediaGenerationParameter.SEED))
        val message = assertRejected(
            planImage(WorkshopPlanInput(prompt = "cat", seed = -1), caps = caps),
            "seed_invalid",
        )
        assertTrue(message, message.contains("seed 不能为负数"))

        val ok = planImage(WorkshopPlanInput(prompt = "cat", seed = 42), caps = caps)
        assertEquals(42L, (ok as WorkshopPlanResult.Ok).plan.seed)
    }

    @Test
    fun `plan maps count to image params only and never to video`() {
        val imagePlan = WorkshopPlan(prompt = "cat", count = 3, resolution = "2K")
        val imageParams = imagePlan.toMediaCreationParams(MediaKind.IMAGE)
        assertEquals(3, imageParams.count)
        assertEquals("2K", imageParams.resolution)

        val videoPlan = WorkshopPlan(prompt = "waves", count = 1, durationSeconds = 6)
        val videoParams = videoPlan.toMediaCreationParams(MediaKind.VIDEO)
        assertNull(videoParams.count)
        assertEquals(6, videoParams.durationSeconds)
    }
}
