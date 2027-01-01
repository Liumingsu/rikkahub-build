package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.rolephone.ROLE_PHONE_CALLS
import me.rerere.rikkahub.data.rolephone.ROLE_PHONE_PHOTOS
import me.rerere.rikkahub.data.rolephone.ROLE_PHONE_THREADS
import me.rerere.rikkahub.data.rolephone.RoleCallDirection
import me.rerere.rikkahub.data.rolephone.RolePhoneCall
import me.rerere.rikkahub.data.rolephone.RolePhoneMessage
import me.rerere.rikkahub.data.rolephone.RolePhonePhoto
import me.rerere.rikkahub.data.rolephone.RolePhoneState
import me.rerere.rikkahub.data.rolephone.RolePhoneStore
import me.rerere.rikkahub.data.rolephone.RolePhoneThread
import me.rerere.rikkahub.data.rolephone.RolePhotoTone
import kotlin.uuid.Uuid

/**
 * 角色手机：先生更新自己那侧的通话、短信、照片、状态与签名。
 *
 * 写入 filesDir/rolephone/state.json，页面通过 RolePhoneStore.contentFlow 实时看到。
 */
internal fun buildRolePhoneTools(context: Context, assistantId: Uuid): List<Tool> = listOf(
    rolePhoneTool(context),
)

private val rolePhoneTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm")

private val rolePhoneDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)

