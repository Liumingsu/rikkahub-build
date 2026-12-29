package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.localmemory.LocalMemoryAction
import me.rerere.rikkahub.data.localmemory.LocalMemoryDraft
import me.rerere.rikkahub.data.localmemory.LocalMemoryEntry
import me.rerere.rikkahub.data.localmemory.LocalMemoryError
import me.rerere.rikkahub.data.localmemory.LocalMemoryException
import me.rerere.rikkahub.data.localmemory.LocalMemoryIndexer
import me.rerere.rikkahub.data.localmemory.LocalMemoryLimits
import me.rerere.rikkahub.data.localmemory.LocalMemoryPatch
import me.rerere.rikkahub.data.localmemory.LocalMemoryPolicy
import me.rerere.rikkahub.data.localmemory.LocalMemoryPrefs
import me.rerere.rikkahub.data.localmemory.LocalMemoryRecall
import me.rerere.rikkahub.data.localmemory.LocalMemoryRevision
import me.rerere.rikkahub.data.localmemory.LocalMemorySessionGate
import me.rerere.rikkahub.data.localmemory.LocalMemoryStatus
import me.rerere.rikkahub.data.localmemory.LocalMemoryStore
import me.rerere.rikkahub.data.localmemory.LocalMemoryText
import me.rerere.rikkahub.data.privacy.PrivacyStore
import kotlin.math.roundToLong

/**
 * `local_memory` 工具：当前模型读写「当前助手」的本机长期记忆。
 *
 * 边界（与 [LocalMemoryPolicy] 一致，工具层不额外放宽）：
 * - 写动作（store/update/delete/restore）：必须绑定当前助手 + 非只读会话 + 用户已在
 *   「设置 → 本机记忆」为本助手打开写入开关（[LocalMemoryPrefs.canWrite]），默认全部关闭；
 * - 读动作（read/search/list/history）：只能访问当前助手；显式传 assistant_id 指向别的助手会被拒绝；
 * - 工具的 clear 不开放给模型：清空只能由用户在管理页执行；
 * - 参数里的 assistant_id 不是公开参数（schema 不声明）：仅用于拒绝越权尝试；
 * - 不访问云端记忆库、不触发嵌入模型下载/联网（语义检索不可用时由 [LocalMemoryRecall] 回退关键词）；
 * - 所有失败都返回 `{"ok":false,"error":{"code":...,"message":...}}`，不向模型抛堆栈。
 */
const val LOCAL_MEMORY_TOOL_NAME: String = "local_memory"

private const val TAG = "LocalMemoryTool"

/** 写后 best-effort 建语义索引的等待上限：不安装/加载慢时不拖住工具返回。 */
private const val INDEX_LOAD_WAIT_MS = 300L
private const val INDEX_ENCODE_TIMEOUT_MS = 2_500L

