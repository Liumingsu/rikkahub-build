package me.rerere.rikkahub.data.datastore

import me.rerere.rikkahub.BuildConfig

import me.rerere.rikkahub.data.ai.mcp.McpCommonOptions
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import kotlin.uuid.Uuid

/** 读盘后和每次修改后都要过一遍，保证内存里的设置始终是规整的。 */
internal fun Settings.normalized(): Settings =
    withBuiltInDefaults()
        .withBiliTubeMcp()
        .withNeteaseMcp()
        .withoutInvalidReferences()
        .withValuesInRange()

// 补齐缺失的内置提供商/助手/TTS，内置提供商和推荐提供商的描述信息始终以代码里的为准
internal fun Settings.withBuiltInDefaults(): Settings {
    var providers = this.providers.ifEmpty { DEFAULT_PROVIDERS }.toMutableList()
    DEFAULT_PROVIDERS.forEach { defaultProvider ->
        if (providers.none { it.id == defaultProvider.id }) {
            providers.add(defaultProvider.copyProvider())
        }
    }
    providers = providers.map { provider ->
        val defaultProvider = DEFAULT_PROVIDERS.find { it.id == provider.id }
        val recommendedProvider = RECOMMENDED_PROVIDERS.find { it.id == provider.id }
        when {
            defaultProvider != null -> provider.copyProvider(
                builtIn = defaultProvider.builtIn,
                description = defaultProvider.description,
                shortDescription = defaultProvider.shortDescription,
            )

            // 描述不落盘，从推荐列表添加的提供商读盘后按 id 补回
            recommendedProvider != null -> provider.copyProvider(
                description = recommendedProvider.description,
                shortDescription = recommendedProvider.shortDescription,
            )

            else -> provider
        }
    }.toMutableList()
    // 内置助手可以删除，只在一个都不剩时补回，不按 id 逐个补齐
    val assistants = this.assistants.ifEmpty { DEFAULT_ASSISTANTS }
    val ttsProviders = this.ttsProviders.ifEmpty { DEFAULT_TTS_PROVIDERS }.toMutableList()
    DEFAULT_TTS_PROVIDERS.forEach { defaultTTSProvider ->
        if (ttsProviders.none { provider -> provider.id == defaultTTSProvider.id }) {
            ttsProviders.add(defaultTTSProvider.copyProvider())
        }
    }
    return copy(
        providers = providers,
        assistants = assistants,
        ttsProviders = ttsProviders,
    )
}

// 去重并清理无效引用
internal fun Settings.withoutInvalidReferences(): Settings {
    val settings = this
    val validMcpServerIds = settings.mcpServers.map { it.id }.toSet()
    val validModeInjectionIds = settings.modeInjections.map { it.id }.toSet()
    val validLorebookIds = settings.lorebooks.map { it.id }.toSet()
    val validQuickMessageIds = settings.quickMessages.map { it.id }.toSet()
    val validModelIds by lazy { settings.providers.flatMap { it.models }.mapTo(HashSet()) { it.id } }
    val asrProviders = settings.asrProviders.distinctBy { it.id }
    return settings.copy(
        // 选中的助手被删除后改选第一个，避免直接读 assistantId 的地方拿到失效的 ID
        assistantId = settings.assistantId
            .takeIf { id -> settings.assistants.any { it.id == id } }
            ?: settings.assistants.firstOrNull()?.id
            ?: settings.assistantId,
        providers = settings.providers.distinctBy { it.id }.map { provider ->
            provider.copyProvider(models = provider.models.distinctBy { model -> model.id })
        },
        assistants = settings.assistants.distinctBy { it.id }.map { assistant ->
            assistant.copy(
                // 过滤掉不存在的 MCP 服务器 ID
                mcpServers = assistant.mcpServers.filter { serverId ->
                    serverId in validMcpServerIds
                }.toSet(),
                // 过滤掉不存在的模式注入 ID
                modeInjectionIds = assistant.modeInjectionIds.filter { id ->
                    id in validModeInjectionIds
                }.toSet(),
                // 过滤掉不存在的 Lorebook ID
                lorebookIds = assistant.lorebookIds.filter { id ->
                    id in validLorebookIds
                }.toSet(),
                // 过滤掉不存在的快捷消息 ID
                quickMessageIds = assistant.quickMessageIds.filter { id ->
                    id in validQuickMessageIds
                }.toSet()
            )
        },
        ttsProviders = settings.ttsProviders.distinctBy { it.id },
        asrProviders = asrProviders,
        selectedASRProviderId = settings.selectedASRProviderId
            ?.takeIf { id -> asrProviders.any { provider -> provider.id == id } }
            ?: asrProviders.firstOrNull()?.id,
        favoriteModels = settings.favoriteModels.filter { it in validModelIds }.distinct(),
        modeInjections = settings.modeInjections.distinctBy { it.id },
        lorebooks = settings.lorebooks.distinctBy { it.id },
        quickMessages = settings.quickMessages.distinctBy { it.id },
    )
}

