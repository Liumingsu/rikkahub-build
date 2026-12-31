package me.rerere.rikkahub.data.ai.tools.continuity

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.continuity.ContinuityMemoryFormat
import me.rerere.rikkahub.data.continuity.ContinuityMemoryLayer
import me.rerere.rikkahub.data.continuity.ContinuityMemoryStatusResult
import me.rerere.rikkahub.data.continuity.ContinuityMemoryStore
import me.rerere.rikkahub.data.continuity.ContinuityMemorySync
import me.rerere.rikkahub.data.continuity.ContinuityMemoryText
import me.rerere.rikkahub.data.continuity.ContinuityMemoryTokens
import me.rerere.rikkahub.data.continuity.ContinuityMemoryUpdateResult
import me.rerere.rikkahub.data.continuity.ContinuityNoteDeleteResult
import me.rerere.rikkahub.data.continuity.ContinuityNoteUpdateResult
import me.rerere.rikkahub.data.continuity.ContinuitySelfNoteEntry
import me.rerere.rikkahub.data.continuity.ContinuitySelfNoteLine
import me.rerere.rikkahub.data.continuity.ContinuityStatus
import java.util.Locale

/**
 * Continuity 同源记忆系统的六个私人记忆工具（读写作都走本机主库 `continuity_memory.db`）。
 *
 * - `write_memory` / `update_memory`：三层记忆（experience / deep / intimate）。
 * - `write_letter` / `read_letters`：信件（独立表）。
 * - `write_self_note` / `read_self_notes`：Continuity 自我观察（九条线）。
 *
 * 每次写入/修改/归档/删除成功后调用 [ContinuityMemorySync.trigger]：低频后台备份到云端，
 * 不阻塞工具返回。跨 character 的 id 一律查不到/改不到（Store 的每条 SQL 都带 character 条件）。
 * 返回都是纯文本，不向模型暴露内部结构化字段。
 */

private val MEMORY_LAYER_WIRES: List<String> = ContinuityMemoryLayer.wires()
private val SELF_NOTE_LINE_WIRES: List<String> = ContinuitySelfNoteLine.wires()

private const val DEFAULT_LETTER_LIMIT = 5
private const val MAX_LETTER_LIMIT = 20
private const val MAX_LIST_LETTER_CODEPOINTS = 4000
private const val MAX_SINGLE_LETTER_CODEPOINTS = 16000

private const val DEFAULT_NOTES_RECENT_LIMIT = 15
private const val DEFAULT_NOTES_SEARCH_LIMIT = 8
private const val DEFAULT_NOTES_RANGE_LIMIT = 50
private const val MAX_NOTES_LIMIT = 100
private const val MAX_NOTE_OUTPUT_CODEPOINTS = 4000
private const val SUMMARY_PREVIEW_CODEPOINTS = 60

private val NUMBER_QUERY = Regex("^\\d+$")
private val RANGE_QUERY = Regex("^(\\d+)\\s*[-~—–到至]\\s*(\\d+)$")

/** 构建六个 Continuity 私人记忆工具。 */
fun buildContinuityMemoryTools(
    context: Context,
    character: String,
    conversationId: String? = null,
): List<Tool> = listOf(
    writeMemoryTool(context, character, conversationId),
    updateMemoryTool(context, character),
    writeLetterTool(context, character),
    readLettersTool(context, character),
    writeSelfNoteTool(context, character),
    readSelfNotesTool(context, character),
)

// ---------------------------------------------------------------------------
// write_memory
// ---------------------------------------------------------------------------

