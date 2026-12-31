# 消息生成链路文档

本文档描述从用户发送消息到 AI 回复完成的完整数据流，涉及的核心类与处理阶段。

## 核心类概览

| 类                          | 职责                          |
|----------------------------|-----------------------------|
| `ChatService`              | 入口与编排层，管理所有会话，对外暴露操作接口      |
| `ConversationSession`      | 单个会话的状态容器（引用计数、生成 Job、处理状态） |
| `GenerationHandler`        | 核心生成逻辑，驱动 Step 循环与工具调用      |
| `InputMessageTransformer`  | 发送给 API 前对消息列表的变换管道         |
| `OutputMessageTransformer` | 接收到流式 chunk 后对消息列表的变换管道     |

---

## 完整生成链路

```
用户发送消息
    │
    ▼
ChatService.sendMessage()
    ├── 取消上一个 Job（cancel + join）
    ├── finishInterruptedPendingTools()  // 补全上次被打断的 Tool 输出
    ├── preprocessUserInputParts()       // 对用户文本执行助手 regex 替换
    ├── 将 UIMessage(USER) 追加到 Conversation.messageNodes
    └── handleMessageComplete()
            │
            ▼
        GenerationHandler.generateText()   ← Flow<GenerationChunk>
            │  (最多 maxSteps=256 轮循环)
            │
            ├─ [若无待处理 Tool] generateInternal()
            │       ├── 构建 internalMessages
            │       │       ├── System message（系统提示 + 记忆 + tool.systemPrompt）
            │       │       ├── limitContext() 按 contextMessageLimit 阶梯式裁剪历史
            │       │       └── InputTransformers 管道
            │       ├── 构建 TextGenerationParams
            │       └── 调用 Provider
            │               ├── stream=true → providerImpl.streamText() 逐 chunk emit
            │               └── stream=false → providerImpl.generateText() 一次返回
            │
            ├─ 每次收到 chunk → OutputTransformers.transforms() (实时)
            │                  → OutputTransformers.visualTransforms() → emit GenerationChunk
            │
            ├─ 生成完毕 → OutputTransformers.visualTransforms()
            │           → OutputTransformers.onGenerationFinish()
            │           → 设置 message.finishedAt
            │
            ├─ 检查最新消息中是否有未执行 Tool
            │       ├── 无 Tool → break（生成结束）
            │       ├── 有 Tool 且需要审批 → 设为 ToolApprovalState.Pending
            │       │                        → emit → break（等待用户审批）
            │       └── 有 Tool 且已审批 → 执行工具（见下）
            │
            ├─ 工具执行
            │       ├── Denied  → 输出 {"error": "denied by user"}
            │       ├── Answered → 直接使用用户提供的答案
            │       └── Auto / Approved → toolDef.execute(args)
            │               ├── 若输出超 32KB 且有 shell 权限 → 截断并写入文件
            │               └── CancellationException 必须向上传播（不能吞掉）
            │
            └─ 将执行结果写回 messages → emit → 继续下一 Step
                    (Tool 结果内联在 ASSISTANT 消息的 parts 中，不创建 TOOL 角色消息)

    ▼
onCompletion（Flow 结束或取消）
    ├── cancelLiveUpdateNotification()
    ├── 对所有消息 finishReasoning()（兜底）
    └── 若 App 不在前台 → sendGenerationDoneNotification()

    ▼
onSuccess
    ├── saveConversation()
    ├── generateTitle()    （异步，使用 titleModel）
    └── generateSuggestion()（异步，使用 suggestionModel）
```

---

## 阶段一：用户消息预处理

**入口**：`ChatService.preprocessUserInputParts()`

对用户输入的 `UIMessagePart.Text` 执行 `Assistant.replaceRegexes(scope=USER)`，即助手配置中 `AffectScope.USER`
的正则替换规则，用于规范化或脱敏输入文本。非文本 Part（图片、文档等）不参与处理。

---

## 阶段二：InputMessage 变换管道

**时机**：`generateInternal()` 构建 `internalMessages` 后，发送给 API 前调用。

变换器按顺序执行（`fold`），每个变换器接收上一个的输出：

| 顺序 | 变换器                            | 说明                                       |
|----|--------------------------------|------------------------------------------|
| 1  | `TimeReminderTransformer`      | 在系统消息中注入当前时间/日期                          |
| 2  | `PromptInjectionTransformer`   | 注入 ModeInjection 和 Lorebook 触发的提示词       |
| 3  | `PlaceholderTransformer`       | 替换消息中的 `{{placeholder}}` 占位符             |
| 4  | `DocumentAsPromptTransformer`  | 将文档附件转换为文本内容注入消息                         |
| 5  | `OcrTransformer`               | 对图片 Part 执行 OCR，将识别结果附加为文本               |
| 6  | `TemplateTransformer`          | 用 Pebble 模板引擎渲染消息（可访问 time/date/role 变量） |
| 7  | `WorkspaceReminderTransformer` | 若对话关联 Workspace，注入工作区路径提示                |

