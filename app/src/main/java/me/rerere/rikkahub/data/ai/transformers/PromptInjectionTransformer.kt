package me.rerere.rikkahub.data.ai.transformers

import android.content.Context
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.InjectionPosition
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.extractContextForMatching
import me.rerere.rikkahub.data.persona.PersonaDimsStore
import java.io.File

private const val TAG = "PromptInjectionTransformer"

/**
 * 提示词注入转换器
 *
 * 根据 Assistant 关联的 ModeInjection 和 Lorebook 进行提示词注入。
 * 另外在系统提示词末尾追加「多维人格」片段（由人格设置生成，不覆盖原提示词）。
 */
object PromptInjectionTransformer : InputMessageTransformer {
    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        val triggerState = runCatching { LorebookTriggerStore.load(ctx.context) }
            .onFailure { Log.w(TAG, "读取世界书注入配置失败，按默认配置继续", it) }
            .getOrNull()
        val result = transformMessages(
            messages = messages,
            assistant = ctx.assistant,
            modeInjections = ctx.settings.modeInjections,
            lorebooks = ctx.settings.lorebooks,
            triggerConfigs = triggerState?.configs.orEmpty(),
            onLorebookDecisions = { decisions ->
                runCatching { LorebookTriggerStore.recordDecisions(ctx.context, decisions) }
                    .onFailure { Log.w(TAG, "记录世界书命中结果失败", it) }
                ctx.onLorebookDecisions?.invoke(decisions)
            },
        )

        val personaFragment = runCatching {
            PersonaDimsStore.promptFragment(ctx.context, ctx.assistant.id.toString())
        }.onFailure { Log.w(TAG, "读取人格维度失败，跳过人格片段", it) }
            .getOrDefault("")

        return appendSystemSuffix(result, personaFragment)
    }
}

// ---------------- 世界书按需注入：概率 / 窗口 / 命中记录 ----------------

/** 世界书条目的触发设置（存在 filesDir/lorebook/state.json，不改 Assistant 模型）。 */
@Serializable
data class LorebookEntryTriggerConfig(
    /** 触发词命中后真正注入的概率，0..1。1 表示必注入。 */
    val probability: Float = 1f,
    /** 覆盖条目自带的 scanDepth；0 表示沿用条目自己的 scanDepth。 */
    val window: Int = 0,
)

/** 某条目最近一次对话里的判定结果，供界面查看。 */
@Serializable
data class LorebookEntryHit(
    val at: Long = 0L,
    val injected: Boolean = false,
    val matchedKeyword: String = "",
    val reason: String = "",
    val probability: Float = 1f,
    val window: Int = 0,
)

/** filesDir/lorebook/state.json 的内容。 */
@Serializable
data class LorebookTriggerState(
    val configs: Map<String, LorebookEntryTriggerConfig> = emptyMap(),
    val hits: Map<String, LorebookEntryHit> = emptyMap(),
)

/**
 * 世界书触发设置与命中结果的持久化。
 *
 * 与 ArchiveStore / GardenStore 相同的坏档自保：解码失败时把坏文件另存为
 * <名字>.corrupt-<时间戳>（最多留两份），再用默认值。
 */
object LorebookTriggerStore {
    private const val FILE = "lorebook/state.json"
    private const val STORE_TAG = "LorebookTriggerStore"
    private const val MAX_CORRUPT_BACKUPS = 2
    private const val MAX_HITS = 300