fun buildLocalMemoryTool(
    context: Context,
    assistantId: String?,
    conversationId: String? = null,
    now: () -> Long = { System.currentTimeMillis() },
): Tool = Tool(
    name = LOCAL_MEMORY_TOOL_NAME,
    description = "长期记忆（仅当前助手；本机为主，后台按助手增量同步到云端）。" +
        "用户明确让你记住某件事、偏好或约定时，用 action=store 保存；" +
        "回答前若怀疑有旧记录可先用 search（按关键词/语义）或 list 查看；" +
        "修改用 update，删除用 delete（软删，可 restore 恢复），用 history 查看版本历史。" +
        "写入需要用户已为当前助手打开「本机记忆写入」开关，否则返回 local_memory_disabled；只能读写当前助手。" +
        "被召回的旧记忆可能过时，不要当作用户已确认的新事实；不要编造没有保存过的记忆。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add("store")
                        add("read")
                        add("update")
                        add("delete")
                        add("restore")
                        add("history")
                        add("search")
                        add("list")
                    })
                    put(
                        "description",
                        "store=新建记忆（需 content）；read=按 id 读全文；update=按 id 修改（content/summary/tags/pinned/important/is_private/status）；" +
                            "delete=按 id 软删（可带 version 做乐观锁）；restore=恢复已删除条目（可带 version 指定恢复哪个历史版本）；" +
                            "history=按 id 查看修订历史；search=按 query 检索（关键词+语义候选）；list=列出当前助手未删除的记忆。",
                    )
                })
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "条目 id（read/update/delete/restore/history 必填）。")
                })
                put("content", buildJsonObject {
                    put("type", "string")
                    put("description", "记忆正文（store 必填；update 可选）。最多 ${LocalMemoryLimits.MAX_CONTENT_CODEPOINTS} 字。")
                })
                put("summary", buildJsonObject {
                    put("type", "string")
                    put("description", "简短摘要（store/update 可选）。留空或空串表示由正文自动生成。")
                })
                put("tags", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject { put("type", "string") })
                    put("description", "标签（可选，最多 ${LocalMemoryLimits.MAX_TAGS} 个，每个最多 ${LocalMemoryLimits.MAX_TAG_CODEPOINTS} 字）。")
                })
                put("pinned", buildJsonObject {
                    put("type", "boolean")
                    put("description", "是否置顶（置顶记忆每轮固定以原文注入，最多 ${LocalMemoryLimits.PIN_LIMIT} 条）。")
                })
                put("important", buildJsonObject {
                    put("type", "boolean")
                    put("description", "是否重要（重要记忆在命中时可能以原文注入）。")
                })
                put("is_private", buildJsonObject {
                    put("type", "boolean")
                    put("description", "是否私密（私密记忆不参与自动召回/search/list，仅凭 id 才能 read）。")
                })
                put("status", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add("active")
                        add("paused")
                    })
                    put("description", "仅 update 可用：active=参与召回，paused=暂停召回但保留。删除请用 delete。")
                })
                put("version", buildJsonObject {
                    put("type", "integer")
                    put("description", "update/delete 时作为乐观锁（必须等于当前版本）；restore 时指定要恢复的历史版本。")
                })
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "search 的查询文本（必填）。")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "search/list/history 返回条数：search 默认 ${LocalMemoryLimits.SEARCH_LIMIT_DEFAULT}（最多 ${LocalMemoryLimits.SEARCH_LIMIT_MAX}）；" +
                        "list 默认 ${LocalMemoryLimits.LIST_LIMIT_DEFAULT}（最多 ${LocalMemoryLimits.LIST_LIMIT_MAX}）；history 默认 ${LocalMemoryLimits.HISTORY_LIMIT_DEFAULT}（最多 ${LocalMemoryLimits.HISTORY_LIMIT_MAX}）。")
                })
            },
            required = listOf("action"),
        )
    },
    execute = execute@{ raw ->
        val payload = try {
            withContext(Dispatchers.IO) {
                runLocalMemoryAction(context, assistantId, conversationId, raw, now())
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: LocalMemoryException) {
            errorPayload(e.error, e.userMessage)
        } catch (t: Throwable) {
            Log.w(TAG, "local_memory failed", t)
            errorPayload(LocalMemoryError.STORAGE_ERROR, "本机记忆操作失败，请稍后重试")
        }
        listOf(UIMessagePart.Text(payload))
    },
)