`PromptInjectionTransformer` 支持四种注入位置：

- `BEFORE_SYSTEM_PROMPT` / `AFTER_SYSTEM_PROMPT` — 插入到系统消息前后
- `TOP_OF_CHAT` — 插入到第一条用户消息前
- `BOTTOM_OF_CHAT` — 插入到最后一条消息前
- `AT_DEPTH` — 从最新消息往前数第 N 条处插入

---

## 阶段三：OutputMessage 变换管道

分三个时机调用：

| 时机                  | 方法                     | 说明                             |
|---------------------|------------------------|--------------------------------|
| 流式 chunk 到达时（实时）    | `transforms()`         | 真实变换，用于内部消息存储                  |
| 流式 chunk 到达时（UI 展示） | `visualTransforms()`   | 视觉变换，不影响实际存储（如流式 think tag 转换） |
| 生成完全结束后             | `onGenerationFinish()` | 最终后处理，如 base64 图片落盘            |

当前 Output 变换器：

| 变换器                                 | transforms            | visualTransform               | onGenerationFinish |
|-------------------------------------|-----------------------|-------------------------------|--------------------|
| `ThinkTagTransformer`               | —                     | ✓（`<think>` → Reasoning Part） | ✓（最终提取）            |
| `Base64ImageToLocalFileTransformer` | —                     | —                             | ✓（base64 → 本地文件）   |
| `RegexOutputTransformer`            | ✓（助手 regex OUTPUT 替换） | —                             | —                  |

---

## 阶段四：工具系统

### 工具注册顺序

`handleMessageComplete()` 中按如下顺序构建工具列表：

1. **Search Tools**（`createSearchTools`）— 当 `settings.enableWebSearch = true` 时
2. **Local Tools**（`localTools.getTools(assistant.localTools)`）— 按助手配置启用：
  - `JavascriptEngine`：执行 JS 代码片段
  - `TimeInfo`：获取当前时间
  - `Clipboard`：读写剪贴板
  - `Tts`：文字转语音
  - `AskUser`：向用户提问（需审批）
  - `ScreenTime`：获取屏幕使用时间
3. **Conversation Tools**（`createConversationTools`）— `enableRecentChatsReference = true` 时，查询历史对话
4. **Workspace Tools**（`createWorkspaceToolsIfReady`）— Workspace Shell 就绪时注入，含 `workspace_shell`
5. **Skill Tools**（`createSkillTools`）— 助手启用的 Skill 列表
6. **MCP Tools** — 所有已连接 MCP 服务器的工具，命名格式 `mcp__{serverName}__{toolName}`
7. **Cloud Memory Tools**（`buildCloudMemoryTools`）— `settings.cloudMemoryEnabled = true` 且 `MemoryCloudClient.isConfigured()` 时注入，通过 `memory_context` / `memory_search` / `memory_write` / `memory_recent` / `memory_update` / `memory_delete` 读写小手机云端记忆库（旧本地记忆工具已移除）

### 旧事浮现（whiff）

助手设置里的 `enableWhiff`（旧事浮现）默认开启。每轮**真实用户消息**发出前，由 `ChatRequestFactory` 在构造请求时调用 `WhiffRuntime.recall(...)`：