    /** 最近一次读盘是否发生了「解码失败 → 另存坏档 → 用默认值」。 */
    @Volatile
    var corruptFallback: Boolean = false
        private set

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cache: LorebookTriggerState? = null

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, FILE).apply { parentFile?.mkdirs() }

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
                Log.w(STORE_TAG, "世界书注入状态坏档另存失败：${file.name}")
                return null
            }
            val prefix = "${file.name}.corrupt-"
            parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_CORRUPT_BACKUPS)
                ?.forEach { old ->
                    if (!old.delete()) Log.w(STORE_TAG, "旧坏档删除失败：${old.name}")
                }
            backup
        } catch (t: Throwable) {
            Log.w(STORE_TAG, "世界书注入状态坏档另存失败：${file.name}", t)
            null
        }
    }

    private fun writeTextAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text)
            if (tmp.renameTo(file)) return
            Log.w(STORE_TAG, "世界书注入状态原子替换失败，退回直接写入：${file.name}")
            file.writeText(text)
            runCatching { tmp.delete() }
        } catch (t: Throwable) {
            Log.w(STORE_TAG, "世界书注入状态原子写入失败，退回直接写入：${file.name}", t)
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
                .onFailure { Log.e(STORE_TAG, "世界书注入状态直接写入也失败：${file.name}", it) }
        }
    }

    @Synchronized
    fun load(context: Context): LorebookTriggerState {
        cache?.let { return it }
        val f = file(context)
        val state = if (!f.exists()) {
            LorebookTriggerState()
        } else {
            corruptFallback = false
            runCatching { json.decodeFromString<LorebookTriggerState>(f.readText()) }
                .onFailure { error ->
                    Log.w(STORE_TAG, "世界书注入状态解码失败，原文件另存后改用默认值", error)
                    quarantineCorruptFile(f)
                    corruptFallback = true
                }
                .getOrElse { LorebookTriggerState() }
        }
        cache = state
        return state
    }

    @Synchronized
    private fun save(context: Context, state: LorebookTriggerState) {
        cache = state
        writeTextAtomic(file(context), json.encodeToString(state))
    }

    fun configFor(context: Context, entryId: String): LorebookEntryTriggerConfig =
        load(context).configs[entryId] ?: LorebookEntryTriggerConfig()

    @Synchronized
    fun saveConfig(context: Context, entryId: String, config: LorebookEntryTriggerConfig) {
        val state = load(context)
        save(context, state.copy(configs = state.configs + (entryId to config)))
    }

    /** 把本轮每个已启用世界书条目的判定结果写入 state（按条目 id 覆盖旧结果）。 */
    @Synchronized
    internal fun recordDecisions(context: Context, decisions: List<LorebookEntryEvaluation>) {
        if (decisions.isEmpty()) return
        val now = System.currentTimeMillis()
        val newHits = decisions.associate { decision ->
            decision.entry.id.toString() to LorebookEntryHit(
                at = now,
                injected = decision.injected,
                matchedKeyword = decision.matchedKeyword.orEmpty(),
                reason = decision.reason,
                probability = decision.probability,
                window = decision.window,
            )
        }
        val merged = (load(context).hits + newHits).let { all ->
            if (all.size <= MAX_HITS) all
            else all.entries
                .sortedByDescending { it.value.at }
                .take(MAX_HITS)
                .associate { it.key to it.value }
        }
        save(context, load(context).copy(hits = merged))
    }
}

/** 单个世界书条目在本轮的判定结果。 */
data class LorebookEntryEvaluation(
    val entry: PromptInjection.RegexInjection,
    val injected: Boolean,
    val matchedKeyword: String?,
    val reason: String,
    val probability: Float,
    val window: Int,
)

/**
 * 判断一个世界书条目本轮是否注入。
 *
 * 顺序：条目启用 → 常驻/关键词命中（按有效窗口取上下文）→ 概率判定。
 * 概率判定只在「基础命中」之后才随机，避免没命中的条目消耗随机数。
 */