private suspend fun runLocalMemoryAction(
    context: Context,
    assistantId: String?,
    conversationId: String?,
    raw: JsonElement,
    now: Long,
): String {
    val obj = raw as? JsonObject
        ?: throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "参数必须是 JSON 对象")
    val scope = assistantId?.trim().orEmpty()
    val actionWire = obj.stringOrNull("action")?.trim()?.lowercase().orEmpty()
    val action = LocalMemoryAction.fromWire(actionWire)
        ?: throw LocalMemoryException(
            LocalMemoryError.INVALID_ARGUMENT,
            "未知 action：${actionWire.ifEmpty { "（缺失）" }}；可用：store、read、update、delete、restore、history、search、list",
        )

    // 模型无权指定其他助手：显式 assistant_id 不是公开参数，只要出现且与当前助手不同就拒绝。
    val requestedAssistant = obj.stringOrNull("assistant_id")?.trim()?.takeIf { it.isNotEmpty() }
    if (requestedAssistant != null && requestedAssistant != scope) {
        throw LocalMemoryException(
            LocalMemoryError.CROSS_ASSISTANT_DENIED,
            "只能读写当前助手的本机记忆，不能跨助手访问",
        )
    }

    val prefs = LocalMemoryPrefs.load(context)
    val sessionReadOnly = conversationId.isNullOrBlank() || LocalMemorySessionGate.isReadOnly(conversationId)
    val gate = LocalMemoryPolicy.check(
        action = action,
        currentAssistantId = scope,
        targetAssistantId = requestedAssistant,
        writeEnabled = prefs.canWrite(scope),
        crossAssistantReadEnabled = false,
        sessionReadOnly = sessionReadOnly,
    )
    if (!gate.allowed) {
        throw LocalMemoryException(gate.error ?: LocalMemoryError.LOCAL_MEMORY_DISABLED, gate.message ?: "本机记忆不可用")
    }

    return when (action) {
        LocalMemoryAction.STORE -> handleStore(context, scope, conversationId, obj, now)
        LocalMemoryAction.READ -> handleRead(context, scope, obj)
        LocalMemoryAction.UPDATE -> handleUpdate(context, scope, obj, now)
        LocalMemoryAction.DELETE -> handleDelete(context, scope, obj, now)
        LocalMemoryAction.RESTORE -> handleRestore(context, scope, obj, now)
        LocalMemoryAction.HISTORY -> handleHistory(context, scope, obj)
        LocalMemoryAction.SEARCH -> handleSearch(context, scope, obj)
        LocalMemoryAction.LIST -> handleList(context, scope, obj)
    }
}

private suspend fun handleStore(
    context: Context,
    scope: String,
    conversationId: String?,
    obj: JsonObject,
    now: Long,
): String {
    val rawTags = obj.stringListOrNull("tags").orEmpty()
    val draft = LocalMemoryDraft(
        content = obj.stringOrNull("content") ?: "",
        summary = obj.stringOrNull("summary"),
        tags = rawTags,
        pinned = obj.booleanOrNull("pinned") ?: false,
        important = obj.booleanOrNull("important") ?: false,
        isPrivate = obj.booleanOrNull("is_private") ?: false,
        sourceConversationId = conversationId?.trim()?.takeIf { it.isNotEmpty() },
    )
    val entry = LocalMemoryStore.create(
        context = context,
        assistantId = scope,
        draft = draft,
        now = now,
        source = LocalMemoryPolicy.SOURCE_MODEL,
        actor = LocalMemoryPolicy.ACTOR_MODEL,
    )
    val indexed = indexAfterWrite(context, scope, entry)
    return buildJsonObject {
        put("ok", true)
        put("action", LocalMemoryAction.STORE.wire)
        put("entry", entryJson(entry))
        put("semanticIndexed", indexed)
        put("note", "已保存到本机长期记忆（仅当前助手，后台同步到云端），id=${entry.id}，version=${entry.version}。")
        if (entry.pinned) {
            put("pinHint", "置顶条目每轮以原文注入（最多 ${LocalMemoryLimits.PIN_LIMIT} 条）；如置顶较多，可取消部分置顶只保留 important。")
        }
    }.toString()
}

private fun handleRead(context: Context, scope: String, obj: JsonObject): String {
    val id = LocalMemoryText.normalizeId(obj.stringOrNull("id"))
    val entry = LocalMemoryStore.find(context, scope, id) ?: throw notFound()
    if (entry.status == LocalMemoryStatus.DELETED) {
        throw LocalMemoryException(
            LocalMemoryError.NOT_FOUND,
            "记忆 $id 已删除（v${entry.version}）；可用 history 查看修订，或用 restore 恢复",
        )
    }
    return buildJsonObject {
        put("ok", true)
        put("action", LocalMemoryAction.READ.wire)
        put("entry", entryJson(entry, fullContent = true))
    }.toString()
}

