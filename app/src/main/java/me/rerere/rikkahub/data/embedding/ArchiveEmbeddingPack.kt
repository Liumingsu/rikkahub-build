package me.rerere.rikkahub.data.embedding

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 一个可独立下载/校验/删除的本地嵌入模型包描述。
 *
 * 模型不进 APK、不进系统备份：包文件放在 noBackupFilesDir/embedding/<id>/ 下，
 * 只有用户明确点「下载模型」或「从文件导入」时才会落盘；下载或导入后一律按 SHA-256 校验，
 * 校验不过就拒绝加载，由调用方降级到词法检索。运行时从不联网。
 */
data class EmbeddingFileSpec(
    val id: String,
    val label: String,
    val fileName: String,
    val sha256: String,
    val sizeBytes: Long,
    val urls: List<String>,
    val mirrorLabels: List<String>,
)

data class EmbeddingPackSpec(
    val id: String,
    val displayName: String,
    val revision: String,
    val dim: Int,
    val queryPrefix: String,
    val maxTokens: Int,
    val files: List<EmbeddingFileSpec>,
    val minFreeBytes: Long,
    val licenseNote: String,
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }
}

/**
 * 往昔中文离线语义模型：BAAI/bge-small-zh-v1.5（MIT），由 Xenova/bge-small-zh-v1.5
 * 的固定 revision 导出 int8 量化 ONNX。SHA-256 / 字节数与 Orbis-3.0.8 已核对过的同名资产一致。
 */
object ArchiveEmbeddingSpec {
    const val MODEL_ID = "model"
    const val VOCAB_ID = "vocab"
    const val MODEL_SHA256 = "15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc"
    const val VOCAB_SHA256 = "45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c"
    const val MODEL_BYTES = 24_010_842L
    const val VOCAB_BYTES = 109_540L
    const val REVISION = "75c43b069aac4d136ba6bc1122f995fedcfd2781"
    const val HF_REPO = "Xenova/bge-small-zh-v1.5"
    const val DIM = 512
    const val MAX_TOKENS = 512

    /** bge 中文检索模型推荐的查询前缀；只有查询侧加，正文侧不加。 */
    const val QUERY_PREFIX = "为这个句子生成表示以用于检索相关文章："

    private const val MODEL_PATH = "onnx/model_quantized.onnx"
    private const val VOCAB_PATH = "vocab.txt"

    private val MODEL_URLS = listOf(
        "https://huggingface.co/$HF_REPO/resolve/$REVISION/$MODEL_PATH",
        "https://hf-mirror.com/$HF_REPO/resolve/$REVISION/$MODEL_PATH",
    )
    private val VOCAB_URLS = listOf(
        "https://huggingface.co/$HF_REPO/resolve/$REVISION/$VOCAB_PATH",
        "https://hf-mirror.com/$HF_REPO/resolve/$REVISION/$VOCAB_PATH",
    )
    private val MIRROR_LABELS = listOf("huggingface.co", "hf-mirror.com")

    val SPEC = EmbeddingPackSpec(
        id = "archive-bge-small-zh-v1.5-int8",
        displayName = "bge-small-zh-v1.5 量化版（int8 ONNX）",
        revision = REVISION,
        dim = DIM,
        queryPrefix = QUERY_PREFIX,
        maxTokens = MAX_TOKENS,
        files = listOf(
            EmbeddingFileSpec(
                id = MODEL_ID,
                label = "模型 model.onnx",
                fileName = "model.onnx",
                sha256 = MODEL_SHA256,
                sizeBytes = MODEL_BYTES,
                urls = MODEL_URLS,
                mirrorLabels = MIRROR_LABELS,
            ),
            EmbeddingFileSpec(
                id = VOCAB_ID,
                label = "词表 vocab.txt",
                fileName = "vocab.txt",
                sha256 = VOCAB_SHA256,
                sizeBytes = VOCAB_BYTES,
                urls = VOCAB_URLS,
                mirrorLabels = MIRROR_LABELS,
            ),
        ),
        // 24.0 MB 模型 + 每题约 0.1 MB 的缓存余量；再给推理/索引留一点安装余量
        minFreeBytes = 40L * 1024L * 1024L,
        licenseNote = "BAAI/bge-small-zh-v1.5（MIT）；量化 ONNX 来自 Xenova/bge-small-zh-v1.5@$REVISION",
    )
}

