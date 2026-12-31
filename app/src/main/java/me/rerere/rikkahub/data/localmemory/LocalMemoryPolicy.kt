package me.rerere.rikkahub.data.localmemory

/**
 * 访问策略（纯逻辑，工具与召回共用）：
 * - 必须绑定当前助手；未绑定直接拒绝。
 * - 写动作只能作用于当前助手，且需要：非只读会话 + 用户为当前助手开启了写入开关。
 * - 读动作默认只能访问当前助手；跨助手读取必须由用户单独开启，且写入永远不可跨助手。
 * - 自动召回/搜索/list/注入都排除私密条目与私密会话来源；只有按 id 显式 read 能读私密条目。
 */
object LocalMemoryPolicy {
    const val SOURCE_MODEL = "model"
    const val SOURCE_USER = "user"
    const val ACTOR_MODEL = "model"
    const val ACTOR_USER = "user"

    const val REVISION_CREATED = "created"
    const val REVISION_UPDATED = "updated"
    const val REVISION_DELETED = "deleted"
    const val REVISION_RESTORED = "restored"

    data class Gate(
        val error: LocalMemoryError? = null,
        val message: String? = null,
    ) {
        val allowed: Boolean get() = error == null
    }

    fun check(
        action: LocalMemoryAction,
        currentAssistantId: String?,
        targetAssistantId: String? = null,
        writeEnabled: Boolean = false,
        crossAssistantReadEnabled: Boolean = false,
        sessionReadOnly: Boolean = true,
    ): Gate {
        val current = currentAssistantId?.trim().orEmpty()
        if (current.isEmpty()) {
            return Gate(LocalMemoryError.ASSISTANT_SCOPE_REQUIRED, "未绑定当前助手，无法使用本机记忆")
        }
        val target = targetAssistantId?.trim().orEmpty().ifEmpty { current }
        val crossAssistant = target != current
        if (action.isWrite) {
            if (crossAssistant) {
                return Gate(
                    LocalMemoryError.CROSS_ASSISTANT_DENIED,
                    "写入只能作用于当前助手；不能修改其他助手的本机记忆",
                )
            }
            if (sessionReadOnly) {
                return Gate(
                    LocalMemoryError.READONLY_SESSION,
                    "当前会话不可写（只读或未绑定会话），已拒绝写入本机记忆",
                )
            }
            if (!writeEnabled) {
                return Gate(
                    LocalMemoryError.LOCAL_MEMORY_DISABLED,
                    "当前助手尚未开启本机记忆写入；请用户到「设置 → 本机记忆」打开「允许当前助手写入」",
                )
            }
            return Gate()
        }
        if (crossAssistant && !crossAssistantReadEnabled) {
            return Gate(
                LocalMemoryError.CROSS_ASSISTANT_DENIED,
                "跨助手读取未开启；默认只能访问当前助手的本机记忆",
            )
        }
        return Gate()
    }

    /**
     * 自动召回/search/list/注入的可见性：私密条目永不出现在自动路径；
     * 来源于私密会话的条目也永不出现在自动路径。
     */
    fun isVisibleToModel(entry: LocalMemoryEntry, privateChatIds: Set<String>): Boolean {
        if (entry.isPrivate) return false
        val source = entry.sourceConversationId
        if (source != null && source in privateChatIds) return false
        return true
    }
}

/**
 * 只读会话闸门。仓库目前没有统一的“只读会话”判定接口，因此默认 fail-closed：
 * provider 返回 true 表示只读；工具在 conversationId 为空时也视为只读。
 * lead 可在聊天会话层调用 [setReadOnlySessionProvider] 注入真实判定。
 */
object LocalMemorySessionGate {
    @Volatile
    private var provider: (String?) -> Boolean = { false }

    fun setReadOnlySessionProvider(provider: (String?) -> Boolean) {
        this.provider = provider
    }

    fun isReadOnly(conversationId: String?): Boolean =
        runCatching { provider(conversationId) }.getOrDefault(false)
}