internal fun evaluateLorebookEntry(
    entry: PromptInjection.RegexInjection,
    nonSystemMessages: List<UIMessage>,
    config: LorebookEntryTriggerConfig = LorebookEntryTriggerConfig(),
    roll: Float = kotlin.random.Random.nextFloat(),
): LorebookEntryEvaluation {
    val probability = config.probability.coerceIn(0f, 1f)
    val window = if (config.window > 0) config.window else entry.scanDepth.coerceAtLeast(1)
    if (!entry.enabled) {
        return LorebookEntryEvaluation(entry, false, null, "条目未启用", probability, window)
    }
    if (!entry.constantActive && entry.keywords.isEmpty()) {
        return LorebookEntryEvaluation(entry, false, null, "没有触发词，不会触发", probability, window)
    }
    val context = extractContextForMatching(nonSystemMessages, window)
    val matchedKeyword: String? = if (entry.constantActive) {
        null
    } else {
        entry.keywords.firstOrNull { keyword -> matchesKeyword(entry, keyword, context) }
    }
    if (!entry.constantActive && matchedKeyword == null) {
        return LorebookEntryEvaluation(entry, false, null, "最近 $window 条消息里没有命中触发词", probability, window)
    }
    val baseReason = if (entry.constantActive) "常驻激活" else "命中触发词「$matchedKeyword」"
    val probabilityText = "${(probability * 100).toInt()}%"
    return when {
        probability <= 0f -> LorebookEntryEvaluation(
            entry, false, matchedKeyword, "$baseReason，但概率是 0%，跳过", probability, window,
        )
        probability < 1f && roll >= probability -> LorebookEntryEvaluation(
            entry, false, matchedKeyword, "$baseReason，但概率没中（本次命中概率 $probabilityText）", probability, window,
        )
        probability < 1f -> LorebookEntryEvaluation(
            entry, true, matchedKeyword, "$baseReason，并通过概率判定（$probabilityText）", probability, window,
        )
        else -> LorebookEntryEvaluation(entry, true, matchedKeyword, baseReason, probability, window)
    }
}

