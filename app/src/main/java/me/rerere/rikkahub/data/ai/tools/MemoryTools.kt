package me.rerere.rikkahub.data.ai.tools

import me.rerere.rikkahub.data.privacy.PrivacyStore
import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.archive.EmotionTagger
import me.rerere.rikkahub.data.memory.MemoryLayer
import me.rerere.rikkahub.data.memory.MemoryLifecycle
import me.rerere.rikkahub.data.memory.MemoryTrack
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import java.time.Instant

object MemoryToolNames {
    const val READ = "memory_read"
    const val WRITE = "memory_write"
    const val STR_REPLACE = "memory_str_replace"
    const val APPEND = "memory_append"
    const val DELETE = "memory_delete"
    const val LIST = "memory_list"
    const val SEED = "memory_seed"

    /** 会改动记忆库的工具 */
    val WRITES = setOf(WRITE, STR_REPLACE, APPEND, DELETE)
}

private const val MAX_READ_PATHS = 20

private const val IF_VERSION_DESCRIPTION =
    "The version returned by the most recent read or write of this file"

private const val LAYER_DESCRIPTION =
    "Authority layer: fact (confirmed fact), summary (default), quote (raw excerpt), vector-clue (weak clue). Defaults to summary."

private const val TRACK_DESCRIPTION =
    "Memory track: fact (objective facts: time, place, events; default) or emotion (feelings at the moment with valence -1..1 and arousal 0..1)."

private const val VALENCE_DESCRIPTION =
    "Emotion track only: valence -1 (unpleasant) .. 1 (pleasant); estimated from the text when omitted."

private const val AROUSAL_DESCRIPTION =
    "Emotion track only: arousal 0 (calm) .. 1 (excited); estimated from the text when omitted."

/**
 * 记忆库的读写工具，[assistantId] 决定操作哪个记忆库（助手自己的或全局的）。
 *
 * 何时读、何时写由 system prompt 里的记忆片段约束，这里只描述每个工具本身。
 */
