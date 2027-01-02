package me.rerere.rikkahub.data.ai

import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.UIMessageQuote
import me.rerere.rikkahub.data.model.Conversation
import kotlin.uuid.Uuid

sealed interface HeartbeatTurnResult {
    /** 这一轮真正走完了模型/工具循环；[message] 是最后一条助手文字，沉默时为空。 */
    data class Completed(val spoken: Boolean, val message: String) : HeartbeatTurnResult

    /** 会话正忙、在等工具审批，或收件箱里还有用户消息，这次让给它。 */
    data object Busy : HeartbeatTurnResult

    data object Failed : HeartbeatTurnResult

    /** 非 ChatService 的投递实现（例如单元测试桩）没有心跳运行能力。 */
    data object Unsupported : HeartbeatTurnResult
}

/**
 * 数据层访问对话读写能力的窄契约。
 *
 * 心跳、媒体回传、定时/约定投递等数据层代码只通过这里读取会话与投递消息或通知；
 * 具体实现由 service 层的 ChatService 提供（Koin 中把本接口绑定到 ChatService），
 * 这样 data 包不需要反向依赖 service 包。方法签名与 ChatService 现有公开方法一致，行为不变。
 */
interface ChatDelivery {
    /** 会话的最新内容：已加载的以内存为准，否则读数据库。 */
    suspend fun getConversation(conversationId: Uuid): Conversation?

    /**
     * 把消息放进会话收件箱。
     * [answer] 为 false 时只留一条用户侧消息、不额外触发 AI 回复。
     */
    fun sendMessage(
        conversationId: Uuid,
        content: List<UIMessagePart>,
        answer: Boolean = true,
        quote: UIMessageQuote? = null,
    )

    /** 放入一条运行时通知，例如后台命令结束、查岗或约定到点的提醒。 */
    fun postNotice(conversationId: Uuid, key: String, notice: UIMessagePart.Notice)

    /**
     * 在真实会话里跑一次完整心跳轮：留下可见的心跳通知、带工具走正常
     * Agent 循环、等待结果。默认不支持，方便既有测试桩保持原行为。
     */
    suspend fun runHeartbeatTurn(
        conversationId: Uuid,
        key: String,
        prompt: String,
        instruction: String,
    ): HeartbeatTurnResult = HeartbeatTurnResult.Unsupported
}