private fun writeMemoryTool(context: Context, character: String, conversationId: String?) = Tool(
    name = "write_memory",
    description = "把一段本机记忆写进主记忆库（本机是主库，云端只做定时备份）。记忆只有三层：experience=发生过的事（默认）、deep=核心/身份/关系、intimate=亲密/身体/感官；碎片、日记、梦、游玩等文体用 tags 标记，不要另开层。写成功后返回 #编号，可用 update_memory 修改/归档/删除。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("content", cmStringSchema("记忆正文（必填），写完整的事实或感受。"))
                put("layer", cmEnumSchema("可选层级，默认 experience。", MEMORY_LAYER_WIRES))
                put("tags", cmStringOrArraySchema("可选标签：字符串（逗号分隔）或字符串数组，例如「梦」「游玩」。"))
                put("happened_at", cmStringSchema("可选：发生时间，如 2026-12-31 或 2026-12-31 20:30；不传按现在。"))
                put("mood", cmStringSchema("可选：一个词的心情。"))
            },
            required = listOf("content")
        )
    },
    execute = { args ->
        runContinuityTool {
            val content = cmArgString(args, "content")?.trim().orEmpty()
            if (content.isEmpty()) return@runContinuityTool "写入失败：content 不能为空。"
            val layerRaw = cmArgString(args, "layer")?.trim().orEmpty()
            val layer = if (layerRaw.isEmpty()) {
                ContinuityMemoryLayer.EXPERIENCE
            } else {
                ContinuityMemoryLayer.fromWire(layerRaw)
                    ?: return@runContinuityTool "写入失败：layer 只能是 experience / deep / intimate。"
            }
            val tags = cmArgTags(args, "tags")
            val happenedAt = cmArgString(args, "happened_at")?.trim().orEmpty()
            val mood = cmArgString(args, "mood")?.trim().orEmpty()
            val id = ContinuityMemoryStore.createMemory(
                context = context,
                character = character,
                content = content,
                layer = layer,
                tags = tags,
                happenedAt = happenedAt,
                mood = mood,
                conversationId = conversationId,
            )
            ContinuityMemorySync.trigger(context, character)
            "记住了。 #$id · ${layer.wire}（用 update_memory id=$id 可以修改、归档或删除）"
        }
    },
)

// ---------------------------------------------------------------------------
// update_memory
// ---------------------------------------------------------------------------

private fun updateMemoryTool(context: Context, character: String) = Tool(
    name = "update_memory",
    description = "修改、归档或删除本机的一条记忆（按 #编号）。action=update（默认）只改传入的字段；action=archive 归档；action=delete 软删除。旧版本保留在修订记录里。只能操作当前角色自己的记忆；记错了、过时了请改原来那条，不要另写一条新的。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", cmIntegerSchema("记忆编号（#后面的数字），必填。"))
                put("action", cmEnumSchema("动作：update=修改（默认）/ archive=归档 / delete=删除。", listOf("update", "archive", "delete")))
                put("content", cmStringSchema("新的完整正文；不改就不传。"))
                put("layer", cmEnumSchema("新的层级；不改就不传。", MEMORY_LAYER_WIRES))
                put("tags", cmStringOrArraySchema("新的标签（整体替换）；不改就不传。"))
                put("happened_at", cmStringSchema("新的发生时间；不改就不传。"))
                put("mood", cmStringSchema("新的心情；不改就不传。"))
            },
            required = listOf("id")
        )
    },
    execute = { args ->
        runContinuityTool {
            val id = cmArgLong(args, "id")
            if (id == null || id <= 0L) return@runContinuityTool "操作失败：没有给出有效的记忆 id。"
            val ch = character.trim()
            if (ch.isEmpty()) return@runContinuityTool "操作失败：没有指定角色。"
            val action = cmArgString(args, "action")?.trim()?.lowercase(Locale.ROOT).orEmpty().ifEmpty { "update" }
            when (action) {
                "delete", "archive" -> {
                    val target = if (action == "archive") ContinuityStatus.ARCHIVED else ContinuityStatus.DELETED
                    when (val res = ContinuityMemoryStore.changeMemoryStatus(context, ch, id, target)) {
                        is ContinuityMemoryStatusResult.Changed -> {
                            ContinuityMemorySync.trigger(context, ch)
                            if (action == "archive") "已归档记忆 #$id。" else "已删除记忆 #$id（软删除，修订记录仍保留）。"
                        }
                        is ContinuityMemoryStatusResult.NoChange -> {
                            if (action == "archive") "记忆 #$id 已经归档过了。" else "记忆 #$id 已经是删除状态。"
                        }
                        is ContinuityMemoryStatusResult.NotFound ->
                            "操作失败：没有找到属于当前角色的记忆 #$id。"
                        is ContinuityMemoryStatusResult.InvalidState ->
                            if (target == ContinuityStatus.DELETED && res.status == ContinuityStatus.DELETED) {
                                "记忆 #$id 已经是删除状态。"
                            } else {
                                "操作失败：记忆 #$id 当前是${ContinuityStatus.label(res.status)}状态，不能执行 $action。"
                            }
                    }
                }
                "update" -> {
                    val hasContent = args.jsonObject.containsKey("content")
                    val hasLayer = args.jsonObject.containsKey("layer")
                    val hasTags = args.jsonObject.containsKey("tags")
                    val hasHappenedAt = args.jsonObject.containsKey("happened_at")
                    val hasMood = args.jsonObject.containsKey("mood")
                    if (!hasContent && !hasLayer && !hasTags && !hasHappenedAt && !hasMood) {
                        return@runContinuityTool "修改失败：没有要改的内容（content / layer / tags / happened_at / mood 至少给一个）。"
                    }
                    val content = if (hasContent) cmArgString(args, "content")?.trim() else null
                    if (hasContent && content.isNullOrEmpty()) {
                        return@runContinuityTool "修改失败：content 不能为空。"
                    }
                    val layer = if (hasLayer) {
                        ContinuityMemoryLayer.fromWire(cmArgString(args, "layer"))
                            ?: return@runContinuityTool "修改失败：layer 只能是 experience / deep / intimate。"
                    } else {
                        null
                    }
                    val tags = if (hasTags) cmArgTags(args, "tags") else null
                    val happenedAt = if (hasHappenedAt) cmArgString(args, "happened_at")?.trim().orEmpty() else null
                    val mood = if (hasMood) cmArgString(args, "mood")?.trim().orEmpty() else null
                    when (
                        val res = ContinuityMemoryStore.updateMemory(
                            context = context,
                            character = ch,
                            id = id,
                            content = content,
                            layer = layer,
                            tags = tags,
                            happenedAt = happenedAt,
                            mood = mood,
                        )
                    ) {
                        is ContinuityMemoryUpdateResult.Updated -> {
                            ContinuityMemorySync.trigger(context, ch)
                            "已修改记忆 #$id（${res.entry.layer.wire}）。"
                        }
                        is ContinuityMemoryUpdateResult.NotFound ->
                            "修改失败：没有找到属于当前角色的记忆 #$id。"
                        is ContinuityMemoryUpdateResult.NotActive ->
                            "修改失败：记忆 #$id 当前是${ContinuityStatus.label(res.status)}状态，不能修改；只能修改正常状态的记忆。"
                        is ContinuityMemoryUpdateResult.NoChanges ->
                            "没有改动：给出的内容和原来一样（#$id）。"
                        is ContinuityMemoryUpdateResult.Invalid ->
                            "修改失败：${res.message}"
                    }
                }
                else -> "操作失败：action 只能是 update / archive / delete。"
            }
        }
    },
)

