package me.rerere.rikkahub.data.repository

import me.rerere.rikkahub.data.model.Assistant

/** 云记忆的归属角色：先生与小深各自独立，其它助手使用自己的稳定 id。 */
object CloudMemoryIdentity {
    const val JIAREN = "liuxingzhou"
    const val XIAOSHEN = "xiaoshen"

    fun characterFor(assistant: Assistant): String = when (assistant.name.trim()) {
        "先生" -> JIAREN
        "小深" -> XIAOSHEN
        else -> "assistant_${assistant.id}"
    }

    /**
     * 记忆库归属：所有助手共用先生的那一份 Continuity 记忆库，都可读可写。
     * 角色身份仍用 [characterFor]（心跳自述、提示词等保持隔离），记忆存取统一走这里。
     */
    fun memoryCharacterFor(@Suppress("UNUSED_PARAMETER") assistant: Assistant): String = JIAREN
}
