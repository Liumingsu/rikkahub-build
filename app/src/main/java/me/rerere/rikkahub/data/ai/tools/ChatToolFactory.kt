package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import android.util.Log
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.tools.continuity.buildContinuityBaseTools
import me.rerere.rikkahub.data.ai.tools.continuity.buildContinuityMemoryTools
import me.rerere.rikkahub.data.ai.tools.groups.TOOL_GROUP_DETAIL_NAME
import me.rerere.rikkahub.data.ai.tools.groups.TOOL_GROUPS_LIST_NAME
import me.rerere.rikkahub.data.ai.tools.local.LocalTools
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.continuity.ContinuityMemoryLegacy
import me.rerere.rikkahub.data.continuity.ContinuityMemorySync
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.schedule.AgreementToolPolicy
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.workspace.WorkspaceShellTaskGateway
import me.rerere.workspace.WorkspaceShellStatus
import java.io.File
import kotlin.uuid.Uuid

private const val TAG = "ChatToolFactory"
private const val MAX_TOOL_OUTPUT_CHARS = 32 * 1024
private const val TOOL_OUTPUT_PREVIEW_CHARS = 4 * 1024

// 搜索结果的体积由用户设置的结果数决定，且结果列表 UI 与引用跳转都依赖完整的 JSON 结构，不参与截断
// #068 discover/call 元入口承载结构化索引与工具结果，截断成文件指针会破坏 JSON 或两层截断
private val TOOLS_WITHOUT_OUTPUT_TRUNCATION = setOf(
    "search_web",
    TOOL_GROUPS_LIST_NAME,
    TOOL_GROUP_DETAIL_NAME,
)

internal fun shouldUseExternalWebSearch(assistant: Assistant, model: Model): Boolean {
    return assistant.enableWebSearch && BuiltInTools.Search !in model.tools
}

class InvalidMcpServerNamesException(val names: List<String>) :
    IllegalStateException("Invalid MCP server names: ${names.joinToString(", ")}")

/** 一次请求装配出的完整工具，以及是否允许套工具分组（约定白名单轮保持原样直给）。 */
class AssembledTools(
    val tools: List<Tool>,
    val groupToolsEnabled: Boolean = true,
)

