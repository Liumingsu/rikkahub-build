package me.rerere.rikkahub.data.embedding

import android.content.Context
import android.net.Uri
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 往昔本地离线语义模型运行时（进程级单例，供往昔、后续语义功能复用）。
 *
 * 约定：
 * - 模型只在用户显式点击后由 EmbeddingPackManager 下载/导入；加载阶段只读本地文件并校验 SHA-256，绝不联网；
 * - 模型未安装/校验失败/加载失败时 state 为 NotInstalled 或 Failed，调用方立即降级到 BM25，不等待；
 * - ONNX 推理串行跑在 IO 单并发通道，单次调用有超时；取消/失败都不会阻塞主线程；
 * - 加载有后台任务 + 代际号（generation），删除/重下/导入会取消旧任务并丢弃过期结果。
 */
@OptIn(ExperimentalCoroutinesApi::class)
object ArchiveEmbeddingRuntime {
    sealed interface State {
        /** 模型未安装（文件不齐或从未下载）：不加载、不联网。 */
        data object NotInstalled : State

        /** 后台正在检查/校验/加载模型。 */
        data class Loading(val stage: String) : State

        /** 可用。loadMs 为模型打开 + 自检耗时。 */
        data class Ready(val dim: Int, val loadMs: Long) : State

        /** 不可用（校验失败/加载失败/自检失败/下载失败），附可直接展示的中文原因。 */
        data class Failed(val reason: String) : State
    }

    sealed interface EncodeResult {
        data class Success(val vector: FloatArray) : EncodeResult
        data class Failure(val reason: String) : EncodeResult
    }

    val spec: EmbeddingPackSpec get() = ArchiveEmbeddingSpec.SPEC

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inferenceDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val lock = Any()
    private val generation = AtomicLong(0L)
    private var appContext: Context? = null
    private var embedder: OnnxTextEmbedder? = null

    @Volatile
    private var loadJob: Job? = null

    @Volatile
    private var downloadJob: Job? = null

    @Volatile
    private var importJob: Job? = null

    @Volatile
    private var deleteJob: Job? = null

    private val _state = MutableStateFlow<State>(State.NotInstalled)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _packState = MutableStateFlow<EmbeddingPackState>(EmbeddingPackState.Absent)
    val packState: StateFlow<EmbeddingPackState> = _packState.asStateFlow()