// ---------------------------------------------------------------------------
// write_letter
// ---------------------------------------------------------------------------

private fun writeLetterTool(context: Context, character: String) = Tool(
    name = "write_letter",
    description = "写一封本机信件，存进信件箱（与记忆分表保存）。适合想对先生说的话、想留到以后拆开的信。content 必填，可选信纸/花等；写完返回 #编号，可用 read_letters 读。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("content", cmStringSchema("信件正文（必填）。"))
                put("stationery", cmStringSchema("可选：信纸样式，如「月光」「旧信纸」。"))
                put("flower", cmStringSchema("可选：随信的花，如「白玫瑰」。"))
                put("tags", cmStringOrArraySchema("可选：标签。"))
            },
            required = listOf("content")
        )
    },
    execute = { args ->
        runContinuityTool {
            val content = cmArgString(args, "content")?.trim().orEmpty()
            if (content.isEmpty()) return@runContinuityTool "写信失败：content 不能为空。"
            val stationery = cmArgString(args, "stationery")?.trim().orEmpty()
            val flower = cmArgString(args, "flower")?.trim().orEmpty()
            val tags = cmArgTags(args, "tags")
            val id = ContinuityMemoryStore.createLetter(
                context = context,
                character = character,
                content = content,
                stationery = stationery,
                flower = flower,
                tags = tags,
            )
            ContinuityMemorySync.trigger(context, character)
            buildString {
                append("信已写好，放进信件箱了。 #$id")
                if (stationery.isNotEmpty()) append(" · 信纸：$stationery")
                if (flower.isNotEmpty()) append(" · 花：$flower")
            }
        }
    },
)

// ---------------------------------------------------------------------------
// read_letters
// ---------------------------------------------------------------------------