private fun rolePhoneTool(context: Context): Tool = Tool(
    name = "role_phone",
    description = """
        Update 先生's role phone (角色手机) — the phone view the user opens from the home page.
        Use it when something should show up on 先生's own phone: sending an SMS (短信),
        making or missing a call (通话记录), adding a photo (相册), or changing his status (状态),
        signature (签名) or the phone owner's name (手机主人).
        action: send_message | add_call | add_photo | set_status | set_note | set_owner
        - send_message: to (contact or thread id), text, optional time, from_owner (default true = 先生 sent it).
        - add_call: to (contact), optional direction (incoming/outgoing/missed), duration, date_label, time, note.
        - add_photo: title, optional tone or tag (Sunset/Flowers/Seaside/Coffee/Snow/Night or 晚霞/花/海/咖啡/雪/夜),
          optional note/caption, date, image_url or image_path.
        - set_status / set_note: text.
        - set_owner: text (or owner).
        Everything is stored locally in the app's files; nothing is sent to the network.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        listOf(
                            "send_message",
                            "add_call",
                            "add_photo",
                            "set_status",
                            "set_note",
                            "set_owner",
                        ).forEach { add(JsonPrimitive(it)) }
                    })
                    put("description", "What to change on the role phone")
                })
                put("to", buildJsonObject {
                    put("type", "string")
                    put("description", "Contact name or thread id (send_message / add_call)")
                })
                put("thread", buildJsonObject {
                    put("type", "string")
                    put("description", "Existing thread id or contact name; alias of to for send_message")
                })
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "Message text (send_message), status (set_status), signature (set_note) or owner name (set_owner)")
                })
                put("from_owner", buildJsonObject {
                    put("type", "boolean")
                    put("description", "send_message: true = sent by 先生 (default), false = received from the contact")
                })
                put("direction", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        listOf("incoming", "outgoing", "missed").forEach { add(JsonPrimitive(it)) }
                    })
                    put("description", "add_call: call direction, default outgoing")
                })
                put("duration", buildJsonObject {
                    put("type", "string")
                    put("description", "add_call: duration text, e.g. 3分20秒")
                })
                put("date_label", buildJsonObject {
                    put("type", "string")
                    put("description", "add_call: date label, e.g. 今天 / 昨天 / 12月14日, default 今天")
                })
                put("time", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional HH:mm; default is now")
                })
                put("note", buildJsonObject {
                    put("type", "string")
                    put("description", "add_call: call note; add_photo: photo caption (alias of caption)")
                })
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "add_photo: photo title")
                })
                put("tag", buildJsonObject {
                    put("type", "string")
                    put("description", "add_photo: mood/tone keyword, e.g. 晚霞 / 花 / 海 / 咖啡 / 雪 / 夜")
                })
                put("tone", buildJsonObject {
                    put("type", "string")
                    put("description", "add_photo: same as tag; Sunset / Flowers / Seaside / Coffee / Snow / Night")
                })
                put("caption", buildJsonObject {
                    put("type", "string")
                    put("description", "add_photo: caption shown under the photo")
                })
                put("date", buildJsonObject {
                    put("type", "string")
                    put("description", "add_photo: date label, default today (M月d日)")
                })
                put("image_url", buildJsonObject {
                    put("type", "string")
                    put("description", "add_photo: optional image URL")
                })
                put("image_path", buildJsonObject {
                    put("type", "string")
                    put("description", "add_photo: optional local image file path")
                })
                put("owner", buildJsonObject {
                    put("type", "string")
                    put("description", "set_owner: new owner name (alias of text)")
                })
            },
            required = listOf("action"),
        )
    },
    execute = { element ->
        val args = element.jsonObject
        val action = args.rolePhoneString("action").lowercase()
        if (action !in ROLE_PHONE_ACTIONS) {
            return@Tool rolePhoneError(
                "action 只能是 ${ROLE_PHONE_ACTIONS.joinToString(" / ")}"
            )
        }
        var created: JsonObject? = null

        val updated = when (action) {
            "send_message" -> {
                val to = args.rolePhoneString("to").ifBlank { args.rolePhoneString("thread") }
                val text = args.rolePhoneString("text")
                if (to.isBlank() || text.isBlank()) {
                    return@Tool rolePhoneError("send_message 需要 to（联系人或会话 id）和 text（短信内容）")
                }
                val fromOwner = args.rolePhoneBool("from_owner") ?: true
                val time = args.rolePhoneString("time").ifBlank {
                    LocalDateTime.now().format(rolePhoneTimeFormatter)
                }
                val now = System.currentTimeMillis()
                val messageId = "msg-$now"
                val message = RolePhoneMessage(
                    id = messageId,
                    fromOwner = fromOwner,
                    text = text.take(2000),
                    time = time,
                )
                RolePhoneStore.update(context, assistantId) { state ->
                    val existing = state.threads ?: ROLE_PHONE_THREADS
                    val index = existing.indexOfFirst { thread ->
                        thread.id == to || thread.name.equals(to, ignoreCase = true)
                    }
                    val threads = if (index >= 0) {
                        val old = existing[index]
                        val updatedThread = old.copy(
                            time = time,
                            messages = old.messages + message,
                        )
                        listOf(updatedThread) + existing.filterIndexed { i, _ -> i != index }
                    } else {
                        listOf(
                            RolePhoneThread(
                                id = "thread-$now",
                                name = to,
                                time = time,
                                messages = listOf(message),
                            )
                        ) + existing
                    }
                    created = buildJsonObject {
                        put("thread_id", threads.first().id)
                        put("thread_name", threads.first().name)
                        put("message_id", messageId)
                        put("from_owner", fromOwner)
                    }
                    state.copy(threads = threads)
                }
            }

            "add_call" -> {
                val to = args.rolePhoneString("to").ifBlank { args.rolePhoneString("name") }
                if (to.isBlank()) {
                    return@Tool rolePhoneError("add_call 需要 to（联系人名字）")
                }
                val direction = parseRoleCallDirection(args.rolePhoneString("direction"))
                val duration = args.rolePhoneString("duration")
                val dateLabel = args.rolePhoneString("date_label")
                    .ifBlank { args.rolePhoneString("date") }
                    .ifBlank { "今天" }
                val time = args.rolePhoneString("time").ifBlank {
                    LocalDateTime.now().format(rolePhoneTimeFormatter)
                }
                val note = args.rolePhoneString("note")
                val now = System.currentTimeMillis()
                val call = RolePhoneCall(
                    id = "call-$now",
                    name = to,
                    direction = direction,
                    dateLabel = dateLabel,
                    time = time,
                    duration = duration,
                    note = note.take(300),
                )
                RolePhoneStore.update(context, assistantId) { state ->
                    val calls = listOf(call) + (state.calls ?: ROLE_PHONE_CALLS)
                    created = buildJsonObject {
                        put("call_id", call.id)
                        put("name", call.name)
                        put("direction", direction.name.lowercase())
                    }
                    state.copy(calls = calls)
                }
            }

            "add_photo" -> {
                val title = args.rolePhoneString("title").ifBlank { "照片" }
                val caption = args.rolePhoneString("caption").ifBlank { args.rolePhoneString("note") }
                val date = args.rolePhoneString("date").ifBlank {
                    LocalDateTime.now().format(rolePhoneDateFormatter)
                }
                val tone = parseRolePhotoTone(
                    args.rolePhoneString("tone").ifBlank { args.rolePhoneString("tag") }
                )
                val imageUrl = args.rolePhoneString("image_url")
                val imagePath = args.rolePhoneString("image_path")
                val now = System.currentTimeMillis()
                val photo = RolePhonePhoto(
                    id = "photo-$now",
                    title = title.take(60),
                    caption = caption.take(500),
                    date = date,
                    tone = tone,
                    imageUrl = imageUrl.take(2000),
                    imagePath = imagePath.take(2000),
                )
                RolePhoneStore.update(context, assistantId) { state ->
                    val photos = listOf(photo) + (state.photos ?: ROLE_PHONE_PHOTOS)
                    created = buildJsonObject {
                        put("photo_id", photo.id)
                        put("title", photo.title)
                        put("tone", tone.name.lowercase())
                    }
                    state.copy(photos = photos)
                }
            }

            "set_status" -> {
                val text = args.rolePhoneString("text").ifBlank { args.rolePhoneString("status") }
                if (text.isBlank()) {
                    return@Tool rolePhoneError("set_status 需要 text（状态内容）")
                }
                val status = text.take(80)
                RolePhoneStore.update(context, assistantId) { state ->
                    created = buildJsonObject { put("status", status) }
                    state.copy(status = status)
                }
            }

            "set_note" -> {
                val text = args.rolePhoneString("text").ifBlank { args.rolePhoneString("note") }
                if (text.isBlank()) {
                    return@Tool rolePhoneError("set_note 需要 text（签名/备注内容）")
                }
                val note = text.take(200)
                RolePhoneStore.update(context, assistantId) { state ->
                    created = buildJsonObject { put("note", note) }
                    state.copy(note = note)
                }
            }

            else -> {
                val text = args.rolePhoneString("text")
                    .ifBlank { args.rolePhoneString("owner") }
                    .ifBlank { args.rolePhoneString("owner_name") }
                if (text.isBlank()) {
                    return@Tool rolePhoneError("set_owner 需要 text（新的手机主人名字）")
                }
                val owner = text.take(20)
                RolePhoneStore.update(context, assistantId) { state ->
                    created = buildJsonObject { put("owner", owner) }
                    state.copy(ownerName = owner)
                }
            }
        } ?: return@Tool rolePhoneError("写入角色手机失败，请检查存储空间后重试")

        val successMessage = when (action) {
            "send_message" -> "已写入一条短信"
            "add_call" -> "已写入一条通话记录"
            "add_photo" -> "已写入一张照片"
            "set_status" -> "已更新角色手机状态"
            "set_note" -> "已更新角色手机签名"
            else -> "已更新角色手机主人"
        }
        val payload = buildJsonObject {
            put("success", true)
            put("action", action)
            put("message", successMessage)
            created?.let { item -> put("item", item) }
            put("updated_at", updated.updatedAt)
            put("owner", updated.ownerName)
            put("counts", buildJsonObject {
                put("calls", (updated.calls ?: ROLE_PHONE_CALLS).size)
                put("threads", (updated.threads ?: ROLE_PHONE_THREADS).size)
                put("photos", (updated.photos ?: ROLE_PHONE_PHOTOS).size)
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private val ROLE_PHONE_ACTIONS = listOf(
    "send_message",
    "add_call",
    "add_photo",
    "set_status",
    "set_note",
    "set_owner",
)

private fun JsonObject.rolePhoneString(key: String): String =
    this[key]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

private fun JsonObject.rolePhoneBool(key: String): Boolean? =
    this[key]?.jsonPrimitive?.contentOrNull?.trim()?.toBooleanStrictOrNull()

private fun parseRoleCallDirection(raw: String): RoleCallDirection {
    val value = raw.trim().lowercase()
    return when {
        value.contains("miss") || value.contains("未接") || value.contains("拒接") -> RoleCallDirection.Missed
        value.contains("in") || value.contains("来电") || value.contains("呼入") -> RoleCallDirection.Incoming
        else -> RoleCallDirection.Outgoing
    }
}

private fun parseRolePhotoTone(raw: String): RolePhotoTone {
    val value = raw.trim().lowercase()
    return when {
        value.contains("flower") || value.contains("花") -> RolePhotoTone.Flowers
        value.contains("sea") || value.contains("海") || value.contains("beach") -> RolePhotoTone.Seaside
        value.contains("coffee") || value.contains("咖啡") -> RolePhotoTone.Coffee
        value.contains("snow") || value.contains("雪") -> RolePhotoTone.Snow
        value.contains("night") || value.contains("夜") || value.contains("moon") -> RolePhotoTone.Night
        else -> RolePhotoTone.Sunset
    }
}

private fun rolePhoneError(message: String): List<UIMessagePart> = listOf(
    UIMessagePart.Text(
        buildJsonObject {
            put("success", false)
            put("error", message)
        }.toString()
    )
)
