package me.rerere.rikkahub.data.privacy

import android.content.Context
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import me.rerere.rikkahub.utils.JsonInstant

/** 设置改动日志里一条「改了什么」的记录；可以撤销一次。 */
@Serializable
data class MemoryFileRestore(
    val memoryId: String,
    val path: String,
    val existedBefore: Boolean,
    val beforeContent: String = "",
)

@Serializable
data class SettingsChangeEntry(
    val id: String,
    val title: String,
    /** 改过的设置字段名（顺序稳定，只用于展示；真正的恢复数据在 settingsBefore 里） */
    val fieldKeys: List<String> = emptyList(),
    /** 改动前这些字段的原始 JSON。只为撤销用，界面上永远不显示内容。 */
    val settingsBefore: Map<String, String> = emptyMap(),
    /** 被改动的记忆文件：撤销时按这里还原 */
    val memoryRestores: List<MemoryFileRestore> = emptyList(),
    val createdAt: Long = 0L,
    val undoneAt: Long? = null,
) {
    val undone: Boolean get() = undoneAt != null
    val isEmpty: Boolean get() = settingsBefore.isEmpty() && memoryRestores.isEmpty()
}

@Serializable
data class SettingsChangeLog(
    val entries: List<SettingsChangeEntry> = emptyList(),
)

data class SettingsApplyResult(
    val changedKeys: List<String>,
    val entry: SettingsChangeEntry?,
)

data class ProbeItem(
    val level: ProbeLevel,
    val text: String,
)

enum class ProbeLevel { OK, INFO, WARN }

sealed interface UndoResult {
    val message: String

    data class Success(val entry: SettingsChangeEntry, override val message: String) : UndoResult
    data class NotFound(override val message: String) : UndoResult
    data class AlreadyUndone(override val message: String) : UndoResult
    data class Failed(override val message: String) : UndoResult
}

/**
 * 设置小助手 / 记忆助手的「可撤销」底座：
 * - 改设置前记一份难点点值的快照（只存 JSON 原文，不记说明文字，不打印日志）；
 * - 改记忆文件前记一份旧文件内容（不存在记 existedBefore=false）；
 * - 撤销时把设置和文件逐项还原，失败的项说清楚原因、不静默吞掉。
 *
 * 目前仓库里没有「设置小助手工具」本身（搜索 set_setting / SettingTool 零命中），
 * 这里交付的是它将来要调用的记录与撤销 API；接线点见 docs/报告.md。
 */
object SettingChanges {
    const val MAX_ENTRIES = 20
    private const val MAX_PREVIEW = 80

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 界面上的分组名。改设置时按这些名字分组显示，比字段名好懂。 */
    private val FIELD_GROUPS = linkedMapOf(
        "对话" to setOf(
            "chatModelId", "fastModelId", "fastModelReasoningLevel", "assistantId",
            "enableAutoTitle", "titlePrompt", "enableSuggestion", "suggestionPrompt",
            "enableAutoCompress", "autoCompressThreshold",
        ),
        "记忆" to setOf("memoryModelId", "memoryModelReasoningLevel"),
        "翻译与识图" to setOf(
            "translateModeId", "translatePrompt", "translateThinkingBudget", "translateTargetLanguage",
            "ocrModelId", "ocrPrompt",
        ),
        "语音" to setOf(
            "ttsProviders", "selectedTTSProviderId", "defaultTTSPlaybackSpeed",
            "asrProviders", "selectedASRProviderId",
        ),
        "外观与功能开关" to setOf(
            "dynamicColor", "themeId", "developerMode", "displaySetting",
            "imageGenerationModelId", "mediaGenerationProviders", "favoriteModels",
        ),
        "备份与提醒" to setOf("backupReminderConfig", "sponsorAlertDismissedAt"),
        "联网服务" to setOf("webServerEnabled", "webServerPort", "webServerJwtEnabled", "webServerLocalhostOnly"),
    )