// 把取值收回合法范围，比如删掉搜索服务后选中的下标可能越界
private fun Settings.withValuesInRange(): Settings = copy(
    searchServiceSelected = searchServiceSelected.coerceIn(0, (searchServices.size - 1).coerceAtLeast(0)),
    defaultTTSPlaybackSpeed = defaultTTSPlaybackSpeed.coerceIn(0.5f, 2.0f),
    autoCompressThreshold = autoCompressThreshold.coerceIn(AUTO_COMPRESS_THRESHOLD_RANGE),
)

/** 自动压缩触发比例的可选范围，设置页的滑块也用它 */
val AUTO_COMPRESS_THRESHOLD_RANGE = 0.5f..0.95f


/** 哔哩哔哩的 MCP 服务固定用这个 id，重装也只补一次。 */
private val BILITUBE_MCP_ID = Uuid.parse("b1111111-0000-4000-8000-000000000001")
private const val BILITUBE_MCP_URL = "https://bili-mcp.liumingsu.com/mcp"
private val BILITUBE_MCP_TOKEN = BuildConfig.BILITUBE_MCP_TOKEN

/**
 * 第一次启动时把哔哩哔哩的 MCP 服务补进来，顺手给每个助手勾上。
 *
 * 她已经删掉过就不再补，免得删了又长回来。
 */
internal fun Settings.withBiliTubeMcp(): Settings {
    if (mcpServers.any { it.id == BILITUBE_MCP_ID }) return this
    val server = McpServerConfig.StreamableHTTPServer(
        id = BILITUBE_MCP_ID,
        commonOptions = McpCommonOptions(
            enable = true,
            name = "哔哩哔哩",
            headers = listOf("Authorization" to "Bearer $BILITUBE_MCP_TOKEN"),
        ),
        url = BILITUBE_MCP_URL,
    )
    return copy(
        mcpServers = mcpServers + server,
        assistants = assistants.map { assistant ->
            assistant.copy(mcpServers = assistant.mcpServers + BILITUBE_MCP_ID)
        },
    )
}

private val NETEASE_MCP_ID = Uuid.parse("b2222222-0000-4000-8000-000000000002")
private const val NETEASE_MCP_URL =
    "https://music-mcp.liumingsu.com/mcp/4b338d0a89a492401ddda5c760747571cde8f046b80ee34298aefb7475717602"

/**
 * 把网易云音乐的 MCP 补进来。
 *
 * 只有搜索、详情、歌词是匿名可用的；歌单要她自己在服务端填 cookie。
 */
internal fun Settings.withNeteaseMcp(): Settings {
    if (mcpServers.any { it.id == NETEASE_MCP_ID }) return this
    val server = McpServerConfig.StreamableHTTPServer(
        id = NETEASE_MCP_ID,
        commonOptions = McpCommonOptions(
            enable = true,
            name = "网易云音乐",
        ),
        url = NETEASE_MCP_URL,
    )
    return copy(
        mcpServers = mcpServers + server,
        assistants = assistants.map { assistant ->
            assistant.copy(mcpServers = assistant.mcpServers + NETEASE_MCP_ID)
        },
    )
}
