package me.rerere.rikkahub.data.privateroom

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import org.koin.core.context.GlobalContext
import java.io.File

/**
 * 页面状态（只含开关/标记，不含笔记正文或密钥）。
 * - [unlocked] 内存中是否有解密缓存；任何锁定/超时/退后台都会让它变回 false。
 * - [fatalError] 例如 security_corrupt / legacy_corrupt；不自动清库，由用户显式重置。
 * - [legacyDeletePending] 旧明文迁移已成功但旧文件删除失败，下次启动或点“重试清理”会自动重试。
 */
internal data class PrivateRoomUiState(
    val loaded: Boolean = false,
    val enabled: Boolean = false,
    val patternSet: Boolean = false,
    val legacy: LegacyInfo = LegacyInfo(),
    val legacyDeletePending: Boolean = false,
    val unlocked: Boolean = false,
    val autoLockSeconds: Int = PrivateRoomSecurity.DEFAULT_AUTO_LOCK_SECONDS,
    val allowedAssistantIds: Set<String> = emptySet(),
    val recoveredFromPrevious: Boolean = false,
    val fatalError: String? = null,
    val revision: Long = 0L,
)

/**
 * Android 门面（单例）：持有 [PrivateRoomRepository]、生命周期观察与空闲定时器。
 * 全局退后台监听用 `ProcessLifecycleOwner`（与项目 ChatFloatingTracker 等一致的既有依赖）。
 * 锁定时同时停掉定时器和清空 UI 标记；解密缓存仅存在于 repository 的 `opened` 字段。
 */
internal object PrivateRoomStore {
    private const val IDLE_POLL_MS = 1_000L

    private val _state = MutableStateFlow(PrivateRoomUiState())
    val state: StateFlow<PrivateRoomUiState> = _state.asStateFlow()

    private val initLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var repo: PrivateRoomRepository? = null

    private var observerRegistered = false
    private var assistantWatcherStarted = false
    private var watcherJob: Job? = null

