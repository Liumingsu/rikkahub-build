package me.rerere.rikkahub.data.mediagen

import kotlinx.coroutines.runBlocking
import me.rerere.mediagen.model.ImageRole
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 纯 JVM 单测：参考图槽位只存应用私有目录、拒绝越界路径、拒绝非图片字节。
 *
 * 用临时目录当 filesDir；不需要 Android SDK。本仓库没有 Kotlin 编译环境时这些测试只是源码。
 */
class ReferenceSlotStoreTest {
    private lateinit var filesDir: File
    private lateinit var store: ReferenceSlotStore

    private val png = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )
    private val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
    private val gif = "GIF89a".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0x01, 0x00)
    private val webp = "RIFF".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0x24, 0x00, 0x00, 0x00) +
        "WEBP".toByteArray(Charsets.ISO_8859_1) + "VP8 ".toByteArray(Charsets.ISO_8859_1)

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("mw-reference-test-").toFile()
        store = ReferenceSlotStore(filesDir)
    }

    @After
    fun tearDown() {
        filesDir.deleteRecursively()
    }

    private fun picked(bytes: ByteArray) = PickedImage(bytes, "png")

    // ------------------------------------------------------------ 槽位名校验

    @Test
    fun `valid slot names include chinese letters digits underscore hyphen and inner space`() {
        listOf("角色", "角色 1", "hero_1", "a-b", "A1").forEach { name ->
            assertNull("expected valid: $name", store.validateSlotName(name))
        }
    }

    @Test
    fun `path-like blank or too long slot names are rejected`() {
        listOf("", "   ", " 角色", "角色 ", "../evil", "a/b", "a\\b", "..", ".", "a".repeat(25), "角色\u0000").forEach { name ->
            assertNotNull("expected invalid: [$name]", store.validateSlotName(name))
        }
    }

    @Test
    fun `slotDir rejects traversal and resolves valid names inside private root`() {
        assertThrows(IllegalArgumentException::class.java) { store.slotDir("../escape") }
        assertThrows(IllegalArgumentException::class.java) { store.slotDir("a/b") }
        assertThrows(IllegalArgumentException::class.java) { store.slotDir("a\\b") }

        val dir = store.slotDir("角色")
        assertTrue(dir.canonicalPath.startsWith(filesDir.canonicalPath + File.separator))
        assertEquals(File(filesDir, "reference_images/角色").canonicalFile, dir)
    }

    @Test
    fun `isInside accepts nested paths and rejects siblings`() {
        val root = File(filesDir, "reference_images")
        assertTrue(ReferenceSlotStore.isInside(root, root))
        assertTrue(ReferenceSlotStore.isInside(root, File(root, "角色/ref-001.png")))
        assertFalse(ReferenceSlotStore.isInside(root, File(filesDir, "reference_images_evil/x.png")))
        assertFalse(ReferenceSlotStore.isInside(root, File(root, "../outside.png")))
    }

    // ------------------------------------------------------------ 图片类型识别

    @Test
    fun `image extension is detected from real bytes`() {
        assertEquals("png", ReferenceSlotStore.detectImageExtension(png))
        assertEquals("jpg", ReferenceSlotStore.detectImageExtension(jpg))
        assertEquals("gif", ReferenceSlotStore.detectImageExtension(gif))
        assertEquals("webp", ReferenceSlotStore.detectImageExtension(webp))
    }

    @Test
    fun `non image bytes and truncated headers are rejected`() {
        assertNull(ReferenceSlotStore.detectImageExtension("hello world".toByteArray()))
        assertNull(ReferenceSlotStore.detectImageExtension(ByteArray(0)))
        assertNull(ReferenceSlotStore.detectImageExtension(png.copyOfRange(0, 7)))
        assertNull(ReferenceSlotStore.detectImageExtension("RIFF".toByteArray() + ByteArray(4) + "WAVE".toByteArray()))
    }

    // ------------------------------------------------------------ 写入 / 列表 / 清空

    @Test
    fun `set writes png into private slot directory and list reports it`() = runBlocking {
        val slot = store.set("角色", listOf(picked(png)))

        assertEquals("角色", slot.name)
        assertEquals(1, slot.files.size)
        assertTrue(slot.files.single().startsWith("ref-"))
        assertTrue(slot.files.single().endsWith(".png"))
        assertEquals(png.size.toLong(), slot.totalBytes)

        val dir = store.slotDir("角色")
        val file = File(dir, slot.files.single())
        assertTrue(file.isFile)
        assertTrue(file.canonicalPath.startsWith(filesDir.canonicalPath + File.separator))
        assertTrue(ReferenceSlotStore.isInside(File(filesDir, "reference_images"), file))

        val list = store.list()
        assertEquals(listOf("角色"), list.map { it.name })
    }

    @Test
    fun `set rejects non image bytes without writing any file`() = runBlocking {
        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.set("坏图", listOf(picked("not an image".toByteArray()))) }
        }
        assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("不是可识别的图片"))
        assertFalse(store.slotDir("坏图").exists())
    }

    @Test
    fun `set rejects files above twenty megabytes`() = runBlocking {
        val tooBig = ByteArray(ReferenceSlotStore.MAX_FILE_BYTES.toInt() + 1)
        png.copyInto(tooBig)

        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.set("大图", listOf(picked(tooBig))) }
        }
        assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("20MB"))
        assertFalse(store.slotDir("大图").exists())
    }

    @Test
    fun `set enforces max files per slot and append limit`() = runBlocking {
        val eight = List(ReferenceSlotStore.MAX_FILES_PER_SLOT) { picked(png) }
        val full = store.set("满", eight)
        assertEquals(ReferenceSlotStore.MAX_FILES_PER_SLOT, full.files.size)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.set("满", listOf(picked(png)), append = true) }
        }
        assertEquals(ReferenceSlotStore.MAX_FILES_PER_SLOT, store.get("满")!!.files.size)
    }

    @Test
    fun `set enforces max slots and offers a clear error`() = runBlocking {
        repeat(ReferenceSlotStore.MAX_SLOTS) { index ->
            store.set("slot$index", listOf(picked(png)))
        }
        assertEquals(ReferenceSlotStore.MAX_SLOTS, store.list().size)

        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.set("overflow", listOf(picked(png))) }
        }
        assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("槽位数量已达上限"))
    }

    @Test
    fun `append keeps existing files while overwrite replaces the slot`() = runBlocking {
        store.set("角色", listOf(picked(png)))
        val appended = store.set("角色", listOf(picked(jpg)), append = true)
        assertEquals(2, appended.files.size)
        assertTrue(appended.files.any { it.endsWith(".jpg") })

        val overwritten = store.set("角色", listOf(picked(gif)))
        assertEquals(1, overwritten.files.size)
        assertTrue(overwritten.files.single().endsWith(".gif"))
        val leftovers = store.slotDir("角色").listFiles()?.filter { it.isFile }.orEmpty()
        assertEquals(1, leftovers.size)
    }

    @Test
    fun `clear removes one slot and clearAll removes everything`() = runBlocking {
        store.set("a", listOf(picked(png), picked(jpg)))
        store.set("b", listOf(picked(gif)))

        val removedA = store.clear("a")
        assertEquals(2, removedA)
        assertFalse(store.slotDir("a").exists())
        assertEquals(0, store.clear("a"))
        assertEquals(listOf("b"), store.list().map { it.name })

        store.set("c", listOf(picked(png), picked(png)))
        val removedAll = store.clearAll()
        assertEquals(3, removedAll)
        assertTrue(store.list().isEmpty())
        assertFalse(File(filesDir, "reference_images/b").exists())
    }

    // ------------------------------------------------------------ 快照与角色

    @Test
    fun `snapshot resolves references into assets relative to filesDir`() = runBlocking {
        store.set("角色", listOf(picked(png), picked(jpg)))

        val result = store.snapshot(listOf(" 角色 ", "角色"), firstFrame = null, lastFrame = null)

        assertTrue("expected Ok but was $result", result is ReferenceSlotStore.SlotSnapshotResult.Ok)
        val assets = (result as ReferenceSlotStore.SlotSnapshotResult.Ok).assets
        assertEquals(2, assets.size)
        assets.forEach { asset ->
            assertEquals(ImageRole.REFERENCE, asset.role)
            assertTrue(asset.path, asset.path.startsWith("reference_images/角色/ref-"))
            assertFalse(asset.path, asset.path.contains("\\"))
            assertTrue(store.resolvePrivateFile(asset.path).isFile)
        }
    }

    @Test
    fun `snapshot rejects missing or empty reference slot with clear message`() = runBlocking {
        val missing = store.snapshot(listOf("不存在"), null, null)
        assertTrue(missing is ReferenceSlotStore.SlotSnapshotResult.Rejected)
        missing as ReferenceSlotStore.SlotSnapshotResult.Rejected
        assertEquals(ReferenceSlotStore.E_CODE_SLOT_EMPTY, missing.code)
        assertTrue(missing.message, missing.message.contains("不存在或为空"))

        store.set("空槽", listOf(picked(png)))
        store.clear("空槽")
        val emptied = store.snapshot(listOf("空槽"), null, null)
        assertTrue(emptied is ReferenceSlotStore.SlotSnapshotResult.Rejected)
        assertEquals(ReferenceSlotStore.E_CODE_SLOT_EMPTY, (emptied as ReferenceSlotStore.SlotSnapshotResult.Rejected).code)
    }

    @Test
    fun `snapshot rejects invalid slot names before touching the file system`() = runBlocking {
        val result = store.snapshot(listOf("../秘密"), null, null)

        assertTrue(result is ReferenceSlotStore.SlotSnapshotResult.Rejected)
        assertEquals(
            ReferenceSlotStore.E_CODE_BAD_SLOT,
            (result as ReferenceSlotStore.SlotSnapshotResult.Rejected).code,
        )
    }

    @Test
    fun `frame slots must contain exactly one image`() = runBlocking {
        store.set("双图", listOf(picked(png), picked(jpg)))
        store.set("单图", listOf(picked(png)))

        val ambiguous = store.snapshot(emptyList(), firstFrame = "双图", lastFrame = null)
        assertTrue(ambiguous is ReferenceSlotStore.SlotSnapshotResult.Rejected)
        ambiguous as ReferenceSlotStore.SlotSnapshotResult.Rejected
        assertEquals(ReferenceSlotStore.E_CODE_SLOT_AMBIGUOUS, ambiguous.code)
        assertTrue(ambiguous.message, ambiguous.message.contains("恰好放 1 张"))

        val ok = store.snapshot(emptyList(), firstFrame = "单图", lastFrame = null)
        assertTrue(ok is ReferenceSlotStore.SlotSnapshotResult.Ok)
        val assets = (ok as ReferenceSlotStore.SlotSnapshotResult.Ok).assets
        assertEquals(1, assets.size)
        assertEquals(ImageRole.FIRST_FRAME, assets.single().role)

        val missingFrame = store.snapshot(emptyList(), firstFrame = null, lastFrame = "没有")
        assertTrue(missingFrame is ReferenceSlotStore.SlotSnapshotResult.Rejected)
        assertEquals(
            ReferenceSlotStore.E_CODE_SLOT_EMPTY,
            (missingFrame as ReferenceSlotStore.SlotSnapshotResult.Rejected).code,
        )
    }

    @Test
    fun `snapshot rejects more than the total asset limit`() = runBlocking {
        store.set("五张", List(5) { picked(png) })
        store.set("四张", List(4) { picked(jpg) })

        val result = store.snapshot(listOf("五张", "四张"), null, null)

        assertTrue(result is ReferenceSlotStore.SlotSnapshotResult.Rejected)
        val rejected = result as ReferenceSlotStore.SlotSnapshotResult.Rejected
        assertEquals(ReferenceSlotStore.E_CODE_TOO_MANY, rejected.code)
        assertTrue(rejected.message, rejected.message.contains("最多带 ${ReferenceSlotStore.MAX_TOTAL_ASSETS} 张"))
    }

    // ------------------------------------------------------------ 私有路径约束

    @Test
    fun `resolvePrivateFile accepts relative private paths and rejects traversal or absolute paths`() = runBlocking {
        val slot = store.set("角色", listOf(picked(png)))
        val relative = "reference_images/角色/${slot.files.single()}"
        val resolved = store.resolvePrivateFile(relative)
        assertTrue(resolved.isFile)
        assertEquals(resolved.canonicalFile, File(filesDir, relative).canonicalFile)

        assertThrows(IllegalArgumentException::class.java) { store.resolvePrivateFile("../outside.png") }
        assertThrows(IllegalArgumentException::class.java) { store.resolvePrivateFile("reference_images/../../outside.png") }
        assertThrows(IllegalArgumentException::class.java) { store.resolvePrivateFile(File(filesDir, "x.png").absolutePath) }
        assertThrows(IllegalArgumentException::class.java) { store.resolvePrivateFile("   ") }
        assertThrows(IllegalArgumentException::class.java) { store.resolvePrivateFile("C:\\Windows\\System32\\drivers\\etc\\hosts") }
    }

    @Test
    fun `toRelative rejects files outside filesDir and round trips private files`() = runBlocking {
        val slot = store.set("角色", listOf(picked(png)))
        val file = File(store.slotDir("角色"), slot.files.single())

        val relative = store.toRelative(file)
        assertEquals("reference_images/角色/${slot.files.single()}", relative)
        assertEquals(file.canonicalFile, store.resolvePrivateFile(relative).canonicalFile)
        assertEquals(file.canonicalFile, store.resolvePrivateFile(store.toRelative(file)).canonicalFile)

        val outside = File(System.getProperty("java.io.tmpdir"), "mw-outside-${System.nanoTime()}.png")
        assertThrows(IllegalArgumentException::class.java) { store.toRelative(outside) }
    }

    @Test
    fun `mime types follow the detected extension`() {
        assertEquals("image/png", ReferenceSlotStore.mimeTypeOfExtension("png"))
        assertEquals("image/jpeg", ReferenceSlotStore.mimeTypeOfExtension("jpg"))
        assertEquals("image/jpeg", ReferenceSlotStore.mimeTypeOfExtension("JPEG"))
        assertEquals("image/webp", ReferenceSlotStore.mimeTypeOfExtension("webp"))
        assertEquals("image/gif", ReferenceSlotStore.mimeTypeOfExtension("gif"))
        assertEquals("application/octet-stream", ReferenceSlotStore.mimeTypeOfExtension("bin"))
    }
}
