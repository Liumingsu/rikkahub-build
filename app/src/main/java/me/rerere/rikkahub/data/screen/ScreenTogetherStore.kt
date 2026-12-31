package me.rerere.rikkahub.data.screen

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * 「一起看屏幕」的本地小存档：filesDir/screen/state.json + filesDir/screen/captures 目录下的 jpg。
 *
 * 只放截到的图和最近几次的一句话记录，不碰数据库。
 */
class ScreenTogetherStore(context: Context) {
    private val appContext = context.applicationContext
    private val rootDir = File(appContext.filesDir, DIR_NAME)
    private val stateFile = File(rootDir, STATE_FILE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val mutex = Mutex()

    fun load(): ScreenTogetherState {
        if (!stateFile.exists()) return ScreenTogetherState()
        return runCatching {
            val text = stateFile.readText(Charsets.UTF_8)
            json.decodeFromString<ScreenTogetherState>(text)
        }.getOrElse {
            backupCorruptState()
            ScreenTogetherState()
        }
    }

    suspend fun addRecord(record: ScreenTogetherRecord): ScreenTogetherState = mutex.withLock {
        val current = load()
        val next = current.copy(records = (listOf(record) + current.records).take(MAX_RECORDS))
        write(next)
        pruneOldCaptures(next)
        next
    }

    suspend fun markSaved(
        recordId: String,
        summary: String,
        memoryPath: String,
    ): ScreenTogetherState = mutex.withLock {
        val current = load()
        val next = current.copy(
            records = current.records.map { record ->
                if (record.id == recordId) {
                    record.copy(summary = summary, savedToMemory = true, memoryPath = memoryPath)
                } else {
                    record
                }
            }
        )
        write(next)
        next
    }

    /**
     * 把一帧 JPEG 字节存成独立文件。文件名带时间戳和随机后缀，避免重名。
     */
    fun saveCapture(source: String, bytes: ByteArray): File {
        val dir = capturesDir()
        ensureDir(dir)
        val fileName = "screen_${source}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.jpg"
        val target = File(dir, fileName)
        val temp = File(dir, "$fileName.tmp")
        temp.writeBytes(bytes)
        atomicMove(temp, target)
        return target
    }

    /**
     * 把存档里的相对路径还原成文件。只允许 filesDir 以内的路径，防止坏档指向外部文件。
     */
    fun fileFor(relativePath: String): File? {
        if (relativePath.isBlank()) return null
        return runCatching {
            val root = appContext.filesDir.canonicalFile
            val candidate = File(appContext.filesDir, relativePath).canonicalFile
            if (candidate.path == root.path || candidate.path.startsWith(root.path + File.separator)) {
                candidate
            } else {
                null
            }
        }.getOrNull()
    }

    fun relativePathOf(file: File): String {
        return runCatching {
            val root = appContext.filesDir.canonicalFile
            val target = file.canonicalFile
            if (target.path.startsWith(root.path + File.separator)) {
                target.relativeTo(root).invariantSeparatorsPath
            } else {
                file.name
            }
        }.getOrElse { file.name }
    }

    private fun write(state: ScreenTogetherState) {
        ensureDir(rootDir)
        val temp = File(rootDir, "$STATE_FILE.tmp")
        temp.writeText(json.encodeToString(state), Charsets.UTF_8)
        atomicMove(temp, stateFile)
    }

    private fun atomicMove(temp: File, target: File) {
        target.parentFile?.let { ensureDir(it) }
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            // 个别文件系统不支持 nio 的原子移动：退回到同目录 rename，再退回覆盖复制
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
    }

    private fun backupCorruptState() {
        runCatching {
            ensureDir(rootDir)
            val newest = File(rootDir, "$STATE_FILE.bad")
            val older = File(rootDir, "$STATE_FILE.bad.1")
            if (newest.exists()) {
                if (older.exists()) older.delete()
                newest.copyTo(older, overwrite = true)
            }
            stateFile.copyTo(newest, overwrite = true)
            stateFile.delete()
        }
    }

    private fun pruneOldCaptures(state: ScreenTogetherState) {
        val referenced = state.records.mapNotNull { it.imagePath }.toSet()
        val cutoff = System.currentTimeMillis() - CAPTURE_KEEP_MS
        capturesDir().listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            if (file.name.endsWith(".tmp")) {
                file.delete()
                return@forEach
            }
            val relative = relativePathOf(file)
            if (relative !in referenced && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    private fun ensureDir(dir: File) {
        if (!dir.exists()) dir.mkdirs()
    }

    private fun capturesDir(): File = File(rootDir, CAPTURES_DIR)

    companion object {
        private const val DIR_NAME = "screen"
        private const val STATE_FILE = "state.json"
        private const val CAPTURES_DIR = "captures"
        private const val MAX_RECORDS = 12
        private const val CAPTURE_KEEP_MS = 24L * 60L * 60L * 1000L
    }
}
