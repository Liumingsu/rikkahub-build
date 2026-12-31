package me.rerere.rikkahub.data.music

import kotlinx.serialization.KSerializer
import java.io.File

/**
 * 音乐相关 JSON 状态文件：原子写、坏档留两份 .bad、凭据文件仅本人可读。
 *
 * 这是「通用要求」里的状态文件约定：先写 .tmp，再 rename 替换；
 * 读坏时不覆盖原文件，把坏档另存为 .bad / .bad.1 后由调用方回默认值。
 */
internal object SafeMusicFiles {
    fun <T> readJsonOrNull(file: File, serializer: KSerializer<T>): T? {
        if (!file.isFile) return null
        val text = runCatching { file.readText() }.getOrNull()
        if (text == null) {
            keepBadCopies(file)
            return null
        }
        return runCatching { musicJson.decodeFromString(serializer, text) }.getOrElse {
            keepBadCopies(file)
            null
        }
    }

    fun writeAtomic(file: File, text: String, ownerOnly: Boolean = true) {
        val parent = file.parentFile ?: return
        parent.mkdirs()
        if (ownerOnly) restrictDir(parent)
        val tmp = File(parent, file.name + ".tmp")
        tmp.writeText(text)
        if (ownerOnly) restrictFile(tmp)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw java.io.IOException("写入失败")
            }
        }
        if (ownerOnly) restrictFile(file)
    }

    /** 坏档保留最近两份：xxx.json.bad（最新）、xxx.json.bad.1（上一份）。 */
    private fun keepBadCopies(file: File) {
        runCatching {
            val parent = file.parentFile ?: return
            val latest = File(parent, file.name + ".bad")
            val older = File(parent, file.name + ".bad.1")
            if (latest.isFile) {
                older.delete()
                latest.renameTo(older)
            }
            file.copyTo(latest, overwrite = true)
        }
    }

    private fun restrictFile(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
            file.setExecutable(false, false)
        }
    }

    private fun restrictDir(dir: File) {
        runCatching {
            dir.setReadable(false, false)
            dir.setExecutable(false, false)
            dir.setReadable(true, true)
            dir.setExecutable(true, true)
        }
    }
}
