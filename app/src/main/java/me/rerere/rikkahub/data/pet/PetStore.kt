package me.rerere.rikkahub.data.pet

import android.content.Context
import android.util.Log
import java.io.File
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore

/** 宠物的状态存在本地一个 JSON 里。 */
object PetStore {
    private const val FILE_NAME = "pet.json"
    private const val TAG = "PetStore"
    private const val MAX_CORRUPT_BACKUPS = 2

    /** 最近一次从磁盘读存档时是否发生「解码失败 → 另存原文件 → 用默认值」的回退。 */
    @Volatile
    var corruptFallback: Boolean = false
        private set

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "pet/pet.json")

    // ---------------- 存档自保：损坏另存 + 原子写 ----------------

    /** 解码失败时把原文件另存为 <名字>.corrupt-<时间戳>，只保留最近 [MAX_CORRUPT_BACKUPS] 份。 */
    private fun quarantineCorruptFile(file: File): File? {
        val parent = file.parentFile ?: return null
        return try {
            val stamp = System.currentTimeMillis()
            var backup = File(parent, "${file.name}.corrupt-$stamp")
            var seq = 1
            while (backup.exists()) {
                backup = File(parent, "${file.name}.corrupt-$stamp-$seq")
                seq++
            }
            val saved = file.renameTo(backup) ||
                runCatching { file.copyTo(backup, overwrite = false); true }.getOrDefault(false)
            if (!saved) {
                Log.w(TAG, "损坏存档另存失败：${file.name}")
                return null
            }
            val prefix = "${file.name}.corrupt-"
            parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_CORRUPT_BACKUPS)
                ?.forEach { old ->
                    if (!old.delete()) Log.w(TAG, "旧损坏存档删除失败：${old.name}")
                }
            backup
        } catch (t: Throwable) {
            Log.w(TAG, "损坏存档另存失败：${file.name}", t)
            null
        }
    }

    /** 先写同目录的 .tmp，再 rename 替换原文件；rename 失败就退回直接写，并记一条日志。 */
    private fun writeTextAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text)
            if (tmp.renameTo(file)) return
            Log.w(TAG, "原子替换失败，退回直接写入：${file.name}")
            file.writeText(text)
            runCatching { tmp.delete() }
        } catch (t: Throwable) {
            Log.w(TAG, "原子写入失败，退回直接写入：${file.name}", t)
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
                .onFailure { Log.e(TAG, "直接写入也失败：${file.name}", it) }
        }
    }

    @Synchronized
    fun load(context: Context,
        assistantId: Uuid): PetState {
        val f = file(context, assistantId)
        if (!f.exists()) return PetState()
        corruptFallback = false
        return runCatching {
            petJson.decodeFromString<PetState>(f.readText())
        }.onFailure { error ->
            Log.w(TAG, "宠物存档解码失败，原文件另存后改用默认值", error)
            quarantineCorruptFile(f)
            corruptFallback = true
        }.getOrElse { PetState() }
    }

    @Synchronized
    fun save(context: Context,
        assistantId: Uuid, state: PetState) {
        writeTextAtomic(file(context, assistantId), petJson.encodeToString(state))
    }

    /** 读的时候顺便按流逝时间结算一次。 */
    fun loadSettled(context: Context,
        assistantId: Uuid): PetState {
        val state = load(context, assistantId)
        val advanced = PetRules.advance(state, System.currentTimeMillis())
        if (advanced != state) save(context, assistantId, advanced)
        return advanced
    }

    fun care(context: Context,
        assistantId: Uuid, action: String): Pair<PetState, String> {
        val state = loadSettled(context, assistantId)
        val (next, message) = PetRules.apply(state, action, System.currentTimeMillis())
        save(context, assistantId, next)
        return next to message
    }

    fun rename(context: Context,
        assistantId: Uuid, name: String) {
        val state = load(context, assistantId)
        save(context, assistantId, state.copy(name = name.trim().ifBlank { state.name }))
    }
}
