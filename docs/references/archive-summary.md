# 先生留下的摘要

往昔和当前对话可以留下两种长期可看的摘要，统一收在独立摘要册里；往昔原文只读不改，上下文压缩也仍然只把摘要放进上下文。

## 摘要来源

- **往昔整理**：在「往昔」页点「让先生整理全部往昔」。先生用当前聊天模型，在后台按会话、按时间顺序逐批阅读往昔里的 user / assistant 原文，每批最多 40 条、12000 字（单条最多 3000 字），带上同一会话的上一轮摘要继续写。每一步成功后立即追加一条带覆盖范围、时间、模型名的累计摘要；已覆盖的原文不会再次整理。取消或中断时，已保存的摘要保留。
- **上下文压缩**：聊天触发上下文压缩时，压缩提示词会让先生自己决定留下什么，并以第一人称写出摘要；`ChatService` 在摘要成功插入上下文后，把这轮摘要也追加进摘要册。原消息仍留在本地。

## 文件与入口

- `app/src/main/java/me/rerere/rikkahub/data/archive/ArchiveSummaryStore.kt`：`ArchiveSummary` 数据类和 `filesDir/archive/summaries.json` 的独立持久化。只追加不覆盖；空 id / 空摘要 / 重复 id 跳过；写入失败不会更新缓存。
- `ArchiveSummaryPlanner.kt`：纯逻辑，负责挑选下一批未覆盖原文、拼对话记录、带上上一轮累计摘要构造 user prompt。
- `ArchiveSummaryOrganizer.kt`：Koin 单例后台整理器，StateFlow 暴露进度；同一时间只跑一个任务。
- `ChatService.kt`：压缩摘要入库处。
- `data/ai/prompts/CompressPrompt.kt`：上下文压缩提示词（第一人称、先生自己取舍）。
- `ui/pages/archive/ArchiveVM.kt`、`ArchivePage.kt`：往昔页的「先生留下的摘要」卡片、整理确认/进度/取消、摘要列表与详情弹窗。

## 显示

往昔页固定显示「先生留下的摘要」与「让先生整理全部往昔」两张卡。摘要列表按时间倒序，每条列出会话标题、轮次、来源（往昔整理 / 上下文压缩）、覆盖条数与正文预览；点开可看完整正文。摘要数据与往昔条目分开保存，清空往昔条目不会删除摘要册。

## 验证

- `app/src/test/java/me/rerere/rikkahub/data/archive/ArchiveSummaryPlannerTest.kt`：批次/字数上限、跳过已覆盖与无关条目、对话记录格式、累计摘要拼接、来源标签。
- `app/src/test/java/me/rerere/rikkahub/data/ai/prompts/CompressPromptTest.kt`：压缩提示词的第一人称取舍要求与 mid-turn 续接说明。
