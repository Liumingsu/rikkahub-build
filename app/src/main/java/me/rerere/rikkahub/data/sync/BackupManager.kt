package me.rerere.rikkahub.data.sync

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.migration.SettingsJsonMigrator
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.AppDatabaseFactory
import me.rerere.rikkahub.data.db.SQLiteConfiguration
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.files.MediaCreationFiles
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Shared archive format and restore lifecycle for local, WebDAV and S3 backups. */
class BackupManager(
    private val context: Context,
    private val database: AppDatabase,
    private val settingsStore: SettingsStore,
    private val json: Json,
) {
    private val restoreMutex = Mutex()

    suspend fun createBackup(includeDatabase: Boolean, includeFiles: Boolean): File = withContext(Dispatchers.IO) {
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        val archive = File.createTempFile("backup_${timestamp}_", ".zip", context.cacheDir)
        val staging = Files.createTempDirectory(context.cacheDir.toPath(), "backup-").toFile()
        try {
            val settings = settingsStore.awaitLoaded()
            ZipOutputStream(FileOutputStream(archive)).use { zip ->
                zip.putNextEntry(ZipEntry("settings.json"))
                val settingsJson = json.encodeSettings(settings, settingsStore.launchCountFlow.first())
                zip.write(settingsJson.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                if (includeDatabase) {
                    val snapshot = File(staging, SQLiteConfiguration.DATABASE_NAME)
                    createDatabaseSnapshot(snapshot)
                    addFile(zip, snapshot, DatabaseBackup.ARCHIVE_DATABASE)
                }
                if (includeFiles) {
                    for (folder in BACKED_UP_FOLDERS) {
                        val directory = File(context.filesDir, folder)
                        val files = if (folder in NESTED_ATTACHMENT_FOLDERS) {
                            directory.walkTopDown().asSequence()
                        } else {
                            directory.listFiles().orEmpty().asSequence()
                        }
                        for (file in files.filter { it.isFile }) {
                            currentCoroutineContext().ensureActive()
                            // A media result still being downloaded is incomplete and gets renamed when it finishes.
                            if (folder == FileFolders.MEDIA_CREATION &&
                                file.name.endsWith(MediaCreationFiles.PARTIAL_SUFFIX)
                            ) {
                                continue
                            }
                            val relative = file.relativeTo(directory).invariantSeparatorsPath
                            PendingRestore.resolveInside(directory, relative)
                            addFile(zip, file, "$folder/$relative")
                        }
                    }
                }
            }
            archive
        } catch (e: Throwable) {
            archive.delete()
            throw e
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun stageRestore(archive: File, includeDatabase: Boolean, includeFiles: Boolean) =
        withContext(Dispatchers.IO) {
            restoreMutex.withLock {
                val restore = pendingRestore(context)
                val staging = restore.createStagingDirectory()
                try {
                    // 恢复是不可撤销的操作：先把现在盘上的数据整份留一份退路，恢复完发现不对还能从这个 zip 拿回来。
                    // 备份失败就中止这次恢复——宁可不恢复，也不能在没有退路的情况下覆盖用户数据。
                    createPreRestoreBackup()
                    val payload = File(staging, "payload")
                    val stagedDatabase = File(payload, "database/${SQLiteConfiguration.DATABASE_NAME}")
                    val stagedWal = File(stagedDatabase.path + "-wal")
                    val seen = mutableSetOf<String>()
                    var restoredEntries = 0
                    ZipFile(archive).use { zip ->
                        for (entry in zip.entries()) {
                            currentCoroutineContext().ensureActive()
                            if (entry.isDirectory) continue
                            val target = when (entry.name) {
                                "settings.json" -> File(staging, "settings.json")
                                DatabaseBackup.ARCHIVE_DATABASE -> if (includeDatabase) stagedDatabase else null
                                DatabaseBackup.WAL -> if (includeDatabase) stagedWal else null
                                DatabaseBackup.SHM -> null // Rebuilt by SQLite; never restore shared-memory state.
                                else -> if (includeFiles && isAttachment(entry.name)) {
                                    PendingRestore.resolveInside(File(payload, "files"), entry.name)
                                } else {
                                    null
                                }
                            } ?: continue
                            require(seen.add(entry.name)) { "Duplicate backup entry: ${entry.name}" }
                            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs()) {
                                "Cannot create backup staging directory"
                            }
                            zip.getInputStream(entry).use { input ->
                                FileOutputStream(target).use { output ->
                                    input.copyTo(output)
                                    output.fd.sync()
                                }
                            }
                            restoredEntries++
                        }
                    }
                    require(restoredEntries > 0) { "No selected data found in the backup" }
                    require(!stagedWal.exists() || stagedDatabase.exists()) { "Backup WAL has no matching database" }
                    if (stagedDatabase.exists()) {
                        DatabaseBackup.normalize(context, stagedDatabase)
                        // Reject unsupported schemas before publishing; run supported old migrations on the copy.
                        val room = AppDatabaseFactory.create(context, stagedDatabase.absolutePath)
                        try {
                            DatabaseBackup.checkpoint(room.openHelper.writableDatabase)
                        } finally {
                            room.close()
                        }
                        DatabaseBackup.removeSidecars(stagedDatabase)
                    }

                    val settingsFile = File(staging, "settings.json")
                    if (settingsFile.exists()) {
                        val migrated = SettingsJsonMigrator.migrate(settingsFile.readText())
                        val settings = json.decodeFromString<Settings>(migrated)
                        require(!settings.init) { "Backup contains uninitialized settings" }
                        // Persist the migrated value once, including generated IDs, for restart/retry consistency.
                        PendingRestore.writeDurably(
                            settingsFile,
                            json.encodeSettings(settings, json.launchCountOf(migrated))
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    restore.publish(staging)
                } finally {
                    staging.deleteRecursively()
                }
            }
        }

    private fun createDatabaseSnapshot(destination: File) {
        try {
            DatabaseBackup.createSnapshot(database.openHelper.writableDatabase, destination)
        } catch (e: Exception) {
            // 迁移失败、降级安装时 Room 打不开库，应用一碰数据库就崩，只能进安全模式导出。
            // 迁移在事务里，失败会回滚，盘上还是迁移前的完整数据，直接从文件拍快照
            Log.w(TAG, "Room snapshot failed, falling back to the database file", e)
            check(!destination.exists() || destination.delete()) { "Cannot remove partial snapshot" }
            try {
                DatabaseBackup.createFileSnapshot(
                    context,
                    context.getDatabasePath(SQLiteConfiguration.DATABASE_NAME),
                    destination
                )
            } catch (fallback: Exception) {
                e.addSuppressed(fallback)
                throw e
            }
        }
    }

    /**
     * 恢复前把现在盘上的数据另存一份到 cacheDir，格式和正常备份完全一样，可以直接当普通备份恢复回来。
     *
     * 只保留最近 [PRE_RESTORE_KEEP] 份：缓存目录会被系统清，留多了只是白占空间。
     */
    private suspend fun createPreRestoreBackup(): File {
        val directory = File(context.cacheDir, PRE_RESTORE_DIR)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create pre-restore directory" }
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern(PRE_RESTORE_TIME_PATTERN))
        val target = File(directory, "pre-restore-$timestamp.zip")
        val backup = createBackup(includeDatabase = true, includeFiles = true)
        try {
            check(backup.renameTo(target)) { "Cannot move pre-restore backup into place" }
        } catch (e: Throwable) {
            backup.delete()
            throw e
        }
        Log.i(TAG, "Pre-restore backup created: ${target.name} (${target.length()} bytes)")
        prunePreRestoreBackups(directory)
        return target
    }

    // 留着最近几份：文件名只是给人看的，按修改时间倒序排，删掉更早的
    private fun prunePreRestoreBackups(directory: File) {
        val backups = directory.listFiles { file -> file.isFile && file.name.endsWith(".zip") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        backups.drop(PRE_RESTORE_KEEP).forEach { stale ->
            if (!stale.delete()) Log.w(TAG, "Cannot delete stale pre-restore backup: ${stale.name}")
        }
    }

    private fun isAttachment(name: String): Boolean {
        val folder = name.substringBefore('/')
        if (folder !in BACKED_UP_FOLDERS || '/' !in name) return false
        val relative = name.substringAfter('/')
        require(relative.isNotBlank()) { "Invalid backup attachment: $name" }
        require(folder in NESTED_ATTACHMENT_FOLDERS || '/' !in relative) { "Invalid backup attachment: $name" }
        return true
    }

    private fun addFile(zip: ZipOutputStream, file: File, name: String) {
        zip.putNextEntry(ZipEntry(name))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }

    companion object {
        private const val TAG = "BackupManager"

        private val ATTACHMENT_FOLDERS =
            listOf(FileFolders.UPLOAD, FileFolders.SKILLS, FileFolders.FONTS, FileFolders.MEDIA_CREATION)

        /**
         * 应用自己的存档，不是用户导入的附件，所以不写进 [FileFolders]。
         * 共同点：都是她亲手产生、删了再也生成不出来的小文本，丢了聊天记录回得来但它回不来。
         * - `archive` 往昔（`data/archive/ArchiveStore.kt` 的 `archive/state.json`）
         * - `garden` 后花园（`data/garden/GardenStore.kt` 的 `garden/entries.json`：日记/锚点/信件/心愿）
         * - `homestead` 家园（`data/homestead/HomesteadStore.kt` 的 `homestead/state.json`：地、柴火、猫、鱼、种子）
         * - `todo` 待办（`data/todo/TodoStore.kt`）
         * - `pet` 宠物（`data/pet/PetStore.kt`）
         * - `soup` 记录（`data/soup/SoupStore.kt`）
         * - `heartbeat` 心跳规则（`data/heartbeat/SentinelStore.kt`）
         * - `jinianri` 纪念日（`data/jinianri/JinianriStore.kt` 的 `jinianri/state.json`）
         * - 以及 2026-12 批次新增的存档：archive_versions、book_skills、bluetears、chengyu、dream、
         *   ershidian、future_instruction、game、gogame、letters、listen_together、memory、memory_lifecycle、
         *   music、now_card、presence、privacy、stickers、tarot、voice、voice_archive、
         *   （privateroom 私密室加密仓绝不进普通备份/导出）
         *   voice_favorites、wake、active（music_account 含 Cookie，不备份）
         *   voice_favorites、wake、active、moments、astro、ears、anydoor、rolephone（music_account 含 Cookie，不备份）
         * 目录名以字面量对齐：各 Store 的常量都是 private，也不能为了备份去改别人的文件。
         */
        private val SAVE_FOLDERS =
            listOf(
                "archive", "garden", "homestead", "todo", "pet", "soup", "heartbeat", "memory_extras", "jinianri",
                "archive_versions", "book_skills", "bluetears", "chengyu", "dream", "ershidian",
                "future_instruction", "game", "gogame", "letters", "listen_together", "music", "memory",
                "memory_lifecycle", "now_card", "presence", "privacy", "stickers", "tarot",
                "voice", "voice_archive", "voice_favorites", "wake", "active",
                "gomoku", "jingziqi", "cipher", "notice", "moments", "astro", "ears", "anydoor", "rolephone",
                "screen",
                "collection", "story", "books", "readui", "gallery_imported", "lorebook",
                "persona", "go", "asr_voice_tuning", "plugins",
                // ELO-002：继承者决策与按助手 UUID 隔离的数据目录必须一起进出备份。
                "assistant_ownership", "assistants",
            )

        /** 一次备份带走的全部目录：四类附件 + 存档。 */
        private val BACKED_UP_FOLDERS = ATTACHMENT_FOLDERS + SAVE_FOLDERS

        /** Backed up with their subdirectories; the other folders only contain top-level files. */
        private val NESTED_ATTACHMENT_FOLDERS =
            setOf(FileFolders.SKILLS, FileFolders.MEDIA_CREATION) + SAVE_FOLDERS

        // 启动次数不在 Settings 里，备份文件里仍放在 settings.json 的这个字段，和旧备份保持一致
        private const val LAUNCH_COUNT_KEY = "launchCount"

        /** 恢复前自动备份的存放目录（在 cacheDir 下）与保留份数。 */
        private const val PRE_RESTORE_DIR = "pre-restore"
        private const val PRE_RESTORE_KEEP = 2

        // 到毫秒：连着恢复两次也不能把上一份覆盖掉
        private const val PRE_RESTORE_TIME_PATTERN = "yyyyMMdd_HHmmss_SSS"

        private fun Json.encodeSettings(settings: Settings, launchCount: Int): String {
            val fields = encodeToJsonElement(settings).jsonObject + (LAUNCH_COUNT_KEY to JsonPrimitive(launchCount))
            return encodeToString(JsonObject(fields))
        }

        // 更早的备份没有这个字段，按 0 恢复，和它还在 Settings 里时的默认值一致
        private fun Json.launchCountOf(settingsJson: String): Int =
            parseToJsonElement(settingsJson).jsonObject[LAUNCH_COUNT_KEY]?.jsonPrimitive?.intOrNull ?: 0

        private fun pendingRestore(context: Context) = PendingRestore(
            root = File(context.noBackupFilesDir, "backup-restore"),
            databaseFile = context.getDatabasePath(SQLiteConfiguration.DATABASE_NAME),
            filesDir = context.filesDir,
        )

        /** Must finish before Koin, Room, SettingsStore or any background consumers are initialized. */
        suspend fun applyPendingRestore(context: Context, json: Json): Boolean = withContext(Dispatchers.IO) {
            pendingRestore(context).apply { settingsJson ->
                SettingsStore.restoreBeforeInitialization(
                    context = context,
                    settings = json.decodeFromString<Settings>(settingsJson),
                    launchCount = json.launchCountOf(settingsJson),
                )
            }
        }
    }
}