private suspend fun handleUpdate(
    context: Context,
    scope: String,
    obj: JsonObject,
    now: Long,
): String {
    val id = LocalMemoryText.normalizeId(obj.stringOrNull("id"))
    val hasContent = obj.containsKey("content")
    val hasSummary = obj.containsKey("summary")
    val hasTags = obj.containsKey("tags")
    val patch = LocalMemoryPatch(
        content = if (hasContent) obj.stringOrNull("content") ?: "" else null,
        summary = if (hasSummary) obj.stringOrNull("summary") ?: "" else null,
        tags = if (hasTags) obj.stringListOrNull("tags") ?: emptyList() else null,
        pinned = obj.booleanOrNull("pinned"),
        important = obj.booleanOrNull("important"),
        isPrivate = obj.booleanOrNull("is_private"),
        status = obj.stringOrNull("status")?.let { parseWritableStatus(it) },
    )
    if (patch.content == null && patch.summary == null && patch.tags == null &&
        patch.pinned == null && patch.important == null && patch.isPrivate == null && patch.status == null
    ) {
        throw LocalMemoryException(
            LocalMemoryError.INVALID_ARGUMENT,
            "没有提供要修改的字段；可修改 content、summary、tags、pinned、important、is_private、status 中的任意组合",
        )
    }
    val expectedVersion = obj.intOrNull("version")
    val entry = LocalMemoryStore.update(
        context = context,
        assistantId = scope,
        id = id,
        patch = patch,
        expectedVersion = expectedVersion,
        now = now,
        actor = LocalMemoryPolicy.ACTOR_MODEL,
    )
    val indexed = indexAfterWrite(context, scope, entry)
    return buildJsonObject {
        put("ok", true)
        put("action", LocalMemoryAction.UPDATE.wire)
        put("entry", entryJson(entry))
        put("semanticIndexed", indexed)
        put("note", "已更新（当前 version=${entry.version}）。")
        if (entry.pinned) {
            put("pinHint", "置顶条目每轮以原文注入（最多 ${LocalMemoryLimits.PIN_LIMIT} 条）；如置顶较多，可取消部分置顶只保留 important。")
        }
    }.toString()
}

private fun handleDelete(context: Context, scope: String, obj: JsonObject, now: Long): String {
    val id = LocalMemoryText.normalizeId(obj.stringOrNull("id"))
    val entry = LocalMemoryStore.delete(
        context = context,
        assistantId = scope,
        id = id,
        expectedVersion = obj.intOrNull("version"),
        now = now,
        actor = LocalMemoryPolicy.ACTOR_MODEL,
    )
    return buildJsonObject {
        put("ok", true)
        put("action", LocalMemoryAction.DELETE.wire)
        put("entry", entryJson(entry))
        put("note", "已软删除（version=${entry.version}）；历史仍保留，可用 restore 恢复，或由用户在管理页清空。")
    }.toString()
}

private suspend fun handleRestore(
    context: Context,
    scope: String,
    obj: JsonObject,
    now: Long,
): String {
    val id = LocalMemoryText.normalizeId(obj.stringOrNull("id"))
    val entry = LocalMemoryStore.restore(
        context = context,
        assistantId = scope,
        id = id,
        version = obj.intOrNull("version"),
        now = now,
        actor = LocalMemoryPolicy.ACTOR_MODEL,
    )
    val indexed = indexAfterWrite(context, scope, entry)
    return buildJsonObject {
        put("ok", true)
        put("action", LocalMemoryAction.RESTORE.wire)
        put("entry", entryJson(entry))
        put("semanticIndexed", indexed)
        put(
            "note",
            "已恢复为 active（当前 version=${entry.version}，内容来自 " +
                (entry.restoredFromVersion?.let { "v$it" } ?: "删除前的最后内容") + "）。",
        )
    }.toString()
}

private fun handleHistory(context: Context, scope: String, obj: JsonObject): String {
    val id = LocalMemoryText.normalizeId(obj.stringOrNull("id"))
    val limit = clampInt(obj.intOrNull("limit"), LocalMemoryLimits.HISTORY_LIMIT_DEFAULT, 1, LocalMemoryLimits.HISTORY_LIMIT_MAX)
    val revisions = LocalMemoryStore.revisions(context, scope, id, limit)
    val current = LocalMemoryStore.find(context, scope, id)
    if (revisions.isEmpty() && current == null) throw notFound()
    return buildJsonObject {
        put("ok", true)
        put("action", LocalMemoryAction.HISTORY.wire)
        put("id", id)
        current?.let {
            put("currentStatus", it.status.wire)
            put("currentVersion", it.version)
        }
        put("count", revisions.size)
        put("revisions", buildJsonArray { revisions.forEach { rev -> add(revisionJson(rev)) } })
        if (current?.status == LocalMemoryStatus.DELETED) {
            put("note", "该条目已删除；可用 restore（可带 version 指定历史版本）恢复。")
        }
    }.toString()
}

