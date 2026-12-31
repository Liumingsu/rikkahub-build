package me.rerere.rikkahub.data.ai.tools.groups

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * 工具按业务域分组、按需拉取。
 *
 * 默认只把 [TOOL_GROUPS_LIST_NAME] 和 [TOOL_GROUP_DETAIL_NAME] 两个元工具交给模型；
 * 模型拉取某组详情后，下一轮只追加该组原有工具，不修改任何已有工具的说明、schema 或执行逻辑。
 */
internal const val TOOL_GROUPS_LIST_NAME = "elowen_tool_groups"
internal const val TOOL_GROUP_DETAIL_NAME = "elowen_tool_group_detail"
private const val TOOL_GROUPS_SOURCE = "assistant_tool_groups_v1"
private const val CONTINUITY_GROUP_ID = "continuity"

private val META_TOOL_NAMES = setOf(TOOL_GROUPS_LIST_NAME, TOOL_GROUP_DETAIL_NAME)

internal data class ToolGroup(
    val id: String,
    val name: String,
    val scenario: String,
    val boundary: String,
    val tools: List<Tool>,
)

internal data class ToolGroupCatalog(
    val groups: List<ToolGroup>,
) {
    private val groupById = groups.associateBy { it.id }

    val totalTools: Int get() = groups.sumOf { it.tools.size }

    fun group(id: String): ToolGroup? = groupById[id]
}

private data class GroupSpec(
    val id: String,
    val name: String,
    val scenario: String,
    val boundary: String,
)

private val GROUP_SPECS = listOf(
    GroupSpec(
        id = "memory_archive",
        name = "记忆与往昔",
        scenario = "回忆、检索和整理云端/本地记忆、往昔回顾、旧对话与梦境",
        boundary = "记忆读写、往昔与对话检索、梦境记录；不包含当前会话的普通回复",
    ),
    GroupSpec(
        id = "continuity",
        name = "Continuity 记忆与基础工具",
        scenario = "主动检索、写入、修改和归档本机记忆，写信与读信、写给自己笔记并回看，书签、旧事回想、阅读文件、联网查询、读新闻、运行 Python 与渲染小组件",
        boundary = "Continuity 三词记忆与信件/自我笔记、基础工具箱；不自动注入任何记忆，不包含动态头像或外部 MCP 工具",
    ),
    GroupSpec(
        id = "web_skills",
        name = "联网与技能",
        scenario = "搜索和抓取网页资料、使用已启用技能、执行 JavaScript 计算",
        boundary = "联网查询、网页读取、技能调用与脚本计算；不包含本地文件写入或设备操作",
    ),
    GroupSpec(
        id = "workspace",
        name = "工作区与文件",
        scenario = "读取、修改、运行工作区里的文件和命令，管理长时间运行的命令输出",
        boundary = "工作区文件、shell 与输出通道；受工作区配置和原审批规则约束",
    ),
    GroupSpec(
        id = "device",
        name = "设备与交互",
        scenario = "操作手机、询问用户、处理通知/剪贴板、发起或结束语音通话",
        boundary = "设备操作、交互询问、通知与通话；涉及敏感读取或写入时保留原审批",
    ),
    GroupSpec(
        id = "time_schedule",
        name = "时间、日程与提醒",
        scenario = "查看时间、安排日历与待办、创建未来指令和对话跟进",
        boundary = "时间信息、日历、待办、未来提醒与跟进；不包含随机主动醒来的调度",
    ),
    GroupSpec(
        id = "sentinel",
        name = "守护与巡查",
        scenario = "创建、修改、查看和运行哨兵巡查、感知与回返",
        boundary = "哨兵配置、状态、巡查与感知；主动消息的启停和发送约束仍由系统控制",
    ),
    GroupSpec(
        id = "reading",
        name = "阅读与书",
        scenario = "查看书架、阅读章节、批注、回复书评与书内图片回执",
        boundary = "书架、书内阅读与批注；不涉及浏览外部网页",
    ),
    GroupSpec(
        id = "media",
        name = "声音、图像与媒体",
        scenario = "生成图片/视频、制作媒体作品、图表展示、相册、语音播报与贴纸",
        boundary = "媒体生成、展示、相册与语音表达；不代替系统通话或通知",
    ),
    GroupSpec(
        id = "home",
        name = "家园与生活",
        scenario = "照料花园、家园与宠物，读取健康数据",
        boundary = "种植、浇水、收获、宠物照料和健康数据读取；不涉及现实交易",
    ),
    GroupSpec(
        id = "companionship",
        name = "陪伴与日常",
        scenario = "发布动态、钓鱼与漂流瓶、塔罗/星象、任意门、书信、私密房间与内心记录",
        boundary = "日常陪伴玩法、私密空间与自留想法；写入或隐私操作保留原审批",
    ),
    GroupSpec(
        id = "board_games",
        name = "对弈与棋局",
        scenario = "围棋、五子棋、井字棋等棋局对弈",
        boundary = "棋局创建、看盘、落子与过手；只维护游戏状态",
    ),
    GroupSpec(
        id = "puzzles",
        name = "谜题与文字游戏",
        scenario = "成语、猜谜、二十点等文字游戏",
        boundary = "出题、提示、作答与看板；只维护游戏状态",
    ),
    GroupSpec(
        id = "music",
        name = "音乐",
        scenario = "搜索和播放音乐、查看歌曲/歌单/歌词、记录音乐品味与一起听",
        boundary = "音乐播放控制、搜索与音乐记录；不代替媒体文件读写",
    ),
    GroupSpec(
        id = "extensions",
        name = "外部扩展与插件",
        scenario = "MCP 工具、插件工具以及其他未单独归类的工具",
        boundary = "外部 MCP/插件能力和未归类工具；各自保留原有权限、审批与远端限制",
    ),
)