fun buildMemoryTools(
    repository: MemoryRepository,
    assistantId: String,
    context: Context? = null,
): List<Tool> = listOf(
    Tool(
        name = MemoryToolNames.READ,
        description = "Read one or more memory files. Returns each file's content and version.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                        put("maxItems", MAX_READ_PATHS)
                        put("description", "Paths of the files to read, e.g. [\"/topics/food.md\"]")
                    })
                },
                required = listOf("path")
            )
        },
        execute = { args ->
            // 有些模型只读一个文件时会直接传字符串
            val paths = when (val path = args.jsonObject["path"]) {
                is JsonArray -> path.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> listOfNotNull(path.contentOrNull)
                else -> emptyList()
            }.take(MAX_READ_PATHS)
            if (paths.isEmpty()) error("path is required")

            val privacy = context?.let { PrivacyStore.load(it) }
            val files = paths.associateWith { path ->
                if (privacy != null && PrivacyStore.isPrivateMemory(privacy, assistantId, path)) null
                else repository.getFile(assistantId, path)
            }
            toolOutput {
                put("files", buildJsonArray {
                    files.values.filterNotNull().forEach { file ->
                        add(buildJsonObject {
                            val meta = MemoryLifecycle.metaFor(assistantId, file)
                            val track = MemoryTrack.parse(meta?.track)
                            put("path", file.path)
                            put("version", file.version)
                            put("track", track.id)
                            if (track == MemoryTrack.EMOTION) {
                                put("valence", meta?.valence ?: 0f)
                                put("arousal", meta?.arousal ?: 0f)
                                put("emotion", EmotionTagger.label(meta?.valence ?: 0f, meta?.arousal ?: 0f))
                            }
                            put("content", file.content)
                        })
                    }
                })
                val notFound = files.filterValues { it == null }.keys
                if (notFound.isNotEmpty()) {
                    put("not_found", buildJsonArray { notFound.forEach { add(it) } })
                }
            }
        }
    ),
    Tool(
        name = MemoryToolNames.WRITE,
        description = """
            Create a memory file or overwrite it entirely. content is the complete file; lines not included are removed.
            if_version: pass "new" for a new file, or the version returned by the most recent read or write of an existing file.
            New files with if_version="new" are held as pending memories and only become official after the user approves them in the memory library; the result says pending=true and no version is returned until then.
            Pass track=emotion (with optional valence and arousal) for feelings; track=fact is the default for objective facts.
        """.trimIndent(),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", stringSchema("Path of the file, e.g. /topics/food.md"))
                    put("content", stringSchema("The complete file content"))
                    put("if_version", stringSchema("\"new\" for a new file, otherwise the file's current version"))
                    put("layer", stringSchema(LAYER_DESCRIPTION))
                    put("evidence", stringSchema("Short source note: what the user said and when, e.g. \"用户 12-05 亲口说的\"."))
                    put("track", stringSchema(TRACK_DESCRIPTION))
                    put("valence", numberSchema(VALENCE_DESCRIPTION))
                    put("arousal", numberSchema(AROUSAL_DESCRIPTION))
                },
                required = listOf("path", "content", "if_version")
            )
        },
        execute = { args ->
            val path = args.string("path")
            val content = args.string("content")
            val ifVersion = args.string("if_version")
            val layer = args.stringOrNull("layer")?.takeIf { it.isNotBlank() }?.let { MemoryLayer.parse(it) }
            val evidence = args.stringOrNull("evidence").orEmpty()
            val track = args.stringOrNull("track")?.takeIf { it.isNotBlank() }?.let { MemoryTrack.parse(it) }
            val valence = args.floatOrNull("valence")
            val arousal = args.floatOrNull("arousal")
            val forbidden = forbiddenMessage(content)
            if (forbidden != null) {
                toolOutput { put("error", forbidden) }
            } else {
                val existing = repository.getFile(assistantId, path)
                if (ifVersion == MemoryRepository.NEW_FILE_VERSION && existing == null) {
                    // 新记忆先进待审队列，用户通过后才真正落库（防助手擅自沉淀）
                    val pending = MemoryLifecycle.recordPending(
                        memoryId = assistantId,
                        path = path,
                        content = content,
                        layer = layer ?: MemoryLayer.SUMMARY,
                        evidence = evidence,
                        source = "assistant",
                        mode = MemoryLifecycle.MODE_CREATE,
                        track = track,
                        valence = valence,
                        arousal = arousal,
                    )
                    if (pending == null) {
                        toolOutput { put("error", invalidPathMessage(path)) }
                    } else {
                        pending.toToolOutput()
                    }
                } else {
                    val result = repository.writeFile(assistantId, path, content, ifVersion)
                    if (result is MemoryWriteResult.Success && result.file != null) {
                        val signal = if (track == MemoryTrack.EMOTION) track.signalFor(content) else null
                        MemoryLifecycle.setMeta(
                            memoryId = assistantId,
                            path = result.file.path,
                            layer = layer,
                            evidence = evidence.takeIf { it.isNotBlank() },
                            track = track,
                            valence = valence ?: signal?.valence,
                            arousal = arousal ?: signal?.arousal,
                        )
                    }
                    result.toToolOutput(path)
                }
            }
        }
    ),
    Tool(
        name = MemoryToolNames.STR_REPLACE,
        description = """
            Replace the single occurrence of old_str in a memory file with new_str. An empty new_str deletes it.
            Rejected when old_str matches zero or several places.
        """.trimIndent(),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", stringSchema("Path of the file"))
                    put("old_str", stringSchema("Text to replace; must match exactly one place"))
                    put("new_str", stringSchema("Replacement text; empty to delete"))
                    put("if_version", stringSchema(IF_VERSION_DESCRIPTION))
                },
                required = listOf("path", "old_str", "new_str", "if_version")
            )
        },
        execute = { args ->
            val path = args.string("path")
            val newStr = args.string("new_str")
            guarded(newStr) {
                repository.replaceInFile(assistantId, path, args.string("old_str"), newStr, args.string("if_version"))
            }.toToolOutput(path)
        }
    ),
    Tool(
        name = MemoryToolNames.APPEND,
        description = """
            Append one line to the end of a memory file. If this path already has a pending memory (for example a graduated seed), the line is merged into the pending memory instead and waits for the user's approval.
            Pass track=emotion (with optional valence and arousal) to mark the file as an emotion-track memory; omit track to keep the current track.
        """.trimIndent(),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", stringSchema("Path of the file"))
                    put("content", stringSchema("The line to append"))
                    put("if_version", stringSchema(IF_VERSION_DESCRIPTION))
                    put("track", stringSchema(TRACK_DESCRIPTION))
                    put("valence", numberSchema(VALENCE_DESCRIPTION))
                    put("arousal", numberSchema(AROUSAL_DESCRIPTION))
                },
                required = listOf("path", "content", "if_version")
            )
        },
        execute = { args ->
            val path = args.string("path")
            val content = args.string("content")
            val track = args.stringOrNull("track")?.takeIf { it.isNotBlank() }?.let { MemoryTrack.parse(it) }
            val valence = args.floatOrNull("valence")
            val arousal = args.floatOrNull("arousal")
            if (content.isBlank()) error("content must not be blank")
            val forbidden = forbiddenMessage(content)
            if (forbidden != null) {
                toolOutput { put("error", forbidden) }
            } else if (MemoryLifecycle.pendingFor(assistantId, path) != null) {
                val pending = MemoryLifecycle.recordPending(
                    memoryId = assistantId,
                    path = path,
                    content = content,
                    source = "assistant",
                    mode = MemoryLifecycle.MODE_APPEND,
                    track = track,
                    valence = valence,
                    arousal = arousal,
                )
                if (pending == null) {
                    toolOutput { put("error", invalidPathMessage(path)) }
                } else {
                    pending.toToolOutput()
                }
            } else {
                val result = guarded(content) {
                    repository.appendToFile(assistantId, path, content, args.string("if_version"))
                }
                if (result is MemoryWriteResult.Success && (track != null || valence != null || arousal != null)) {
                    result.file?.let { file ->
                        val signal = if (track == MemoryTrack.EMOTION) track.signalFor(file.content) else null
                        MemoryLifecycle.setMeta(
                            memoryId = assistantId,
                            path = file.path,
                            track = track,
                            valence = valence ?: signal?.valence,
                            arousal = arousal ?: signal?.arousal,
                        )
                    }
                }
                result.toToolOutput(path)
            }
        }
    ),
    Tool(
        name = MemoryToolNames.DELETE,
        description = "Delete an entire memory file. Only use when the user explicitly asks to forget a whole topic.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", stringSchema("Path of the file"))
                    put("if_version", stringSchema(IF_VERSION_DESCRIPTION))
                },
                required = listOf("path", "if_version")
            )
        },
        execute = { args ->
            val path = args.string("path")
            repository.deleteFile(assistantId, path, args.string("if_version")).toToolOutput(path)
        }
    ),
    Tool(
        name = MemoryToolNames.SEED,
        description = """
            Record a weak clue (a single unconfirmed mention) as a seed instead of writing memory directly.
            A seed stays out of memory until the same key+path has been seen ${MemoryLifecycle.SEED_MIN_SIGHTINGS} times across ${MemoryLifecycle.SEED_MIN_DAYS} different days; then it graduates into the user's pending review queue.
            Use this for one-off tastes, hints and uncertain inferences; stable facts go through memory_write as usual.
            Pass track=emotion (with optional valence and arousal) for a feeling; track=fact is the default.
        """.trimIndent(),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("key", stringSchema("Stable seed key, e.g. \"food-likes-matcha\""))
                    put("path", stringSchema("Memory file this clue would eventually belong to, e.g. /topics/food.md"))
                    put("content", stringSchema("One-line candidate memory"))
                    put("layer", stringSchema(LAYER_DESCRIPTION))
                    put("evidence", stringSchema("Short source note for this sighting"))
                    put("track", stringSchema(TRACK_DESCRIPTION))
                    put("valence", numberSchema(VALENCE_DESCRIPTION))
                    put("arousal", numberSchema(AROUSAL_DESCRIPTION))
                },
                required = listOf("key", "path", "content")
            )
        },
        execute = { args ->
            val key = args.string("key")
            val path = args.string("path")
            val content = args.string("content")
            val layer = args.stringOrNull("layer")?.takeIf { it.isNotBlank() }?.let { MemoryLayer.parse(it) }
            val evidence = args.stringOrNull("evidence").orEmpty()
            val track = args.stringOrNull("track")?.takeIf { it.isNotBlank() }?.let { MemoryTrack.parse(it) }
            val valence = args.floatOrNull("valence")
            val arousal = args.floatOrNull("arousal")
            val forbidden = forbiddenMessage(content)
            if (forbidden != null) {
                toolOutput { put("error", forbidden) }
            } else {
                val result = MemoryLifecycle.recordSeed(
                    memoryId = assistantId,
                    key = key,
                    path = path,
                    content = content,
                    layer = layer ?: MemoryLayer.SUMMARY,
                    evidence = evidence,
                    track = track,
                    valence = valence,
                    arousal = arousal,
                )
                if (result == null) {
                    toolOutput {
                        put(
                            "error",
                            "Invalid seed: key and content must not be blank, and path must be an absolute .md path, e.g. /topics/food.md.",
                        )
                    }
                } else {
                    toolOutput {
                        put("key", result.seed.key)
                        put("path", result.seed.path)
                        put("count", result.seed.count)
                        put("days", result.seed.seenDays.size)
                        put("required_count", MemoryLifecycle.SEED_MIN_SIGHTINGS)
                        put("required_days", MemoryLifecycle.SEED_MIN_DAYS)
                        put("graduated", result.graduated)
                        result.pending?.let { pending ->
                            put("pending", true)
                            put("pending_id", pending.id)
                            put("message", "种子已满门槛并进入用户待审队列，通过后才会写入正式记忆。")
                        }
                    }
                }
            }
        }
    ),
    Tool(
        name = MemoryToolNames.LIST,
        description = "List memory files (path, size, update time, track), optionally filtered by path prefix and/or memory track.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path_prefix", stringSchema("Only list files whose path starts with this, e.g. /people/"))
                    put("track", stringSchema("Only list files on this memory track: fact or emotion."))
                }
            )
        },
        execute = { args ->
            val prefix = (args.jsonObject["path_prefix"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val track = args.stringOrNull("track")?.takeIf { it.isNotBlank() }?.let { MemoryTrack.parse(it) }
            val privacy = context?.let { PrivacyStore.load(it) }
            val allFiles = repository.getFiles(assistantId)
            val metas = MemoryLifecycle.promptMetas(allFiles, memoryId = assistantId)
            val files = allFiles.filter {
                it.path.startsWith(prefix) &&
                    !(privacy != null && PrivacyStore.isPrivateMemory(privacy, assistantId, it.path)) &&
                    (track == null || (metas[it.path]?.track ?: MemoryTrack.FACT) == track)
            }
            toolOutput {
                put("files", buildJsonArray {
                    files.forEach { file ->
                        add(buildJsonObject {
                            val meta = metas[file.path]
                            val fileTrack = meta?.track ?: MemoryTrack.FACT
                            put("path", file.path)
                            put("size", file.content.toByteArray().size)
                            put("updated_at", Instant.ofEpochMilli(file.updatedAt).toString())
                            put("track", fileTrack.id)
                            if (fileTrack == MemoryTrack.EMOTION) {
                                put("valence", meta?.valence ?: 0f)
                                put("arousal", meta?.arousal ?: 0f)
                                put("emotion", EmotionTagger.label(meta?.valence ?: 0f, meta?.arousal ?: 0f))
                            }
                        })
                    }
                })
            }
        }
    ),
)