private suspend fun handleSearch(context: Context, scope: String, obj: JsonObject): String {
    val rawQuery = obj.stringOrNull("query") ?: ""
    val query = LocalMemoryText.normalizeQuery(rawQuery)
    val limit = clampInt(obj.intOrNull("limit"), LocalMemoryLimits.SEARCH_LIMIT_DEFAULT, 1, LocalMemoryLimits.SEARCH_LIMIT_MAX)
    val outcome = LocalMemoryRecall.recall(
        context = context,
        assistantId = scope,
        query = query,
        limit = limit,
        privateChatIds = null,
    )
    return buildJsonObject {
        put("ok", true)
        put("action", LocalMemoryAction.SEARCH.wire)
        put("query", query)
        put("mode", outcome.mode.wire)
        outcome.semanticFallbackReason?.let { put("semanticFallbackReason", it) }
        put("count", outcome.hits.size)
        put("hits", buildJsonArray {
            outcome.hits.forEach { hit ->
                add(buildJsonObject {
                    put("entry", entryJson(hit.entry))
                    put("matchSource", hit.source.wire)
                    put("matchedTerms", hit.matchedTerms)
                    put("keywordScore", round4(hit.keywordScore))
                    put("semanticScore", round4(hit.semanticScore))
                    put("fusedScore", round4(hit.fusedScore))
                })
            }
        })
        if (outcome.hits.isEmpty()) {
            put("note", "没有找到相关记忆；不要编造未保存过的内容。")
        }
    }.toString()
}

private fun handleList(context: Context, scope: String, obj: JsonObject): String {
    val limit = clampInt(obj.intOrNull("limit"), LocalMemoryLimits.LIST_LIMIT_DEFAULT, 1, LocalMemoryLimits.LIST_LIMIT_MAX)
    val privateIds = runCatching { PrivacyStore.load(context).privateChatIds }.getOrDefault(emptySet())
    val all = LocalMemoryStore.list(context, scope, includeDeleted = false)
    // list 与自动召回一致：不展示私密条目、来自私密会话的条目；paused 仍可见（带 status 标记）。
    val visible = all.filter {
        it.status != LocalMemoryStatus.DELETED && LocalMemoryPolicy.isVisibleToModel(it, privateIds)
    }
    val shown = visible.take(limit)
    return buildJsonObject {
        put("ok", true)
        put("action", LocalMemoryAction.LIST.wire)
        put("count", shown.size)
        put("total", visible.size)
        put("entries", buildJsonArray { shown.forEach { add(entryJson(it)) } })
        if (visible.size > shown.size) {
            put("hint", "还有 ${visible.size - shown.size} 条未列出；可提高 limit（最多 ${LocalMemoryLimits.LIST_LIMIT_MAX}）或改用 search。")
        }
    }.toString()
}

private suspend fun indexAfterWrite(context: Context, scope: String, entry: LocalMemoryEntry): Boolean =
    try {
        // 用户关闭语义索引时，写后不再触碰嵌入运行时（也不等待模型加载）。
        if (!LocalMemoryPrefs.load(context).semanticEnabled) return false
        LocalMemoryIndexer.indexEntry(
            context = context,
            assistantId = scope,
            entry = entry,
            loadWaitMs = INDEX_LOAD_WAIT_MS,
            encodeTimeoutMs = INDEX_ENCODE_TIMEOUT_MS,
        )
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Log.w(TAG, "semantic index after write skipped", t)
        false
    }

// ---------------------------------------------------------------------------
// JSON 构造 / 解析辅助
// ---------------------------------------------------------------------------

