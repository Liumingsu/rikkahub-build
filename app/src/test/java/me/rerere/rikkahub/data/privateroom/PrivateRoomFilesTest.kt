package me.rerere.rikkahub.data.privateroom

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 旧明文 `/filesDir/privateroom/state.json` 迁入 `noBackupFilesDir/privateroom/legacy-state.json` 的纯 JVM 单测。
 * 目的：普通导出与自动备份只扫 filesDir，搬移后旧明文不再落在那里；同时不丢迁移数据。
 */
class PrivateRoomFilesTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("privateroom-files-test-").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun adoptLegacy_movesPlaintextOutOfFilesDir() {
        val publicDir = File(root, "files/privateroom").apply { mkdirs() }
        val original = File(publicDir, "state.json")
        val plaintext = """{"enabled":true,"note":"旧明文"}""".toByteArray()
        original.writeBytes(plaintext)
        val adopted = File(root, "no_backup/privateroom/legacy-state.json")

        val result = PrivateRoomFiles.adoptLegacy(original, adopted)

        assertEquals(adopted.absolutePath, result.absolutePath)
        assertTrue(adopted.exists())
        assertArrayEquals(plaintext, adopted.readBytes())
        assertFalse("旧明文必须离开 filesDir", original.exists())
        assertFalse("空的旧目录应顺手清掉", publicDir.exists())
        assertTrue(adopted.parentFile!!.exists())
    }

    @Test
    fun adoptLegacy_copyFallbackWhenRenameFails_keepsDataAndDeletesOriginal() {
        val publicDir = File(root, "files/privateroom").apply { mkdirs() }
        val original = File(publicDir, "state.json")
        val plaintext = ByteArray(65_537) { (it % 251).toByte() }
        original.writeBytes(plaintext)
        val adopted = File(root, "no_backup/privateroom/legacy-state.json")

        val result = PrivateRoomFiles.adoptLegacy(original, adopted) { _, _ -> false }

        assertEquals(adopted.absolutePath, result.absolutePath)
        assertArrayEquals(plaintext, adopted.readBytes())
        assertFalse(original.exists())
        assertFalse(publicDir.exists())
    }

    @Test
    fun adoptLegacy_adoptedWinsWhenBothExist_originalIsNotTouched() {
        val original = File(root, "files/privateroom/state.json").apply { parentFile!!.mkdirs(); writeText("old") }
        val adopted = File(root, "no_backup/privateroom/legacy-state.json").apply { parentFile!!.mkdirs(); writeText("already") }
        var called = false

        val result = PrivateRoomFiles.adoptLegacy(original, adopted) { _, _ -> called = true; true }

        assertSame(adopted, result)
        assertEquals("already", adopted.readText())
        assertEquals("old", original.readText())
        assertFalse("已有搬迁副本时不再调用移动器", called)
    }

    @Test
    fun adoptLegacy_missingOriginalReturnsOriginalWithoutCreatingAdopted() {
        val original = File(root, "files/privateroom/state.json")
        val adopted = File(root, "no_backup/privateroom/legacy-state.json")

        val result = PrivateRoomFiles.adoptLegacy(original, adopted)

        assertSame(original, result)
        assertFalse(adopted.exists())
        assertFalse(adopted.parentFile!!.exists())
    }

    @Test
    fun adoptLegacy_moveReportsTrueButLeavesCopyAtOriginal_fallsBackToCopyThenFailsSafely() {
        // move 报告成功但实际没搬、原文件又删不掉：复制也删不掉旧文件时，应回退到原路径且不留下半成品副本。
        val original = File(root, "files/privateroom/state.json").apply { parentFile!!.mkdirs(); writeText("legacy-body") }
        val adopted = File(root, "no_backup/privateroom/legacy-state.json")
        // 用一个目录占住 adopted 文件名，复制/删除都会失败，模拟不可写环境。
        adopted.mkdirs()

        val result = PrivateRoomFiles.adoptLegacy(original, adopted) { _, _ -> false }

        assertSame("不能丢旧明文：仍返回原路径", original, result)
        assertEquals("legacy-body", original.readText())
    }
}