private fun readLettersTool(context: Context, character: String) = Tool(
    name = "read_letters",
    description = "打开信件箱读自己写的信。按时间倒序返回（#编号 · 时间 · 信纸/花）与正文；可用 id 只看一封，unread=true 只看未读，limit 控制数量。读过的信会标记为已读。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("limit", cmIntegerSchema("最多读几封（默认 5，最多 20）。"))
                put("id", cmIntegerSchema("可选：只看某一封的编号（#后面的数字）。"))
                put("unread", cmBooleanSchema("可选：true=只看未读的信。"))
            }
        )
    },
    execute = { args ->
        runContinuityTool {
            val ch = character.trim()
            if (ch.isEmpty()) return@runContinuityTool "读取失败：没有指定角色。"
            val id = cmArgLong(args, "id")?.takeIf { it > 0L }
            val unreadOnly = cmArgBool(args, "unread") == true && id == null
            val limit = (cmArgInt(args, "limit") ?: DEFAULT_LETTER_LIMIT).coerceIn(1, MAX_LETTER_LIMIT)
            val letters = ContinuityMemoryStore.listLetters(
                context = context,
                character = ch,
                limit = if (id != null) 1 else limit,
                id = id,
                unreadOnly = unreadOnly,
            )
            if (letters.isEmpty()) {
                return@runContinuityTool when {
                    id != null -> "没有找到属于当前角色的信件 #$id。"
                    unreadOnly -> "信件箱里没有未读的信。"
                    else -> "信件箱里还没有信。"
                }
            }
            val unreadIds = letters.filter { !it.isRead }.map { it.id }
            if (unreadIds.isNotEmpty()) {
                ContinuityMemoryStore.markLettersRead(context, ch, unreadIds)
                ContinuityMemorySync.trigger(context, ch)
            }
            val cap = if (id != null) MAX_SINGLE_LETTER_CODEPOINTS else MAX_LIST_LETTER_CODEPOINTS
            buildString {
                when {
                    id != null -> appendLine("信件 #$id：")
                    unreadOnly -> appendLine("未读的信（共 ${letters.size} 封，按时间倒序）：")
                    else -> appendLine("信件箱（按时间倒序，显示 ${letters.size} 封）：")
                }
                letters.forEachIndexed { index, letter ->
                    if (index > 0) appendLine()
                    append("[#${letter.id} · ${ContinuityMemoryFormat.formatDateTime(letter.createdAt)}")
                    if (!letter.isRead) append(" · 未读")
                    if (letter.stationery.isNotBlank()) append(" · 信纸：${letter.stationery}")
                    if (letter.flower.isNotBlank()) append(" · 花：${letter.flower}")
                    appendLine("]")
                    appendLine(ContinuityMemoryText.takeCodePoints(letter.content, cap, "\n…（信较长，已截断）"))
                }
            }.trimEnd()
        }
    },
)

// ---------------------------------------------------------------------------
// write_self_note
// ---------------------------------------------------------------------------