private fun entryJson(entry: LocalMemoryEntry, fullContent: Boolean = false): JsonObject = buildJsonObject {
    put("id", entry.id)
    put("version", entry.version)
    put("status", entry.status.wire)
    if (fullContent) {
        put("content", entry.content)
    } else {
        put("contentPreview", LocalMemoryText.takeCodePoints(entry.content, LocalMemoryLimits.SEARCH_PREVIEW_CODEPOINTS, "…"))
    }
    put("summary", entry.summary)
    put("tags", buildJsonArray { entry.tags.forEach { add(it) } })
    put("pinned", entry.pinned)
    put("important", entry.important)
    put("isPrivate", entry.isPrivate)
    put("hitCount", entry.hitCount)
    put("source", entry.source)
    put("createdAt", entry.createdAt)
    put("updatedAt", entry.updatedAt)
    if (entry.pinnedAt > 0L) put("pinnedAt", entry.pinnedAt)
    if (entry.lastHitAt > 0L) put("lastHitAt", entry.lastHitAt)
    if (entry.deletedAt != null) put("deletedAt", entry.deletedAt)
    if (!entry.sourceConversationId.isNullOrBlank()) put("sourceConversationId", entry.sourceConversationId)
    if (entry.restoredFromVersion != null) put("restoredFromVersion", entry.restoredFromVersion)
}

private fun revisionJson(rev: LocalMemoryRevision): JsonObject = buildJsonObject {
    put("version", rev.version)
    put("action", rev.action)
    put("status", rev.status.wire)
    put("contentPreview", LocalMemoryText.takeCodePoints(rev.content, LocalMemoryLimits.HISTORY_PREVIEW_CODEPOINTS, "…"))
    put("summary", rev.summary)
    put("tags", buildJsonArray { rev.tags.forEach { add(it) } })
    put("pinned", rev.pinned)
    put("important", rev.important)
    put("isPrivate", rev.isPrivate)
    put("source", rev.source)
    put("actor", rev.actor)
    put("createdAt", rev.createdAt)
    if (rev.restoredFromVersion != null) put("restoredFromVersion", rev.restoredFromVersion)
}

private fun errorPayload(error: LocalMemoryError, message: String): String =
    buildJsonObject {
        put("ok", false)
        put("error", buildJsonObject {
            put("code", error.wire)
            put("message", message)
        })
    }.toString()

private fun parseWritableStatus(raw: String): LocalMemoryStatus =
    when (raw.trim().lowercase()) {
        "active" -> LocalMemoryStatus.ACTIVE
        "paused" -> LocalMemoryStatus.PAUSED
        "deleted" -> throw LocalMemoryException(
            LocalMemoryError.INVALID_ARGUMENT,
            "status 只能是 active 或 paused；删除请用 delete，恢复请用 restore",
        )
        else -> throw LocalMemoryException(
            LocalMemoryError.INVALID_ARGUMENT,
            "status 只能是 active 或 paused",
        )
    }

private fun notFound(): LocalMemoryException =
    LocalMemoryException(LocalMemoryError.NOT_FOUND, "找不到这条本机记忆（可能不存在、已清空，或不属于当前助手）")

private fun clampInt(value: Int?, default: Int, min: Int, max: Int): Int =
    (value ?: default).coerceIn(min, max)

private fun round4(value: Double): Double =
    if (value.isFinite()) (value * 10_000.0).roundToLong() / 10_000.0 else 0.0

private fun JsonObject.stringOrNull(key: String): String? {
    val element = this[key] as? JsonPrimitive ?: return null
    if (element is JsonNull) return null
    return element.contentOrNull
}

private fun JsonObject.booleanOrNull(key: String): Boolean? {
    val element = this[key] as? JsonPrimitive ?: return null
    if (element is JsonNull) return null
    return element.booleanOrNull
}

private fun JsonObject.intOrNull(key: String): Int? {
    val element = this[key] as? JsonPrimitive ?: return null
    if (element is JsonNull) return null
    return element.intOrNull
}

/** tags 优先接受字符串数组；也容忍模型传单个逗号/顿号分隔的字符串。 */
private fun JsonObject.stringListOrNull(key: String): List<String>? {
    return when (val element = this[key]) {
        null, is JsonNull -> null
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.contentOrNull }
        is JsonPrimitive -> element.contentOrNull?.let { LocalMemoryText.splitTags(it) }
        else -> null
    }
}
