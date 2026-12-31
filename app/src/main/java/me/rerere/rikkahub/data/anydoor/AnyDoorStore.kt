package me.rerere.rikkahub.data.anydoor

import android.content.Context
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 「任意门」本地存储：列表在 filesDir/anydoor/state.json，每个小应用的网页在 filesDir/anydoor/<id>.html。
 *
 * 约束：
 * - 写入先写 .tmp 再 rename，避免写一半留下坏文件；state.json 解析失败时把坏档另存为
 *   state.json.bad-<时间戳>（只留最近两份）再回退到空列表，不静默丢证据。
 * - id 只允许安全字符，防止路径穿越。
 */
object AnyDoorStore {
    const val MAX_APPS = 100
    private const val DIR_NAME = "anydoor"
    private const val STATE_FILE_NAME = "state.json"
    private const val MAX_BAD_BACKUPS = 2

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    private fun stateFile(context: Context): File = File(dir(context), STATE_FILE_NAME)

    private fun htmlFile(context: Context, id: String): File = File(dir(context), "$id.html")

    private fun isSafeId(id: String): Boolean = SAFE_ID.matches(id)

    @Synchronized
    fun load(context: Context): AnyDoorState {
        val file = stateFile(context)
        if (!file.isFile) return AnyDoorState()
        return try {
            val text = file.readText()
            if (text.isBlank()) return AnyDoorState()
            val state = json.decodeFromString<AnyDoorState>(text)
            state.copy(apps = state.apps.filter { isSafeId(it.id) })
        } catch (e: Exception) {
            backupBadState(file)
            AnyDoorState()
        }
    }

    private fun backupBadState(file: File) {
        runCatching {
            val parent = file.parentFile
            val backup = File(parent, "$STATE_FILE_NAME.bad-${System.currentTimeMillis()}")
            file.copyTo(backup, overwrite = true)
            parent?.listFiles { child -> child.name.startsWith("$STATE_FILE_NAME.bad-") }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_BAD_BACKUPS)
                ?.forEach { old -> old.delete() }
        }
    }

    /** 保存一个刚生成的小页面：先落网页正文，再更新列表；任何一步失败都回传中文原因。 */
    @Synchronized
    fun saveApp(context: Context, prompt: String, htmlTitle: String, html: String): Result<AnyDoorApp> {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            return Result.failure(IllegalStateException("需求描述是空的，没法生成小页面。"))
        }
        if (html.isBlank()) {
            return Result.failure(IllegalStateException("生成的网页是空的，没有保存。"))
        }
        if (html.length > AnyDoorHtml.MAX_HTML_CHARS) {
            return Result.failure(IllegalStateException("生成的网页太大了，没有保存。"))
        }

        val app = AnyDoorApp(
            title = displayTitle(htmlTitle, cleanPrompt),
            prompt = cleanPrompt,
        )
        val target = htmlFile(context, app.id)
        return try {
            atomicWrite(target, html)
            val state = load(context)
            val all = state.apps + app
            val dropped = if (all.size > MAX_APPS) all.dropLast(MAX_APPS) else emptyList()
            val kept = if (all.size > MAX_APPS) all.takeLast(MAX_APPS) else all
            if (!saveState(context, state.copy(apps = kept))) {
                target.delete()
                return Result.failure(IllegalStateException("保存小页面列表失败：写入本地存储出错。"))
            }
            dropped.forEach { old -> htmlFile(context, old.id).delete() }
            Result.success(app)
        } catch (e: Exception) {
            runCatching { target.delete() }
            Result.failure(IllegalStateException("保存小页面失败：${e.message ?: "写入文件出错"}", e))
        }
    }

    /** 删除一个小页面（网页文件 + 列表条目）；返回是否有东西真的被删掉。 */
    @Synchronized
    fun delete(context: Context, id: String): Boolean {
        if (!isSafeId(id)) return false
        val state = load(context)
        val inState = state.apps.any { it.id == id }
        val file = htmlFile(context, id)
        val hadFile = file.isFile
        if (inState) {
            val saved = saveState(context, state.copy(apps = state.apps.filterNot { it.id == id }))
            if (!saved) return false
        }
        val fileGone = if (hadFile) runCatching { file.delete() }.getOrDefault(false) else true
        return inState || (hadFile && fileGone)
    }

    /** 读取网页正文；不存在或读失败返回 null，由页面给中文提示。 */
    fun readHtml(context: Context, id: String): String? {
        if (!isSafeId(id)) return null
        val file = htmlFile(context, id)
        if (!file.isFile) return null
        return runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** 列表里显示的标题：优先网页 <title>，没有就用需求描述首行，最长 20 字。 */
    internal fun displayTitle(title: String, prompt: String): String {
        val cleanTitle = title.trim()
        if (cleanTitle.isNotEmpty()) return cleanTitle.take(40)
        val line = prompt.trim().lineSequence().firstOrNull().orEmpty().trim()
        if (line.isEmpty()) return "我的小页面"
        return if (line.length <= 20) line else line.take(20) + "…"
    }

    private fun saveState(context: Context, state: AnyDoorState): Boolean = runCatching {
        atomicWrite(stateFile(context), json.encodeToString(state))
    }.isSuccess

    private fun atomicWrite(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.delete()
            val renamed = tmp.renameTo(target)
            if (!renamed) {
                tmp.delete()
                throw IllegalStateException("写入 ${target.name} 失败")
            }
        }
    }
}