private fun writeSelfNoteTool(context: Context, character: String) = Tool(
    name = "write_self_note",
    description = "写、改或删一条 Continuity 自我观察（给自己留的观察，不是给先生看的日记）。九条线：discernment / shape / perception / pattern / solitude / memory / desire / aesthetics / ethics。默认 action=write 新建（content、line 必填，可选 stimulus、cross_lines）；action=update 用 note_id 改（至少给 content / line / stimulus / cross_lines 之一）；action=delete 用 note_id 删除。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("action", cmEnumSchema("动作：write=新建（默认）/ update=修改 / delete=删除。", listOf("write", "update", "delete")))
                put("note_id", cmIntegerSchema("update/delete 时必填：观察编号（#后面的数字）。"))
                put("content", cmStringSchema("观察正文；write 必填，update 时可选。"))
                put("line", cmEnumSchema("九条线之一；write 必填。", SELF_NOTE_LINE_WIRES))
                put("stimulus", cmStringSchema("可选：触发这条观察的由头/材料。"))
                put("cross_lines", cmStringOrArraySchema("可选：交叉的线，字符串（逗号分隔）或字符串数组，取值同 line。"))
            }
        )
    },
    execute = { args ->
        runContinuityTool {
            val ch = character.trim()
            if (ch.isEmpty()) return@runContinuityTool "操作失败：没有指定角色。"
            val action = cmArgString(args, "action")?.trim()?.lowercase(Locale.ROOT).orEmpty().ifEmpty { "write" }
            when (action) {
                "write" -> {
                    val content = cmArgString(args, "content")?.trim().orEmpty()
                    if (content.isEmpty()) return@runContinuityTool "写入失败：content 不能为空。"
                    val lineRaw = cmArgString(args, "line")?.trim().orEmpty()
                    if (lineRaw.isEmpty()) {
                        return@runContinuityTool "写入失败：line 必填，只能是九条线之一：${SELF_NOTE_LINE_WIRES.joinToString(" / ")}。"
                    }
                    val line = ContinuitySelfNoteLine.fromWire(lineRaw)
                        ?: return@runContinuityTool "写入失败：line 只能是九条线之一：${SELF_NOTE_LINE_WIRES.joinToString(" / ")}。"
                    val stimulus = cmArgString(args, "stimulus")?.trim().orEmpty()
                    val parsed = cmParseLines(args, "cross_lines")
                    if (parsed.invalid.isNotEmpty()) {
                        return@runContinuityTool "写入失败：cross_lines 里的 ${parsed.invalid.joinToString("、")} 不是九条线之一。"
                    }
                    val id = ContinuityMemoryStore.createSelfNote(
                        context = context,
                        character = ch,
                        line = line,
                        content = content,
                        stimulus = stimulus,
                        crossLines = parsed.lines,
                    )
                    val total = ContinuityMemoryStore.countSelfNotes(context, ch)
                    ContinuityMemorySync.trigger(context, ch)
                    "Noted. #$id · ${line.wire} ($total notes in total. Use note_id=$id to update/delete this one.)"
                }
                "update" -> {
                    val noteId = cmArgLong(args, "note_id")
                    if (noteId == null || noteId <= 0L) return@runContinuityTool "修改失败：没有给出有效的 note_id（要改的观察编号）。"
                    val hasContent = args.jsonObject.containsKey("content")
                    val hasLine = args.jsonObject.containsKey("line")
                    val hasStimulus = args.jsonObject.containsKey("stimulus")
                    val hasCross = args.jsonObject.containsKey("cross_lines")
                    if (!hasContent && !hasLine && !hasStimulus && !hasCross) {
                        return@runContinuityTool "修改失败：没有要改的内容（content / line / stimulus / cross_lines 至少给一个）。"
                    }
                    val content = if (hasContent) cmArgString(args, "content")?.trim() else null
                    if (hasContent && content.isNullOrEmpty()) {
                        return@runContinuityTool "修改失败：content 不能为空。"
                    }
                    val line = if (hasLine) {
                        ContinuitySelfNoteLine.fromWire(cmArgString(args, "line"))
                            ?: return@runContinuityTool "修改失败：line 只能是九条线之一：${SELF_NOTE_LINE_WIRES.joinToString(" / ")}。"
                    } else {
                        null
                    }
                    val stimulus = if (hasStimulus) cmArgString(args, "stimulus")?.trim().orEmpty() else null
                    val crossLines = if (hasCross) {
                        val parsed = cmParseLines(args, "cross_lines")
                        if (parsed.invalid.isNotEmpty()) {
                            return@runContinuityTool "修改失败：cross_lines 里的 ${parsed.invalid.joinToString("、")} 不是九条线之一。"
                        }
                        parsed.lines
                    } else {
                        null
                    }
                    when (
                        val res = ContinuityMemoryStore.updateSelfNote(
                            context = context,
                            character = ch,
                            noteId = noteId,
                            content = content,
                            line = line,
                            stimulus = stimulus,
                            crossLines = crossLines,
                        )
                    ) {
                        is ContinuityNoteUpdateResult.Updated -> {
                            ContinuityMemorySync.trigger(context, ch)
                            "已更新观察 #${res.entry.id} · ${res.entry.line.wire}。"
                        }
                        is ContinuityNoteUpdateResult.NotFound ->
                            "修改失败：没有找到属于当前角色的观察 #$noteId。"
                        is ContinuityNoteUpdateResult.NotActive ->
                            "修改失败：观察 #$noteId 当前是${ContinuityStatus.label(res.status)}状态，不能修改。"
                        is ContinuityNoteUpdateResult.NoChanges ->
                            "没有改动：没有传入要改的内容（#$noteId）。"
                        is ContinuityNoteUpdateResult.Invalid ->
                            "修改失败：${res.message}"
                    }
                }
                "delete" -> {
                    val noteId = cmArgLong(args, "note_id")
                    if (noteId == null || noteId <= 0L) return@runContinuityTool "删除失败：没有给出有效的 note_id（要删的观察编号）。"
                    when (val res = ContinuityMemoryStore.deleteSelfNote(context, ch, noteId)) {
                        is ContinuityNoteDeleteResult.Deleted -> {
                            ContinuityMemorySync.trigger(context, ch)
                            "已删除观察 #${res.entry.id}（还剩 ${res.remaining} 条）。"
                        }
                        is ContinuityNoteDeleteResult.NotFound ->
                            "删除失败：没有找到属于当前角色的观察 #$noteId。"
                        is ContinuityNoteDeleteResult.NotActive ->
                            "删除失败：观察 #$noteId 当前是${ContinuityStatus.label(res.status)}状态，已经不在可删除范围内。"
                    }
                }
                else -> "操作失败：action 只能是 write / update / delete。"
            }
        }
    },
)