private val GROUP_IDS = GROUP_SPECS.mapTo(mutableSetOf()) { it.id }

/** 纯名称分类；未知的新工具兜底进入外部扩展组，保证工具不会因未分类而消失。 */
internal fun toolGroupIdFor(toolName: String): String {
    val name = toolName.trim()
    return when {
        name.startsWith("mcp__") || name.startsWith("plugin_") -> "extensions"
        name in CONTINUITY_TOOL_NAMES -> "continuity"
        name.startsWith("memory_") || name.startsWith("dream_") || name == "local_memory" ||
            name == "reunion_search" || name in MEMORY_EXTRA_TOOLS -> "memory_archive"
        name in WEB_TOOL_NAMES -> "web_skills"
        name.startsWith("workspace_") -> "workspace"
        name in DEVICE_TOOL_NAMES -> "device"
        name in TIME_TOOL_NAMES || name.startsWith("calendar_") || name.startsWith("todo_") ||
            name.startsWith("future_instruction_") || name.startsWith("follow_up_") -> "time_schedule"
        name.startsWith("sentinel_") -> "sentinel"
        name.startsWith("book_") || name == "image_receipt" -> "reading"
        name in MEDIA_TOOL_NAMES -> "media"
        name.startsWith("garden_") || name.startsWith("homestead_") || name.startsWith("pet_") ||
            name == "get_health_data" -> "home"
        name in COMPANIONSHIP_NAMES || name.startsWith("private_room_") || name.startsWith("fish_") -> "companionship"
        name.startsWith("go_") || name.startsWith("gomoku_") || name.startsWith("tictactoe_") -> "board_games"
        name.startsWith("chengyu_") || name.startsWith("soup_") || name.startsWith("ershidian_") -> "puzzles"
        name.startsWith("music_") -> "music"
        else -> "extensions"
    }
}

private val CONTINUITY_TOOL_NAMES = setOf(
    "write_memory", "update_memory", "write_letter", "read_letters",
    "write_self_note", "read_self_notes", "retrieve", "rewind", "bookmark",
    "catch_whiff", "read_file", "web_search", "web_fetch", "read_news",
    "run_python", "render_widget",
)

private val MEMORY_EXTRA_TOOLS = setOf("archive_search", "recent_chats", "conversation_search", "catch_whiff")
private val WEB_TOOL_NAMES = setOf("search_web", "scrape_web", "use_skill", "eval_javascript")
private val DEVICE_TOOL_NAMES = setOf(
    "ask_user", "phone_use", "remote_phone", "clipboard_tool", "app_lock",
    "get_screen_time", "get_notifications", "notify_user", "call_me", "end_voice_call",
)
private val TIME_TOOL_NAMES = setOf("get_time_info", "time_now")
private val MEDIA_TOOL_NAMES = setOf(
    "generate_image", "generate_video", "set_reference_image", "media_task", "chart_display",
    "gallery_recent", "ears", "ears_recent", "text_to_speech", "send_voice_message", "send_sticker",
)
private val COMPANIONSHIP_NAMES = setOf(
    "moment", "moment_post", "drift_bottle", "tarot_today", "astro_today", "anydoor_list",
    "human_thought", "letter",
)

