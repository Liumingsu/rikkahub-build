package me.rerere.rikkahub.ui.pages.localmemory

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.localmemory.LocalMemoryDraft
import me.rerere.rikkahub.data.localmemory.LocalMemoryEntry
import me.rerere.rikkahub.data.localmemory.LocalMemoryException
import me.rerere.rikkahub.data.localmemory.LocalMemoryIndexer
import me.rerere.rikkahub.data.localmemory.LocalMemoryPatch
import me.rerere.rikkahub.data.localmemory.LocalMemoryPolicy
import me.rerere.rikkahub.data.localmemory.LocalMemoryPrefs
import me.rerere.rikkahub.data.localmemory.LocalMemoryRevision
import me.rerere.rikkahub.data.localmemory.LocalMemoryStatus
import me.rerere.rikkahub.data.localmemory.LocalMemoryStore
import me.rerere.rikkahub.data.localmemory.LocalMemoryText

/** 本机记忆页的开关快照（纯展示模型）；真正的 SharedPreferences 读写只在 [LocalMemoryVM] 内。 */
data class LocalMemoryPrefsUiState(
    val recallEnabled: Boolean = false,
    val semanticEnabled: Boolean = true,
    val writeEnabledAssistants: Set<String> = emptySet(),
) {
    fun canWrite(assistantId: String?): Boolean {
        val id = assistantId?.trim().orEmpty()
        return id.isNotEmpty() && id in writeEnabledAssistants
    }
}

/**
 * 新建/编辑对话框会话。 [entry] == null 表示新建；[assistantId] 是打开对话框时选中的助手，
 * 保存始终写回这个助手（避免保存途中切换作用域写错地方）；[error] 是对话框内回显的失败原因。
 */
data class LocalMemoryEditorUiState(
    val assistantId: String,
    val entry: LocalMemoryEntry? = null,
    val saving: Boolean = false,
    val error: String? = null,
)

/** 历史版本对话框会话；[loading] 只覆盖历史读取，恢复进度见 [LocalMemoryVM.restoring]。 */
data class LocalMemoryHistoryUiState(
    val assistantId: String,
    val entry: LocalMemoryEntry,
    val revisions: List<LocalMemoryRevision> = emptyList(),
    val loading: Boolean = true,
)

/**
 * 「设置 → 本机记忆」页的状态持有者（同域，无 Koin 绑定，由 [LocalMemoryPage] 用应用 Context + Compose 工厂构造）。
 *
 * 页面与弹窗只读这里的 Compose 状态、调用这里的动作；[LocalMemoryStore] / [LocalMemoryIndexer] /
 * [LocalMemoryPrefs] 的读写、索引与错误文案映射全部收口在本 VM：
 * - 列表/计数/待建向量：页面在「选中助手 / 是否含已删除 / 助手列表」变化时调 [load]；写操作成功后 VM 内部 [reload]；
 * - 用户动作：暂停·启用、软删、清空、重建索引走 [runAction]（`busy` 防重复点击，异常转文案，成功刷新 + Snackbar），
 *   编辑保存走 [submitEditor]（`saving` 防重复提交，失败只回显在对话框内、不丢输入），删除条目可经 [restoreFromHistory]
 *   或历史对话框恢复；
 * - 语义不变：所有写操作仍由用户点击触发，`source=user` / `actor=user`，不经过模型工具、不受「写入开关」限制
 *   （开关只约束模型工具）；Store/Indexer 的数据读写与索引在 IO 线程执行（prefs 开关沿用原逻辑在主线程即时写入），
 *   取消原样抛出、不算失败。
 *
 * 页面自己的瞬时展示状态（展开的条目、清空二次确认、SnackbarHost）仍留在 Compose；选中助手与「显示已删除」
 * 仍由页面的 `rememberSaveable` 持有，经 [load] 绑定到 VM。
 */
class LocalMemoryVM(appContext: Context) : ViewModel() {
    private val context: Context = appContext.applicationContext

    // ---- 页面可见状态（mutableStateOf，Compose 读取即自动重组） ----