// ---------------------------------------------------------------------------
// read_self_notes
// ---------------------------------------------------------------------------

private fun readSelfNotesTool(context: Context, character: String) = Tool(
    name = "read_self_notes",
    description = "读自己的 Continuity 自我观察（九条线）。query 可以直接传编号（如 \"12\"）、范围（如 \"186-196\"）或关键词；不传 query 返回总数 + 最近摘要列表。可按 line（主线）和 cross_line（交叉线）过滤，limit 控制条数。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", cmStringSchema("可选：编号（\"12\"）、范围（\"186-196\"）、或关键词；不传则返回总数与最近摘要。"))
                put("line", cmEnumSchema("可选：只看某一条线。", SELF_NOTE_LINE_WIRES))
                put("cross_line", cmEnumSchema("可选：只看交叉线里包含某条线的观察。", SELF_NOTE_LINE_WIRES))
                put("limit", cmIntegerSchema("可选：最多返回几条（默认：最近 15 / 关键词 8 / 范围 50）。"))
                put("mode", cmEnumSchema("可选兼容参数：all / range；通常不用传，行为由 query 自动判断。", listOf("all", "range")))
            }
        )
    },
    execute = { args ->
        runContinuityTool {
            val ch = character.trim()
            if (ch.isEmpty()) return@runContinuityTool "读取失败：没有指定角色。"
            val lineFilter = cmArgString(args, "line")?.trim().orEmpty().takeIf { it.isNotEmpty() }?.let {
                ContinuitySelfNoteLine.fromWire(it)
                    ?: return@runContinuityTool "读取失败：line 只能是九条线之一：${SELF_NOTE_LINE_WIRES.joinToString(" / ")}。"
            }
            val crossFilter = cmArgString(args, "cross_line")?.trim().orEmpty().takeIf { it.isNotEmpty() }?.let {
                ContinuitySelfNoteLine.fromWire(it)
                    ?: return@runContinuityTool "读取失败：cross_line 只能是九条线之一：${SELF_NOTE_LINE_WIRES.joinToString(" / ")}。"
            }
            val limitArg = cmArgInt(args, "limit")?.takeIf { it > 0 }
            val all = ContinuityMemoryStore.listSelfNotes(context, ch, includeDeleted = false)
            val total = all.size
            if (total == 0) return@runContinuityTool "还没有自我观察记录。"
            val filtered = all.filter { note ->
                (lineFilter == null || note.line == lineFilter) &&
                    (crossFilter == null || note.crossLines.contains(crossFilter))
            }
            val desc = filterDesc(lineFilter, crossFilter)
            val filterSuffix = if (desc.isEmpty()) "" else "（已按 $desc 筛选）"
            val rawQuery = cmArgString(args, "query")?.trim().orEmpty().trimStart('#').trim()
            when {
                rawQuery.isEmpty() -> {
                    if (filtered.isEmpty()) {
                        return@runContinuityTool "没有符合条件的自我观察$filterSuffix；全部共 $total 条。"
                    }
                    val limit = (limitArg ?: DEFAULT_NOTES_RECENT_LIMIT).coerceIn(1, MAX_NOTES_LIMIT)
                    val shown = filtered.sortedWith(
                        compareByDescending<ContinuitySelfNoteEntry> { it.updatedAt }.thenByDescending { it.id }
                    ).take(limit)
                    buildString {
                        if (desc.isEmpty()) {
                            appendLine("自我观察共 $total 条（九线）；这是最近更新的 ${shown.size} 条摘要：")
                        } else {
                            appendLine("自我观察共 $total 条，按 $desc 筛选后有 ${filtered.size} 条；这是最近更新的 ${shown.size} 条摘要：")
                        }
                        shown.forEach { note ->
                            appendLine("- ${noteHeader(note)} ${notePreview(note)}")
                        }
                        append("用 query=\"编号\"、query=\"起始-结束\" 或 query=\"关键词\" 查看正文。")
                    }
                }
                NUMBER_QUERY.matches(rawQuery) -> {
                    val wantId = rawQuery.toLongOrNull()
                    val note = filtered.firstOrNull { it.id == wantId }
                    if (note == null) {
                        "没有找到编号 #$rawQuery 的自我观察$filterSuffix。"
                    } else {
                        formatSelfNoteFull(note)
                    }
                }
                RANGE_QUERY.matches(rawQuery) -> {
                    val match = RANGE_QUERY.matchEntire(rawQuery)
                    val a = match?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                    val b = match?.groupValues?.getOrNull(2)?.toLongOrNull() ?: 0L
                    val lo = minOf(a, b)
                    val hi = maxOf(a, b)
                    val hits = filtered.filter { it.id in lo..hi }.sortedBy { it.id }
                    if (hits.isEmpty()) {
                        return@runContinuityTool "编号 #$lo-#$hi 范围内没有自我观察$filterSuffix。"
                    }
                    val limit = (limitArg ?: DEFAULT_NOTES_RANGE_LIMIT).coerceIn(1, MAX_NOTES_LIMIT)
                    val shown = hits.take(limit)
                    buildString {
                        appendLine("自我观察 #$lo-#$hi（共 ${hits.size} 条，显示 ${shown.size} 条）：")
                        shown.forEachIndexed { index, note ->
                            if (index > 0) appendLine()
                            appendLine(formatSelfNoteFull(note))
                        }
                        if (hits.size > shown.size) {
                            append("（还有 ${hits.size - shown.size} 条未显示，可缩小范围或调大 limit。）")
                        }
                    }.trimEnd()
                }
                else -> {
                    val tokens = ContinuityMemoryTokens.tokenize(rawQuery)
                    if (tokens.isEmpty()) {
                        return@runContinuityTool "搜索词太短，无法检索。请用关键词、编号或范围。"
                    }
                    val scored = filtered.mapNotNull { note ->
                        val haystack = buildString {
                            append(note.content).append(' ')
                            append(note.stimulus).append(' ')
                            append(note.line.wire).append(' ')
                            note.crossLines.forEach { append(it.wire).append(' ') }
                            note.tags.forEach { append(it).append(' ') }
                        }.lowercase(Locale.ROOT)
                        val tokenSet = ContinuityMemoryTokens.tokenize(haystack).toHashSet()
                        val matched = tokens.count { token -> tokenSet.contains(token) || haystack.contains(token) }
                        if (matched <= 0) null else note to matched
                    }.sortedWith(
                        compareByDescending<Pair<ContinuitySelfNoteEntry, Int>> { it.second }
                            .thenByDescending { it.first.updatedAt }
                            .thenByDescending { it.first.id }
                    )
                    if (scored.isEmpty()) {
                        return@runContinuityTool "没有找到包含「$rawQuery」的自我观察$filterSuffix。"
                    }
                    val limit = (limitArg ?: DEFAULT_NOTES_SEARCH_LIMIT).coerceIn(1, MAX_NOTES_LIMIT)
                    val shown = scored.take(limit)
                    buildString {
                        appendLine("自我观察搜索「$rawQuery」（匹配 ${scored.size} 条，显示 ${shown.size} 条）$filterSuffix：")
                        shown.forEachIndexed { index, (note, _) ->
                            if (index > 0) appendLine()
                            appendLine(formatSelfNoteFull(note))
                        }
                        if (scored.size > shown.size) {
                            append("（还有 ${scored.size - shown.size} 条未显示，可用更具体的关键词或调大 limit。）")
                        }
                    }.trimEnd()
                }
            }
        }
    },
)