- **往昔**：从 `ArchiveStore` 取已导入的旧对话，排除当前会话、私密会话、引文来自私密会话的条目、已归档条目和工具/思考记录；用 `ArchiveRrf` 做词法召回，本地离线语义模型已就绪时再补一路本地语义，最后由 `ArchiveHybridRanker` 与 `WhiffPlanner` 挑选、按同段对话补充紧跟的助手回复。往昔一路最多 1.1 秒，超时只用已有结果或跳过。
- **云端记忆**：在 `settings.cloudMemoryEnabled` 开启且 `MemoryCloudClient.isConfigured()` 时，用 `/rest/search` 取相关记忆；独立 `whiffClient` 限时 1 秒，可随协程取消。
- **本机记忆**：沿用 `LocalMemoryInjection` 的同轮独立注入（需本机记忆自己的开关开启）；whiff 不重复取，只把已经在本轮上下文里的内容排除，避免同一件事说两遍。
- **合流**：`WhiffPlanner.formatBlockWithKeys` 把旧对话与云端记忆拼成一段短提示，并去掉本轮请求里已有的云端记忆、本机记忆、往昔交接内容；结果作为 `ChatTurnContext.whiffBlock`，由 `buildStep` 放进当轮动态上下文的 `ChatContextSection("旧事浮现（whiff）")`，附在最后一条真实 user 后面，只随请求快照存在，不写回会话。
- **冷却去重**：`WhiffCooldownStore` 按会话在应用私有 Preferences 里记 6 小时冷却，只存 key 和时间（往昔用条目 id、正文短哈希，引文实际显示时也记正文短哈希；云端记忆用正文短哈希），不存原文，每会话最多 600 条，会话删除时一并清理。只有真正写进 whiff 正文的条目才记冷却；6 小时内同一段旧对话或同一条记忆不在这个会话里反复浮出。补“下一条回复”时从冷却过滤前的候选里找真正的紧邻回复，若它在冷却（或本轮已排在前面显示过）就宁可这次不补，不顺延到更晚的回复。冷却在构造当轮请求时写入，之后即使网络失败也按“本轮已浮现”计。读写失败只跳过冷却，不影响召回或聊天。
- **不触发**：私密当前会话、工具续轮、助手重生成、压缩检查点、仅通知消息和合成用户消息都不会自动召回；任一路失败静默跳过，不拖垮正常聊天。助手的“旧事浮现（whiff）”卡片在 `AssistantBasicPage` 里可随时关闭。

### 工具审批状态机

```
Auto（默认）
    │ toolDef.needsApproval() == true
    ▼
Pending ──── 用户操作 ────► Approved → 执行工具
                       ──► Denied   → 返回拒绝错误
                       ──► Answered → 使用用户提供的文本作为结果
```

审批流程由 `ChatService.handleToolApproval()` 触发，更新状态后重新调用 `handleMessageComplete()`，`GenerationHandler` 检测到
`canResumeExecution` 的 Tool 后直接跳过本轮生成，进入工具执行阶段。

### 工具输出截断

当 Workspace Shell 工具可用且工具输出超过 **32KB** 时，输出被截断：

- 前 4KB 保留在消息中
- 完整输出写入 `filesDir/tool_outputs/{toolCallId}.txt`
- 消息中附带 shell 读取指令提示

`search_web` 不参与截断：结果体积由用户设置的结果数决定，且结果列表 UI 与引用跳转依赖完整的 JSON。

---

## 阶段五：会话生命周期管理

`ConversationSession` 使用**原子引用计数**管理内存生命周期：

- `acquire()` / `release()` — UI 页面打开/关闭时调用
- `refCount == 0 && !isGenerating` — 触发 5 秒空闲超时后，`ChatService.removeSession()` 清理 session
- `setJob()` — 设置生成 Job，完成后自动置 null 并触发空闲检查

---

## 阶段六：后台通知

| 通知类型                 | 触发条件           | Channel                                    |
|----------------------|----------------|--------------------------------------------|
| Live Update（ongoing） | 生成过程中且 App 在后台 | `CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID` |
| 生成完成                 | 生成结束且 App 在后台  | `CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID`   |

Live Update 通知内容根据当前生成状态动态更新：

- 工具执行中 → 显示工具名与输入预览
- 推理中（Reasoning）→ 显示推理内容片段
- 写回复中 → 显示文本内容片段

---

## 关键文件路径

```
app/src/main/java/me/rerere/rikkahub/
├── service/
│   ├── ChatService.kt              # 编排入口
│   └── ConversationSession.kt      # 会话状态容器
└── data/ai/
    ├── GenerationHandler.kt        # 核心生成逻辑
    ├── transformers/
    │   ├── Transformer.kt          # 接口定义与扩展函数
    │   ├── PromptInjectionTransformer.kt
    │   ├── TemplateTransformer.kt
    │   ├── TimeReminderTransformer.kt
    │   ├── ThinkTagTransformer.kt
    │   ├── RegexOutputTransformer.kt
    │   ├── DocumentAsPromptTransformer.kt
    │   ├── OcrTransformer.kt
    │   ├── Base64ImageToLocalFileTransformer.kt
    │   ├── PlaceholderTransformer.kt
    │   └── WorkspaceReminderTransformer.kt
    └── tools/
        ├── SearchTools.kt
        ├── ConversationTools.kt
        ├── WorkspaceTools.kt
        ├── SkillsTools.kt
        ├── MemoryTools.kt
        └── local/
            └── LocalTools.kt       # 本地工具注册表
```
