package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.privateroom.PrivateRoomAccessStatus
import me.rerere.rikkahub.data.privateroom.PrivateRoomException
import me.rerere.rikkahub.data.privateroom.PrivateRoomPolicy
import me.rerere.rikkahub.data.privateroom.PrivateRoomRequestInfo
import me.rerere.rikkahub.data.privateroom.PrivateRoomStore
import me.rerere.rikkahub.data.privateroom.PrivateRoomStorageException

/**
 * #217 私密室受控 AI 工具（7 个）。
 *
 * 隔离契约：
 * - 每个工具都绑定构建时的 [assistantId]（房间所有者）；只能列/读/写/删自己名下记录，看不到人类本机笔记或其他助手记录。
 * - 只有人类在私密室页面显式为该助手开启权限，且解锁态未锁定/未超时，工具才执行。
 * - `private_room_requests` 只返回真实待批申请；`private_room_decide` 批准必须显式 `record_ids` 子集。
 * - 写/删走聊天原生 `needsApproval`（用户在聊天里确认后再执行）；删除不可恢复，并连带撤销相关许可。
 * - 所有失败只返回错误码与中文说明，不回显正文/密钥；不伪造申请。
 *
 * 接线（由共享文件持有者按 handoff 落地）：LocalToolOption.PrivateRoom + LocalTools.getTools 中
 * `if (options.contains(LocalToolOption.PrivateRoom) && assistant != null) tools.addAll(buildPrivateRoomTools(context, assistant.id.toString()))`。
 */
internal fun buildPrivateRoomTools(context: Context, assistantId: String): List<Tool> = listOf(
    privateRoomListTool(context, assistantId),
    privateRoomReadTool(context, assistantId),
    privateRoomWriteTool(context, assistantId),
    privateRoomDeleteTool(context, assistantId),
    privateRoomRequestsTool(context, assistantId),
    privateRoomDecideTool(context, assistantId),
    privateRoomRevokeTool(context, assistantId),
)

private fun privateRoomListTool(context: Context, assistantId: String): Tool = Tool(
    name = "private_room_list",
    description = "列出当前助手自己名下私密室笔记的标题/id/版本（不含正文，也不含人类本机笔记或其他助手的记录）。私密室必须先由人类解锁并为本助手打开开关；否则会返回错误。需要看正文再用 private_room_read。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("note", buildJsonObject {
                    put("type", "string")
                    put("description", "可选，无实际作用；本工具只列当前助手自己的记录，不能指定其他所有者")
                })
            },
            required = emptyList(),
        )
    },
    execute = {
        toolCall(context, assistantId) { r ->
            val records = r.aiList(assistantId)
            buildJsonObject {
                put("ok", true)
                put("records", buildJsonArray {
                    records.forEach { rec ->
                        add(buildJsonObject {
                            put("record_id", rec.id)
                            put("title", rec.title)
                            put("version", rec.version)
                            put("updated_at", rec.updatedAt)
                        })
                    }
                })
                put("note", "只包含当前助手自己的私密室记录，共 ${records.size} 条。")
            }.toString()
        }
    },
)

private fun privateRoomReadTool(context: Context, assistantId: String): Tool = Tool(
    name = "private_room_read",
    description = "读取当前助手自己名下的一条私密室笔记（含正文）。只能读自己的记录；读不到别人的或人类本机笔记。仅在用户确实需要你查看/引用自己的私密笔记时调用，不要在回复里原样泄露敏感正文。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("record_id", buildJsonObject {
                    put("type", "string")
                    put("description", "要读取的记录 id，必须属于当前助手（可先用 private_room_list 查看）")
                })
            },
            required = listOf("record_id"),
        )
    },
    execute = { args ->
        toolCall(context, assistantId) { r ->
            val params = args.jsonObjectOrNull()
            val recordId = params.stringOrNull("record_id").orEmpty()
            val rec = r.aiRead(assistantId, recordId)
            buildJsonObject {
                put("ok", true)
                put("record_id", rec.id)
                put("title", rec.title)
                put("body", rec.body)
                put("version", rec.version)
                put("created_at", rec.createdAt)
                put("updated_at", rec.updatedAt)
            }.toString()
        }
    },
)

