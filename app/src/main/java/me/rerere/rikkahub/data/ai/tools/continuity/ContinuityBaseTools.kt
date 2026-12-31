@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package me.rerere.rikkahub.data.ai.tools.continuity

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.buildWhiffRecallTools
import me.rerere.rikkahub.data.continuity.retrieveFormatted
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import kotlin.uuid.Uuid

/**
 * Continuity 风格的基础工具箱（恰好 10 个工具）。
 *
 * 返回顺序与名称固定：
 * retrieve, rewind, bookmark, catch_whiff, read_file, web_search, web_fetch, read_news, run_python, render_widget
 *
 * 不包含动态头像工具（由其它工具组提供）。本文件只声明工具及其参数 schema，
 * 具体实现位于同目录 ContinuityBaseSupport.kt。
 *
 * 所有工具：
 * - execute 统一在 Dispatchers.IO 上运行（jsonTool 包裹；catch_whiff 也额外包裹）；
 * - 非取消异常一律转成可读的 UIMessagePart.Text，不向上抛出；
 * - CancellationException 原样抛出，保证取消语义；
 * - 不写死任何 API key，也不新增外部依赖。
 */
fun buildContinuityBaseTools(
    context: Context,
    assistant: Assistant,
    conversationId: Uuid? = null,
): List<Tool> {
    val appContext = context.applicationContext
    val character = CloudMemoryIdentity.memoryCharacterFor(assistant)
    val bookmarkCharacterId = assistant.id.toString()

    // 1. retrieve：必须走 data/continuity 中另一位 agent 提供的本机记忆检索。
    val retrieveTool = Tool(
        name = "retrieve",
        description = "从本机 Continuity 记忆库中检索关于当前角色的相关记忆（active 的 experience / deep / intimate 三层，不含私密条目、信件与自我笔记）。当用户提到过去、旧事、承诺、偏好、关系，或你需要回忆之前发生过什么时使用。只读，不会修改记忆；query 用贴近原文的关键词或短句，不要写整段长文。返回按相关度排序的记忆片段；没有匹配时会明确说明，不要凭空捏造记忆内容。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("query", buildJsonObject {
                        put("type", "string")
                        put("description", "必填。检索关键词或短句，例如「上次去海边」「咖啡偏好」「答应过的事」。尽量使用可能在记忆中出现的原文措辞。")
                    })
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put("description", "可选。最多返回多少条记忆，默认 8，范围 1-20（超过 20 按 20 处理）。")
                        put("minimum", 1)
                        put("maximum", 20)
                        put("default", 8)
                    })
                },
                required = listOf("query"),
            )
        },
        execute = jsonTool { args ->
            val params = args.argsObject()
            val query = params.textArg("query")?.trim().orEmpty()
            if (query.isEmpty()) throw IllegalArgumentException("缺少必填参数 query（检索关键词）。")
            val limit = (params.intArg("limit") ?: 8).coerceIn(1, 20)
            val result = retrieveFormatted(appContext, character, query, limit)
            result.ifBlank { "没有检索到与「$query」相关的记忆。" }
        },
    )

    // 2. rewind：读取当前会话的原文（只限当前 conversationId，不跨会话）。
    val rewindTool = Tool(
        name = "rewind",
        description = "回看当前会话的原文，用于核对用户原话、前面说过的细节或自己此前答应过什么。只读当前会话的用户与助手文本（不含系统提示、工具输出与附件），不会读取其它会话或其它用户的数据。不传 query 时返回最近 turns 轮原文（每轮含用户与助手消息，默认 6 轮，最多 20 轮）；传 query 时返回同时包含所有关键词的最近原文片段（最多 8 条）。返回带会话内消息序号和时间；过长的原文会被截断，此时可缩小 query 或 turns。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("query", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。要查找的关键词，多个词用空格分隔且需同时出现（不区分大小写）；留空则回看最近对话。")
                    })
                    put("turns", buildJsonObject {
                        put("type", "integer")
                        put("description", "可选。没有 query 时回看最近多少轮（每轮约含用户+助手各一条），默认 6，范围 1-20。")
                        put("minimum", 1)
                        put("maximum", 20)
                        put("default", 6)
                    })
                },
            )
        },
        execute = jsonTool { args ->
            val params = args.argsObject()
            rewindForTool(
                conversationId = conversationId,
                queryRaw = params.textArg("query"),
                turnsRaw = params.intArg("turns"),
            )
        },
    )

    // 3. bookmark：按角色隔离的本地书签 / 摘录。
    val bookmarkTool = Tool(
        name = "bookmark",
        description = "管理当前角色的本地书签与摘录（用于长期保存值得收藏的原话、结论或片段，是独立于记忆库的收藏夹）。action=save（默认）：保存一条书签，content 必填，可选 note（备注）、source（出处）、conversation_id、message_id；success 返回 #id。action=list：列出最近书签（可选 limit，默认 20，最大 50）。action=delete：按 id 删除（如 bm_1）。书签存储在本机应用私有 SharedPreferences（JSON），按当前助手/角色隔离；跨会话后仍可查看。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("action", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。save（默认）/ list / delete。")
                        put("enum", buildJsonArray {
                            add(JsonPrimitive("save"))
                            add(JsonPrimitive("list"))
                            add(JsonPrimitive("delete"))
                        })
                        put("default", "save")
                    })
                    put("content", buildJsonObject {
                        put("type", "string")
                        put("description", "action=save 时必填。要保存的原文、摘录或摘要内容。")
                    })
                    put("note", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。对这条书签的备注或收藏理由。")
                    })
                    put("source", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。出处标题、链接或书名等。")
                    })
                    put("conversation_id", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。来源会话的 id。")
                    })
                    put("message_id", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。来源消息的 id。")
                    })
                    put("id", buildJsonObject {
                        put("type", "string")
                        put("description", "action=delete 时必填。要删除的书签 id（如 bm_1）。")
                    })
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put("description", "可选。action=list 时最多列出多少条，默认 20，范围 1-50。")
                        put("minimum", 1)
                        put("maximum", 50)
                    })
                },
            )
        },
        execute = jsonTool { args ->
            bookmarkForTool(appContext, bookmarkCharacterId, args.argsObject())
        },
    )

    // 4. catch_whiff：非空会话复用 buildWhiffRecallTools；空会话给出同名降级工具，保证列表中只有一个。
    val reusedWhiff = if (conversationId != null) {
        buildWhiffRecallTools(appContext, conversationId).firstOrNull { it.name == "catch_whiff" }
    } else {
        null
    }
    val catchWhiffTool = if (reusedWhiff != null) {
        val base = reusedWhiff
        base.copy(
            execute = { args ->
                withContext(Dispatchers.IO) {
                    try {
                        base.execute(args)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        listOf(UIMessagePart.Text("读取自动回想记录失败：${e.message?.takeIf { it.isNotBlank() } ?: "未知错误"}"))
                    }
                }
            },
        )
    } else {
        Tool(
            name = "catch_whiff",
            description = "回看这个会话里最近几次系统自动附上的旧事（whiff）记录。刚开口前自己想起过什么、是不是旧事、有没有记错，可以用它对照；只读，不会重新搜索或写记忆。当前没有绑定会话，调用时只会返回空提示。",
            parameters = {
                InputSchema.Obj(properties = buildJsonObject { })
            },
            execute = { _ ->
                withContext(Dispatchers.IO) {
                    listOf(UIMessagePart.Text("当前没有绑定会话，暂时没有可回看的自动回想记录。"))
                }
            },
        )
    }

    // 5. read_file：工作区相对路径优先；没有 workspace 时可安全读取应用私有目录内的文本文件。
    val readFileTool = Tool(
        name = "read_file",
        description = "读取文本文件内容并带行号返回。path 可以是：当前工作区内的相对路径（如 notes/todo.md，需要助手已配置工作区，走工作区只读接口）；应用私有目录（files/、cache/、external files/ 及其子目录，例如聊天附件 upload/）内的相对路径；或者这些私有目录内的绝对路径 / file:// URI。相对路径先尝试工作区，找不到再尝试应用私有目录。path 也可用 ~ 表示应用 files 目录、用 \${filesDir} / \${cacheDir} 占位。只支持 UTF-8 文本，二进制文件、目录、超出允许根目录的路径（包括用 .. 或符号链接越界）都会被拒绝；单文件最多 64 KB。默认从第 1 行返回 200 行、整体约 12000 字符上限，超过会被截断；可用 start_line / end_line（从 1 开始，含端点）分段读取。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", buildJsonObject {
                        put("type", "string")
                        put("description", "必填。工作区相对路径，或应用私有目录内的绝对路径 / file:// URI。可先用已知的附件路径或工作区文件路径。")
                    })
                    put("start_line", buildJsonObject {
                        put("type", "integer")
                        put("description", "可选。起始行号（从 1 开始，含该行），默认 1。")
                        put("minimum", 1)
                    })
                    put("end_line", buildJsonObject {
                        put("type", "integer")
                        put("description", "可选。结束行号（含该行）；不传时默认读 200 行。")
                        put("minimum", 1)
                    })
                },
                required = listOf("path"),
            )
        },
        execute = jsonTool { args ->
            val params = args.argsObject()
            val path = params.textArg("path")?.trim().orEmpty()
            if (path.isEmpty()) throw IllegalArgumentException("缺少必填参数 path（文件路径）。")
            readFileForTool(
                context = appContext,
                assistant = assistant,
                pathRaw = path,
                startLineRaw = params.intArg("start_line"),
                endLineRaw = params.intArg("end_line"),
            )
        },
    )

    // 6. web_search：复用当前已配置的 SearchService（不写死 key）。
    val webSearchTool = Tool(
        name = "web_search",
        description = "使用当前应用已配置的搜索服务进行联网搜索（支持多提供商，无需也不接受 API key 参数）。适用于查询最新信息、核对事实或查找资料。query 必填，使用简洁关键词而不是整段长句，专有名词与错误信息保持原样；count 可选，默认 8，范围 1-20。返回搜索服务提供的综合摘要（如有）与逐条结果（标题、链接、发布时间、摘要片段）。搜索服务未配置或调用失败时会返回可读的错误说明，不会编造结果。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("query", buildJsonObject {
                        put("type", "string")
                        put("description", "必填。简洁的搜索关键词，避免整段长句；专有名词、产品名与报错原文尽量保留。")
                    })
                    put("count", buildJsonObject {
                        put("type", "integer")
                        put("description", "可选。希望返回的结果数量，默认 8，范围 1-20（超过按 20 处理）。")
                        put("minimum", 1)
                        put("maximum", 20)
                        put("default", 8)
                    })
                },
                required = listOf("query"),
            )
        },
        execute = jsonTool { args ->
            val params = args.argsObject()
            val query = params.textArg("query")?.trim().orEmpty()
            if (query.isEmpty()) throw IllegalArgumentException("缺少必填参数 query（搜索关键词）。")
            webSearchForTool(query, params.intArg("count"))
        },
    )

    // 7. web_fetch：优先持久化配置的抓取服务，失败时直接 HTTP + Jsoup。
    val webFetchTool = Tool(
        name = "web_fetch",
        description = "抓取指定网页并提取可读正文。url 必填，支持 http:// 或 https://（可省略协议，默认按 https 处理）。优先使用当前搜索服务已配置的网页抓取能力（保留其标题/发布时间等元数据）；未配置或失败时，用应用网络直接发起 HTTP GET，并把 HTML 转为纯文本。返回 URL、Content-Type、标题/描述/发布时间（有则返回）与正文；最多读取前 256 KB 字节、输出约 12000 字符。不会执行 JavaScript，也不处理登录、验证码、PDF 或图片等二进制资源（这些情况会返回说明）。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("url", buildJsonObject {
                        put("type", "string")
                        put("description", "必填。要抓取的网页地址，例如 https://example.com/article（支持省略协议）。")
                    })
                },
                required = listOf("url"),
            )
        },
        execute = jsonTool { args ->
            val params = args.argsObject()
            val url = params.textArg("url")?.trim().orEmpty()
            if (url.isEmpty()) throw IllegalArgumentException("缺少必填参数 url（网页地址）。")
            webFetchForTool(url)
        },
    )

    // 8. read_news：搜索新闻优先；失败时直连公开 RSS/Atom。
    val readNewsTool = Tool(
        name = "read_news",
        description = "读取最新新闻。默认先尝试用当前已配置的搜索服务检索新闻；搜索不可用、未配置或没有结果时，直接抓取并解析公开 RSS/Atom 源（BBC、The Guardian、Google News 中文、Hacker News、The Verge、ScienceDaily、ESPN 等，不写死 API key）。category 可选：top（默认，头条）/ world（国际）/ china（中国）/ tech（科技）/ business（财经）/ science（科学）/ sports（体育）/ culture（文化娱乐），也接受中文分类名；未识别的 category 会当作 topic 关键词。topic 可选：给定时优先按主题搜索，失败后从 RSS 中按关键词筛选，并覆盖 category 的常规列表。limit 可选，默认 8，范围 1-15。返回标题、来源、发布时间、原文链接与摘要；个别源超时或失败会注明，不会伪造新闻。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("category", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。新闻分类：top（默认）/ world / china / tech / business / science / sports / culture，或对应中文（头条/国际/中国/科技/财经/科学/体育/文化娱乐）。")
                    })
                    put("topic", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。新闻主题关键词，例如「人工智能」「美联储」「欧冠」。给定时优先按主题检索/筛选。")
                    })
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put("description", "可选。希望返回多少条新闻，默认 8，范围 1-15（超过按 15 处理）。")
                        put("minimum", 1)
                        put("maximum", 15)
                        put("default", 8)
                    })
                },
            )
        },
        execute = jsonTool { args ->
            val params = args.argsObject()
            readNewsForTool(
                categoryRaw = params.textArg("category"),
                topicRaw = params.textArg("topic"),
                limitRaw = params.intArg("limit"),
            )
        },
    )

    // 9. run_python：仅通过已配置工作区的命令执行通道运行，走原生工具审批。
    val runPythonTool = Tool(
        name = "run_python",
        description = "在当前助手绑定的工作区里运行一段 Python 3 代码：通过命令 python3 - 从标准输入把代码交给工作区环境执行，不依赖预先存在的脚本文件，也不使用手机本机 shell 或 root 权限。仅当助手已配置工作区且终端环境已就绪时可用，否则返回清晰的说明文本（工具仍可被看到和调用）。code 必填；可读取/写入工作区文件、导入环境内已安装的库。不要写交互式 input() 或无限循环。timeout_seconds 可选，默认 30，范围 1-120 秒；超时、非零退出码与输出截断都会在结果中注明。stdout/stderr 各最多约 8000 字符。执行前会向用户请求审批。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("code", buildJsonObject {
                        put("type", "string")
                        put("description", "必填。要运行的 Python 3 源码（通过 stdin 传给 python3 -）。避免交互式输入和无限循环。")
                    })
                    put("timeout_seconds", buildJsonObject {
                        put("type", "integer")
                        put("description", "可选。执行超时时间（秒），默认 30，范围 1-120（超过按 120 处理）。")
                        put("minimum", 1)
                        put("maximum", 120)
                        put("default", 30)
                    })
                },
                required = listOf("code"),
            )
        },
        needsApproval = { _ -> true },
        execute = jsonTool { args ->
            val params = args.argsObject()
            val code = params.textArg("code") ?: throw IllegalArgumentException("缺少必填参数 code（Python 代码）。")
            if (code.isBlank()) throw IllegalArgumentException("code 不能为空。")
            runPythonForTool(assistant, code, params.intArg("timeout_seconds"))
        },
    )

    // 10. render_widget：只返回现有聊天 UI 已支持的 Markdown / 代码块，不声称完整浏览器渲染。
    val renderWidgetTool = Tool(
        name = "render_widget",
        description = "在聊天中展示一个静态小组件/卡片，返回聊天 UI 可直接渲染的 Markdown 文本（UIMessagePart.Text）。kind=markdown（默认）：content 当作 Markdown 直接渲染，适合标题、列表、表格、提示框等；kind=mermaid：把 content 作为 Mermaid 源码放入 mermaid 代码块，由现有 UI 渲染为流程图/时序图等（不保证所有图表类型都受支持）；kind=html 或 svg：把 content 作为静态 HTML/SVG 代码块返回，现有聊天代码块提供 WebView 预览按钮——这不是通用浏览器组件，不执行 JavaScript，且只允许静态白名单标签，会拒绝脚本、style/iframe/表单等标签、on* 事件属性、src/href、javascript:、data:text/html、srcdoc、@import、url() 与 expression()；kind=code：返回普通代码块。title 是组件标题，content 必填。若只是展示数据，优先用 markdown 表格或 mermaid。HTML/SVG/Mermaid 源码上限 8000 字符，Markdown 上限 16000 字符，超限会返回错误提示。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("title", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。小组件标题（会作为三级标题显示在内容上方），默认「小组件」。")
                    })
                    put("content", buildJsonObject {
                        put("type", "string")
                        put("description", "必填。按 kind 传入 Markdown 文本、Mermaid 源码、静态 HTML 片段、SVG 源码或普通代码。")
                    })
                    put("kind", buildJsonObject {
                        put("type", "string")
                        put("description", "可选。markdown（默认，自动识别 html/svg/mermaid 源码）、mermaid、html、svg、code。")
                        put("enum", buildJsonArray {
                            add(JsonPrimitive("markdown"))
                            add(JsonPrimitive("mermaid"))
                            add(JsonPrimitive("html"))
                            add(JsonPrimitive("svg"))
                            add(JsonPrimitive("code"))
                        })
                    })
                },
                required = listOf("content"),
            )
        },
        execute = jsonTool { args ->
            val params = args.argsObject()
            val content = params.textArg("content") ?: throw IllegalArgumentException("缺少必填参数 content（组件内容）。")
            if (content.isBlank()) throw IllegalArgumentException("content 不能为空。")
            renderWidgetForTool(
                titleRaw = params.textArg("title"),
                contentRaw = content,
                kindRaw = params.textArg("kind"),
            )
        },
    )

    return listOf(
        retrieveTool,
        rewindTool,
        bookmarkTool,
        catchWhiffTool,
        readFileTool,
        webSearchTool,
        webFetchTool,
        readNewsTool,
        runPythonTool,
        renderWidgetTool,
    )
}

/**
 * 统一把「产生一段结果文本」的实现包装成 Tool.execute：
 * - 在 Dispatchers.IO 上执行；
 * - 成功时返回单条 UIMessagePart.Text；
 * - 普通异常转成可读文本（不回抛），CancellationException 继续向上抛。
 */
private fun jsonTool(
    executeText: suspend (JsonElement) -> String,
): suspend (JsonElement) -> List<UIMessagePart> = { args ->
    withContext(Dispatchers.IO) {
        try {
            listOf(UIMessagePart.Text(executeText(args)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = e.message?.trim().orEmpty()
            listOf(UIMessagePart.Text(if (message.isNotEmpty()) message else "工具执行失败：${e.javaClass.simpleName}"))
        }
    }
}
