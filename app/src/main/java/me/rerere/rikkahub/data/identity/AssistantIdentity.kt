package me.rerere.rikkahub.data.identity

import kotlin.uuid.Uuid

/**
 * 助手归属内核（纯 Kotlin，无 Android 依赖，可在 JVM 单测中直接运行）。
 *
 * 硬性规则：
 * - 助手身份只认 UUID，显示名（包括两个「先生」）永不参与计算。
 * - 除显式选中的旧共享数据继承者外，每个助手使用自己独立的 scope 与独立目录。
 * - 找不到/未选中继承者时返回空空间，绝不回退到「当前助手」「第一个助手」或旧公共池。
 */
object AssistantIdentity {
    /** 旧共享云端池在服务端的历史键；仅作为继承者的显式映射，不再作为多助手共用键。 */
    const val LEGACY_CLOUD_SCOPE = "liuxingzhou"

    /** 新 scope 的前缀，后接去掉连字符的助手 UUID，改名不变、跨设备稳定。 */
    const val SCOPE_PREFIX = "assistant_"

    private val SCOPE_PATTERN = Regex("^[A-Za-z0-9_.-]{1,96}$")

    /** 新助手的稳定云端 scope key。 */
    fun scopeKey(assistantId: Uuid): String = SCOPE_PREFIX + assistantId.toString().replace("-", "")

    /** 从新 scope 解析回 assistantId；旧共享键返回 null。 */
    fun assistantIdFromScope(scope: String): Uuid? {
        if (!scope.startsWith(SCOPE_PREFIX)) return null
        val raw = scope.removePrefix(SCOPE_PREFIX)
        if (raw.length != 32) return null
        val hyphenated = raw.substring(0, 8) + "-" + raw.substring(8, 12) + "-" +
            raw.substring(12, 16) + "-" + raw.substring(16, 20) + "-" + raw.substring(20)
        return runCatching { Uuid.parse(hyphenated) }.getOrNull()
    }

    /** 拒绝空串、通配符和任何会落到别的助手空间的键。 */
    fun isValidScope(scope: String?): Boolean {
        if (scope == null) return false
        val trimmed = scope.trim()
        return trimmed.isNotEmpty() && trimmed != "*" && SCOPE_PATTERN.matches(trimmed)
    }

    fun requireScope(scope: String?): String =
        scope?.trim()?.takeIf(::isValidScope)
            ?: throw IllegalArgumentException("非法的助手 scope：不能为空、不能为通配符")
}

/** 跨助手访问的显式拒绝异常；调用方不得吞掉后回退到别的助手。 */
class CrossAssistantAccessException(message: String) : SecurityException(message)

/**
 * 一次持久化的归属决策：唯一继承者 + 由其派生的 scope/目录映射。
 *
 * @param legacyOwnerAssistantId 旧共享池唯一继承者的 UUID；null 表示尚未由用户选择。
 */
class AssistantOwnership(val legacyOwnerAssistantId: Uuid?) {
    fun isLegacyOwner(assistantId: Uuid): Boolean =
        legacyOwnerAssistantId != null && assistantId == legacyOwnerAssistantId

    /** 该助手在云端/Continuity 库中的唯一 scope。 */
    fun scopeFor(assistantId: Uuid): String =
        if (isLegacyOwner(assistantId)) AssistantIdentity.LEGACY_CLOUD_SCOPE
        else AssistantIdentity.scopeKey(assistantId)

    /**
     * 该助手的 JSON/DB 文件相对于 filesDir 的路径。
     * 继承者直接沿用旧路径（零拷贝迁移、可回滚）；其它助手使用 assistants/<uuid>/ 独立目录。
     */
    fun relativeDataPath(assistantId: Uuid, legacyRelativePath: String): String {
        val clean = legacyRelativePath.trim('/')
        return if (isLegacyOwner(assistantId)) clean
        else "assistants/${assistantId}/$clean"
    }

    fun canAccess(assistantId: Uuid, scope: String): Boolean = scopeFor(assistantId) == scope

    fun requireAccess(assistantId: Uuid, scope: String) {
        if (!canAccess(assistantId, scope)) {
            throw CrossAssistantAccessException(
                "助手 $assistantId 无权访问 scope=$scope",
            )
        }
    }

    /** 选择继承者：一次性、幂等、不可改选；未选择之前保持 null。 */
    fun selectLegacyOwner(candidate: Uuid, knownAssistantIds: Set<Uuid>): AssistantOwnership {
        require(candidate in knownAssistantIds) { "继承者必须是当前已存在的助手" }
        return when (legacyOwnerAssistantId) {
            candidate -> this
            null -> AssistantOwnership(candidate)
            else -> throw IllegalStateException("旧数据继承者已经选定，不能重复或改选")
        }
    }
}
