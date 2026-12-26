package me.rerere.rikkahub.data.go

import android.content.Context
import java.io.File

/** 题库和进度都存在本地。 */
object TsumegoStore {
    private const val FILE = "tsumego.json"

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "go/$FILE").apply { parentFile?.mkdirs() }

    private val ASSETS = listOf(
        "tsumego_gogameguru.json",
        "tsumego_pack2.json",
        "tsumego_pro.json",
        "tsumego_pro2.json",
    )

    private var assetCache: List<TsumegoProblem>? = null

    /** 内置题库，从 assets 里读一次就缓存住。 */
    @Synchronized
    private fun loadAsset(context: Context): List<TsumegoProblem> {
        assetCache?.let { return it }
        val all = mutableListOf<TsumegoProblem>()
        for (name in ASSETS) {
            val part = runCatching {
                context.assets.open(name).use { input ->
                    tsumegoJson.decodeFromString<List<TsumegoProblem>>(
                        input.readBytes().decodeToString()
                    )
                }
            }.getOrElse { emptyList() }
            all.addAll(part)
        }
        assetCache = all
        return all
    }

    fun loadAll(context: Context): List<TsumegoProblem> {
        val imported = runCatching {
            val f = file(context)
            if (!f.exists()) emptyList()
            else tsumegoJson.decodeFromString<List<TsumegoProblem>>(f.readText())
        }.getOrElse { emptyList() }
        return BuiltinTsumego.problems + loadAsset(context) + imported
    }

    fun saveImported(context: Context, problems: List<TsumegoProblem>) {
        runCatching { file(context).writeText(tsumegoJson.encodeToString(problems)) }
    }

    fun importSgf(context: Context, text: String): Int {
        val parsed = SgfParser.parseCollection(text, "imp" + System.currentTimeMillis())
        if (parsed.isEmpty()) return 0
        val existing = runCatching {
            val f = file(context)
            if (!f.exists()) emptyList() else tsumegoJson.decodeFromString<List<TsumegoProblem>>(f.readText())
        }.getOrElse { emptyList() }
        saveImported(context, existing + parsed)
        return parsed.size
    }

    // ---- 进度 ----
    private const val PROGRESS = "progress.json"

    private fun progressFile(context: Context): File =
        File(context.applicationContext.filesDir, "go/$PROGRESS").apply { parentFile?.mkdirs() }

    fun progress(context: Context): TsumegoProgress =
        runCatching {
            val f = progressFile(context)
            if (!f.exists()) TsumegoProgress()
            else tsumegoJson.decodeFromString<TsumegoProgress>(f.readText())
        }.getOrElse { TsumegoProgress() }

    fun markSolved(context: Context, id: String) {
        val p = progress(context)
        val next = p.copy(solved = (p.solved + id).distinct(), tried = p.tried + 1)
        runCatching { progressFile(context).writeText(tsumegoJson.encodeToString(next)) }
    }

    fun markTried(context: Context) {
        val p = progress(context)
        runCatching {
            progressFile(context).writeText(tsumegoJson.encodeToString(p.copy(tried = p.tried + 1)))
        }
    }
}