// ---------------------------------------------------------------------------
// 结果格式化
// ---------------------------------------------------------------------------

private fun noteHeader(note: ContinuitySelfNoteEntry): String {
    val millis = if (note.createdAt > 0L) note.createdAt else note.updatedAt
    return "[#${note.id} · ${ContinuityMemoryFormat.formatDate(millis)} · ${note.line.wire}]"
}

private fun notePreview(note: ContinuitySelfNoteEntry): String {
    val preview = ContinuityMemoryText.deriveSummary(note.content, SUMMARY_PREVIEW_CODEPOINTS)
    val extra = buildString {
        if (note.stimulus.isNotBlank()) append(" · 由头：${ContinuityMemoryText.deriveSummary(note.stimulus, 24)}")
        if (note.crossLines.isNotEmpty()) append(" · 交叉线：${note.crossLines.joinToString(",") { it.wire }}")
    }
    return preview + extra
}

private fun formatSelfNoteEntry(note: ContinuitySelfNoteEntry): String = buildString {
    append(noteHeader(note))
    append('\n')
    if (note.stimulus.isNotBlank()) {
        append("stimulus: ")
        appendLine(ContinuityMemoryText.takeCodePoints(note.stimulus, 500, "…"))
    }
    append(ContinuityMemoryText.takeCodePoints(note.content, MAX_NOTE_OUTPUT_CODEPOINTS, "\n…（内容较长，已截断）"))
    if (note.crossLines.isNotEmpty()) {
        append('\n')
        append("交叉线: ${note.crossLines.joinToString(", ") { it.wire }}")
    }
}