    /** 只在主线程调用（Compose LaunchedEffect / 主线程点击）；首次注册全局退后台自动锁。 */
    fun ensureLoaded(context: Context) {
        val app = context.applicationContext
        repository(app)
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { ensureLoaded(app) }
            return
        }
        synchronized(initLock) {
            if (!observerRegistered) {
                observerRegistered = true
                ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                    override fun onStop(owner: LifecycleOwner) {
                        lock("background")
                    }
                })
            }
            // #217：切换当前助手（设置里的 assistantId 变更）时清理解密缓存并锁定；
            // 只监听内存里的 settingsFlow，不额外持久化任何关联信息。
            if (!assistantWatcherStarted) {
                val settingsStore = runCatching { GlobalContext.get().get<SettingsStore>() }.getOrNull()
                if (settingsStore != null) {
                    assistantWatcherStarted = true
                    scope.launch {
                        var lastId: String? = null
                        settingsStore.settingsFlow.collect { settings ->
                            val currentId = settings.assistantId.toString()
                            if (lastId != null && lastId != currentId) lock("assistant_switched")
                            lastId = currentId
                        }
                    }
                }
            }
        }
        refresh(app)
    }

    /** 页面/工具之外的线程也能安全取得仓库；只会创建仓库，不注册生命周期观察。 */
    fun repository(context: Context): PrivateRoomRepository {
        repo?.let { return it }
        synchronized(initLock) {
            repo?.let { return it }
            val app = context.applicationContext
            appContext = app
            val privateDir = File(app.noBackupFilesDir, "privateroom")
            // 旧版明文存档位于 filesDir，会被普通导出/自动备份扫到；首次访问仓库即搬进 noBackup 目录。
            val legacyFile = PrivateRoomFiles.adoptLegacy(
                original = File(app.filesDir, "privateroom/state.json"),
                adopted = File(privateDir, "legacy-state.json"),
            )
            val created = PrivateRoomRepository(
                dir = privateDir,
                legacyFile = legacyFile,
                deviceKey = AndroidKeystoreDeviceKey(app),
            )
            repo = created
            return created
        }
    }

    /** AI 工具专用：取仓库（内部仍要求人类已在房间里为该助手开启开关）。 */
    fun aiRepository(context: Context): PrivateRoomRepository = repository(context)

    private fun repoOrThrow(): PrivateRoomRepository = repository(appContext ?: throw PrivateRoomException("not_initialized"))

    private fun refresh(app: Context, recovered: Boolean = false) {
        val r = repository(app)
        val sec = r.securitySnapshot()
        val securityError = r.probeSecurityError()
        val legacyRaw = r.inspectLegacy()
        var deletePending = false
        if (sec?.legacyMigratedAt != null && legacyRaw.present) {
            val cleaned = r.cleanupMigratedLegacy()
            deletePending = !cleaned
        }
        val legacyForUi = if (sec?.legacyMigratedAt != null) LegacyInfo() else legacyRaw
        val enabled = sec?.enabled == true
        val patternSet = enabled && sec.patternVersion in 1..2 && sec.patternDigest.isNotBlank()
        val fatal = when {
            securityError != null -> securityError
            legacyForUi.corrupt -> "legacy_corrupt"
            enabled && sec != null && sec.patternVersion !in 1..2 -> "security_corrupt"
            else -> null
        }
        val prev = _state.value
        _state.value = PrivateRoomUiState(
            loaded = true,
            enabled = enabled,
            patternSet = patternSet,
            legacy = legacyForUi,
            legacyDeletePending = deletePending,
            unlocked = r.isUnlocked(),
            autoLockSeconds = sec?.autoLockSeconds ?: PrivateRoomSecurity.DEFAULT_AUTO_LOCK_SECONDS,
            allowedAssistantIds = sec?.allowedAssistantIds?.toSet() ?: emptySet(),
            recoveredFromPrevious = (recovered || prev.recoveredFromPrevious) && r.isUnlocked(),
            fatalError = fatal,
            revision = prev.revision + 1,
        )
        if (r.isUnlocked()) startIdleWatcher(app) else stopIdleWatcher()
    }

    private fun startIdleWatcher(app: Context) {
        watcherJob?.cancel()
        watcherJob = scope.launch {
            while (isActive) {
                delay(IDLE_POLL_MS)
                val r = runCatching { repository(app) }.getOrNull() ?: break
                val locked = runCatching { r.lockIfIdle() }.getOrDefault(false)
                if (locked) {
                    runCatching { refresh(app) }
                    break
                }
                if (!r.isUnlocked()) break
            }
        }
    }

    private fun stopIdleWatcher() {
        watcherJob?.cancel()
        watcherJob = null
    }

    // ───────── 写入/状态操作（返回 null 表示成功，否则为错误码；页面统一映射中文提示） ─────────

    fun setup(pattern: List<Int>): String? = runOp { it.setup(pattern) }

    fun unlock(pattern: List<Int>): String? {
        val app = appContext ?: return "not_initialized"
        val r = repository(app)
        return try {
            when (val outcome = r.unlock(pattern)) {
                is PrivateRoomUnlockOutcome.Failed -> {
                    refresh(app)
                    outcome.code
                }
                is PrivateRoomUnlockOutcome.Unlocked -> {
                    refresh(app, recovered = outcome.recoveredFromPrevious)
                    null
                }
            }
        } catch (e: Exception) {
            refresh(app)
            e.message ?: "unlock_failed"
        }
    }

    fun lock(reason: String = "manual") {
        val app = appContext ?: return
        runCatching { repository(app).lock(reason) }
        runCatching { refresh(app) }
    }

    fun migrateLegacy(): String? = runOp { it.migrateLegacy() }

    fun setPatternForMigratedRoom(pattern: List<Int>): String? = runOp { it.setPatternForMigratedRoom(pattern) }

    fun cleanupMigratedLegacy(): Boolean {
        val app = appContext ?: return false
        val ok = runCatching { repository(app).cleanupMigratedLegacy() }.getOrDefault(false)
        runCatching { refresh(app) }
        return ok && !_state.value.legacyDeletePending
    }

    fun changePattern(pattern: List<Int>): String? = runOp { it.changePattern(pattern) }

    fun setAutoLockSeconds(seconds: Int): String? = runOp { it.setAutoLockSeconds(seconds) }

    fun setAssistantToolsAllowed(assistantId: String, allowed: Boolean): String? =
        runOp { it.setAssistantToolsAllowed(assistantId, allowed) }

    fun clearAll() {
        val app = appContext ?: return
        stopIdleWatcher()
        runCatching { repository(app).clearAll() }
        runCatching { refresh(app) }
    }

    private inline fun runOp(block: (PrivateRoomRepository) -> String?): String? {
        val app = appContext ?: return "not_initialized"
        val result = try {
            block(repository(app))
        } catch (e: Exception) {
            e.message ?: "operation_failed"
        }
        runCatching { refresh(app) }
        return result
    }

    // ───────── 查询（未解锁时抛 room_locked 或返回空；页面用 runCatching / state.unlocked 判断） ─────────

    fun localRecords(): List<PrivateRoomRecordSummary> = runCatching { repoOrThrow().humanListLocal() }.getOrDefault(emptyList())

    fun readLocal(recordId: String): PrivateRoomRecord = repoOrThrow().humanReadLocal(recordId)

    fun saveLocal(title: String, body: String, recordId: String? = null): PrivateRoomRecordSummary =
        repoOrThrow().humanWriteLocal(title, body, recordId)

    fun deleteLocal(recordId: String) = repoOrThrow().humanDeleteLocal(recordId)

    fun requestAccess(assistantId: String, purpose: String, ttlSeconds: Int): PrivateRoomRequestInfo =
        repoOrThrow().humanRequestAccess(assistantId, purpose, ttlSeconds)

    fun requestsFor(assistantId: String): List<PrivateRoomRequestInfo> = runCatching { repoOrThrow().humanRequests(assistantId) }.getOrDefault(emptyList())

    fun isGranted(assistantId: String, requestId: String): Boolean =
        runCatching { repoOrThrow().humanIsGranted(assistantId, requestId) }.getOrDefault(false)

    fun grantedRecords(assistantId: String, requestId: String): List<PrivateRoomRecordSummary> =
        repoOrThrow().humanGrantedRecords(assistantId, requestId)

    fun readGranted(assistantId: String, requestId: String, recordId: String): PrivateRoomRecord =
        repoOrThrow().humanReadGranted(assistantId, requestId, recordId)

    fun revokeRequest(assistantId: String, requestId: String): PrivateRoomRequestInfo =
        repoOrThrow().humanRevoke(assistantId, requestId)

    fun auditEvents(): List<PrivateRoomAuditEvent> = runCatching { repoOrThrow().auditEvents() }.getOrDefault(emptyList())
}
