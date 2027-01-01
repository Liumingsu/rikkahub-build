package me.rerere.rikkahub.data.repository

import me.rerere.rikkahub.data.identity.AssistantIdentity
import me.rerere.rikkahub.data.identity.AssistantOwnership
import me.rerere.rikkahub.data.model.Assistant

/**
 * 云记忆 / Continuity 记忆的归属角色。
 *
 * 只认助手 UUID：
 * - 旧共享池的唯一继承者显式映射到历史键 [LEGACY_CLOUD_SCOPE]（`liuxingzhou`），
 *   以便继续访问旧云端记忆；该键不再被多个助手共用。
 * - 其它助手使用 `assistant_<无连字符 UUID>`，改名、重名、空名字都不影响归属。
 * - 未选择继承者时，任何助手都不会落到 `liuxingzhou`，各自使用独立空空间。
 */
object CloudMemoryIdentity {
    const val JIAREN = AssistantIdentity.LEGACY_CLOUD_SCOPE
    const val XIAOSHEN = "xiaoshen"

    @Volatile
    private var ownership: AssistantOwnership = AssistantOwnership(null)

    fun setOwnership(value: AssistantOwnership) {
        ownership = value
    }

    fun currentOwnership(): AssistantOwnership = ownership

    /** 角色身份与记忆作用域统一按 UUID 派生；不再按显示名映射。 */
    fun characterFor(assistant: Assistant): String = ownership.scopeFor(assistant.id)

    /** 记忆库归属；与 [characterFor] 一致，绝不返回所有助手共用的公共角色。 */
    fun memoryCharacterFor(assistant: Assistant): String = characterFor(assistant)

    fun scopeFor(assistantId: kotlin.uuid.Uuid): String = ownership.scopeFor(assistantId)
}