private fun privateRoomWriteTool(context: Context, assistantId: String): Tool = Tool(
    name = "private_room_write",
    description = "在当前助手自己名下的私密室创建一条新笔记，或更新自己已有的一条笔记（传入 record_id 表示更新）。不能写入人类本机笔记或其他助手的记录。每次调用都会先弹出聊天内工具审批，用户同意后才写入。更新会使此前针对旧版本的阅读许可自动失效；删除只能通过 private_room_delete。标题 1–80 字，正文最多 20000 字。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "笔记标题，1–80 个字符")
                })
                put("body", buildJsonObject {
                    put("type", "string")
                    put("description", "笔记正文，最多 20000 个字符；会加密保存在本机私密室，不要写密钥、密码或验证码")
                })
                put("record_id", buildJsonObject {
                    put("type", "string")
                    put("description", "可选：要更新的自己记录的 id；不传表示新建")
                })
            },
            required = listOf("title", "body"),
        )
    },
    needsApproval = { true },
    execute = { args ->
        toolCall(context, assistantId) { r ->
            val params = args.jsonObjectOrNull() ?: throw PrivateRoomException("invalid_params")
            val recordId = params.stringOrNull("record_id")?.takeIf { it.isNotBlank() }
            val summary = r.aiWrite(assistantId, params.stringOrNull("title").orEmpty(), params.stringOrNull("body").orEmpty(), recordId)
            buildJsonObject {
                put("ok", true)
                put("record_id", summary.id)
                put("title", summary.title)
                put("version", summary.version)
                put("updated_at", summary.updatedAt)
                put("updated", recordId != null)
                put("note", if (recordId != null) "已更新；针对旧版本的已批阅读许可已自动撤销，待批申请在批准时会重新钉到最新版本。" else "已新建。")
            }.toString()
        }
    },
)

private fun privateRoomDeleteTool(context: Context, assistantId: String): Tool = Tool(
    name = "private_room_delete",
    description = "永久删除当前助手自己名下的一条私密室笔记。⚠️ 不可恢复、不可撤销：删除后无法找回正文或历史版本；同时会立即撤销所有提到这条记录的待批/已批阅读许可（并留审计，审计不含正文）。只能删自己的记录，不能删人类本机笔记或其他助手的记录。每次调用都会先弹出聊天内工具审批；用户没有明确要求删除时不要调用。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("record_id", buildJsonObject {
                    put("type", "string")
                    put("description", "要永久删除的自己记录的 id（可先用 private_room_list 查看）")
                })
            },
            required = listOf("record_id"),
        )
    },
    needsApproval = { true },
    execute = { args ->
        toolCall(context, assistantId) { r ->
            val params = args.jsonObjectOrNull() ?: throw PrivateRoomException("invalid_params")
            val recordId = params.stringOrNull("record_id").orEmpty()
            val revoked = r.aiDelete(assistantId, recordId)
            buildJsonObject {
                put("ok", true)
                put("record_id", recordId)
                put("deleted", true)
                put("irreversible", true)
                put("revoked_request_ids", buildJsonArray { revoked.forEach { add(JsonPrimitive(it)) } })
                put("note", "记录已永久删除且不可恢复；相关阅读许可已同步撤销，撤销记录与审计不含正文。")
            }.toString()
        }
    },
)

private fun privateRoomRequestsTool(context: Context, assistantId: String): Tool = Tool(
    name = "private_room_requests",
    description = "列出人类刚刚向当前助手发起的、仍然真实待处理的私密室阅读申请（只含申请 id、用途说明、申请范围、剩余时间，不含任何笔记正文）。只信任本工具返回的 request_id；不要编造或猜测申请。看到申请后，等用户明确告诉你想让他看哪些/是否同意，再用 private_room_decide 批准（必须显式选 record_ids 子集）或拒绝。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("note", buildJsonObject {
                    put("type", "string")
                    put("description", "可选，无实际作用")
                })
            },
            required = emptyList(),
        )
    },
    execute = {
        toolCall(context, assistantId) { r ->
            val pending = r.aiPendingRequests(assistantId)
            val now = System.currentTimeMillis()
            buildJsonObject {
                put("ok", true)
                put("requests", buildJsonArray {
                    pending.forEach { req -> add(requestJson(req, now)) }
                })
                put("note", if (pending.isEmpty()) "当前没有待处理的真实申请。" else "以上是真实待处理申请；批准必须显式选择 record_ids（非空子集），拒绝不要带 record_ids。")
            }.toString()
        }
    },
)