    /** 字段名 -> 中文名 */
    val FIELD_LABELS: Map<String, String> = mapOf(
        "chatModelId" to "聊天模型",
        "fastModelId" to "快速模型",
        "fastModelReasoningLevel" to "快速模型思考强度",
        "memoryModelId" to "记忆模型",
        "memoryModelReasoningLevel" to "记忆模型思考强度",
        "imageGenerationModelId" to "画图模型",
        "assistantId" to "当前助手",
        "enableAutoTitle" to "自动生成标题",
        "titlePrompt" to "标题提示词",
        "enableSuggestion" to "自动生成建议",
        "suggestionPrompt" to "建议提示词",
        "enableAutoCompress" to "自动压缩上下文",
        "autoCompressThreshold" to "自动压缩阈值",
        "translateModeId" to "翻译模型",
        "translatePrompt" to "翻译提示词",
        "translateThinkingBudget" to "翻译思考预算",
        "translateTargetLanguage" to "翻译目标语言",
        "ocrModelId" to "识图模型",
        "ocrPrompt" to "识图提示词",
        "assistantTags" to "助手标签",
        "searchServices" to "搜索服务",
        "searchCommonOptions" to "搜索通用选项",
        "searchServiceSelected" to "选中的搜索服务",
        "mcpServers" to "MCP 服务",
        "selectedTTSProviderId" to "语音合成服务",
        "defaultTTSPlaybackSpeed" to "语音默认语速",
        "selectedASRProviderId" to "语音识别服务",
        "ttsProviders" to "语音合成服务列表",
        "asrProviders" to "语音识别服务列表",
        "mediaGenerationProviders" to "媒体生成服务",
        "favoriteModels" to "收藏的模型",
        "dynamicColor" to "动态取色",
        "themeId" to "主题",
        "customThemes" to "自定义主题",
        "developerMode" to "开发者模式",
        "displaySetting" to "显示设置",
        "networkSetting" to "网络设置",
        "providers" to "供应商配置",
        "assistants" to "助手配置",
        "webDavConfig" to "WebDAV 备份",
        "s3Config" to "S3 备份",
        "uploadS3Config" to "S3 上传",
        "webServerEnabled" to "内置网页服务",
        "webServerPort" to "网页服务端口",
        "webServerJwtEnabled" to "网页服务令牌",
        "webServerAccessPassword" to "网页服务密码",
        "webServerLocalhostOnly" to "网页服务仅本机",
        "backupReminderConfig" to "备份提醒",
        "sponsorAlertDismissedAt" to "赞助提示",
        "modeInjections" to "注入条目",
        "lorebooks" to "设定集",
        "quickMessages" to "快捷消息",
    )

    /** 内容敏感或太长、不适合在界面上露原文的字段 */
    private val HIDDEN_FIELDS = setOf(
        "providers", "assistants", "searchServices", "mcpServers", "webDavConfig", "s3Config",
        "uploadS3Config", "mediaGenerationProviders", "ttsProviders", "asrProviders",
        "webServerAccessPassword", "webServerJwtEnabled", "networkSetting", "customThemes",
        "modeInjections", "lorebooks", "quickMessages", "backupReminderConfig", "sponsorAlertDismissedAt",
    )

    fun fieldLabel(key: String): String = FIELD_LABELS[key] ?: key

    fun fieldGroup(key: String): String =
        FIELD_GROUPS.entries.firstOrNull { key in it.value }?.key ?: "其他"

    // ---------------- 存储：filesDir/privacy/setting_changes.json ----------------

    private fun logFile(context: Context): File =
        File(context.applicationContext.filesDir, "privacy/setting_changes.json").apply {
            parentFile?.mkdirs()
        }

    private fun quarantine(file: File) {
        val parent = file.parentFile ?: return
        val stamp = System.currentTimeMillis()
        var backup = File(parent, "${file.name}.bad-$stamp")
        var seq = 1
        while (backup.exists()) {
            backup = File(parent, "${file.name}.bad-$stamp-$seq")
            seq++
        }
        val saved = runCatching {
            file.renameTo(backup) || runCatching { file.copyTo(backup, overwrite = false) }.isSuccess
        }.getOrDefault(false)
        if (!saved) return
        parent.listFiles { f -> f.isFile && f.name.startsWith("${file.name}.bad-") }
            ?.sortedByDescending { it.name }
            ?.drop(2)
            ?.forEach { old -> runCatching { old.delete() } }
    }

