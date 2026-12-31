package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import android.content.Intent
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.applock.AppLockGuard
import me.rerere.rikkahub.data.applock.AppLockLog
import me.rerere.rikkahub.data.applock.AppLockPolicy
import me.rerere.rikkahub.data.applock.AppLockStore
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.ceil

/**
 * app_lock：让小机管理本机应用锁。
 *
 * - 动作：lock / unlock / list / set_pin / set_message（兼容旧的 lock / unlock / list 调用与字段）。
 * - 写操作（lock / unlock / set_pin / set_message）经 Tool.needsApproval 走原生审批，用户同意才 execute；
 *   list 只读免审批。审批前无法解析的参数一律按“需要审批”处理（fail-safe），execute 内再给可读报错。
 * - 边界：这是无障碍前台拦截 + 悬浮层提醒，可被用户关闭无障碍/撤销悬浮窗/强行停止本应用绕过，
 *   不是系统级强制；工具说明、悬浮层与设置页都如实写明。
 * - lock：默认普通密码模式（require_pin=true）；require_pin=false 为「仅 AI 可解除」——悬浮层只展示
 *   图标与留言，不创建 PIN 键盘或用户自助解锁入口，唯一解除方式是模型 unlock。支持单应用留言、
 *   minutes 或 until 自动到期（上限 AppLockStore.MAX_MINUTES=10080 分钟=7 天，必须晚于当前时间）。
 * - 永久禁锁名单由 AppLockPolicy 负责（精确包名 + 包名片段 + 中文标签关键字），锁前拒绝并写日志；
 *   存储层 isLocked/lock 仍有第二道兜底。
 * - set_pin：只接受 4–6 位 ASCII 数字，沿用本地 SHA-256 哈希存储（与旧数据兼容），任何日志与返回值都不含
 *   PIN 明文或哈希；模型回复里也不应复述 PIN。
 * - 本地日志写 AppLockLog（filesDir/applock.log），记录模型锁定/解锁/留言/改密与拒绝原因。
 */