    /** 自动回忆 / 语义候选 / 各助手写入开关的快照。 */
    var prefs by mutableStateOf(LocalMemoryPrefsUiState())
        private set

    /** 当前选中助手的条目（含已删除与否由 `includeDeleted` 决定）。 */
    var entries by mutableStateOf<List<LocalMemoryEntry>>(emptyList())
        private set

    /** 每个助手未删除条目数（用于助手列表的「N 条记忆」）。 */
    var counts by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    /** 当前助手缺少与当前版本匹配向量的条目数。 */
    var pendingVectors by mutableStateOf(0)
        private set

    /** 正在读取列表/计数/待建向量。 */
    var loading by mutableStateOf(false)
        private set

    /** 有一个用户动作（暂停·启用 / 删除 / 恢复 / 重建索引 / 清空）在执行，用于防重复点击。 */
    var busy by mutableStateOf(false)
        private set

    /** 新建/编辑对话框；null 表示未打开。 */
    var editor by mutableStateOf<LocalMemoryEditorUiState?>(null)
        private set

    /** 历史版本对话框；null 表示未打开。 */
    var history by mutableStateOf<LocalMemoryHistoryUiState?>(null)
        private set

    /** 正在从历史恢复（含列表行上的「恢复」按钮与历史对话框里的恢复）；与 [busy] 相互独立，保持原按钮启用规则。 */
    var restoring by mutableStateOf(false)
        private set

    /** 一次性 Snackbar 文案；页面用 `LaunchedEffect` 收集后交给 `SnackbarHostState`（按顺序展示）。 */
    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    // ---- 内部：最近一次 load() 绑定的范围，写操作后据此重读 ----
    private var activeAssistantId: String = ""
    private var activeAssistantIds: List<String> = emptyList()
    private var activeIncludeDeleted: Boolean = false

    private var loadJob: Job? = null
    private var loadGeneration: Int = 0
    private var historyJob: Job? = null

    init {
        refreshPrefs()
    }

    // ---------------------------------------------------------------- 开关（LocalMemoryPrefs）

    private fun refreshPrefs() {
        val loaded = LocalMemoryPrefs.load(context)
        prefs = LocalMemoryPrefsUiState(
            recallEnabled = loaded.recallEnabled,
            semanticEnabled = loaded.semanticEnabled,
            writeEnabledAssistants = loaded.writeEnabledAssistants,
        )
    }

    /** 「自动回忆本机记忆」开关：改 prefs → 重读 → 刷新列表 + Snackbar（与原页面 `setRecall` 一致，不受 `busy` 限制）。 */
    fun setRecallEnabled(enabled: Boolean) {
        LocalMemoryPrefs.setRecallEnabled(context, enabled)
        refreshPrefs()
        afterWrite(if (enabled) "已开启自动回忆：聊天会按当前输入检索本机记忆" else "已关闭自动回忆：聊天不再注入本机记忆")
    }

    /** 「允许某助手写入本机记忆」开关：改 prefs → 重读 → 刷新列表 + Snackbar；[assistantName] 只用于提示文案。 */
    fun setWriteEnabled(assistantId: String, assistantName: String, enabled: Boolean) {
        val id = assistantId.trim()
        if (id.isEmpty()) return
        LocalMemoryPrefs.setWriteEnabled(context, id, enabled)
        refreshPrefs()
        val name = assistantName.takeIf { it.isNotBlank() } ?: "当前助手"
        afterWrite(if (enabled) "已允许「$name」写入本机记忆" else "已关闭「$name」的写入；已有记忆不受影响")
    }

    /** 「语义候选」开关：只改 prefs 并刷新开关快照；不重读列表、不弹 Snackbar（与原页面内联逻辑一致）。 */
    fun setSemanticEnabled(enabled: Boolean) {
        LocalMemoryPrefs.setSemanticEnabled(context, enabled)
        refreshPrefs()
    }

    // ---------------------------------------------------------------- 列表加载