/** 这次工具调用成功改动的记忆文件路径；不是写工具、还没执行或写入被拒绝时返回 null */
fun UIMessagePart.Tool.memoryWritePath(): String? {
    if (toolName !in MemoryToolNames.WRITES || !isExecuted) return null
    val result = runCatching {
        Json.parseToJsonElement(output.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
    }.getOrNull() as? JsonObject ?: return null
    if ("error" in result) return null
    // 待审记忆还没进记忆库，不算本轮改动的记忆文件
    if ((result["pending"] as? JsonPrimitive)?.contentOrNull == "true") return null
    return (result["path"] as? JsonPrimitive)?.contentOrNull
}

private fun stringSchema(description: String) = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun numberSchema(description: String) = buildJsonObject {
    put("type", "number")
    put("description", description)
}

private fun JsonElement.string(key: String): String =
    (jsonObject[key] as? JsonPrimitive)?.contentOrNull ?: error("$key is required")

private fun JsonElement.stringOrNull(key: String): String? =
    (jsonObject[key] as? JsonPrimitive)?.contentOrNull

private fun JsonElement.floatOrNull(key: String): Float? =
    (jsonObject[key] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull()

private fun toolOutput(builder: JsonObjectBuilder.() -> Unit): List<UIMessagePart> =
    listOf(UIMessagePart.Text(buildJsonObject(builder).toString()))

private fun forbiddenMessage(content: String): String? {
    val forbidden = findForbiddenMemoryContent(content) ?: return null
    return "Refused: the content looks like it contains $forbidden, which is never stored in memory. " +
        "Leave it out, and tell the user in one sentence that it cannot be saved."
}

private fun invalidPathMessage(path: String): String =
    "Invalid path \"$path\". Use an absolute path ending in .md, e.g. /topics/food.md."

private fun me.rerere.rikkahub.data.memory.PendingMemory.toToolOutput(): List<UIMessagePart> = toolOutput {
    put("path", path)
    put("pending", true)
    put("pending_id", id)
    put("mode", mode)
    put("track", track)
    put("message", "这条记忆已进入用户待审队列，用户通过后才会成为正式记忆；请如实告诉用户在记忆库的待审列表里确认。")
}

private inline fun guarded(content: String, write: () -> MemoryWriteResult): MemoryWriteResult {
    val forbidden = forbiddenMessage(content) ?: return write()
    return MemoryWriteResult.Rejected(forbidden)
}

// 冲突时带上最新内容和版本，模型可以在同一轮里合并后重试
private fun MemoryWriteResult.toToolOutput(path: String): List<UIMessagePart> = toolOutput {
    when (val result = this@toToolOutput) {
        is MemoryWriteResult.Success -> {
            val file = result.file
            put("path", file?.path ?: path)
            if (file != null) put("version", file.version) else put("deleted", true)
        }

        is MemoryWriteResult.Conflict -> putConflict(path, result.current)
        is MemoryWriteResult.Rejected -> put("error", result.reason)
    }
}

private fun JsonObjectBuilder.putConflict(path: String, current: MemoryFile?) {
    if (current == null) {
        put(
            "error",
            "$path does not exist. Create it with ${MemoryToolNames.WRITE} and " +
                "if_version=\"${MemoryRepository.NEW_FILE_VERSION}\"."
        )
        return
    }
    put(
        "error",
        "Version conflict: $path already exists or has changed since you read it. " +
            "Merge your change into current_content and retry with current_version."
    )
    put("current_version", current.version)
    put("current_content", current.content)
}