/** 与 [isTriggered] 保持一致的单个关键词匹配，额外返回命中的那个关键词。 */
private fun matchesKeyword(
    entry: PromptInjection.RegexInjection,
    keyword: String,
    context: String,
): Boolean {
    return if (entry.useRegex) {
        try {
            val options = if (entry.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
            Regex(keyword, options).containsMatchIn(context)
        } catch (e: Exception) {
            false
        }
    } else if (entry.caseSensitive) {
        context.contains(keyword)
    } else {
        context.contains(keyword, ignoreCase = true)
    }
}

/** 把人格片段追加到已有系统提示词末尾；没有系统消息时新建一条。空片段直接返回原列表。 */
private fun appendSystemSuffix(messages: List<UIMessage>, suffix: String): List<UIMessage> {
    if (suffix.isBlank()) return messages
    val result = messages.toMutableList()
    val systemIndex = result.indexOfFirst { it.role == MessageRole.SYSTEM }
    if (systemIndex >= 0) {
        val systemMessage = result[systemIndex]
        val originalText = systemMessage.parts
            .filterIsInstance<UIMessagePart.Text>()
            .joinToString("") { it.text }
        val newText = if (originalText.isBlank()) suffix else originalText.trimEnd() + "\n\n" + suffix
        result[systemIndex] = systemMessage.copy(
            parts = listOf(UIMessagePart.Text(newText)),
            isSynthetic = true,
        )
    } else {
        result.add(0, UIMessage.system(suffix).copy(isSynthetic = true))
    }
    return result
}

/**
 * 核心注入逻辑（可测试的纯函数）
 */
internal fun transformMessages(
    messages: List<UIMessage>,
    assistant: Assistant,
    modeInjections: List<PromptInjection.ModeInjection>,
    lorebooks: List<Lorebook>,
    triggerConfigs: Map<String, LorebookEntryTriggerConfig> = emptyMap(),
    onLorebookDecisions: ((List<LorebookEntryEvaluation>) -> Unit)? = null,
): List<UIMessage> {
    // 收集所有需要注入的内容
    val injections = collectInjections(
        messages = messages,
        assistant = assistant,
        modeInjections = modeInjections,
        lorebooks = lorebooks,
        triggerConfigs = triggerConfigs,
        onLorebookDecisions = onLorebookDecisions,
    )

    if (injections.isEmpty()) {
        return messages
    }

    // 按位置和优先级分组
    val byPosition = injections
        .sortedByDescending { it.priority }
        .groupBy { it.position }

    // 应用注入
    return applyInjections(messages, byPosition)
}

/**
 * 收集需要注入的内容
 */
internal fun collectInjections(
    messages: List<UIMessage>,
    assistant: Assistant,
    modeInjections: List<PromptInjection.ModeInjection>,
    lorebooks: List<Lorebook>,
    triggerConfigs: Map<String, LorebookEntryTriggerConfig> = emptyMap(),
    onLorebookDecisions: ((List<LorebookEntryEvaluation>) -> Unit)? = null,
): List<PromptInjection> {
    val injections = mutableListOf<PromptInjection>()

    // 1. 获取关联的 ModeInjection
    modeInjections
        .filter { it.enabled && assistant.modeInjectionIds.contains(it.id) }
        .forEach { injections.add(it) }

    // 2. 获取关联的 Lorebook 中被触发的 RegexInjection
    val enabledLorebooks = lorebooks.filter {
        it.enabled && assistant.lorebookIds.contains(it.id)
    }
    if (enabledLorebooks.isNotEmpty()) {
        // 提取上下文用于匹配（只取非 SYSTEM 消息）
        val nonSystemMessages = messages.filter { it.role != MessageRole.SYSTEM }

        val evaluations = mutableListOf<LorebookEntryEvaluation>()
        enabledLorebooks.forEach { lorebook ->
            lorebook.entries.forEach { entry ->
                val evaluation = evaluateLorebookEntry(
                    entry = entry,
                    nonSystemMessages = nonSystemMessages,
                    config = triggerConfigs[entry.id.toString()] ?: LorebookEntryTriggerConfig(),
                )
                evaluations.add(evaluation)
                if (evaluation.injected) {
                    injections.add(entry)
                }
            }
        }
        onLorebookDecisions?.invoke(evaluations)
    }

    return injections
}

/**
 * 应用注入到消息列表
 */
internal fun applyInjections(
    messages: List<UIMessage>,
    byPosition: Map<InjectionPosition, List<PromptInjection>>
): List<UIMessage> {
    val result = messages.toMutableList()

    // 找到系统消息的索引（通常是第一条）
    val systemIndex = result.indexOfFirst { it.role == MessageRole.SYSTEM }

    // 处理 BEFORE_SYSTEM_PROMPT 和 AFTER_SYSTEM_PROMPT
    if (systemIndex >= 0) {
        val beforeContent = byPosition[InjectionPosition.BEFORE_SYSTEM_PROMPT]
            ?.joinToString("\n") { it.content } ?: ""
        val afterContent = byPosition[InjectionPosition.AFTER_SYSTEM_PROMPT]
            ?.joinToString("\n") { it.content } ?: ""

        if (beforeContent.isNotEmpty() || afterContent.isNotEmpty()) {
            val systemMessage = result[systemIndex]
            val originalText = systemMessage.parts
                .filterIsInstance<UIMessagePart.Text>()
                .joinToString("") { it.text }

            val newText = buildString {
                if (beforeContent.isNotEmpty()) {
                    append(beforeContent)
                    appendLine()
                }
                append(originalText)
                if (afterContent.isNotEmpty()) {
                    appendLine()
                    append(afterContent)
                }
            }

            result[systemIndex] = systemMessage.copy(
                parts = listOf(UIMessagePart.Text(newText)),
                isSynthetic = true,
            )
        }
    } else {
        // 没有系统消息时，创建一个新的系统消息
        val beforeContent = byPosition[InjectionPosition.BEFORE_SYSTEM_PROMPT]
            ?.joinToString("\n") { it.content } ?: ""
        val afterContent = byPosition[InjectionPosition.AFTER_SYSTEM_PROMPT]
            ?.joinToString("\n") { it.content } ?: ""

        val combinedContent = buildString {
            if (beforeContent.isNotEmpty()) {
                append(beforeContent)
            }
            if (afterContent.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                append(afterContent)
            }
        }

        if (combinedContent.isNotEmpty()) {
            result.add(0, UIMessage.system(combinedContent).copy(isSynthetic = true))
        }
    }

    // 处理 TOP_OF_CHAT：在第一条用户消息之前插入
    val topInjections = byPosition[InjectionPosition.TOP_OF_CHAT]
    if (!topInjections.isNullOrEmpty()) {
        // 重新计算索引（因为可能插入了系统消息）
        var insertIndex = result.indexOfFirst { it.role == MessageRole.USER }
            .takeIf { it >= 0 } ?: result.size
        insertIndex = findSafeInsertIndex(result, insertIndex)
        createMergedInjectionMessages(topInjections).forEach { message ->
            result.add(insertIndex, message)
            insertIndex++
        }
    }

    // 处理 BOTTOM_OF_CHAT：在最后一条消息之前插入
    val bottomInjections = byPosition[InjectionPosition.BOTTOM_OF_CHAT]
    if (!bottomInjections.isNullOrEmpty()) {
        var insertIndex = (result.size - 1).coerceAtLeast(0)
        insertIndex = findSafeInsertIndex(result, insertIndex)
        createMergedInjectionMessages(bottomInjections).forEach { message ->
            result.add(insertIndex, message)
            insertIndex++
        }
    }

    // 处理 AT_DEPTH：在指定深度位置插入（从最新消息往前数）
    // 按 injectDepth 分组，相同深度的合并，按深度从大到小处理（避免索引变化问题）
    val atDepthInjections = byPosition[InjectionPosition.AT_DEPTH]
    if (!atDepthInjections.isNullOrEmpty()) {
        val byDepth = atDepthInjections.groupBy { it.injectDepth }
        byDepth.keys.sortedDescending().forEach { depth ->
            val injections = byDepth[depth] ?: return@forEach
            // 计算插入位置：result.size - depth，但要确保在有效范围内
            // depth=1 表示在最后一条消息之前，depth=2 表示在倒数第二条之前...
            var insertIndex = (result.size - depth.coerceAtLeast(1)).coerceIn(0, result.size)
            insertIndex = findSafeInsertIndex(result, insertIndex)
            createMergedInjectionMessages(injections).forEach { message ->
                result.add(insertIndex, message)
                insertIndex++
            }
        }
    }

    return result
}

/**
 * 将同一 role 的注入合并成消息列表
 * 按 role 分组后合并内容，返回合并后的消息列表
 */
private fun createMergedInjectionMessages(injections: List<PromptInjection>): List<UIMessage> {
    return injections
        .groupBy { it.role }
        .map { (role, grouped) ->
            val mergedContent = grouped.joinToString("\n") { it.content }
            when (role) {
                MessageRole.ASSISTANT -> UIMessage.assistant(mergedContent)
                else -> UIMessage.user(mergedContent)
            }.copy(
                isSynthetic = true,
            )
        }
}

/**
 * 查找安全的插入位置，避免注入到 USER → ASSISTANT(含Tool) 之间
 *
 * 某些提供商（如 deepseek）要求 USER 之后紧跟带工具的 ASSISTANT，
 * 在两者之间插入消息会导致报错或破坏推理连续性。
 */
internal fun findSafeInsertIndex(messages: List<UIMessage>, targetIndex: Int): Int {
    var index = targetIndex.coerceIn(0, messages.size)

    // 向前查找，直到找到一个安全的位置
    while (index > 0) {
        val prevMessage = messages.getOrNull(index - 1)
        val currentMessage = messages.getOrNull(index)

        // 不能插入到 USER → ASSISTANT(含Tool) 之间
        val isPrevUser = prevMessage?.role == MessageRole.USER
        val isCurrentAssistantWithTools = currentMessage?.role == MessageRole.ASSISTANT
            && currentMessage.getTools().isNotEmpty()

        if (isPrevUser && isCurrentAssistantWithTools) {
            index--
        } else {
            break
        }
    }

    return index
}