    /**
     * 绑定页面当前范围并重读数据：先读条目，再读各助手计数与待建向量数；中途取消/被更新的调用取代时丢弃旧结果。
     * 页面在「选中助手 / 是否含已删除 / 助手列表变化」时调用；写操作成功后 VM 内部自动 [reload]。
     */
    fun load(assistantId: String, assistantIds: List<String>, includeDeleted: Boolean) {
        val scopeId = assistantId.trim()
        activeAssistantId = scopeId
        activeAssistantIds = assistantIds
        activeIncludeDeleted = includeDeleted
        loadJob?.cancel()
        loadGeneration += 1
        if (scopeId.isEmpty()) {
            entries = emptyList()
            counts = emptyMap()
            pendingVectors = 0
            loading = false
            return
        }
        loading = true
        val generation = loadGeneration
        loadJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { LocalMemoryStore.list(context, scopeId, includeDeleted) }.getOrDefault(emptyList())
            }
            if (generation != loadGeneration) return@launch
            entries = loaded
            val ids = assistantIds
            counts = withContext(Dispatchers.IO) {
                ids.associateWith { id ->
                    runCatching { LocalMemoryStore.list(context, id, includeDeleted = false).size }.getOrDefault(0)
                }
            }
            if (generation != loadGeneration) return@launch
            pendingVectors = withContext(Dispatchers.IO) { LocalMemoryIndexer.pendingCount(context, scopeId) }
            if (generation != loadGeneration) return@launch
            loading = false
        }
    }

    /** 按最近一次 [load] 绑定的范围重读；供写操作成功后刷新。 */
    private fun reload() {
        load(activeAssistantId, activeAssistantIds, activeIncludeDeleted)
    }

    /** 成功后的统一收尾：重读 + Snackbar。 */
    private fun afterWrite(message: String) {
        reload()
        messageChannel.trySend(message)
    }

    /**
     * 串行化的用户动作：`busy` 防重复点击；异常转成用户可读文案；成功后统一刷新 + Snackbar。
     * 取消（页面/VM 销毁）原样抛出，不当作失败也不弹提示。
     */
    private fun runAction(block: suspend () -> String) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            val message = try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                localMemoryFailure(t)
            } finally {
                busy = false
            }
            afterWrite(message)
        }
    }

    // ---------------------------------------------------------------- 新建 / 编辑

    /** 打开「新建」对话框；与页面原规则一致：`busy` 或未选中助手时不打开。 */
    fun openCreate() {
        if (busy || activeAssistantId.isBlank()) return
        editor = LocalMemoryEditorUiState(assistantId = activeAssistantId, entry = null)
    }

    /** 打开「编辑」对话框；`busy` 时不打开。 */
    fun openEdit(entry: LocalMemoryEntry) {
        if (busy || activeAssistantId.isBlank()) return
        editor = LocalMemoryEditorUiState(assistantId = activeAssistantId, entry = entry)
    }

    /** 关闭编辑对话框；保存中不可关闭（保留原 `if (!saving)` 语义）。 */
    fun dismissEditor() {
        val current = editor ?: return
        if (current.saving) return
        editor = null
    }

    /**
     * 提交编辑/新建：写 Store（新建 `source=user`、`actor=user`；编辑带 `expectedVersion` 乐观锁、`actor=user`），
     * 之后 best-effort 补建向量（模型未装/离线只影响语义候选）。
     * 成功：关闭对话框 + 重读 + Snackbar「已新建 / 已保存（vN）」；失败：不关闭、输入保留、错误显示在对话框内。
     */
    internal fun submitEditor(values: LocalMemoryEditorValues) {
        val current = editor ?: return
        if (current.saving) return
        val assistantId = current.assistantId
        if (assistantId.isBlank()) return
        val wasCreate = current.entry == null
        val target = current.entry
        editor = current.copy(saving = true, error = null)
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    if (wasCreate) {
                        LocalMemoryStore.create(
                            context = context,
                            assistantId = assistantId,
                            draft = LocalMemoryDraft(
                                content = values.content,
                                summary = values.summary,
                                tags = LocalMemoryText.splitTags(values.tags),
                                pinned = values.pinned,
                                important = values.important,
                                isPrivate = values.isPrivate,
                            ),
                            now = now,
                            source = LocalMemoryPolicy.SOURCE_USER,
                            actor = LocalMemoryPolicy.ACTOR_USER,
                        )
                    } else {
                        LocalMemoryStore.update(
                            context = context,
                            assistantId = assistantId,
                            id = target?.id ?: error("missing edit target"),
                            patch = LocalMemoryPatch(
                                content = values.content,
                                summary = values.summary,
                                tags = LocalMemoryText.splitTags(values.tags),
                                pinned = values.pinned,
                                important = values.important,
                                isPrivate = values.isPrivate,
                            ),
                            expectedVersion = target?.version,
                            now = now,
                            actor = LocalMemoryPolicy.ACTOR_USER,
                        )
                    }
                }
                // 正文变化后旧向量已由 Store 删除；这里 best-effort 补建。模型未装/离线只影响语义候选。
                withContext(Dispatchers.IO) {
                    runCatching {
                        LocalMemoryIndexer.indexEntry(
                            context = context,
                            assistantId = assistantId,
                            entry = saved,
                            loadWaitMs = 300L,
                            encodeTimeoutMs = 2_500L,
                        )
                    }
                }
                editor = null
                reload()
                messageChannel.trySend(if (wasCreate) "已新建（v${saved.version}）" else "已保存（v${saved.version}）")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // 不关闭对话框，保留用户输入；错误显示在对话框内（如置顶已满、版本冲突）。
                editor = current.copy(saving = false, error = localMemoryFailure(t))
            } finally {
                // 成功时已置 null；失败/取消时确保不会卡在「保存中…」。
                val latest = editor
                if (latest != null && latest.saving) editor = latest.copy(saving = false)
            }
        }
    }

    // ---------------------------------------------------------------- 暂停·启用 / 软删 / 清空 / 重建索引

    /** 暂停或重新启用条目（用户动作：`actor=user`，带 `expectedVersion` 乐观锁）；成功后重读 + Snackbar。 */
    fun togglePause(entry: LocalMemoryEntry) {
        val assistantId = activeAssistantId
        runAction {
            val target = if (entry.status == LocalMemoryStatus.ACTIVE) LocalMemoryStatus.PAUSED else LocalMemoryStatus.ACTIVE
            val updated = withContext(Dispatchers.IO) {
                LocalMemoryStore.update(
                    context = context,
                    assistantId = assistantId,
                    id = entry.id,
                    patch = LocalMemoryPatch(status = target),
                    expectedVersion = entry.version,
                    actor = LocalMemoryPolicy.ACTOR_USER,
                )
            }
            if (updated.status == LocalMemoryStatus.PAUSED) {
                "已暂停「${updated.summary.take(16)}」：不参与自动回忆与搜索，仍保留"
            } else {
                "已重新启用「${updated.summary.take(16)}」"
            }
        }
    }

    /** 软删除条目（用户动作：`actor=user`，带 `expectedVersion`）；成功后重读 + Snackbar 提示可恢复。 */
    fun deleteEntry(entry: LocalMemoryEntry) {
        val assistantId = activeAssistantId
        runAction {
            withContext(Dispatchers.IO) {
                LocalMemoryStore.delete(
                    context = context,
                    assistantId = assistantId,
                    id = entry.id,
                    expectedVersion = entry.version,
                    actor = LocalMemoryPolicy.ACTOR_USER,
                )
            }
            "已软删除「${entry.summary.take(16)}」；打开「显示已删除」可恢复"
        }
    }

    /** 手动补建当前助手的语义索引（[LocalMemoryIndexer.indexPending]），按返回的 Summary 组织提示文案。 */
    fun rebuildIndex() {
        val assistantId = activeAssistantId
        runAction {
            val summary = LocalMemoryIndexer.indexPending(context, assistantId)
            when {
                summary.notReadyReason != null -> "语义索引未完成：${summary.notReadyReason}"
                summary.indexed == 0 && summary.failed == 0 -> "语义索引已是最新，无需重建"
                summary.failed > 0 -> "语义索引：新增 ${summary.indexed} 条，跳过 ${summary.skipped} 条，失败 ${summary.failed} 条；失败多为模型未就绪或离线，可稍后重试"
                else -> "语义索引完成：新增 ${summary.indexed} 条，跳过 ${summary.skipped} 条"
            }
        }
    }

    /** 清空当前选中助手的全部本机记忆（条目 + 历史 + 向量）；二次确认由页面负责，这里只在确认后执行。 */
    fun clearCurrentAssistant() {
        val assistantId = activeAssistantId
        runAction {
            val removed = withContext(Dispatchers.IO) {
                LocalMemoryStore.purgeAssistant(context, assistantId)
            }
            "已清空 $removed 条本机记忆（含历史与向量）"
        }
    }

    // ---------------------------------------------------------------- 历史版本 / 恢复

    /**
     * 打开历史对话框并读取修订：先把目标与加载态显示出来，再异步读 `revisions`（读取失败按空列表展示，与原页面一致）。
     * 关闭或再次打开会取消上一次历史读取；结果只在目标仍匹配时落回状态。
     */
    fun openHistory(entry: LocalMemoryEntry) {
        if (busy || restoring) return
        val assistantId = activeAssistantId
        historyJob?.cancel()
        history = LocalMemoryHistoryUiState(assistantId = assistantId, entry = entry, loading = true)
        historyJob = viewModelScope.launch {
            val revisions = try {
                withContext(Dispatchers.IO) {
                    LocalMemoryStore.revisions(context, assistantId, entry.id)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                emptyList()
            }
            val current = history ?: return@launch
            if (current.assistantId == assistantId && current.entry.id == entry.id) {
                history = current.copy(revisions = revisions, loading = false)
            }
        }
    }

    /** 关闭历史对话框；恢复中不可关闭（保留原 `if (!restoring)` 语义）。 */
    fun dismissHistory() {
        if (restoring) return
        historyJob?.cancel()
        history = null
    }

    /**
     * 从历史恢复：指定 [version] 恢复该版本，null 恢复删除前最新（Store.restore 语义）。
     * 用于历史对话框里的「恢复到此版本 / 恢复删除前最新」，也用于已删除条目行上的「恢复」按钮。
     * 恢复成功后 best-effort 补建向量；无论成功失败都关闭历史、重读并 Snackbar（失败为可读错误文案），与原页面一致。
     */
    fun restoreFromHistory(entry: LocalMemoryEntry, version: Int?) {
        if (busy || restoring) return
        val assistantId = history?.takeIf { it.entry.id == entry.id }?.assistantId ?: activeAssistantId
        restoring = true
        historyJob?.cancel()
        viewModelScope.launch {
            val message = try {
                val restored = withContext(Dispatchers.IO) {
                    LocalMemoryStore.restore(
                        context = context,
                        assistantId = assistantId,
                        id = entry.id,
                        version = version,
                        actor = LocalMemoryPolicy.ACTOR_USER,
                    )
                }
                withContext(Dispatchers.IO) {
                    runCatching {
                        LocalMemoryIndexer.indexEntry(
                            context = context,
                            assistantId = assistantId,
                            entry = restored,
                            loadWaitMs = 300L,
                            encodeTimeoutMs = 2_500L,
                        )
                    }
                }
                "已恢复（v${restored.version}）；当前状态：${if (restored.pinned) "置顶" else if (restored.important) "重要" else "普通"}"
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                localMemoryFailure(t)
            } finally {
                restoring = false
            }
            history = null
            reload()
            messageChannel.trySend(message)
        }
    }

    companion object {
        /**
         * 无需新增 Koin 绑定：VM 只需要应用 Context；页面用 `viewModel(factory = LocalMemoryVM.factory(appContext))`
         * 取得由当前页面（NavBackStackEntry）托管的实例，离开页面时随 ViewModelStore 清理、`viewModelScope` 取消。
         */
        fun factory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer { LocalMemoryVM(context.applicationContext) }
        }
    }
}

/** 把 Store/Prefs 抛出的 [LocalMemoryException] 转成用户可读文案；未知异常不泄露细节。 */
private fun localMemoryFailure(t: Throwable): String =
    (t as? LocalMemoryException)?.userMessage?.takeIf { it.isNotBlank() } ?: "操作失败，请稍后重试"