    /**
     * 幂等启动：已就绪/正在加载/正在下载/正在导入时不重复启动。
     * 只检查本地文件并加载；模型不存在时状态停在 NotInstalled，不触发任何网络请求。
     */
    fun ensureStarted(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            appContext = app
            if (embedder != null || _state.value is State.Ready) return
            if (loadJob?.isActive == true || downloadJob?.isActive == true || importJob?.isActive == true) return
            _state.value = State.Loading("检查本地模型")
            val gen = generation.get()
            loadJob = scope.launch { loadInternal(app, gen) }
        }
    }

    private suspend fun loadInternal(app: Context, gen: Long) {
        val manager = EmbeddingPackManager(app, spec)
        try {
            if (!manager.hasAllFiles()) {
                // 可选：若后续把校验过的模型放进 assets/archive-embedding/，可免下载释放；默认未内置
                val bundled = manager.bundledAssetFiles(BUNDLED_ASSET_DIR)
                val allBundled = spec.files.all { it.fileName in bundled }
                if (allBundled) {
                    if (gen == generation.get()) _state.value = State.Loading("从安装包释放模型")
                    val installed = manager.installFromAssets(BUNDLED_ASSET_DIR) { st ->
                        if (gen == generation.get()) _packState.value = st
                    }
                    if (installed.isFailure || !manager.hasAllFiles()) {
                        if (gen == generation.get()) {
                            _packState.value = EmbeddingPackState.Failed(
                                "内置模型释放失败：${installed.exceptionOrNull()?.message ?: "未知错误"}",
                            )
                            _state.value = State.Failed("模型文件不完整")
                        }
                        return
                    }
                }
            }
            if (!manager.hasAllFiles()) {
                if (gen == generation.get()) {
                    val present = manager.presentFiles()
                    val missing = manager.missingFiles()
                    _packState.value = when {
                        present.isEmpty() -> EmbeddingPackState.Absent
                        missing.isNotEmpty() -> EmbeddingPackState.Partial(
                            present = present.map { it.label },
                            missing = missing.map { it.label },
                        )
                        else -> EmbeddingPackState.Absent
                    }
                    _state.value = State.NotInstalled
                }
                return
            }
            if (gen == generation.get()) {
                _state.value = State.Loading("校验模型文件（SHA-256）")
                _packState.value = EmbeddingPackState.Verifying("校验模型包（SHA-256）")
            }
            val verifyError = withContext(Dispatchers.IO) {
                manager.verifyAll().exceptionOrNull()?.message ?: ""
            }
            if (gen != generation.get()) return
            if (verifyError.isNotEmpty()) {
                _packState.value = EmbeddingPackState.Failed(verifyError)
                _state.value = State.Failed("校验失败：$verifyError")
                return
            }
            _packState.value = EmbeddingPackState.Ready
            _state.value = State.Loading("加载模型（CPU 单线程）")
            val startedAt = System.currentTimeMillis()
            val opened = withContext(inferenceDispatcher) {
                runCatching { OnnxTextEmbedder.open(manager.modelFile(), manager.vocabFile(), spec) }
            }
            val created = opened.getOrNull()
            if (gen != generation.get()) {
                created?.close()
                return
            }
            if (created == null) {
                val reason = opened.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "ONNX 模型加载失败"
                _state.value = State.Failed(reason)
                return
            }
            // 自检：跑一次查询编码，提前暴露模型损坏/ABI 不匹配，避免第一次真实检索才失败
            val warm = withContext(inferenceDispatcher) {
                runCatching { created.encode("自检", query = true) }
            }
            if (gen != generation.get()) {
                created.close()
                return
            }
            if (warm.isFailure) {
                created.close()
                val reason = warm.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "推理出错"
                _state.value = State.Failed("模型自检失败：$reason")
                return
            }
            embedder = created
            _state.value = State.Ready(spec.dim, System.currentTimeMillis() - startedAt)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (gen == generation.get()) {
                _state.value = State.Failed(t.message?.takeIf { it.isNotBlank() } ?: "本地模型加载出错")
            }
        }
    }

    /** 等待模型离开 Loading（最多 timeoutMs）；返回当时状态，不抛超时异常。 */
    suspend fun awaitReady(timeoutMs: Long): State {
        val cur = _state.value
        if (cur !is State.Loading) return cur
        return withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            state.filter { it !is State.Loading }.first()
        } ?: _state.value
    }

    fun stateReason(state: State): String = when (state) {
        is State.NotInstalled -> "本地语义模型未下载"
        is State.Loading -> "本地语义模型加载中（${state.stage}）"
        is State.Failed -> "本地语义模型不可用：${state.reason}"
        is State.Ready -> ""
    }

    /** 查询编码：拼 bge 查询前缀；最多等 timeoutMs（含加载等待与推理）。 */
    suspend fun encodeQuery(text: String, timeoutMs: Long = 4_000L): EncodeResult =
        encode(text, query = true, timeoutMs = timeoutMs)

    /** 正文编码：不加查询前缀；用于后台建本地语义索引。 */
    suspend fun encodeDocument(text: String, timeoutMs: Long = 8_000L): EncodeResult =
        encode(text, query = false, timeoutMs = timeoutMs)

    private suspend fun encode(text: String, query: Boolean, timeoutMs: Long): EncodeResult {
        val waitStart = System.currentTimeMillis()
        val s = awaitReady(timeoutMs)
        if (s !is State.Ready) {
            val waited = System.currentTimeMillis() - waitStart
            return EncodeResult.Failure(
                if (s is State.Loading) "本地语义模型加载中（等待 ${waited}ms，${s.stage}）" else stateReason(s),
            )
        }
        val current = embedder ?: return EncodeResult.Failure("本地语义模型尚未就绪")
        return try {
            val vector = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
                withContext(inferenceDispatcher) { current.encode(text, query) }
            }
            if (vector == null) EncodeResult.Failure("本地语义推理超时（${timeoutMs}ms）")
            else EncodeResult.Success(vector)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            EncodeResult.Failure(t.message?.takeIf { it.isNotBlank() } ?: "本地语义推理失败")
        }
    }

    /**
     * 用户显式触发下载（仅 UI 点击）。下载完成会自动开始校验并加载。
     * 已就绪时不会重复下载；下载中重复点击忽略。
     */
    fun startDownload(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            appContext = app
            if (downloadJob?.isActive == true) return
            if (embedder != null && _state.value is State.Ready) return
            generation.incrementAndGet()
            loadJob?.cancel()
            loadJob = null
            importJob?.cancel()
            importJob = null
            val old = embedder
            embedder = null
            _state.value = State.Loading("准备下载模型")
            _packState.value = EmbeddingPackState.Downloading(spec.files.first().label, 0L, spec.totalBytes, "")
            val gen = generation.get()
            downloadJob = scope.launch {
                if (old != null) runCatching { withContext(inferenceDispatcher) { old.close() } }
                val manager = EmbeddingPackManager(app, spec)
                val result = manager.download { st ->
                    if (gen == generation.get()) _packState.value = st
                }
                if (gen != generation.get()) return@launch
                if (result.isSuccess) {
                    _packState.value = EmbeddingPackState.Ready
                    ensureStarted(app)
                } else {
                    val reason = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                    _packState.value = EmbeddingPackState.Failed("下载失败：$reason")
                    _state.value = State.Failed("下载失败：$reason")
                }
            }
        }
    }

    /**
     * 用户显式从系统文件选择器导入 model.onnx 或 vocab.txt（一次一个）。
     * 按 SHA-256 识别文件；两个文件齐了自动校验并加载，缺一个则停在 Partial 并提示还缺哪个。
     */
    fun startImport(context: Context, uri: Uri) {
        val app = context.applicationContext
        val target = uri
        synchronized(lock) {
            appContext = app
            if (importJob?.isActive == true || downloadJob?.isActive == true) return
            generation.incrementAndGet()
            loadJob?.cancel()
            loadJob = null
            val old = embedder
            embedder = null
            _state.value = State.Loading("导入模型文件")
            val gen = generation.get()
            importJob = scope.launch {
                if (old != null) runCatching { withContext(inferenceDispatcher) { old.close() } }
                val manager = EmbeddingPackManager(app, spec)
                val st = manager.importFromUri(target) { p ->
                    if (gen == generation.get()) _packState.value = p
                }
                if (gen != generation.get()) return@launch
                _packState.value = st
                when (st) {
                    is EmbeddingPackState.Ready -> ensureStarted(app)
                    is EmbeddingPackState.Partial -> _state.value = State.NotInstalled
                    is EmbeddingPackState.Failed -> _state.value = State.Failed(st.message)
                    else -> _state.value = State.NotInstalled
                }
            }
        }
    }

    /** 用户显式删除本地模型：取消下载/加载/导入，关闭会话，删文件，回到 NotInstalled。 */
    fun startDelete(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            appContext = app
            generation.incrementAndGet()
            loadJob?.cancel()
            loadJob = null
            downloadJob?.cancel()
            downloadJob = null
            importJob?.cancel()
            importJob = null
            val old = embedder
            embedder = null
            _state.value = State.NotInstalled
            _packState.value = EmbeddingPackState.Absent
            deleteJob = scope.launch {
                if (old != null) runCatching { withContext(inferenceDispatcher) { old.close() } }
                withContext(Dispatchers.IO) {
                    runCatching { EmbeddingPackManager(app, spec).deleteFiles() }
                }
            }
        }
    }

    /** 进程退出/测试用：不删文件，仅取消任务并释放原生会话。 */
    fun shutdown() {
        synchronized(lock) {
            generation.incrementAndGet()
            loadJob?.cancel()
            loadJob = null
            downloadJob?.cancel()
            downloadJob = null
            importJob?.cancel()
            importJob = null
            val old = embedder
            embedder = null
            if (old != null) runCatching { old.close() }
            _state.value = State.NotInstalled
        }
    }

    /** 供后台索引判断是否需要把任务重排（先看当前状态，不阻塞）。 */
    fun snapshot(): State = _state.value

    const val BUNDLED_ASSET_DIR = "archive-embedding"
}