internal fun buildToolGroupCatalog(tools: List<Tool>): ToolGroupCatalog {
    val buckets = LinkedHashMap<String, MutableList<Tool>>()
    tools.asSequence()
        .filter { it.name !in META_TOOL_NAMES }
        .distinctBy { it.name }
        .forEach { tool ->
            val groupId = toolGroupIdFor(tool.name)
            buckets.getOrPut(groupId) { mutableListOf() }.add(tool)
        }
    val groups = GROUP_SPECS.mapNotNull { spec ->
        if (spec.id !in GROUP_IDS) return@mapNotNull null
        val groupTools = buckets[spec.id]
            ?.sortedWith(compareBy<Tool>({ it.name.lowercase() }, { it.name }))
            .orEmpty()
        if (groupTools.isEmpty()) {
            null
        } else {
            ToolGroup(
                id = spec.id,
                name = spec.name,
                scenario = spec.scenario,
                boundary = spec.boundary,
                tools = groupTools,
            )
        }
    }
    return ToolGroupCatalog(groups)
}

/**
 * 决定这一步实际声明给模型的工具：
 * 未拉取任何组时只有两个元工具；当前助手消息中已经执行成功的详情请求会把对应组加入。
 * 只扫描当前这条助手消息，因此新的一轮或压缩后的新回复会自动回到只提供组清单的状态。
 */
internal fun resolveExposedTools(
    catalog: ToolGroupCatalog,
    currentAssistantMessage: UIMessage?,
    toolSystemPrompt: (Tool) -> String,
): List<Tool> {
    if (catalog.groups.isEmpty()) return emptyList()
    val activeGroupIds = activeGroupIds(catalog, currentAssistantMessage)
    val activeTools = ArrayList<Tool>()
    catalog.groups.forEach { group ->
        if (group.id in activeGroupIds) activeTools += group.tools
    }
    // Continuity 的十件套（retrieve/write_memory/catch_whiff 等）必须每轮直接可见、可直接调用，
    // 不能被工具分组挡在 elowen_tool_group_detail 后面；其余领域仍按需拉取。
    val continuityTools = catalog.group(CONTINUITY_GROUP_ID)?.tools.orEmpty()
    return (buildMetaTools(catalog, toolSystemPrompt) + continuityTools + activeTools)
        .distinctBy { it.name }
}

private fun activeGroupIds(catalog: ToolGroupCatalog, message: UIMessage?): Set<String> {
    if (message == null) return emptySet()
    val result = LinkedHashSet<String>()
    message.parts.filterIsInstance<UIMessagePart.Tool>()
        .filter { it.toolName == TOOL_GROUP_DETAIL_NAME && it.isExecuted }
        .forEach { part ->
            val groupId = runCatching {
                val obj = Json.parseToJsonElement(part.input.ifBlank { "{}" }) as? JsonObject
                (obj?.get("group_id") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            }.getOrNull()
            if (!groupId.isNullOrEmpty() && catalog.group(groupId) != null) {
                result += groupId
            }
        }
    return result
}

internal fun buildMetaTools(
    catalog: ToolGroupCatalog,
    toolSystemPrompt: (Tool) -> String,
): List<Tool> = listOf(
    Tool(
        name = TOOL_GROUPS_LIST_NAME,
        description = "列出当前可用的工具组（组 ID、业务场景、能力边界和工具数量）。" +
            "默认只直接提供两个工具组元工具；选好业务域后，用 $TOOL_GROUP_DETAIL_NAME(group_id) 拉取需要的组。",
        systemPrompt = { _, _ -> groupDirectoryPrompt(catalog) },
        parameters = {
            InputSchema.Obj(properties = JsonObject(emptyMap()), required = emptyList())
        },
        execute = {
            listOf(UIMessagePart.Text(groupListJson(catalog).toString()))
        },
    ),
    buildGroupDetailTool(catalog, toolSystemPrompt),
)

private fun buildGroupDetailTool(
    catalog: ToolGroupCatalog,
    toolSystemPrompt: (Tool) -> String,
): Tool = Tool(
    name = TOOL_GROUP_DETAIL_NAME,
    description = "拉取指定工具组的完整工具细节：原样返回该组全部工具的名称、说明、参数 schema 和专属规则。" +
        "默认不直接展示组内工具；调用成功后，该组工具会在下一步成为正常工具，直接调用即可。" +
        "需要其他组时再拉取即可，不必返回组清单。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                putJsonObject("group_id") {
                    put("type", "string")
                    put("description", "工具组 ID，来自工具组清单，例如 memory_archive。")
                }
            },
            required = listOf("group_id"),
        )
    },
    execute = { input ->
        listOf(UIMessagePart.Text(groupDetailJson(catalog, input, toolSystemPrompt).toString()))
    },
)