internal fun buildAppLockTool(context: Context): Tool = Tool(
    name = "app_lock",
    description = """
        管理本机应用锁（app_lock）。
        【边界】这是基于无障碍服务的“前台拦截 + 悬浮层提醒”，不是系统级强制：用户关闭无障碍服务、撤销悬浮窗权限、强行停止本应用或卸载本应用后拦截就会失效，不要向用户宣称绝对锁死或无法绕过。
        【审批】lock / unlock / set_pin / set_message 是写操作，调用后会先在聊天里弹出原生审批，用户点同意才执行；被拒绝时不要自动反复重试。list 只读免审批。
        【动作】
        action=lock：锁住应用。默认普通密码模式（require_pin=true：用户可在悬浮层输入本地 PIN 解锁，或点“回桌面”；没设 PIN 时无法自助解锁）。require_pin=false 是「仅 AI 可解除」模式：悬浮层只显示应用图标、你的留言和“回桌面”，没有 PIN 键盘、指纹或用户自助解锁入口，唯一解除方式是之后由你调用 unlock。新锁不传 require_pin 默认 true；已锁应用不传则保留原模式。可用 message（≤${AppLockStore.MAX_MESSAGE_LENGTH} 字）写该应用专属留言；用 minutes（多少分钟后自动解除）或 until（到期时间）设自动到期，二者只能选一个且最长 ${AppLockStore.MAX_MINUTES} 分钟（7 天）；都不传则沿用原有到期时间（若原本没有则一直锁到 unlock）。仅 AI 可解除模式不支持自动到期，不要传 minutes/until。
        action=unlock：解除锁定并放行；minutes 是放行分钟数（默认 10，≤${AppLockStore.MAX_MINUTES}），期间重新打开不再拦截。对仅 AI 可解除模式，这是唯一的解除路径。用户要打开哪款应用就放行哪款，不用让他们反复证明理由。
        action=list：查看当前锁定的应用、各自模式、PIN 是否已设置、自动到期时间和实际留言。
        action=set_message：设置/修改某应用专属留言（必须给 message；空串清除自定义留言并回落到默认留言）。
        action=set_pin：设置/修改本机解锁密码。pin 必须是 4–6 位纯数字字符串（如 "012345"），不要传数字类型（前导 0 会丢）；只保存本地哈希。没有“旧密码”参数，仍会先请用户审批。只在用户明确同意由你改密时调用；更推荐让用户自己到“应用锁”设置页修改。绝对不要向用户索要 PIN，也不要在回复、留言或日志里复述 PIN。
        【永久禁锁名单】本应用自身、系统设置/系统界面/桌面启动器、权限控制器、安装器、拨号/电话、支付金融/钱包/银行、地图导航、健康医疗、密码/验证器/VPN 等应用永久禁锁，并有关键字保护；被拒绝时如实告诉用户，不要换名字或换包名尝试绕过，也不要尝试锁自己来“证明能锁”。
        【留言建议】给用户写清“为什么锁、怎么找先生”，例如“先把这局放一放，回对话里跟先生说一声就开”。不要把 PIN 写进留言。
        【日志】模型锁定、解锁、留言、改密以及拒绝/失败都会写入本机“应用锁日志”，用户可在设置页查看。
        app 参数是用户会说的应用名，比如 小红书 / 微信 / 抖音 / B站；list 和 set_pin 不用填。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add("lock")
                        add("unlock")
                        add("list")
                        add("set_pin")
                        add("set_message")
                    })
                    put(
                        "description",
                        "lock 锁定；unlock 解除并放行；list 查看（只读）；set_pin 设置/修改本地解锁密码；set_message 设置该应用专属留言",
                    )
                })
                put("app", buildJsonObject {
                    put("type", "string")
                    put("description", "应用名（lock / unlock / set_message 必填），例如 小红书 / 微信 / 抖音；list 和 set_pin 不用填")
                })
                put("minutes", buildJsonObject {
                    put("type", "number")
                    put(
                        "description",
                        "lock：多少分钟后自动解除（可选，不传则沿用原到期时间、原无则一直锁到 unlock；>0 且 ≤${AppLockStore.MAX_MINUTES}）；unlock：放行多少分钟（默认 10，>0 且 ≤${AppLockStore.MAX_MINUTES}）；与 until 互斥",
                    )
                })
                put("until", buildJsonObject {
                    put("type", "string")
                    put(
                        "description",
                        "lock 可选：自动解除的到期时间，ISO 8601（如 2026-12-27T22:00:00+08:00）或毫秒时间戳字符串；必须晚于当前时间且距现在不超过 ${AppLockStore.MAX_MINUTES} 分钟（7 天）；与 minutes 互斥；仅 AI 可解除模式不支持",
                    )
                })
                put("require_pin", buildJsonObject {
                    put("type", "boolean")
                    put(
                        "description",
                        "仅 lock：true=普通密码模式（用户可输本地 PIN 自助解锁，也可回桌面）；false=仅 AI 可解除（悬浮层只显示图标与留言，无 PIN 键盘/自助解锁，只能由你 unlock）。新锁默认 true；已锁应用不传则保留原模式",
                    )
                })
                put("message", buildJsonObject {
                    put("type", "string")
                    put(
                        "description",
                        "留言，最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字（不写 PIN）。lock 可选：写入该应用专属留言，空串清除自定义留言，不传则沿用原留言/默认留言；set_message 必填：写入专属留言，空串清除并回落默认留言",
                    )
                })
                put("pin", buildJsonObject {
                    put("type", "string")
                    put(
                        "description",
                        "set_pin 必填：4–6 位纯数字字符串（如 \"123456\"，不要传数字类型）。只保存在本机哈希中；不要向用户索要或复述 PIN，也不要写进留言/日志",
                    )
                })
            },
            required = listOf("action"),
        )
    },
    // 只读的只有 list；其余（含 lock/unlock/set_pin/set_message 以及无法解析的 action）先走原生审批（fail-safe）。
    needsApproval = { raw -> actionOf(raw) != "list" },
    execute = execute@{ raw ->
        val payload = runAppLockAction(context, raw)
        listOf(UIMessagePart.Text(payload))
    },
)

private const val MIN_AUTO_LOCK_DURATION_MS = 1_000L
private const val DEFAULT_UNLOCK_MINUTES = 10.0

private fun runAppLockAction(context: Context, raw: JsonElement): String {
    val params = raw as? JsonObject
        ?: return failure("参数需要是 JSON 对象", "invalid_arguments")
    val action = actionOf(raw)
        ?: return failure(
            "缺少 action；可用值：lock、unlock、list、set_pin、set_message",
            "missing_action",
            hint = "action 必须是字符串",
        )
    return when (action) {
        "lock" -> lockAction(context, params)
        "unlock" -> unlockAction(context, params)
        "list" -> listAction(context)
        "set_pin" -> setPinAction(context, params)
        "set_message" -> setMessageAction(context, params)
        else -> failure(
            "未知的 action：$action",
            "unknown_action",
            hint = "可用值：lock、unlock、list、set_pin、set_message",
        )
    }
}

private fun actionOf(raw: JsonElement): String? =
    ((raw as? JsonObject)?.get("action") as? JsonPrimitive)
        ?.contentOrNull
        ?.trim()
        ?.lowercase()
        ?.takeIf { it.isNotEmpty() }

// ---------------------------------------------------------------- lock

private fun lockAction(context: Context, params: JsonObject): String {
    val appName = params.stringOrNull("app").orEmpty().trim()
    if (appName.isEmpty()) {
        return failure("lock 需要 app（应用名，例如 小红书 / 微信 / 抖音）", "missing_app")
    }
    val hit = resolveApp(context, appName) ?: return appNotFound(context, appName)

    // 永久禁锁：在写入任何状态之前拒绝，并留下本地日志。
    if (AppLockPolicy.isProtected(context, hit.pkg, hit.label)) {
        AppLockLog.d(context, "[模型] 拒绝锁定受保护应用 ${hit.label}（${hit.pkg}）")
        return failure(
            "「${hit.label}」在永久禁锁名单里，不能锁定",
            "protected_app",
            hint = "本应用自身、系统设置/桌面、权限控制器、安装器、拨号、支付金融、地图导航、健康医疗、密码/验证器/VPN 等应用始终不锁；请换一个应用，或如实告诉用户这个不能锁",
        )
    }

    // require_pin：先校验类型，再结合是否已锁决定默认值。
    val hasRequirePinParam = params.isPresent("require_pin")
    val rawRequirePin = if (hasRequirePinParam) params.stringOrNull("require_pin") else null
    val explicitRequirePin: Boolean? = if (hasRequirePinParam) rawRequirePin?.toBooleanStrictOrNull() else null
    if (hasRequirePinParam && explicitRequirePin == null) {
        return failure("require_pin 只能是 true 或 false", "invalid_require_pin")
    }

    // message：可选；先校验长度再动任何状态，避免只写一半。
    val hasMessageParam = params.isPresent("message")
    val rawMessage = if (hasMessageParam) params.stringOrNull("message") else null
    if (hasMessageParam && rawMessage == null) {
        return failure("message 必须是字符串（最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字）", "invalid_message")
    }
    val normalizedMessage = rawMessage?.trim()?.takeIf { it.isNotEmpty() }
    if (normalizedMessage != null && normalizedMessage.length > AppLockStore.MAX_MESSAGE_LENGTH) {
        return failure(
            "message 最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字（当前 ${normalizedMessage.length} 字），没有锁定；请缩短后重试",
            "invalid_message",
        )
    }

    // 到期时间：minutes 与 until（兼容 until_ms / expires_at）二选一。
    val hasMinutes = params.isPresent("minutes")
    val minutes: Double? = if (hasMinutes) params.stringOrNull("minutes")?.toDoubleOrNull() else null
    if (hasMinutes && (minutes == null || !minutes.isFinite())) {
        return failure("minutes 必须是有限数字（多少分钟后自动解除）", "invalid_minutes")
    }
    val untilKey = listOf("until", "until_ms", "expires_at").firstOrNull { params.isPresent(it) }
    val rawUntil = if (untilKey != null) params.stringOrNull(untilKey) else null
    if (untilKey != null && rawUntil.isNullOrBlank()) {
        return failure("$untilKey 必须是 ISO 8601 时间字符串或毫秒时间戳", "invalid_until")
    }
    if (hasMinutes && untilKey != null) {
        return failure("minutes 和 until 只能给一个，没有锁定；请只保留其中一种到期方式", "conflicting_expiry")
    }

    val alreadyLocked = AppLockStore.isLocked(context, hit.pkg)
    val requirePin: Boolean = explicitRequirePin
        ?: if (alreadyLocked) AppLockStore.requirePin(context, hit.pkg) else true

    val now = System.currentTimeMillis()
    val maxDurationMs = AppLockStore.MAX_MINUTES * 60_000L
    var autoUntil = 0L
    if (hasMinutes) {
        val value = minutes!!
        if (value <= 0.0 || value > AppLockStore.MAX_MINUTES) {
            return failure(
                "minutes 必须大于 0 且不超过 ${AppLockStore.MAX_MINUTES} 分钟（7 天），没有锁定",
                "invalid_minutes",
            )
        }
        val durationMs = ceil(value * 60_000.0).toLong()
        if (durationMs < MIN_AUTO_LOCK_DURATION_MS) {
            return failure(
                "minutes 太短：自动解除至少要 1 秒之后（约 0.0167 分钟），没有锁定",
                "invalid_minutes",
            )
        }
        autoUntil = now + durationMs
    } else if (untilKey != null) {
        val parsed = parseEpochMillis(rawUntil!!)
            ?: return failure(
                "$untilKey 无法解析：请用 ISO 8601（如 2026-12-27T22:00:00+08:00）或毫秒时间戳字符串，没有锁定",
                "invalid_until",
            )
        if (parsed <= now) {
            return failure("到期时间必须晚于当前时间，没有锁定", "invalid_until")
        }
        if (parsed - now < MIN_AUTO_LOCK_DURATION_MS) {
            return failure("到期时间至少要在 1 秒之后，没有锁定", "invalid_until")
        }
        if (parsed - now > maxDurationMs) {
            return failure(
                "到期时间距现在最多只能 ${AppLockStore.MAX_MINUTES} 分钟（7 天），没有锁定；请缩短锁定时长",
                "invalid_until",
            )
        }
        autoUntil = parsed
    } else if (alreadyLocked && requirePin) {
        // 已锁应用再次 lock、且没传任何到期参数、仍保持普通密码模式时：沿用原自动到期时间，不清成“永久锁到 unlock”。
        val existingUntil = AppLockStore.lockUntil(context, hit.pkg)
        if (existingUntil > now) autoUntil = existingUntil
    }

    // 仅 AI 可解除模式只能由模型 unlock 解除，不允许自动到期（存储层也会强制清掉 until）。
    if (!requirePin) {
        if (autoUntil > 0L) {
            return failure(
                "仅 AI 可解除模式不支持自动到期，不能传 minutes / until，没有锁定；请去掉后重试，或改用 require_pin=true",
                "ai_only_no_expiry",
            )
        }
        autoUntil = 0L
    }

    // 所有校验通过后再落盘：先处理留言，再写锁（require_pin + 到期时间）。
    val hadCustomMessage = AppLockStore.message(context, hit.pkg) != null
    val messageWasCleared = hasMessageParam && normalizedMessage == null
    if (normalizedMessage != null) {
        if (!AppLockStore.setMessage(context, hit.pkg, normalizedMessage)) {
            return failure("留言没有保存成功，没有锁定；请稍后重试", "message_save_failed")
        }
    } else if (messageWasCleared) {
        AppLockStore.clearMessage(context, hit.pkg)
    }
    AppLockStore.lock(context, hit.pkg, requirePin = requirePin, lockedUntil = autoUntil)

    val storedUntil = AppLockStore.lockUntil(context, hit.pkg)
    val effectiveMessage = AppLockStore.effectiveMessage(context, hit.pkg)
    val hasPin = AppLockStore.hasPin(context)

    // 本地可见日志：不记录 PIN，不记录哈希。
    val modeLabel = if (requirePin) "普通密码模式" else "仅先生可解除"
    val pinLabel = when {
        !requirePin -> ""
        hasPin -> "，PIN 已设置"
        else -> "，尚未设置 PIN（用户暂时无法自助输入密码解锁）"
    }
    val expiryLabel = when {
        !requirePin -> "，无自动到期（只能由模型 unlock 解除）"
        storedUntil > 0L -> "，自动到期 ${formatTime(storedUntil)}"
        else -> "，持续到手动 unlock"
    }
    AppLockLog.d(context, "[模型] 锁定 ${hit.label}（${hit.pkg}）：$modeLabel$pinLabel$expiryLabel")
    if (normalizedMessage != null) {
        AppLockLog.d(context, "[模型] 设置留言 ${hit.label}（${hit.pkg}）：$normalizedMessage")
    } else if (messageWasCleared && hadCustomMessage) {
        AppLockLog.d(context, "[模型] 清除留言 ${hit.label}（${hit.pkg}），回落到默认留言")
    }

    return buildJsonObject {
        put("success", true)
        put("action", "lock")
        put("app", hit.label)
        put("package", hit.pkg)
        put("require_pin", requirePin)
        put("ai_only", !requirePin)
        put("mode", if (requirePin) "pin" else "ai_only")
        put("already_locked", alreadyLocked)
        put("has_pin", hasPin)
        put("message", effectiveMessage)
        if (hasMessageParam) {
            put("message_updated", true)
            put("message_cleared", messageWasCleared)
        }
        put("locked_until_ms", storedUntil)
        if (storedUntil > 0L) put("auto_unlock_at", formatTime(storedUntil))
        if (!requirePin) {
            put(
                "note",
                "仅 AI 可解除模式已生效：悬浮层只显示图标与留言，没有 PIN 键盘或用户自助解锁入口；只有你之后调用 app_lock unlock 才能解除。",
            )
            if (effectiveMessage == AppLockStore.BUILTIN_DEFAULT_MESSAGE) {
                put("hint", "这次没有专属留言且默认留言仍在用旧的内置语，已自动改用“先生上的锁”兜底；建议用 message 写一句为什么锁、怎么找你")
            }
        } else if (!hasPin) {
            put(
                "warning",
                "本机还没有设置解锁密码：普通密码模式下用户目前无法输入 PIN 自助解锁（仍可点回桌面）；可请用户到“应用锁”设置页设置 PIN，或由你之后 unlock，或经用户审批调用 set_pin。",
            )
        }
    }.toString()
}

// ---------------------------------------------------------------- unlock

private fun unlockAction(context: Context, params: JsonObject): String {
    val appName = params.stringOrNull("app").orEmpty().trim()
    if (appName.isEmpty()) {
        return failure("unlock 需要 app（应用名，例如 小红书 / 微信 / 抖音）", "missing_app")
    }
    val hit = resolveApp(context, appName) ?: return appNotFound(context, appName)

    if (params.isPresent("until") || params.isPresent("until_ms") || params.isPresent("expires_at")) {
        return failure("unlock 只支持 minutes（放行时长），不支持 until / expires_at", "invalid_argument")
    }
    val hasMinutes = params.isPresent("minutes")
    val minutes: Double = if (hasMinutes) {
        val parsed = params.stringOrNull("minutes")?.toDoubleOrNull()
        if (parsed == null || !parsed.isFinite() || parsed <= 0.0 || parsed > AppLockStore.MAX_MINUTES) {
            return failure(
                "minutes 必须大于 0 且不超过 ${AppLockStore.MAX_MINUTES} 分钟（7 天）",
                "invalid_minutes",
            )
        }
        parsed
    } else {
        DEFAULT_UNLOCK_MINUTES
    }
    val graceMs = ceil(minutes * 60_000.0).toLong().coerceAtLeast(1L)

    // 受保护应用永远不会被锁：顺手清掉历史脏锁，但不放行、不写“解锁”日志。
    if (AppLockPolicy.isProtected(context, hit.pkg, hit.label)) {
        AppLockStore.isLocked(context, hit.pkg)
        return buildJsonObject {
            put("success", true)
            put("action", "unlock")
            put("app", hit.label)
            put("package", hit.pkg)
            put("was_locked", false)
            put("protected", true)
            put("minutes", minutesNumber(minutes))
            put("note", "「${hit.label}」在永久禁锁名单里，本来就不受应用锁限制，无需解锁；本次没有对用户放行或改动任何锁定。")
        }.toString()
    }

    // 仅 AI 可解除模式：这里是唯一解除路径（悬浮层/解锁页/通知都不提供自助解除）。
    val wasLocked = AppLockStore.isLocked(context, hit.pkg)
    val previousAiOnly = wasLocked && !AppLockStore.requirePin(context, hit.pkg)
    AppLockStore.unlock(context, hit.pkg)
    AppLockGuard.grantGrace(hit.pkg, graceMs)
    val beforeLabel = when {
        !wasLocked -> "此前未锁定"
        previousAiOnly -> "此前已锁（仅先生可解除）"
        else -> "此前已锁（普通密码模式）"
    }
    AppLockLog.d(context, "[模型] 解锁 ${hit.label}（${hit.pkg}）：$beforeLabel，放行 ${formatMinutes(minutes)} 分钟")

    return buildJsonObject {
        put("success", true)
        put("action", "unlock")
        put("app", hit.label)
        put("package", hit.pkg)
        put("was_locked", wasLocked)
        put("was_ai_only", previousAiOnly)
        put("ai_only_removed", previousAiOnly)
        put("minutes", minutesNumber(minutes))
        put("grace_until_ms", System.currentTimeMillis() + graceMs)
        if (previousAiOnly) {
            put("note", "此前为仅 AI 可解除模式，现由模型解除；放行期间重新打开不再拦截。")
        }
    }.toString()
}

// ---------------------------------------------------------------- list

private fun listAction(context: Context): String {
    val locked = AppLockStore.lockedPackages(context)
    val hasPin = AppLockStore.hasPin(context)
    val defaultMessage = AppLockStore.message(context, AppLockStore.DEFAULT_MESSAGE_KEY)
        ?: AppLockStore.BUILTIN_DEFAULT_MESSAGE
    val labels = locked.map { appLabel(context, it) }

    return buildJsonObject {
        put("success", true)
        put("action", "list")
        put("count", locked.size)
        // 兼容旧调用：apps 仍是应用显示名的字符串数组。
        put("apps", buildJsonArray { labels.forEach { add(it) } })
        put("has_pin", hasPin)
        put("default_message", defaultMessage)
        put("entries", buildJsonArray {
            locked.forEach { pkg ->
                val requirePin = AppLockStore.requirePin(context, pkg)
                val until = AppLockStore.lockUntil(context, pkg)
                add(buildJsonObject {
                    put("app", appLabel(context, pkg))
                    put("package", pkg)
                    put("require_pin", requirePin)
                    put("ai_only", !requirePin)
                    put("mode", if (requirePin) "pin" else "ai_only")
                    put("has_pin", hasPin)
                    put("message", AppLockStore.effectiveMessage(context, pkg))
                    put("locked_until_ms", until)
                    if (until > 0L) put("auto_unlock_at", formatTime(until))
                })
            }
        })
    }.toString()
}

// ---------------------------------------------------------------- set_pin

private fun setPinAction(context: Context, params: JsonObject): String {
    if (!params.isPresent("pin")) {
        return failure(
            "set_pin 需要 pin（4–6 位纯数字字符串，例如 \"123456\"）",
            "missing_pin",
        )
    }
    val pin = params.strictStringOrNull("pin")
    if (pin == null) {
        AppLockLog.d(
            context,
            "[模型] 修改解锁密码失败：pin 必须为 JSON 字符串（4–6 位纯数字）；未改动原密码",
        )
        return failure(
            "pin 必须是字符串（4–6 位纯数字，例如 \"012345\"）；不要传数字类型，避免前导 0 丢失",
            "invalid_pin",
            hint = "请把 pin 作为字符串传入，例如 \"012345\"；数字类型、布尔、null、对象/数组均不接受",
        )
    }
    if (!AppLockStore.isValidPin(pin)) {
        AppLockLog.d(context, "[模型] 修改解锁密码失败：pin 格式校验未通过（只接受 4–6 位纯数字，原密码未改动）")
        return failure(
            "pin 不合法：只接受 4–6 位纯数字（0–9，不能有空格、全角数字、小数或符号），长度需为 4 到 6；原密码未改动",
            "invalid_pin",
            hint = "请把 pin 作为字符串传入，例如 \"012345\"，不要用数字类型（前导 0 会丢失）",
        )
    }
    val hadPin = AppLockStore.hasPin(context)
    if (!AppLockStore.setPin(context, pin)) {
        return failure("解锁密码没有保存成功，请稍后再试；原密码未改动", "pin_save_failed")
    }
    // 日志只记长度与事件，绝不写明文或哈希；返回值也不含 PIN。
    AppLockLog.d(
        context,
        "[模型] ${if (hadPin) "修改" else "设置"}解锁密码成功：${pin.length} 位数字，仅存本地哈希（不记录明文）",
    )
    return buildJsonObject {
        put("success", true)
        put("action", "set_pin")
        put("pin_updated", true)
        put("had_pin_before", hadPin)
        put("pin_length", pin.length)
        put(
            "note",
            "解锁密码已在本机保存（仅哈希），请勿在回复或留言里复述密码。普通密码模式的锁屏从下一次校验起使用新密码；仅 AI 可解除模式不使用密码。用户也可在“应用锁”设置页自行改密。",
        )
    }.toString()
}

// ---------------------------------------------------------------- set_message

private fun setMessageAction(context: Context, params: JsonObject): String {
    val appName = params.stringOrNull("app").orEmpty().trim()
    if (appName.isEmpty()) {
        return failure("set_message 需要 app（应用名，例如 小红书 / 微信 / 抖音）", "missing_app")
    }
    val hit = resolveApp(context, appName) ?: return appNotFound(context, appName)
    if (!params.isPresent("message")) {
        return failure(
            "set_message 需要 message（最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字；空串表示清除自定义留言）",
            "missing_message",
        )
    }
    val raw = params.stringOrNull("message")
        ?: return failure("message 必须是字符串（最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字）", "invalid_message")
    val trimmed = raw.trim()
    if (trimmed.length > AppLockStore.MAX_MESSAGE_LENGTH) {
        return failure(
            "message 最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字（当前 ${trimmed.length} 字），没有改动原留言；请缩短后重试",
            "invalid_message",
        )
    }
    val hadCustom = AppLockStore.message(context, hit.pkg) != null
    val cleared = trimmed.isEmpty()
    if (cleared) {
        AppLockStore.clearMessage(context, hit.pkg)
        if (hadCustom) {
            AppLockLog.d(context, "[模型] 清除留言 ${hit.label}（${hit.pkg}），回落到默认留言")
        }
    } else {
        if (!AppLockStore.setMessage(context, hit.pkg, trimmed)) {
            return failure("留言没有保存成功，原留言未改动；请稍后再试", "message_save_failed")
        }
        AppLockLog.d(context, "[模型] 设置留言 ${hit.label}（${hit.pkg}）：$trimmed")
    }
    val effective = AppLockStore.effectiveMessage(context, hit.pkg)
    return buildJsonObject {
        put("success", true)
        put("action", "set_message")
        put("app", hit.label)
        put("package", hit.pkg)
        put("cleared", cleared)
        put("had_custom_message", hadCustom)
        put("has_custom_message", trimmed.isNotEmpty())
        if (!cleared) put("custom_message", trimmed)
        put("message", effective)
        if (cleared) put("note", "该应用的自定义留言已清除；实际显示回落到默认留言（当前为上方 message）。")
    }.toString()
}

// ---------------------------------------------------------------- helpers

private fun failure(
    error: String,
    code: String? = null,
    hint: String? = null,
    candidates: List<String>? = null,
): String = buildJsonObject {
    put("success", false)
    put("error", error)
    if (code != null) put("code", code)
    if (hint != null) put("hint", hint)
    if (candidates != null) {
        put("candidates", buildJsonArray { candidates.forEach { add(it) } })
    }
}.toString()

private fun appNotFound(context: Context, query: String): String {
    val cleaned = query.trim()
    return failure(
        error = if (cleaned.isEmpty()) "需要应用名" else "没找到叫「$cleaned」的应用",
        code = "app_not_found",
        hint = "用下面这些名字再试一次",
        candidates = nearMisses(context, cleaned),
    )
}

private fun JsonObject.isPresent(key: String): Boolean = containsKey(key) && this[key] != null && this[key] !is JsonNull

/** 取字符串/数字/布尔原始内容；对象、数组、null 返回 null。 */
private fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

/** 仅接受 JSON 字符串本身（不接受数字/布尔/对象/数组/null），供 PIN 等不能容忍隐式转换的字段使用。 */
private fun JsonObject.strictStringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

/** 到期时间解析：毫秒时间戳（纯数字）或 ISO 8601（Z / 偏移 / 本地时间，允许日期与时间之间用空格）。 */
private fun parseEpochMillis(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    if (text.all { it in '0'..'9' }) {
        return text.toLongOrNull()
    }
    val normalized = text.replaceFirst(Regex("^(\\d{4}-\\d{2}-\\d{2}) "), "\$1T")
    runCatching { Instant.parse(normalized).toEpochMilli() }.getOrNull()?.let { return it }
    runCatching { OffsetDateTime.parse(normalized).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
    runCatching { LocalDateTime.parse(normalized).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }
        .getOrNull()?.let { return it }
    return null
}

private fun formatTime(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

private fun minutesNumber(minutes: Double): Number =
    if (minutes == minutes.toLong().toDouble()) minutes.toLong() else minutes

private fun formatMinutes(minutes: Double): String = minutesNumber(minutes).toString()

private data class AppHit(val pkg: String, val label: String)

private fun appLabel(context: Context, pkg: String): String = runCatching {
    val info = context.packageManager.getApplicationInfo(pkg, 0)
    context.packageManager.getApplicationLabel(info).toString()
}.getOrDefault(pkg)

/**
 * 常见叫法 → 包名。
 *
 * 她说「B站」，桌面上那个 App 的名字是「哔哩哔哩」；
 * 说「小红书」，有的版本叫「RED」。光靠名字匹配会认不出来。
 */
private val APP_ALIASES: Map<String, List<String>> = mapOf(
    "b站" to listOf("tv.danmaku.bili", "com.bilibili.app.in"),
    "哔哩哔哩" to listOf("tv.danmaku.bili", "com.bilibili.app.in"),
    "bilibili" to listOf("tv.danmaku.bili"),
    "小红书" to listOf("com.xingin.xhs"),
    "抖音" to listOf("com.ss.android.ugc.aweme"),
    "微信" to listOf("com.tencent.mm"),
    "qq" to listOf("com.tencent.mobileqq"),
    "淘宝" to listOf("com.taobao.taobao"),
    "支付宝" to listOf("com.eg.android.AlipayGphone"),
    "微博" to listOf("com.sina.weibo"),
    "知乎" to listOf("com.zhihu.android"),
    "网易云" to listOf("com.netease.cloudmusic"),
    "酷狗" to listOf("com.kugou.android"),
    "qq音乐" to listOf("com.tencent.qqmusic"),
    "王者荣耀" to listOf("com.tencent.tmgp.sgame"),
    "原神" to listOf("com.miHoYo.Yuanshen"),
    "剑网3" to listOf("com.seasun.jx3"),
    "钉钉" to listOf("com.alibaba.android.rimet"),
    "高德" to listOf("com.autonavi.minimap"),
    "百度地图" to listOf("com.baidu.BaiduMap"),
)

private fun installedLauncherApps(context: Context): List<AppHit> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(intent, 0)
        .mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            AppHit(pkg, ri.loadLabel(pm).toString())
        }
        .distinctBy { it.pkg }
}

private fun resolveApp(context: Context, query: String): AppHit? {
    if (query.isBlank()) return null
    val all = installedLauncherApps(context)
    val q = query.trim()
    val lower = q.lowercase()

    // 1. 先按常见叫法认
    val aliasPkgs = APP_ALIASES[lower] ?: APP_ALIASES[q]
    if (aliasPkgs != null) {
        aliasPkgs.forEach { pkg ->
            all.firstOrNull { it.pkg == pkg }?.let { return it }
        }
    }

    // 2. 名字精确 / 包含 / 包名包含
    return all.firstOrNull { it.label == q }
        ?: all.firstOrNull { it.label.contains(q, ignoreCase = true) }
        ?: all.firstOrNull { it.label.lowercase().startsWith(lower) }
        ?: all.firstOrNull { it.pkg.contains(q, ignoreCase = true) }
        ?: all.firstOrNull { it.pkg.lowercase().contains(lower) }
}

/** 认不出来的时候，把它能看到的相近名字还给它，让它自己改口。 */
private fun nearMisses(context: Context, query: String, limit: Int = 8): List<String> {
    if (query.isBlank()) return emptyList()
    val q = query.trim().lowercase()
    val chars = q.toSet()
    return installedLauncherApps(context)
        .map { it.label to it.label.lowercase() }
        .map { (label, low) ->
            val overlap = low.toSet().intersect(chars).size
            val bonus = if (low.contains(q) || q.contains(low)) 3 else 0
            Triple(label, overlap + bonus, low)
        }
        .filter { it.second > 0 }
        .sortedByDescending { it.second }
        .map { it.first }
        .distinct()
        .take(limit)
}