/** Creates the complete tool set for one generation run, including approval resumption. */
class ChatToolFactory(
    private val context: Context,
    private val conversationRepository: ConversationRepository,
    private val localTools: LocalTools,
    private val mcpManager: McpManager,
    private val skillManager: SkillManager,
    private val workspaceRepository: WorkspaceRepository,
    private val backgroundShellGateway: WorkspaceShellTaskGateway,
) {
    suspend fun createTools(
        settings: Settings,
        assistant: Assistant,
        model: Model,
        conversationId: Uuid,
        workspaceCwd: String? = null,
    ): AssembledTools {
        // ELO-002：记忆 scope 严格来自当前会话绑定的助手 UUID；只有旧共享池唯一继承者映射到 liuxingzhou。
        val character = CloudMemoryIdentity.memoryCharacterFor(assistant)
        // 本地 Continuity 工具箱不再依赖云端开关：所有助手始终可读写本机主记忆库。
        val continuityMemoryEnabled = true
        if (continuityMemoryEnabled) {
            runCatching {
                ContinuityMemoryLegacy.ensureMigrated(
                    context = context,
                    character = character,
                    legacyAssistantId = assistant.id.toString(),
                )
            }.onFailure { Log.w(TAG, "legacy memory migration failed", it) }
            ContinuityMemorySync.trigger(context, character)
        }
        val workspaceTools =
            createWorkspaceToolsIfReady(assistant.workspaceId?.toString(), workspaceCwd, conversationId)
        val tools = buildList {
            if (continuityMemoryEnabled) {
                addAll(buildContinuityMemoryTools(context, character, conversationId.toString()))
                addAll(buildContinuityBaseTools(context, assistant, conversationId))
            } else if (assistant.enableWhiff) {
                addAll(buildWhiffRecallTools(context, conversationId))
            }
            if (shouldUseExternalWebSearch(assistant, model)) {
                addAll(createSearchTools(settings))
            }
            // 来电工具需要绑定当前助手与会话（#128）：call_me 的来电人名称与 end_voice_call 的归属都以此为准
            addAll(localTools.getTools(assistant.localTools, assistant, conversationId))
            if (assistant.enableRecentChatsReference) {
                addAll(createConversationTools(conversationRepository, assistant.id, context))
            }
            addAll(workspaceTools)
            if (assistant.enabledSkills.isNotEmpty()) {
                addAll(
                    createSkillTools(
                        enabledSkills = assistant.enabledSkills,
                        allSkills = skillManager.listSkills(),
                    )
                )
            }

            val mcpTools = mcpManager.getAllAvailableTools(assistant)
            val invalidNames = mcpTools
                .map { it.second }
                .distinct()
                .filter { name -> name.isEmpty() || !name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
            if (invalidNames.isNotEmpty()) {
                throw InvalidMcpServerNamesException(invalidNames)
            }
            mcpTools.forEach { (serverId, serverName, tool) ->
                add(
                    Tool(
                        name = "mcp__${serverName}__${tool.name}",
                        description = tool.description ?: "",
                        parameters = { tool.inputSchema },
                        needsApproval = { tool.needsApproval },
                        execute = { mcpManager.callTool(serverId, tool.name, it.jsonObject) },
                    )
                )
            }
        }
        // 过长的输出存成文件让模型用 shell 按需读取；没有 shell 时模型读不到文件，只能原样返回。
        // 文件放在本机, 只有本地 Rootfs 挂载了 /tool_outputs, 远程工作区同样读不到
        val canReadToolOutputs = workspaceTools.isNotEmpty() &&
            assistant.workspaceId?.let { workspaceRepository.getById(it.toString()) }?.capabilities()?.rootfs == true
        // 工具定义属于请求前缀：按名称固定排序，避免 MCP 或本地工具返回顺序变化导致整段缓存失效
        val orderedTools = tools.sortedBy { it.name }
        // 约定触发的工具白名单（#074）：本轮如果携带约定 Notice 的隐藏标记，只把白名单里的工具装配进请求；
        // 没有标记（普通对话/一次性指令）时完全保持原列表。只按名字过滤，写操作原有的 needsApproval 不受影响。
        val agreementPolicy = runCatching {
            AgreementToolPolicy.resolve(conversationRepository.getConversationById(conversationId))
        }.onFailure {
            Log.w(TAG, "agreement tool policy resolve failed: ${it.message}")
        }.getOrNull()
        if (agreementPolicy != null) {
            Log.i(TAG, "agreement tool policy active: ${agreementPolicy.allowedTools.size} allowed")
        }
        val permittedTools = AgreementToolPolicy.filterTools(agreementPolicy, orderedTools)
        val effectiveTools = if (canReadToolOutputs) permittedTools.map(::withOutputTruncation) else permittedTools
        // 工具按业务域分组在请求组装时按需进行；约定白名单轮保持原样直给，避免改变白名单语义。
        return AssembledTools(
            tools = effectiveTools,
            groupToolsEnabled = agreementPolicy == null,
        )
    }

    private fun withOutputTruncation(tool: Tool): Tool {
        if (tool.name in TOOLS_WITHOUT_OUTPUT_TRUNCATION) return tool
        val execute = tool.execute
        return tool.copy(execute = { truncateOutput(execute(it)) })
    }

    private fun truncateOutput(output: List<UIMessagePart>): List<UIMessagePart> {
        val textParts = output.filterIsInstance<UIMessagePart.Text>()
        val totalChars = textParts.sumOf { it.text.length }
        if (totalChars <= MAX_TOOL_OUTPUT_CHARS) return output

        val fileName = "${Uuid.random()}.txt"
        Log.i(TAG, "truncateOutput: saving $totalChars chars to $fileName")
        val fullText = textParts.joinToString("\n") { it.text }
        val outputDir = File(context.filesDir, FileFolders.TOOL_OUTPUTS).apply { mkdirs() }
        File(outputDir, fileName).writeText(fullText)

        return listOf(
            UIMessagePart.Text(
                buildString {
                    appendLine("[Tool output truncated: $totalChars characters total]")
                    appendLine("Full output saved to: /tool_outputs/$fileName")
                    appendLine("Use shell to read: `cat /tool_outputs/$fileName`")
                    appendLine("Use shell to search: `grep \"pattern\" /tool_outputs/$fileName`")
                    appendLine()
                    append(fullText.take(TOOL_OUTPUT_PREVIEW_CHARS))
                }
            )
        ) + output.filter { it !is UIMessagePart.Text }
    }

    private suspend fun createWorkspaceToolsIfReady(
        workspaceId: String?,
        cwd: String?,
        conversationId: Uuid,
    ): List<Tool> {
        if (workspaceId.isNullOrBlank()) return emptyList()
        val workspace = workspaceRepository.getById(workspaceId) ?: return emptyList()
        if (workspace.shellStatus != WorkspaceShellStatus.READY.name) {
            Log.d(
                TAG,
                "createWorkspaceToolsIfReady: skip workspace tools, workspace=$workspaceId, status=${workspace.shellStatus}"
            )
            return emptyList()
        }
        return createWorkspaceTools(workspaceId, workspaceRepository, cwd, conversationId, backgroundShellGateway)
    }
}
