package me.rerere.rikkahub.data.heartbeat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory

class HeartbeatTimelineTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    private fun legacy(
        id: String,
        date: String,
        dateLabel: String = date,
        text: String = "旧心跳原文 $id",
        index: Int = 1,
        importedAt: Long = 0L,
        dateEstimated: Boolean = false,
    ) = HeartbeatRecord(
        id = id,
        index = index,
        dateLabel = dateLabel,
        date = date,
        dateEstimated = dateEstimated,
        text = text,
        importedAt = importedAt,
    )

    private fun beat(
        id: String,
        atMs: Long,
        outcome: String = "silent",
        note: String = "",
        message: String = "",
        nextMinutes: Int = 55,
        modelName: String = "",
    ) = HeartbeatLoopBeat(
        id = id,
        at = atMs,
        outcome = outcome,
        note = note,
        message = message,
        nextMinutes = nextMinutes,
        modelName = modelName,
    )

    private fun tempFile(): File =
        File(createTempDirectory("heartbeat-timeline-test").toFile(), "timeline_beats.json")

    @Test
    fun `legacy day precision sorts at local midnight and unknown date goes last`() {
        val exact = beat("loop-1", at(2026, 12, 17, 4, 53), outcome = "spoke", message = "一句心里话")
        val day = legacy("hb-day", "2026-12-17", dateEstimated = true)
        val unknown = legacy("hb-unknown", "", dateLabel = "日期不详")
        val merged = HeartbeatTimeline.mergeEntries(listOf(day, unknown), listOf(exact), zone = zone)

        assertEquals(listOf("loop:loop-1", "legacy:hb-day", "legacy:hb-unknown"), merged.entries.map { it.stableId })
        assertEquals(TimelineDatePrecision.EXACT, merged.entries[0].datePrecision)
        assertEquals(TimelineDatePrecision.DAY, merged.entries[1].datePrecision)
        assertEquals(TimelineDatePrecision.UNKNOWN, merged.entries[2].datePrecision)
        assertNull(merged.entries[1].occurredAtMs)
        assertEquals(at(2026, 12, 17, 0, 0), merged.entries[1].sortAtMs)
        assertEquals(Long.MIN_VALUE, merged.entries[2].sortAtMs)
        assertTrue(merged.entries[1].title.startsWith("约"))
        assertFalse(merged.entries[1].title.contains("前"))
        assertTrue(merged.entries[2].title.contains("日期不详"))
    }

    @Test
    fun `same day legacy records use index ascending then importedAt descending`() {
        val firstOld = legacy("a", "2026-12-17", index = 1, importedAt = 100L)
        val firstNew = legacy("b", "2026-12-17", index = 1, importedAt = 300L)
        val second = legacy("c", "2026-12-17", index = 2, importedAt = 400L)
        val entries = HeartbeatTimeline.mergeEntries(listOf(firstOld, second, firstNew), emptyList(), zone = zone).entries
        assertEquals(listOf("legacy:b", "legacy:a", "legacy:c"), entries.map { it.stableId })
    }

    @Test
    fun `same millisecond beats both survive replay dedups and same id conflict keeps both`() {
        val now = at(2026, 12, 17, 4, 53)
        val first = beat("loop-same-1", now, message = "第一条")
        val second = beat("loop-same-2", now, message = "第二条")

        val once = HeartbeatTimeline.mergeLoopBeats(emptyList(), listOf(first, second))
        assertEquals(2, once.beats.size)
        assertEquals(listOf("loop-same-1", "loop-same-2"), once.beats.map { it.id })

        val replay = HeartbeatTimeline.mergeLoopBeats(once.beats, listOf(first.copy(), second.copy()))
        assertFalse(replay.changed)
        assertEquals(2, replay.beats.size)

        val conflict = HeartbeatTimeline.mergeLoopBeats(once.beats, listOf(first.copy(message = "改写后的第一条")))
        assertEquals(3, conflict.beats.size)
        assertEquals(1, conflict.conflictCount)
        assertTrue(conflict.beats.any { it.id.startsWith("loop-same-1#") })
    }

    @Test
    fun `retention holds 90 beats after loop window shrinks and backfill is idempotent`() {
        val target = tempFile()
        val base = at(2026, 12, 1, 0, 0)
        val all = (1..90).map { beat("loop-$it", base + it * 60_000L, message = "第 $it 次") }
        val first80 = all.take(80)

        assertTrue(HeartbeatTimelineStore.mergeInto(target, first80, first80))
        assertTrue(HeartbeatTimelineStore.mergeInto(target, all.drop(80), all.takeLast(80)))
        assertEquals(90, HeartbeatTimelineStore.loadFrom(target).beats.size)

        // 模拟 loop.json 仍只保留最近 80 条，重复回填不会产生重复。
        val window = all.sortedByDescending { it.at }.take(80)
        assertTrue(HeartbeatTimelineStore.mergeInto(target, window, window))
        val reloaded = HeartbeatTimelineStore.loadFrom(target)
        assertFalse(reloaded.corrupt)
        assertEquals(90, reloaded.beats.size)
        assertEquals(90, reloaded.beats.distinctBy { it.id }.size)

        // 模拟留存写失败后下一次用窗口补回：先只写窗口，再合并新写入。
        val fresh = tempFile()
        assertTrue(HeartbeatTimelineStore.mergeInto(fresh, emptyList(), window))
        assertEquals(80, HeartbeatTimelineStore.loadFrom(fresh).beats.size)
        val newBeat = beat("loop-91", base + 91 * 60_000L, message = "第 91 次")
        assertTrue(HeartbeatTimelineStore.mergeInto(fresh, listOf(newBeat), listOf(newBeat) + window.take(79)))
        assertEquals(81, HeartbeatTimelineStore.loadFrom(fresh).beats.size)
    }

    @Test
    fun `corrupt file is quarantined and readable window still shows`() {
        val target = tempFile()
        target.parentFile?.mkdirs()
        target.writeText("{ broken json", Charsets.UTF_8)

        val loaded = HeartbeatTimelineStore.loadFrom(target)
        assertTrue(loaded.corrupt)
        assertTrue(loaded.beats.isEmpty())
        val backups = target.parentFile!!.listFiles { file -> file.name.startsWith("${target.name}.corrupt-") }
        assertTrue(!backups.isNullOrEmpty())

        val window = (1..5).map { beat("loop-$it", at(2026, 12, 17, it, 0)) }
        assertTrue(HeartbeatTimelineStore.mergeInto(target, emptyList(), window))
        assertEquals(5, HeartbeatTimelineStore.loadFrom(target).beats.size)
        assertTrue(target.parentFile!!.listFiles { file -> file.name.startsWith("${target.name}.corrupt-") }!!.isNotEmpty())

        val fromLegacy = HeartbeatTimeline.mergeEntries(listOf(legacy("hb-1", "2026-12-16")), window, zone = zone)
        assertEquals(6, fromLegacy.entries.size)
    }

    @Test
    fun `outcome quiet aliases silent and sleep marker never leaks into legacy`() {
        assertEquals("silent", HeartbeatTimeline.normalizeOutcome("quiet"))
        assertEquals(HeartbeatTimeline.outcomeLabel("quiet"), HeartbeatTimeline.outcomeLabel("silent"))
        assertEquals("只是安静着", HeartbeatTimeline.outcomeLabel("quiet"))
        assertEquals("说了一句话", HeartbeatTimeline.outcomeLabel("spoke"))
        assertEquals("醒来时出了点差错", HeartbeatTimeline.outcomeLabel("error"))

        val oldText = "Thinking 一段字\n[sleep：55min]"
        val old = legacy("hb-sleep", "2026-12-17", text = oldText)
        val oldEntry = HeartbeatTimeline.buildLegacyEntry(old, zone)
        assertEquals(oldText, oldEntry.rawText)
        assertEquals(heartbeatSections(oldText), oldEntry.sections)
        assertNull(oldEntry.outcome)
        assertEquals(0, oldEntry.nextMinutes)

        val newBeat = beat("loop-sleep", at(2026, 12, 17, 4, 53), message = "心里话\n[sleep：45min]", nextMinutes = 0)
        val newEntry = HeartbeatTimeline.buildLoopEntry(newBeat, zone = zone)
        assertFalse(newEntry.rawText.contains("sleep"))
        assertEquals(45, newEntry.nextMinutes)
        assertEquals("心里话\n[sleep：45min]", newEntry.message)

        val a = HeartbeatTimeline.newBeatId(at(2026, 12, 17, 4, 53))
        val b = HeartbeatTimeline.newBeatId(at(2026, 12, 17, 4, 53))
        assertTrue(a.startsWith("loop-"))
        assertNotEquals(a, b)
    }

    @Test
    fun `same id loop conflict compares every source field and replay dedups`() {
        val baseAt = at(2026, 12, 17, 4, 53)
        val base = beat("loop-fields", baseAt, message = "原始消息")
        val variants = listOf(
            base.copy(at = baseAt + 1_000L),
            base.copy(message = "改写后的消息"),
            base.copy(modelName = "另一个模型"),
            base.copy(nextMinutes = 90),
            base.copy(outcome = "spoke"),
            base.copy(note = "补记"),
        )
        for (variant in variants) {
            val merged = HeartbeatTimeline.mergeEntries(emptyList(), listOf(base, variant))
            assertEquals("同 id 字段变化不应静默丢弃：$variant", 2, merged.entries.size)
            assertEquals(1, merged.conflictCount)
            assertEquals(1, merged.entries.count { it.stableId == "loop:loop-fields" })
            val conflict = merged.entries.single { it.stableId.startsWith("loop:loop-fields#") }
            assertEquals(variant.at, conflict.occurredAtMs)
            assertEquals(variant.modelName, conflict.modelName)
            assertEquals(variant.nextMinutes, conflict.nextMinutes)
            assertEquals(HeartbeatTimeline.normalizeOutcome(variant.outcome), conflict.outcome)
            assertEquals(variant.note, conflict.note)
        }

        val replay = HeartbeatTimeline.mergeEntries(emptyList(), listOf(base.copy(), base.copy()))
        assertEquals(1, replay.entries.size)
        assertEquals(0, replay.conflictCount)
    }

    @Test
    fun `same id legacy conflict compares every source field and replay dedups`() {
        val base = legacy("hb-fields", "2026-12-17", text = "原始正文", index = 1, importedAt = 100L)
        val variants = listOf(
            base.copy(dateLabel = "约 2026-12-17"),
            base.copy(importedAt = 200L),
            base.copy(date = "2026-12-18"),
            base.copy(dateEstimated = true),
            base.copy(text = "改写正文"),
            base.copy(index = 2),
        )
        for (variant in variants) {
            val merged = HeartbeatTimeline.mergeEntries(listOf(base, variant), emptyList())
            assertEquals("同 id 旧记录字段变化不应静默丢弃：$variant", 2, merged.entries.size)
            assertEquals(1, merged.conflictCount)
            assertEquals(1, merged.entries.count { it.stableId.startsWith("legacy:hb-fields#") })
        }

        val replay = HeartbeatTimeline.mergeEntries(listOf(base, base.copy()), emptyList())
        assertEquals(1, replay.entries.size)
        assertEquals(0, replay.conflictCount)
    }

    @Test
    fun `loadFrom preserves unsuffixed same id different content without silent dedup`() {
        val target = tempFile()
        target.parentFile?.mkdirs()
        val first = beat("loop-disk", 1_700_000_000_000L, message = "first")
        val second = first.copy(at = first.at + 1_000L, message = "second")
        val third = first.copy(modelName = "other-model")
        fun jsonOf(beats: List<HeartbeatLoopBeat>): String =
            "{\"version\":1,\"beats\":[" + beats.joinToString(",") { item ->
                "{\"id\":\"${item.id}\",\"at\":${item.at},\"outcome\":\"${item.outcome}\"," +
                    "\"note\":\"${item.note}\",\"message\":\"${item.message}\"," +
                    "\"nextMinutes\":${item.nextMinutes},\"modelName\":\"${item.modelName}\"}"
            } + "]}"

        target.writeText(jsonOf(listOf(first, second, third, first.copy())), Charsets.UTF_8)

        val loaded = HeartbeatTimelineStore.loadFrom(target)
        assertFalse(loaded.corrupt)
        assertEquals(3, loaded.beats.size)
        assertEquals("loop-disk", loaded.beats[0].id)
        assertTrue(loaded.beats[1].id.startsWith("loop-disk#"))
        assertTrue(loaded.beats[2].id.startsWith("loop-disk#"))
        assertNotEquals(loaded.beats[1].id, loaded.beats[2].id)
        assertEquals(second.copy(id = loaded.beats[1].id), loaded.beats[1])
        assertEquals(third.copy(id = loaded.beats[2].id), loaded.beats[2])

        // 重复读取保持幂等，不产生新后缀
        assertEquals(loaded.beats, HeartbeatTimelineStore.loadFrom(target).beats)
    }

    @Test
    fun `loop update and timeline snapshot interleave without lock inversion`() {
        val loopLock = Any()
        val timelineLock = Any()
        val loopOwner = AtomicReference<Thread?>(null)
        val timelineOwner = AtomicReference<Thread?>(null)
        val violations = Collections.synchronizedList(mutableListOf<String>())
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val loopCommitDone = CountDownLatch(1)
        val writerBetweenLocks = CountDownLatch(1)
        val readerInTimeline = CountDownLatch(1)
        val finished = CountDownLatch(2)
        val timeoutMs = 5_000L

        fun checkNoNestedLock(holder: String) {
            val current = Thread.currentThread()
            if (holder == "loop" && timelineOwner.get() === current) violations.add("Loop 锁内持有 Timeline 锁")
            if (holder == "timeline" && loopOwner.get() === current) violations.add("Timeline 锁内持有 Loop 锁")
        }

        fun runLoopCritical(phase: Int) {
            synchronized(loopLock) {
                loopOwner.set(Thread.currentThread())
                try {
                    checkNoNestedLock("loop")
                    if (phase == 0) loopCommitDone.countDown()
                } finally {
                    loopOwner.set(null)
                }
            }
        }

        fun runTimelineCritical(phase: Int) {
            synchronized(timelineLock) {
                timelineOwner.set(Thread.currentThread())
                try {
                    checkNoNestedLock("timeline")
                    if (phase == 0) readerInTimeline.countDown()
                } finally {
                    timelineOwner.set(null)
                }
            }
        }

        val writer = Thread({
            try {
                repeat(20) { phase ->
                    HeartbeatStoreCoordinator.commitLoopThenMerge(
                        commitLoop = { runLoopCritical(phase) },
                        mergeTimeline = {
                            if (phase == 0) {
                                // 两阶段交错：Loop 锁已释放，此时让快照进入 Timeline 锁
                                writerBetweenLocks.countDown()
                                assertTrue(readerInTimeline.await(timeoutMs, TimeUnit.MILLISECONDS))
                            }
                            runTimelineCritical(phase)
                        },
                    )
                }
            } catch (error: Throwable) {
                errors.add(error)
            } finally {
                finished.countDown()
            }
        }, "heartbeat-loop-update")

        val reader = Thread({
            try {
                repeat(20) { phase ->
                    HeartbeatStoreCoordinator.snapshotFromInputs(
                        readLoopWindow = {
                            if (phase == 0) assertTrue(loopCommitDone.await(timeoutMs, TimeUnit.MILLISECONDS))
                            runLoopCritical(phase)
                            emptyList()
                        },
                        readLegacy = { emptyList() },
                        buildSnapshot = { _, _ ->
                            if (phase == 0) assertTrue(writerBetweenLocks.await(timeoutMs, TimeUnit.MILLISECONDS))
                            runTimelineCritical(phase)
                        },
                    )
                }
            } catch (error: Throwable) {
                errors.add(error)
            } finally {
                finished.countDown()
            }
        }, "heartbeat-timeline-snapshot")

        writer.start()
        reader.start()
        assertTrue("两个线程未在超时内结束，疑似死锁", finished.await(timeoutMs, TimeUnit.MILLISECONDS))
        writer.join(timeoutMs)
        reader.join(timeoutMs)
        assertFalse(writer.isAlive)
        assertFalse(reader.isAlive)
        assertTrue("并发线程异常：$errors", errors.isEmpty())
        assertTrue("检测到锁序倒置：$violations", violations.isEmpty())
    }
}