    private fun writeTextAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text)
            if (tmp.renameTo(file)) return
            if (file.exists()) file.delete()
            if (tmp.renameTo(file)) return
            file.writeText(text)
            runCatching { tmp.delete() }
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
        }
    }

    @Synchronized
    fun load(context: Context): SettingsChangeLog {
        val file = logFile(context)
        if (!file.exists()) return SettingsChangeLog()
        return runCatching {
            json.decodeFromString(SettingsChangeLog.serializer(), file.readText())
        }.getOrElse {
            quarantine(file)
            SettingsChangeLog()
        }
    }

    @Synchronized
    private fun save(context: Context, log: SettingsChangeLog) {
        writeTextAtomic(logFile(context), json.encodeToString(SettingsChangeLog.serializer(), log))
    }

    // ---------------- 记录改动 ----------------

    private fun prepend(context: Context, entry: SettingsChangeEntry): SettingsChangeEntry {
        val current = load(context)
        val next = SettingsChangeLog(entries = (listOf(entry) + current.entries).take(MAX_ENTRIES))
        runCatching { save(context, next) }
        return entry
    }

    /**
     * 给「设置小助手工具」用：改设置前先调它，把要动的字段的旧值记下来。
     * 顺序：记录旧值 → 调用方再改设置；撤销时按旧值恢复。
     * [before] 的值是字段的 JSON 元素（字符串、数字、布尔、对象都行）。
     * 返回的 entry.id 就是撤销时要传的 id。
     */
    fun recordSettingsChange(
        context: Context,
        title: String,
        fieldKeys: List<String>,
        before: Map<String, JsonElement>,
    ): SettingsChangeEntry {
        val keys = if (fieldKeys.isNotEmpty()) fieldKeys else before.keys.toList()
        val entry = SettingsChangeEntry(
            id = UUID.randomUUID().toString(),
            title = title.ifBlank { "改设置" },
            fieldKeys = keys,
            settingsBefore = keys.associateWith { key -> (before[key] ?: JsonNull).toString() },
            createdAt = System.currentTimeMillis(),
        )
        if (entry.settingsBefore.isNotEmpty()) prepend(context, entry)
        return entry
    }

    /**
     * 给记忆助手用：改记忆文件前把旧文件内容记下来，撤销时能原样放回去。
     * [before] 的 key 是文件路径，value 是改之前的文件（新建的文件传 null）。
     */
    fun recordMemoryChanges(
        context: Context,
        title: String,
        memoryId: String,
        before: Map<String, MemoryFile?>,
    ): SettingsChangeEntry {
        val restores = before.mapNotNull { (rawPath, file) ->
            val path = MemoryFile.normalizePath(rawPath) ?: return@mapNotNull null
            MemoryFileRestore(
                memoryId = memoryId,
                path = path,
                existedBefore = file != null,
                beforeContent = file?.content ?: "",
            )
        }
        val entry = SettingsChangeEntry(
            id = UUID.randomUUID().toString(),
            title = title.ifBlank { "改记忆" },
            memoryRestores = restores,
            createdAt = System.currentTimeMillis(),
        )
        if (restores.isNotEmpty()) prepend(context, entry)
        return entry
    }

    /**
     * 一次性完成「记旧值 + 改设置 + 写撤销记录」。
     *
     * 给将来接入的设置助手工具用：把要设置的字段写进 [update]，调用它会：
     * 1) 用 [Settings.serializer] 对比前后两份设置，找出真正变化的字段（没变的不记）；
     * 2) 把变化字段的旧值写进撤销记录；
     * 3) 真正写入设置。
     *
     * [update] 应该是纯函数（只根据入参算新值），因为实际写入时会再算一次。
     * 返回值里的 entry.id 交给用户界面上的「撤销」按钮；记录同时会写进本机撤销日志。
     */
    suspend fun applySettingsChange(
        context: Context,
        settingsStore: SettingsStore,
        title: String,
        update: (Settings) -> Settings,
    ): SettingsApplyResult {
        val before = settingsStore.awaitLoaded()
        val after = update(before)
        val beforeJson = JsonInstant.encodeToJsonElement(Settings.serializer(), before).jsonObject
        val afterJson = JsonInstant.encodeToJsonElement(Settings.serializer(), after).jsonObject
        val changedKeys = (beforeJson.keys + afterJson.keys)
            .filter { beforeJson[it] != afterJson[it] }
            .sorted()
        if (changedKeys.isEmpty()) return SettingsApplyResult(emptyList(), null)
        val entry = SettingsChangeEntry(
            id = UUID.randomUUID().toString(),
            title = title.ifBlank { "改设置" },
            fieldKeys = changedKeys,
            settingsBefore = changedKeys.associateWith { key ->
                (beforeJson[key] ?: JsonNull).toString()
            },
            createdAt = System.currentTimeMillis(),
        )
        // 先记下「改之前是什么」，再真正写入设置
        prepend(context, entry)
        try {
            settingsStore.update(update)
        } catch (t: Throwable) {
            // 写设置失败：把刚记下的记录收回来，避免留下「能撤销但没改过」的假记录
            val log = load(context)
            save(context, log.copy(entries = log.entries.filterNot { it.id == entry.id }))
            throw t
        }
        return SettingsApplyResult(changedKeys, entry)
    }

    // ---------------- 撤销 ----------------

    private fun preview(element: JsonElement?): String {
        if (element == null || element is JsonNull) return "（没有）"
        val raw = when {
            element is JsonPrimitive && element.isString -> element.content
            element is JsonPrimitive && element.content == "true" -> "开"
            element is JsonPrimitive && element.content == "false" -> "关"
            else -> element.toString()
        }
        val flat = raw.replace('\n', ' ').replace('\r', ' ').trim()
        val shown = if (flat.length <= MAX_PREVIEW) flat else flat.take(MAX_PREVIEW) + "…"
        return if (shown.isEmpty()) "（空）" else shown
    }

    /** 给「修改记录」界面用：一条记录里改了什么、改成什么。敏感字段不露原文。 */
    fun describeEntry(entry: SettingsChangeEntry): List<String> {
        val lines = mutableListOf<String>()
        entry.fieldKeys.forEach { key ->
            val label = fieldLabel(key)
            if (key in HIDDEN_FIELDS) {
                lines += "$label：已改动（内容不显示）"
            } else {
                val raw = entry.settingsBefore[key]
                val element = raw?.let { runCatching { JsonInstant.parseToJsonElement(it) }.getOrNull() }
                lines += "$label：改动前是 ${preview(element)}"
            }
        }
        entry.memoryRestores.distinctBy { it.memoryId to it.path }.forEach { file ->
            val action = if (file.existedBefore) "改过" else "新建了"
            lines += "记忆文件 ${file.path}：$action（内容已留底）"
        }
        return lines
    }

    /**
     * 撤销一条记录：先把设置改回去，再把记忆文件放回原样。
     * 任何一步没成功都会在结果里说明，不会假装成功；记录不会标记成已撤销，可以再点一次。
     */
    suspend fun undo(
        context: Context,
        entryId: String,
        settingsStore: SettingsStore?,
        memoryRepository: MemoryRepository? = null,
    ): UndoResult = withContext(Dispatchers.IO) {
        val log = load(context)
        val entry = log.entries.firstOrNull { it.id == entryId }
            ?: return@withContext UndoResult.NotFound("找不到这次修改的记录，可能已经被新的记录挤掉了。")
        if (entry.undoneAt != null) {
            return@withContext UndoResult.AlreadyUndone("「${entry.title}」已经撤销过了。")
        }
        if (entry.isEmpty) {
            return@withContext UndoResult.Failed("这条记录里没有可以撤销的内容。")
        }

        val restore = mutableMapOf<String, JsonElement>()
        entry.settingsBefore.forEach { (key, raw) ->
            val parsed = runCatching { JsonInstant.parseToJsonElement(raw) }.getOrNull()
            if (parsed == null) {
                return@withContext UndoResult.Failed(
                    "撤销记录已损坏（设置项「${fieldLabel(key)}」），没有改动任何内容。"
                )
            }
            restore[key] = parsed
        }

        if (restore.isNotEmpty()) {
            if (settingsStore == null) {
                return@withContext UndoResult.Failed("设置还没准备好，稍等一下再点撤销。")
            }
            try {
                settingsStore.update { current ->
                    val currentObj = JsonInstant.encodeToJsonElement(Settings.serializer(), current).jsonObject
                    val merged = buildJsonObject {
                        currentObj.forEach { (key, value) ->
                            put(key, restore[key] ?: value)
                        }
                        restore.forEach { (key, value) ->
                            if (key !in currentObj) put(key, value)
                        }
                    }
                    JsonInstant.decodeFromJsonElement(Settings.serializer(), merged)
                        .copy(init = current.init)
                }
            } catch (t: Throwable) {
                return@withContext UndoResult.Failed(
                    "撤销设置时出错：${t.message ?: t.javaClass.simpleName}。没有改动记忆文件，可以稍后再试一次。"
                )
            }
        }

        val failures = mutableListOf<String>()
        entry.memoryRestores.forEach { file ->
            val problem = runCatching {
                if (memoryRepository == null) {
                    "记忆仓库还没准备好"
                } else if (file.existedBefore) {
                    when (val result = memoryRepository.writeFile(
                        assistantId = file.memoryId,
                        path = file.path,
                        content = file.beforeContent,
                        ifVersion = null,
                    )) {
                        is MemoryWriteResult.Success -> null
                        is MemoryWriteResult.Conflict -> "这个记忆文件后来又改过，没有覆盖"
                        is MemoryWriteResult.Rejected -> "现在不能写这个记忆文件（${result.reason}）"
                    }
                } else {
                    when (val result = memoryRepository.deleteFile(
                        assistantId = file.memoryId,
                        path = file.path,
                        ifVersion = null,
                    )) {
                        is MemoryWriteResult.Success -> null
                        // current == null 表示文件已经不在了，对「撤销创建」来说正是想要的状态
                        is MemoryWriteResult.Conflict -> if (result.current == null) null
                        else "这个记忆文件已经不在原来的样子了，没有删除"
                        is MemoryWriteResult.Rejected -> "现在不能删这个记忆文件（${result.reason}）"
                    }
                }
            }.getOrElse { "读写记忆文件出错：${it.message ?: it.javaClass.simpleName}" }
            if (problem != null) failures += "${file.path}（$problem）"
        }
        if (failures.isNotEmpty()) {
            val prefix = if (restore.isNotEmpty()) "设置已经改回去了，但" else ""
            return@withContext UndoResult.Failed(
                "撤销没有全部完成：$prefix${failures.joinToString("；")}。可以稍后再点一次撤销。"
            )
        }

        val now = System.currentTimeMillis()
        val latest = load(context)
        val updated = latest.entries.map { if (it.id == entryId) it.copy(undoneAt = now) else it }
        save(context, latest.copy(entries = updated))

        val parts = mutableListOf<String>()
        if (entry.settingsBefore.isNotEmpty()) parts += "${entry.settingsBefore.size} 项设置"
        val fileCount = entry.memoryRestores.distinctBy { it.memoryId to it.path }.size
        if (fileCount > 0) parts += "$fileCount 个记忆文件"
        UndoResult.Success(
            entry = entry.copy(undoneAt = now),
            message = "已撤销「${entry.title}」" +
                if (parts.isEmpty()) "。" else "，恢复了${parts.joinToString("、")}。",
        )
    }

    // ---------------- 自检探针 ----------------

    private fun providerName(provider: ProviderSetting): String =
        provider.name.ifBlank { provider.javaClass.simpleName }

    /**
     * 「自检探针」：用大白话列出容易导致「助手不干活」的设置问题。
     * 纯只读，不改任何设置。
     */
    fun probe(settings: Settings): List<ProbeItem> {
        if (settings.init) {
            return listOf(ProbeItem(ProbeLevel.INFO, "正在读取本机设置，稍等一下再自检。"))
        }
        val items = mutableListOf<ProbeItem>()

        val assistant = settings.assistants.find { it.id == settings.assistantId }
            ?: settings.assistants.firstOrNull()
        if (assistant == null) {
            items += ProbeItem(ProbeLevel.WARN, "还没有创建助手。到「助手」里建一个，聊天和记忆才有地方挂。")
        } else {
            val name = assistant.name.ifBlank { "未命名助手" }
            items += ProbeItem(ProbeLevel.OK, "当前助手：$name。")
        }

        // 聊天模型
        val chatModel = assistant?.let { settings.findModelById(it.chatModelId) }
            ?: settings.findModelById(settings.chatModelId)
        if (chatModel == null) {
            items += ProbeItem(ProbeLevel.WARN, "聊天模型没有选，或者选中的模型已经被删掉了。到「模型」里重新挑一个，否则发消息会报错。")
        } else {
            val provider = chatModel.findProvider(settings.providers)
            val modelName = chatModel.displayName.ifBlank { chatModel.modelId }
            when {
                provider == null -> items += ProbeItem(
                    ProbeLevel.WARN,
                    "聊天模型「$modelName」找不到对应的供应商，可能供应商已经被删掉了。",
                )
                !provider.enabled -> items += ProbeItem(
                    ProbeLevel.WARN,
                    "聊天模型「$modelName」所在的供应商「${providerName(provider)}」被关掉了，发消息会失败。到「模型」里打开它。",
                )
                provider is ProviderSetting.ApiKey && provider.apiKey.isBlank() -> items += ProbeItem(
                    ProbeLevel.WARN,
                    "供应商「${providerName(provider)}」还没填 API Key，发消息会失败。",
                )
                provider is ProviderSetting.Account && provider.credential == null -> items += ProbeItem(
                    ProbeLevel.WARN,
                    "供应商「${providerName(provider)}」还没登录账号，请先到模型设置里登录，或换一个模型。",
                )
                else -> items += ProbeItem(ProbeLevel.OK, "聊天模型：$modelName（供应商「${providerName(provider)}」）。")
            }
        }

        // 记忆
        if (assistant != null) {
            if (!assistant.enableMemory) {
                items += ProbeItem(ProbeLevel.INFO, "记忆已关闭：助手不会读取也不会写入记忆文件。")
            } else {
                if (assistant.useGlobalMemory) {
                    items += ProbeItem(ProbeLevel.INFO, "记忆开着：所有助手共用一份全局记忆。")
                } else {
                    items += ProbeItem(ProbeLevel.OK, "记忆开着：当前助手用自己的记忆库。")
                }
                val memoryModel = settings.memoryModelId
                if (memoryModel != null) {
                    val found = settings.findModelById(memoryModel)
                    if (found == null) {
                        items += ProbeItem(
                            ProbeLevel.WARN,
                            "记忆模型已经失效（原来选的模型不在了）。到设置里重新选一个记忆模型，或者留空跟随聊天模型。",
                        )
                    } else {
                        items += ProbeItem(ProbeLevel.OK, "记忆整理用的模型：${found.displayName.ifBlank { found.modelId }}。")
                    }
                } else {
                    items += ProbeItem(ProbeLevel.INFO, "没有单独指定记忆模型，整理记忆时会用聊天模型。")
                }
            }
        }

        // 语音合成 TTS
        val tts = settings.getSelectedTTSProvider()
        if (tts == null) {
            items += ProbeItem(ProbeLevel.INFO, "语音合成（TTS）还没配置：朗读功能暂时不能用。不用就不管。")
        } else {
            items += ProbeItem(ProbeLevel.OK, "语音合成（TTS）服务：${tts.name.ifBlank { "未命名" }}。")
        }

        // 语音识别 ASR
        val asr = settings.getSelectedASRProvider()
        if (asr == null) {
            items += ProbeItem(ProbeLevel.INFO, "语音识别（ASR）还没配置：语音输入暂时不能用。不用就不管。")
        } else {
            items += ProbeItem(ProbeLevel.OK, "语音识别（ASR）服务：${asr.name.ifBlank { "未命名" }}。")
        }

        // 自动压缩
        if (!settings.enableAutoCompress) {
            items += ProbeItem(ProbeLevel.INFO, "自动压缩已关闭，长对话不会自动生成摘要。")
        } else {
            val percent = (settings.autoCompressThreshold * 100).toInt()
            if (settings.autoCompressThreshold < 0.3f || settings.autoCompressThreshold > 0.95f) {
                items += ProbeItem(
                    ProbeLevel.WARN,
                    "自动压缩阈值是 $percent%，偏极端，可能太早或太晚触发自动压缩。建议在 50% 到 90% 之间。",
                )
            } else {
                items += ProbeItem(ProbeLevel.OK, "自动压缩阈值 $percent%，正常。")
            }
        }

        return items
    }
}