/** 模型包管理状态（给 UI 与日志用）。 */
sealed interface EmbeddingPackState {
    /** 没有任何模型文件。 */
    data object Absent : EmbeddingPackState

    /** 正在从下载线路读取；receivedBytes / totalBytes 是整包口径。 */
    data class Downloading(
        val fileLabel: String,
        val receivedBytes: Long,
        val totalBytes: Long,
        val mirrorLabel: String,
    ) : EmbeddingPackState

    /** 正在读文件 / 校验 SHA-256 / 释放安装包内文件。 */
    data class Verifying(val label: String) : EmbeddingPackState

    /** 只导入了一部分文件（例如只有 model.onnx），还缺另一些。 */
    data class Partial(val present: List<String>, val missing: List<String>) : EmbeddingPackState

    /** 模型文件齐全且校验通过。 */
    data object Ready : EmbeddingPackState

    /** 出错（下载/导入/校验失败）。 */
    data class Failed(val message: String) : EmbeddingPackState
}

/**
 * 模型包的文件管理：下载、从 SAF 导入、从 assets 释放（可选，默认 APK 不带模型）、校验、删除。
 * 不碰 ONNX Runtime，不触发加载；所有重活都在 Dispatchers.IO。
 */
class EmbeddingPackManager(
    context: Context,
    val spec: EmbeddingPackSpec = ArchiveEmbeddingSpec.SPEC,
) {
    private val appContext: Context = context.applicationContext

    val directory: File
        get() = File(File(appContext.noBackupFilesDir, "embedding"), spec.id)

    fun fileFor(file: EmbeddingFileSpec): File = File(directory, file.fileName)

    fun modelFile(): File = fileFor(spec.files.first { it.id == ArchiveEmbeddingSpec.MODEL_ID })

    fun vocabFile(): File = fileFor(spec.files.first { it.id == ArchiveEmbeddingSpec.VOCAB_ID })

    fun presentFiles(): List<EmbeddingFileSpec> =
        spec.files.filter { val f = fileFor(it); f.isFile && f.length() > 0L }

    fun missingFiles(): List<EmbeddingFileSpec> =
        spec.files.filter { val f = fileFor(it); !(f.isFile && f.length() > 0L) }

    fun hasAllFiles(): Boolean = missingFiles().isEmpty()

    /** 只读目录列表，不读内容；用于判断可选的内置模型资产是否存在。 */
    fun bundledAssetFiles(assetDir: String): List<String> =
        runCatching { appContext.assets.list(assetDir)?.toList() ?: emptyList() }.getOrDefault(emptyList())

    /** 全量校验：存在、字节数、SHA-256 三层都必须通过。 */
    fun verifyAll(): Result<Unit> = runCatching {
        for (file in spec.files) {
            val target = fileFor(file)
            require(target.isFile) { "缺少 ${file.label}" }
            require(target.length() == file.sizeBytes) {
                "${file.label} 大小不对（${target.length()} 字节，应为 ${file.sizeBytes}）"
            }
            val actual = sha256(target)
            require(actual == file.sha256) { "${file.label} SHA-256 校验失败，已拒绝加载" }
        }
    }

    fun deleteFiles() {
        directory.deleteRecursively()
    }

    /**
     * 显式下载（仅用户点击触发）。逐文件流式计算 SHA-256，先写 .part，校验通过才原子改名；
     * Hugging Face 失败时依次回退 hf-mirror。下载完的状态回调是整包进度。
     */
    suspend fun download(onState: (EmbeddingPackState) -> Unit = {}): Result<Unit> =
        withContext(Dispatchers.IO) {
            val dir = directory
            if (!dir.isDirectory && !dir.mkdirs()) {
                return@withContext Result.failure(IOException("无法创建模型目录"))
            }
            val existing = spec.files.filter { fileFor(it).isFile }.sumOf { fileFor(it).length().coerceAtMost(it.sizeBytes) }
            val stillNeeded = (spec.totalBytes - existing).coerceAtLeast(0L)
            val usable = dir.usableSpace
            if (usable in 1 until (spec.minFreeBytes + stillNeeded)) {
                val needMb = (spec.minFreeBytes + stillNeeded) / 1024L / 1024L
                return@withContext Result.failure(IOException("存储空间不足，至少需要约 $needMb MB 可用空间"))
            }
            try {
                for ((index, file) in spec.files.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val target = fileFor(file)
                    if (target.isFile && target.length() == file.sizeBytes && sha256(target) == file.sha256) continue
                    val tmp = File(dir, file.fileName + ".part")
                    var lastError: Throwable? = null
                    var ok = false
                    for (u in file.urls.indices) {
                        currentCoroutineContext().ensureActive()
                        val mirror = file.mirrorLabels.getOrElse(u) { "线路${u + 1}" }
                        try {
                            tmp.delete()
                            downloadOne(file.urls[u], file, index, tmp) { received ->
                                onState(EmbeddingPackState.Downloading(file.label, received, spec.totalBytes, mirror))
                            }
                            ok = true
                            break
                        } catch (ce: CancellationException) {
                            tmp.delete()
                            throw ce
                        } catch (t: Throwable) {
                            lastError = t
                            tmp.delete()
                        }
                    }
                    if (!ok) {
                        throw IOException("${file.label} 下载失败（${lastError?.message ?: "网络不可用"}）", lastError)
                    }
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }
                onState(EmbeddingPackState.Ready)
                Result.success(Unit)
            } catch (ce: CancellationException) {
                dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { runCatching { it.delete() } }
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    private suspend fun downloadOne(
        url: String,
        file: EmbeddingFileSpec,
        index: Int,
        tmp: File,
        onProgress: (Long) -> Unit,
    ) {
        val completed = spec.files.take(index).sumOf { it.sizeBytes }
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Elowen-Android/embedding-pack")
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            var input: InputStream = conn.inputStream
            if (conn.contentEncoding?.contains("gzip", ignoreCase = true) == true) {
                input = GZIPInputStream(input)
            }
            val md = MessageDigest.getInstance("SHA-256")
            var received = 0L
            var lastReport = 0L
            input.use { source ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = source.read(buf)
                        if (n < 0) break
                        received += n
                        if (received > file.sizeBytes) {
                            throw IOException("文件超出预期大小（${file.sizeBytes} 字节）")
                        }
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        val now = System.nanoTime()
                        if (now - lastReport >= 120_000_000L) {
                            lastReport = now
                            onProgress(completed + received)
                        }
                    }
                    out.fd.sync()
                }
            }
            if (received != file.sizeBytes) {
                throw IOException("下载不完整（$received / ${file.sizeBytes} 字节）")
            }
            val actual = md.digest().toHex()
            if (actual != file.sha256) throw IOException("SHA-256 校验失败，已拒绝写入")
            onProgress(completed + received)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * 从系统文件选择器导入 model.onnx 或 vocab.txt（一次一个文件）。
     * 复制上限为包内最大单文件大小，边读边算 SHA-256；按 SHA-256 自动识别文件身份，不信任文件名。
     */
    suspend fun importFromUri(
        uri: Uri,
        onState: (EmbeddingPackState) -> Unit = {},
    ): EmbeddingPackState = withContext(Dispatchers.IO) {
        val dir = directory
        if (!dir.isDirectory && !dir.mkdirs()) return@withContext EmbeddingPackState.Failed("无法创建模型目录")
        val maxBytes = spec.files.maxOf { it.sizeBytes }
        val tmp = File(dir, "import.part")
        try {
            onState(EmbeddingPackState.Verifying("读取所选文件并校验 SHA-256"))
            val source = appContext.contentResolver.openInputStream(uri)
                ?: return@withContext EmbeddingPackState.Failed("无法打开所选文件")
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var tooBig = false
            source.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes + 1L) {
                            tooBig = true
                            break
                        }
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }
            if (tooBig) {
                tmp.delete()
                return@withContext EmbeddingPackState.Failed(
                    "所选文件过大：模型应为 24.0 MB、词表应为 0.1 MB；这不是本机模型包的文件，已拒绝"
                )
            }
            val actual = md.digest().toHex()
            val matched = spec.files.firstOrNull { it.sha256 == actual }
            if (matched == null) {
                tmp.delete()
                return@withContext EmbeddingPackState.Failed(
                    "SHA-256 不匹配：所选文件不是本机模型包的 model.onnx 或 vocab.txt，已拒绝导入"
                )
            }
            val target = fileFor(matched)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            val missing = missingFiles()
            if (missing.isNotEmpty()) {
                val state = EmbeddingPackState.Partial(
                    present = presentFiles().map { it.label },
                    missing = missing.map { it.label },
                )
                onState(state)
                state
            } else {
                onState(EmbeddingPackState.Verifying("校验模型包"))
                verifyAll().fold(
                    onSuccess = { onState(EmbeddingPackState.Ready); EmbeddingPackState.Ready },
                    onFailure = { e -> EmbeddingPackState.Failed(e.message ?: "校验失败") },
                )
            }
        } catch (ce: CancellationException) {
            tmp.delete()
            throw ce
        } catch (t: Throwable) {
            tmp.delete()
            EmbeddingPackState.Failed("导入失败：${t.message ?: "读文件出错"}")
        }
    }

    /**
     * 可选路径：若主代理/后续把已校验的 model.onnx + vocab.txt 放进 assets/<assetDir>/，
     * 可从这里释放到 noBackupFilesDir（同样逐个校验 SHA-256）。默认 APK 未内置模型。
     */
    suspend fun installFromAssets(
        assetDir: String = "archive-embedding",
        onState: (EmbeddingPackState) -> Unit = {},
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val dir = directory
        try {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("无法创建模型目录")
            for ((index, file) in spec.files.withIndex()) {
                currentCoroutineContext().ensureActive()
                val target = fileFor(file)
                if (target.isFile && target.length() == file.sizeBytes && sha256(target) == file.sha256) continue
                onState(EmbeddingPackState.Verifying("释放安装包内的 ${file.label}"))
                val tmp = File(dir, file.fileName + ".assets.part")
                tmp.delete()
                val stream = runCatching { appContext.assets.open("$assetDir/${file.fileName}") }.getOrNull()
                    ?: throw IOException("安装包内没有 assets/$assetDir/${file.fileName}")
                val md = MessageDigest.getInstance("SHA-256")
                var total = 0L
                stream.use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > file.sizeBytes) throw IOException("${file.label} 超出预期大小")
                            out.write(buf, 0, n)
                            md.update(buf, 0, n)
                        }
                        out.fd.sync()
                    }
                }
                if (total != file.sizeBytes) {
                    tmp.delete()
                    throw IOException("${file.label} 大小不符（$total / ${file.sizeBytes}）")
                }
                if (md.digest().toHex() != file.sha256) {
                    tmp.delete()
                    throw IOException("${file.label} SHA-256 校验失败")
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                val done = spec.files.take(index + 1).sumOf { it.sizeBytes }
                onState(EmbeddingPackState.Downloading(file.label, done, spec.totalBytes, "安装包内置"))
            }
            onState(EmbeddingPackState.Ready)
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    companion object {
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().toHex()
        }
    }
}

internal fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    val digits = "0123456789abcdef"
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = digits[v ushr 4]
        out[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(out)
}