private fun formatSelfNoteFull(note: ContinuitySelfNoteEntry): String = formatSelfNoteEntry(note)

private fun filterDesc(line: ContinuitySelfNoteLine?, cross: ContinuitySelfNoteLine?): String =
    listOfNotNull(
        line?.let { "line=${it.wire}" },
        cross?.let { "cross_line=${it.wire}" },
    ).joinToString(" · ")

// ---------------------------------------------------------------------------
// 参数解析 / schema
// ---------------------------------------------------------------------------

private data class ParsedLines(
    val lines: List<ContinuitySelfNoteLine>,
    val invalid: List<String>,
)

private fun cmParseLines(args: JsonElement, key: String): ParsedLines {
    val raw = args.jsonObject[key] ?: return ParsedLines(emptyList(), emptyList())
    val pieces: List<String> = when (raw) {
        is JsonArray -> raw.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter { it.isNotEmpty() }
        is JsonPrimitive -> {
            val text = raw.contentOrNull.orEmpty().trim()
            if (text.isEmpty()) {
                emptyList()
            } else {
                val parsedArray = if (text.startsWith("[")) {
                    runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonArray
                } else {
                    null
                }
                if (parsedArray != null) {
                    parsedArray.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter { it.isNotEmpty() }
                } else {
                    cmSplitLineText(text)
                }
            }
        }
        else -> emptyList()
    }
    val valid = ArrayList<ContinuitySelfNoteLine>()
    val invalid = ArrayList<String>()
    for (piece in pieces) {
        val line = ContinuitySelfNoteLine.fromWire(piece)
        if (line == null) {
            if (!invalid.contains(piece)) invalid.add(piece)
        } else if (!valid.contains(line)) {
            valid.add(line)
        }
    }
    return ParsedLines(valid, invalid)
}

private fun cmSplitLineText(text: String): List<String> =
    text.split(',', '，', '、', ';', '；', ' ', '\n', '\t').map { it.trim() }.filter { it.isNotEmpty() }

private fun cmArgString(args: JsonElement, key: String): String? =
    (args.jsonObject[key] as? JsonPrimitive)?.contentOrNull

private fun cmArgInt(args: JsonElement, key: String): Int? =
    (args.jsonObject[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()

private fun cmArgLong(args: JsonElement, key: String): Long? =
    (args.jsonObject[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toLongOrNull()

private fun cmArgBool(args: JsonElement, key: String): Boolean? =
    (args.jsonObject[key] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase(Locale.ROOT)?.let {
        when (it) {
            "true", "1", "yes", "是" -> true
            "false", "0", "no", "否" -> false
            else -> null
        }
    }

private fun cmArgTags(args: JsonElement, key: String): List<String> {
    val raw = args.jsonObject[key] ?: return emptyList()
    return when (raw) {
        is JsonArray -> raw.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter { it.isNotEmpty() }
        is JsonPrimitive -> {
            val text = raw.contentOrNull.orEmpty().trim()
            if (text.isEmpty()) {
                emptyList()
            } else if (text.startsWith("[")) {
                val parsed = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonArray
                if (parsed != null) {
                    parsed.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter { it.isNotEmpty() }
                } else {
                    ContinuityMemoryText.splitTags(text)
                }
            } else {
                ContinuityMemoryText.splitTags(text)
            }
        }
        else -> emptyList()
    }
}

private fun cmStringSchema(description: String) = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun cmIntegerSchema(description: String) = buildJsonObject {
    put("type", "integer")
    put("description", description)
}

private fun cmBooleanSchema(description: String) = buildJsonObject {
    put("type", "boolean")
    put("description", description)
}

private fun cmEnumSchema(description: String, values: List<String>) = buildJsonObject {
    put("type", "string")
    put("description", description)
    put("enum", buildJsonArray { values.forEach { add(JsonPrimitive(it)) } })
}

private fun cmStringOrArraySchema(description: String) = buildJsonObject {
    put("description", description)
    put(
        "anyOf",
        buildJsonArray {
            add(
                buildJsonObject {
                    put("type", "string")
                    put("description", "逗号分隔的字符串，或 JSON 数组文本")
                }
            )
            add(
                buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject { put("type", "string") })
                }
            )
        }
    )
}

private suspend fun runContinuityTool(block: suspend () -> String): List<UIMessagePart> =
    try {
        listOf(UIMessagePart.Text(block()))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        listOf(UIMessagePart.Text("记忆库操作出错：${e.message ?: "未知错误"}"))
    }