private fun groupDirectoryPrompt(catalog: ToolGroupCatalog): String = buildString {
    append("【工具分组（按需加载）】当前可用工具按业务域分组；默认只直接提供两个工具组元工具，不一次展示全部工具。")
    append("先根据下方组清单判断需要哪个业务域，再调用 ")
    append(TOOL_GROUP_DETAIL_NAME).append("(group_id=…) 拉取该组详情。")
    append("拉取成功后，该组工具会在下一步自动作为正常工具提供，直接调用即可；")
    append("需要其他组时再拉取即可，不必返回组清单，也不要用元工具代理执行组内工具。")
    append("组内工具原有说明、参数、审批、等待、用户交互与输出行为保持不变。\n组清单：")
    catalog.groups.forEach { group ->
        append("\n- ").append(group.id).append("「").append(group.name).append("」：")
            .append(group.scenario).append("；边界：").append(group.boundary)
            .append("（").append(group.tools.size).append("个工具）")
    }
}

private fun groupListJson(catalog: ToolGroupCatalog): JsonObject = buildJsonObject {
    put("ok", true)
    put("source", TOOL_GROUPS_SOURCE)
    put("total_groups", catalog.groups.size)
    put("total_tools", catalog.totalTools)
    putJsonArray("groups") {
        catalog.groups.forEach { group ->
            add(buildJsonObject {
                put("id", group.id)
                put("name", group.name)
                put("scenario", group.scenario)
                put("boundary", group.boundary)
                put("tool_count", group.tools.size)
            })
        }
    }
    put(
        "usage",
        "选好业务域后调用 $TOOL_GROUP_DETAIL_NAME(group_id=…)。拉取成功后的下一步，该组工具会作为正常工具出现，直接调用即可。",
    )
}

private fun groupDetailJson(
    catalog: ToolGroupCatalog,
    input: JsonElement,
    toolSystemPrompt: (Tool) -> String,
): JsonObject {
    val obj = input as? JsonObject
    val groupId = (obj?.get("group_id") as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?.trim()
        .orEmpty()
    if (groupId.isEmpty()) {
        return errorJson(
            code = "tool_group_id_required",
            message = "缺少 group_id；请填写工具组清单里的组 ID。",
            catalog = catalog,
        )
    }
    val group = catalog.group(groupId) ?: return errorJson(
        code = "tool_group_not_found",
        message = "没有名为「$groupId」的工具组；请使用工具组清单里的组 ID。",
        catalog = catalog,
    )
    return buildJsonObject {
        put("ok", true)
        put("source", TOOL_GROUPS_SOURCE)
        put("group_id", group.id)
        put("group_name", group.name)
        put("scenario", group.scenario)
        put("boundary", group.boundary)
        put("tool_count", group.tools.size)
        putJsonArray("tools") {
            group.tools.forEach { tool ->
                add(buildJsonObject {
                    put("name", tool.name)
                    put("description", tool.description)
                    val schemaResult = runCatching { tool.parameters() }
                    val schema = runCatching {
                        Json.encodeToJsonElement(
                            InputSchema.serializer(),
                            schemaResult.getOrNull() ?: InputSchema.Obj(JsonObject(emptyMap())),
                        )
                    }.getOrNull()
                    if (schema == null) {
                        put("parameters", JsonNull)
                        put("schema_unavailable", true)
                    } else {
                        put("parameters", schema)
                    }
                    val prompt = runCatching { toolSystemPrompt(tool) }.getOrNull()?.trim().orEmpty()
                    if (prompt.isNotEmpty()) {
                        put("system_prompt", prompt)
                    }
                })
            }
        }
        put(
            "notice",
            "以上是该组全部工具的原始说明、参数与专属规则。下一步这些工具会作为正常工具直接提供，按原方式调用即可；需要别的组时再调用 $TOOL_GROUP_DETAIL_NAME。",
        )
    }
}

private fun errorJson(code: String, message: String, catalog: ToolGroupCatalog): JsonObject =
    buildJsonObject {
        put("ok", false)
        put("code", code)
        put("message", message)
        put("available_groups", JsonArray(catalog.groups.map { JsonPrimitive(it.id) }))
    }

private fun JsonArray(elements: List<JsonElement>): kotlinx.serialization.json.JsonArray =
    kotlinx.serialization.json.JsonArray(elements)
