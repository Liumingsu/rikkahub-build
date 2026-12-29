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
}