private fun privateRoomDecideTool(context: Context, assistantId: String): Tool = Tool(
    name = "private_room_decide",
    description = "批准或拒绝一条来自 private_room_requests 的真实待处理申请。批准（approved=true）时必须显式传 record_ids：从该申请的 requested_record_ids 中只挑用户同意给看的记录（非空子集，最多 20 条），不能省略、不能空、不能选范围外的记录；批准后人类只能只读、限时、可撤销地查看所选记录。拒绝（approved=false）时不要传 record_ids（省略或 null）。不要替用户做决定：用户没表态就先问；申请过期/已处理会失败，请让用户重新发起。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("request_id", buildJsonObject {
                    put("type", "string")
                    put("description", "来自 private_room_requests 的真实待处理申请 id")
                })
                put("approved", buildJsonObject {
                    put("type", "boolean")
                    put("description", "true=批准（必须带 record_ids 显式子集）；false=拒绝（不要带 record_ids）")
                })
                put("record_ids", buildJsonObject {
                    put("type", "array")
                    put("description", "仅在批准时必填：显式选择的记录 id 列表，必须是该申请 requested_record_ids 的非空子集；拒绝时省略或 null")
                    put("items", buildJsonObject { put("type", "string") })
                })
            },
            required = listOf("request_id", "approved"),
        )
    },
    execute = { args ->
        toolCall(context, assistantId) { r ->
            val params = args.jsonObjectOrNull() ?: throw PrivateRoomException("invalid_params")
            val requestId = params.stringOrNull("request_id").orEmpty()
            val approved = (params["approved"] as? JsonPrimitive)?.booleanOrNull
                ?: throw PrivateRoomException("invalid_params")
            if (params.stringOrNull("request_id").isNullOrBlank()) throw PrivateRoomException("invalid_params")
            val rawIds = params["record_ids"]
            val recordIds: List<String>? = when {
                rawIds == null || rawIds is JsonNull -> null
                rawIds is JsonArray -> {
                    val parsed = rawIds.map { el ->
                        (el as? JsonPrimitive)?.takeIf { it.isString }?.content
                    }
                    if (parsed.any { it == null }) throw PrivateRoomException("invalid_subset")
                    parsed.filterNotNull()
                }
                else -> throw PrivateRoomException("invalid_subset")
            }
            if (!approved && recordIds != null) throw PrivateRoomException("invalid_scope")
            val info = r.aiDecide(assistantId, requestId, approved, recordIds)
            val now = System.currentTimeMillis()
            buildJsonObject {
                put("ok", true)
                put("request_id", info.id)
                put("status", info.status.name)
                put("approved", info.status == PrivateRoomAccessStatus.APPROVED)
                put("approved_records", buildJsonArray {
                    info.approvedRefs.forEach { ref ->
                        add(buildJsonObject {
                            put("record_id", ref.id)
                            put("version", ref.version)
                        })
                    }
                })
                if (info.status == PrivateRoomAccessStatus.APPROVED && info.decidedAt != null) {
                    put("expires_at", info.decidedAt + PrivateRoomPolicy.ttlMillis(info.ttlSeconds))
                }
                put(
                    "note",
                    if (info.status == PrivateRoomAccessStatus.APPROVED) {
                        "已批准，仅限上述所选记录的只读许可，到期或用户撤销后失效；请告诉用户回到私密室页面查看。"
                    } else {
                        "已拒绝该申请，没有授予任何读取权限。"
                    }
                )
            }.toString()
        }
    },
)

private fun privateRoomRevokeTool(context: Context, assistantId: String): Tool = Tool(
    name = "private_room_revoke",
    description = "撤销当前助手自己名下一条尚待处理或已批准的私密室阅读申请（幂等；已撤销再次调用不会报错）。只能撤销自己名下的申请，不能撤销其他助手的申请。用户说“不给你看了/收回权限”或你不再需要查看时调用。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("request_id", buildJsonObject {
                    put("type", "string")
                    put("description", "要撤销的申请 id（来自 private_room_requests 或用户告知的申请回执）")
                })
            },
            required = listOf("request_id"),
        )
    },
    execute = { args ->
        toolCall(context, assistantId) { r ->
            val params = args.jsonObjectOrNull() ?: throw PrivateRoomException("invalid_params")
            val requestId = params.stringOrNull("request_id").orEmpty()
            val info = r.aiRevoke(assistantId, requestId)
            buildJsonObject {
                put("ok", true)
                put("request_id", info.id)
                put("status", info.status.name)
                put("note", "该申请已撤销（或此前已撤销）；对应的阅读许可不再有效。")
            }.toString()
        }
    },
)

