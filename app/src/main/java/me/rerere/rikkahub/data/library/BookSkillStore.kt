package me.rerere.rikkahub.data.library

import android.content.Context
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File

/**
 * 技能卡缓存：每本书一个 JSON，按（章节, 正文指纹）复用，避免重复生成。
 *
 * 读取失败不静默吞掉：返回带原因的 Result，界面会明确提示。
 */
object BookSkillStore {
    private const val DIR = "book_skills"

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR).apply { mkdirs() }

    private fun file(context: Context, bookId: String) = File(dir(context), "$bookId.json")

    @Synchronized
    fun load(context: Context, bookId: String): Result<List<BookSkillCard>> {
        val f = file(context, bookId)
        if (!f.exists()) return Result.success(emptyList())
        return runCatching {
            bookJson.decodeFromString<List<BookSkillCard>>(f.readText(Charsets.UTF_8))
        }.recoverCatching { error ->
            throw IllegalStateException("技能卡缓存损坏（${f.name}）：${error.message ?: "格式不正确"}", error)
        }
    }

    @Synchronized
    fun save(context: Context, card: BookSkillCard): Result<Unit> = runCatching {
        val existing = load(context, card.bookId).getOrElse {
            // 缓存坏了不静默丢弃：先把坏文件另存一份，再按当前技能卡重建缓存
            val broken = file(context, card.bookId)
            if (broken.exists()) {
                broken.copyTo(
                    File(broken.parentFile, "${broken.name}.broken.${System.currentTimeMillis()}"),
                    overwrite = true,
                )
            }
            emptyList()
        }
        val updated = existing.filterNot { it.chapterIndex == card.chapterIndex } + card
        val f = file(context, card.bookId)
        val tmp = File(f.parentFile, "${f.name}.tmp")
        try {
            tmp.writeText(bookJson.encodeToString(updated), Charsets.UTF_8)
            if (!tmp.renameTo(f)) error("没能替换技能卡缓存文件")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
