package me.rerere.rikkahub.data.usage

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import kotlin.uuid.Uuid

/**
 * 027 回合小票持久化（独立 SharedPreferences，不触碰 Conversation / UIMessage / Settings 数据库）：
 *
 * - 回执明细按会话单独一个 JSON：`turn_receipts_v1_<conversationId>`；
 * - 设置（价目表/显示币种/汇率/会话手动价）：`turn_receipt_settings_v1`；
 * - 未完成回合（流式生成中/等待审批）：`turn_receipt_pending_v1`（单独存放，进程被杀也不会变成 0 元/已结算）；
 * - 损坏的 JSON 不当作空写回：原文备份到 `turn_receipts_v1_corrupt_<conversationId>_<ts>` 后再回退空表。
 *
 * 线程模型：所有写操作在 IO 线程 + 两把互斥锁（ledger 串行化文件读写；reconcile 串行化旧消息对账）。
 * 展示流：`flowOf(conversationId)` 合并"已落账文件"与"生成中临时条目"，正在流式生成的回合只以
 * 临时条目出现，不会写进已落账文件；生成结束后由 [bookRuntimeReceipt] 原子替换。
 */
class TurnReceiptStore(
    context: Context,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<TurnReceiptSettings> = _settings.asStateFlow()

    private val _pending = MutableStateFlow(loadPending())
    val pending: StateFlow<Map<String, TurnReceiptEntry>> = _pending.asStateFlow()

    /** 已落账回执的内存镜像（按会话）；未加载的会话首次读取时从 prefs 读入。 */
    private val _cache = MutableStateFlow<Map<String, List<TurnReceiptEntry>>>(emptyMap())

    private val ledgerMutex = Mutex()
    private val reconcileMutex = Mutex()

    // ------------------------------------------------------------------ 读取/订阅

    /**
     * 会话回执流：已落账（运行时 + 已对账的旧消息派生）+ 临时条目（生成中/等待审批）。
     * 首次使用前建议先调用一次 [reconcileLegacy] 或 [receipts]（两者都会把会话文件读进内存镜像）。
     */
    fun flowOf(conversationId: String): Flow<List<TurnReceiptEntry>> =
        combine(_cache, _pending) { cache, pending ->
            mergeEntries(
                booked = cache[conversationId].orEmpty(),
                provisional = pending.values.filter { it.conversationId == conversationId },
            )
        }.distinctUntilChanged()

    /** 当前设置下的展示视图流（价格实时估算；改价/改显示币种后自动重算）。 */
    fun viewOf(conversationId: String): Flow<TurnReceiptSessionView?> =
        combine(flowOf(conversationId), _settings) { entries, settings ->
            entries.takeIf { it.isNotEmpty() }?.let { TurnReceiptPresenter.present(conversationId, it, settings) }
        }.distinctUntilChanged()

    /** 读取一个会话的全部回执（已落账 + 临时），并把会话文件加载进内存镜像。 */
    suspend fun receipts(conversationId: String): List<TurnReceiptEntry> = withContext(Dispatchers.IO) {
        ledgerMutex.withLock {
            val fileEntries = readFileLocked(conversationId)
            prunePendingLocked(conversationId, fileEntries)
            val merged = mergeEntries(fileEntries, pendingFor(conversationId))
            _cache.update { it + (conversationId to fileEntries) }
            merged
        }
    }

    /** 最近一次加载到内存的会话回执（不触发 IO）。 */
    fun cached(conversationId: String): List<TurnReceiptEntry> = _cache.value[conversationId].orEmpty()

    // ------------------------------------------------------------------ 旧消息只读对账

    /**
     * 把旧消息（027 之前的、没有运行时回执的助手消息）按需只读推导为派生回执：
     * - 不改写 UIMessage，不迁移数据库，不写回消息；派生结果只存在本 store 的会话文件里；
     * - 有运行时回执/临时条目的消息不再派生，运行时记录优先；
     * - 派生是幂等的（id = legacy:<conversationId>:<messageId>），重复对账不会重复累计；
     * - 仅当旧消息带 usage 或工具/截图/Notice 证据时才派生；无任何证据的旧消息不显示（避免历史全是"未知"）；
     * - 派生集合以传入的当前分支消息为准：旧派生记录随消息分支切换/删除而消失，运行时记录不受影响。
     *
     * 由会话小票页/聊天页在打开会话时调用（不要在每次流式 chunk 上调用）。
     */
    suspend fun reconcileLegacy(
        conversationId: String,
        messages: List<UIMessage>,
        modelsByConfigId: Map<Uuid, Pair<ProviderSetting, Model>> = emptyMap(),
    ): List<TurnReceiptEntry> = withContext(Dispatchers.IO) {
        // 关闭保存后不再从旧消息派生/写入任何回执（也不把派生结果持久化）。
        if (!_settings.value.saveReceipts) return@withContext emptyList()
        reconcileMutex.withLock {
            ledgerMutex.withLock {
                val stored = readFileLocked(conversationId)
                prunePendingLocked(conversationId, stored)
                val pending = pendingFor(conversationId)
                val runtime = stored.filter { it.receiptKind == TurnReceiptKind.RUNTIME }
                val runtimeMessageIds = runtime.mapNotNull { it.assistantMessageId }.toSet()
                val pendingMessageIds = pending.mapNotNull { it.assistantMessageId }.toSet()
                val legacy = messages.mapNotNull { message ->
                    TurnReceiptLegacy.fromAssistantMessage(
                        message = message,
                        conversationId = conversationId,
                        modelsByConfigId = modelsByConfigId,
                    )
                }.filter { entry ->
                    val messageId = entry.assistantMessageId
                    messageId == null || (messageId !in runtimeMessageIds && messageId !in pendingMessageIds)
                }
                val merged = (runtime + legacy).sortedWith(compareBy<TurnReceiptEntry> { it.startedAtMs }.thenBy { it.id })
                if (merged != stored.sortedWith(compareBy<TurnReceiptEntry> { it.startedAtMs }.thenBy { it.id })) {
                    writeFileLocked(conversationId, merged)
                }
                _cache.update { it + (conversationId to merged) }
                mergeEntries(merged, pending)
            }
        }
    }

    // ------------------------------------------------------------------ 运行时落账（由 lead 接线调用）

    /**
     * 落账一个已结束的运行时回合（成功/中断/失败/审批挂起皆可）。同 id 或同 assistantMessageId 的旧运行时记录被替换；
     * 对应临时条目被移除。全部在一个 IO 事务里完成，不会出现"已落账 + 临时"双份。
     *
     * 不修改 UIMessage 本身（消息里的 usage/stepCount 是事实来源之一）。
     */
    suspend fun bookRuntimeReceipt(entry: TurnReceiptEntry) = withContext(Dispatchers.IO) {
        require(entry.receiptKind == TurnReceiptKind.RUNTIME) { "bookRuntimeReceipt 只接受运行时回执" }
        require(!entry.provisional) { "临时条目请用 upsertPending；落账只接受已结束的条目" }
        // 关闭保存后不落账（防御：Recorder 侧也会提前跳过）。
        if (!_settings.value.saveReceipts) return@withContext
        ledgerMutex.withLock {
            val existing = readFileLocked(entry.conversationId)
            val kept = existing.filterNot { old ->
                old.id == entry.id ||
                    (entry.assistantMessageId != null &&
                        old.receiptKind == TurnReceiptKind.RUNTIME &&
                        old.assistantMessageId == entry.assistantMessageId)
            }
            val merged = capEntries(kept + entry)
            writeFileLocked(entry.conversationId, merged)
            prunePendingLocked(entry.conversationId, merged, alsoRemoveReceiptId = entry.id)
            _cache.update { it + (entry.conversationId to merged) }
        }
    }

    /**
     * 写入/更新一个未完成回合的临时条目（provisional = true；流式生成中或等待审批）。
     * 临时条目只存在 `turn_receipt_pending_v1`，不进已落账文件；若同 id/同消息已有运行时落账记录则忽略（落账优先）。
     */
    suspend fun upsertPending(entry: TurnReceiptEntry) = withContext(Dispatchers.IO) {
        require(entry.provisional) { "upsertPending 只接受 provisional=true 的临时条目" }
        // 关闭保存后不写临时回执（防御：Recorder 侧也会提前跳过）。
        if (!_settings.value.saveReceipts) return@withContext
        ledgerMutex.withLock {
            val booked = readFileLocked(entry.conversationId)
            val covered = booked.any { old ->
                old.id == entry.id ||
                    (entry.assistantMessageId != null &&
                        old.receiptKind == TurnReceiptKind.RUNTIME &&
                        old.assistantMessageId == entry.assistantMessageId)
            }
            if (covered) {
                prunePendingLocked(entry.conversationId, booked, alsoRemoveReceiptId = entry.id)
                _cache.update { it + (entry.conversationId to booked) }
            } else {
                persistPendingLocked(_pending.value + (entry.id to entry))
                _cache.update { it + (entry.conversationId to booked) }
            }
        }
    }

    /** 按临时条目 id 移除（例如审批挂起后又恢复、或回合已落账）。 */
    suspend fun removePending(receiptId: String) {
        withContext(Dispatchers.IO) {
            ledgerMutex.withLock {
                val current = _pending.value
                if (current.containsKey(receiptId)) persistPendingLocked(current - receiptId)
            }
        }
    }

    /** 移除某条 assistant 消息关联的全部临时条目（生成被取消/进程恢复后的清理）。 */
    suspend fun removePendingForMessage(conversationId: String, assistantMessageId: String) {
        withContext(Dispatchers.IO) {
            ledgerMutex.withLock {
                val current = _pending.value
                val next = current.filterNot { (_, e) -> e.conversationId == conversationId && e.assistantMessageId == assistantMessageId }
                if (next.size != current.size) persistPendingLocked(next)
            }
        }
    }

    /** 清掉一个会话的全部临时条目（新回合开始前兜底清理上一次残留；不会动已落账记录）。 */
    suspend fun clearPending(conversationId: String) {
        withContext(Dispatchers.IO) {
            ledgerMutex.withLock {
                val current = _pending.value
                val next = current.filterNot { (_, e) -> e.conversationId == conversationId }
                if (next.size != current.size) persistPendingLocked(next)
            }
        }
    }

    // ------------------------------------------------------------------ 删除会话（由 lead 接线调用）

    /**
     * 删除一个会话的全部回执数据（已落账文件、损坏备份、临时条目、会话手动价）。
     * 只动本 store 自己的 prefs 键；不删除会话/消息本身（由 ChatService 现有删除流程负责）。
     */
    suspend fun deleteConversation(conversationId: String) = withContext(Dispatchers.IO) {
        ledgerMutex.withLock {
            val editor = prefs.edit().remove(fileKey(conversationId))
            prefs.all.keys
                .filter { it.startsWith(CORRUPT_PREFIX + conversationId + "_") }
                .forEach { editor.remove(it) }
            editor.commit()
            _cache.update { it - conversationId }
            val currentPending = _pending.value
            val nextPending = currentPending.filterNot { (_, e) -> e.conversationId == conversationId }
            if (nextPending.size != currentPending.size) {
                prefs.edit().putString(KEY_PENDING, TurnReceiptCodec.encodePending(nextPending)).commit()
                _pending.value = nextPending
            }
            val s = _settings.value
            if (s.manualPrices.containsKey(conversationId)) {
                val next = s.copy(manualPrices = s.manualPrices - conversationId)
                prefs.edit().putString(KEY_SETTINGS, TurnReceiptCodec.encodeSettings(next)).commit()
                _settings.value = next
            }
        }
    }

    // ------------------------------------------------------------------ 设置（价目表/显示币种/汇率/会话手动价）

    /** 更新设置并持久化；返回规范化后的最新设置。 */
    suspend fun updateSettings(transform: (TurnReceiptSettings) -> TurnReceiptSettings): TurnReceiptSettings =
        withContext(Dispatchers.IO) {
            ledgerMutex.withLock {
                val current = _settings.value
                val next = normalizeSettings(transform(current))
                if (next != current) {
                    prefs.edit().putString(KEY_SETTINGS, TurnReceiptCodec.encodeSettings(next)).commit()
                    _settings.value = next
                }
                next
            }
        }

    suspend fun setDisplayCurrency(code: String): TurnReceiptSettings =
        updateSettings { it.copy(displayCurrency = code) }

    /** 汇率口径：1 USD = ? CNY。留空表示不做跨币种折算（相关金额显示未知）。 */
    suspend fun setUsdToCnyRate(raw: String): TurnReceiptSettings =
        updateSettings { it.copy(usdToCnyRate = raw.trim()) }

    /** 新增/更新一条模型价目（每百万 token 单价，统一用 [TurnPriceBook.currency] 计）。 */
    suspend fun upsertPriceRule(rule: TurnModelPriceRule, currency: String? = null): TurnReceiptSettings =
        updateSettings { s ->
            val book = if (currency != null) s.priceBook.copy(currency = currency) else s.priceBook
            s.copy(priceBook = book.upsert(rule.copy(
                providerId = rule.providerId.trim(),
                providerName = rule.providerName.trim(),
                modelId = rule.modelId.trim(),
                modelDisplayName = rule.modelDisplayName.trim(),
                inputPerMillion = rule.inputPerMillion.trim(),
                outputPerMillion = rule.outputPerMillion.trim(),
                cachedInputPerMillion = rule.cachedInputPerMillion.trim(),
                reasoningOutputPerMillion = rule.reasoningOutputPerMillion.trim(),
            )))
        }

    suspend fun removePriceRule(providerId: String, modelId: String): TurnReceiptSettings =
        updateSettings { s ->
            s.copy(priceBook = s.priceBook.copy(rules = s.priceBook.rules.filterNot { it.providerId == providerId && it.modelId == modelId }))
        }

    /** 给某会话设置手动固定价；传 null 表示清除（回到模型价目表/未配置）。 */
    suspend fun setManualPrice(conversationId: String, price: TurnManualPrice?): TurnReceiptSettings =
        updateSettings { s ->
            s.copy(manualPrices = if (price == null) s.manualPrices - conversationId else s.manualPrices + (conversationId to price))
        }

    /**
     * 开启/关闭本机保存回合小票（文档 027「明细可随会话导出并可关闭保存」）。
     *
     * 关闭时：不再落账、不再写临时回执、不再从旧消息派生；并立即清除已保存的会话回执、临时回执
     * 与损坏备份。价目表 / 汇率 / 显示币种 / 会话手动价属于价格设置，保留不清。
     * 重新开启后，新回合恢复落账；旧消息重新按只读派生显示（此前保存的运行时回执已被清除）。
     */
    suspend fun setSaveReceipts(enabled: Boolean): TurnReceiptSettings {
        val next = updateSettings { it.copy(saveReceipts = enabled) }
        if (!enabled) purgeSavedReceipts()
        return next
    }

    /** 只删除本机已保存的回执（已落账 + 临时 + 损坏备份），不动价格设置；用于关闭保存。 */
    suspend fun purgeSavedReceipts() = withContext(Dispatchers.IO) {
        ledgerMutex.withLock {
            val editor = prefs.edit()
            prefs.all.keys
                .filter { it.startsWith(FILE_PREFIX) || it.startsWith(CORRUPT_PREFIX) }
                .forEach { editor.remove(it) }
            editor.remove(KEY_PENDING)
            editor.commit()
            _cache.value = emptyMap()
            _pending.value = emptyMap()
        }
    }

    // ------------------------------------------------------------------ 内部实现

    private fun pendingFor(conversationId: String): List<TurnReceiptEntry> =
        _pending.value.values.filter { it.conversationId == conversationId }

    /** 清掉已被运行时落账覆盖、或指定 id 的临时条目。 */
    private fun prunePendingLocked(conversationId: String, booked: List<TurnReceiptEntry>, alsoRemoveReceiptId: String? = null) {
        val current = _pending.value
        val runtime = booked.filter { it.receiptKind == TurnReceiptKind.RUNTIME }
        val runtimeIds = runtime.map { it.id }.toSet()
        val runtimeMsgIds = runtime.mapNotNull { it.assistantMessageId }.toSet()
        val next = current.filterNot { (id, e) ->
            e.conversationId == conversationId && (
                id == alsoRemoveReceiptId ||
                    id in runtimeIds ||
                    (e.assistantMessageId != null && e.assistantMessageId in runtimeMsgIds)
                )
        }
        if (next.size != current.size) persistPendingLocked(next)
    }

    private fun persistPendingLocked(next: Map<String, TurnReceiptEntry>) {
        prefs.edit().putString(KEY_PENDING, TurnReceiptCodec.encodePending(next)).commit()
        _pending.value = next
    }

    private fun readFileLocked(conversationId: String): List<TurnReceiptEntry> {
        val key = fileKey(conversationId)
        val raw = prefs.getString(key, null) ?: return emptyList()
        val decoded = TurnReceiptCodec.decodeEntries(raw)
        if (decoded != null) return decoded
        // 损坏：备份原文后不覆盖（直到下一次确实要写），回退空表。避免把损坏数据静默丢掉。
        val backupKey = CORRUPT_PREFIX + conversationId + "_" + clock()
        if (!prefs.contains(backupKey)) {
            prefs.edit().putString(backupKey, raw).commit()
        }
        return emptyList()
    }

    private fun writeFileLocked(conversationId: String, entries: List<TurnReceiptEntry>) {
        val file = TurnReceiptFile(entries = entries.sortedWith(compareBy<TurnReceiptEntry> { it.startedAtMs }.thenBy { it.id }))
        prefs.edit().putString(fileKey(conversationId), TurnReceiptCodec.encodeFile(file)).commit()
    }

    private fun capEntries(entries: List<TurnReceiptEntry>): List<TurnReceiptEntry> {
        if (entries.size <= MAX_RECEIPTS_PER_CONVERSATION) return entries
        // 超上限时保留最新的 MAX 条（按开始时间；中断/长回合通常较新也会保留）；其余丢弃，避免 prefs 无限增长。
        return entries.sortedWith(compareBy<TurnReceiptEntry> { it.startedAtMs }.thenBy { it.id }).takeLast(MAX_RECEIPTS_PER_CONVERSATION)
    }

    private fun normalizeSettings(input: TurnReceiptSettings): TurnReceiptSettings {
        val display = TurnCurrency.normalize(input.displayCurrency).takeIf { it in TurnCurrency.DISPLAY_CURRENCIES } ?: TurnCurrency.USD
        val bookCurrency = TurnCurrency.normalize(input.priceBook.currency).takeIf { it in TurnCurrency.DISPLAY_CURRENCIES } ?: TurnCurrency.USD
        return input.copy(
            displayCurrency = display,
            usdToCnyRate = input.usdToCnyRate.trim(),
            priceBook = input.priceBook.copy(currency = bookCurrency),
            manualPrices = input.manualPrices.mapValues { (_, p) -> p.copy(currency = TurnCurrency.normalize(p.currency).ifEmpty { display }) },
        )
    }

    private fun loadSettings(): TurnReceiptSettings {
        val raw = prefs.getString(KEY_SETTINGS, null)
        return TurnReceiptCodec.decodeSettings(raw)?.let { normalizeSettings(it) } ?: TurnReceiptSettings()
    }

    private fun loadPending(): Map<String, TurnReceiptEntry> {
        val raw = prefs.getString(KEY_PENDING, null)
        return TurnReceiptCodec.decodePending(raw) ?: emptyMap()
    }

    private fun fileKey(conversationId: String): String = FILE_PREFIX + conversationId

    companion object {
        const val PREFS_NAME: String = "elowen_turn_receipts"
        const val KEY_SETTINGS: String = "turn_receipt_settings_v1"
        const val KEY_PENDING: String = "turn_receipt_pending_v1"
        const val FILE_PREFIX: String = "turn_receipts_v1_"
        const val CORRUPT_PREFIX: String = "turn_receipts_v1_corrupt_"

        /** 单会话最多保留的已落账回执条数（超出丢最旧；正常使用远达不到）。 */
        const val MAX_RECEIPTS_PER_CONVERSATION: Int = 400
    }
}

/**
 * 纯合并逻辑（可单测）：已落账条目 + 临时条目。
 * - 会话内按开始时间排序（稳定排序，再按 id 兜底）；
 * - 临时条目若已被同 id 或同 assistantMessageId 的运行时回执覆盖，则丢弃（落账优先、不双计）。
 */
internal fun mergeEntries(
    booked: List<TurnReceiptEntry>,
    provisional: List<TurnReceiptEntry>,
): List<TurnReceiptEntry> {
    val runtime = booked.filter { it.receiptKind == TurnReceiptKind.RUNTIME }
    val runtimeIds = runtime.map { it.id }.toSet()
    val runtimeMsgIds = runtime.mapNotNull { it.assistantMessageId }.toSet()
    val cleanPending = provisional.filter { p ->
        p.provisional && p.id !in runtimeIds && (p.assistantMessageId == null || p.assistantMessageId !in runtimeMsgIds)
    }
    return (booked + cleanPending).sortedWith(compareBy<TurnReceiptEntry> { it.startedAtMs }.thenBy { it.id })
}