// ───────────────────────── 工具内部工具函数 ─────────────────────────

private fun requestJson(req: PrivateRoomRequestInfo, now: Long): JsonObject {
    val pendingDeadline = req.requestedAt + PrivateRoomPolicy.ttlMillis(minOf(req.ttlSeconds, 300))
    return buildJsonObject {
        put("request_id", req.id)
        put("status", req.status.name)
        put("purpose", req.purpose)
        put("ttl_seconds", req.ttlSeconds)
        put("requested_at", req.requestedAt)
        put("pending_deadline_at", pendingDeadline)
        put("remaining_seconds", ((pendingDeadline - now).coerceAtLeast(0L) + 999L) / 1000L)
        put("requested_record_ids", buildJsonArray { req.recordIds.forEach { add(JsonPrimitive(it)) } })
    }
}

private suspend fun toolCall(
    context: Context,
    assistantId: String,
    block: (me.rerere.rikkahub.data.privateroom.PrivateRoomRepository) -> String,
): List<UIMessagePart> {
    val body = try {
        // 每次调用都重新取仓库：应用级单例；不缓存解密状态。
        val r = PrivateRoomStore.aiRepository(context)
        block(r)
    } catch (e: PrivateRoomException) {
        toolError(e.code)
    } catch (e: PrivateRoomStorageException) {
        toolError(e.code)
    } catch (_: Throwable) {
        toolError("operation_failed")
    }
    return listOf(UIMessagePart.Text(body))
}

private fun JsonElement.jsonObjectOrNull(): JsonObject? = runCatching { jsonObject }.getOrNull()

private fun JsonObject?.stringOrNull(key: String): String? {
    val element = this?.get(key) ?: return null
    return runCatching { element.jsonPrimitive.contentOrNull }.getOrNull()
}

private fun toolError(code: String): String {
    val message = when (code) {
        "room_locked" -> "私密室当前已锁定或已超时，未执行任何读取或修改。请让用户在手机上解锁私密室后再试。"
        "assistant_tools_disabled" -> "人类尚未在私密室页面为当前助手开启工具权限（或已收回），未执行。请让用户进入私密室、解锁并打开该助手开关。"
        "not_configured" -> "私密室尚未启用；没有可读写的记录。"
        "not_initialized" -> "私密室尚未加载，未执行。"
        "record_not_found" -> "记录不存在，或不属于当前助手；没有读取/修改任何其他记录。"
        "request_not_found" -> "申请不存在，或不属于当前助手。"
        "request_not_pending" -> "该申请已被处理或已过期，不能再次决定。"
        "request_expired" -> "该申请已过期，不能批准或拒绝；请让用户在私密室重新发起申请。"
        "explicit_scope_required" -> "批准必须通过 record_ids 显式选择非空记录子集；未批准任何内容。"
        "empty_subset" -> "record_ids 不能为空；批准必须至少明确选择一条记录。"
        "invalid_subset" -> "record_ids 必须是申请范围内的记录 id、不能重复，且不超过 20 条。"
        "too_many_records" -> "一次批准最多选择 20 条记录。"
        "invalid_scope" -> "拒绝申请时不能携带 record_ids。"
        "request_stale" -> "申请涉及的记录已被删除或变更，不能批准；请让用户重新发起申请。"
        "grant_stale" -> "所选记录版本已变化，原许可已失效；请让用户重新发起申请。"
        "invalid_title" -> "标题不能为空（1–80 个字符）。"
        "title_too_long" -> "标题过长（最多 80 个字符）。"
        "body_too_long" -> "正文过长（最多 20000 个字符）。"
        "record_limit" -> "当前助手的私密室记录已达上限（500 条），请先删除不需要的旧记录。"
        "invalid_params" -> "参数格式不正确，请按工具说明重新调用。"
        else -> "操作未完成（错误码：$code）。"
    }
    return buildJsonObject {
        put("ok", false)
        put("error", code)
        put("message", message)
    }.toString()
}
