package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.active.ActiveRuleGate
import me.rerere.rikkahub.data.wake.WakeTrace
import me.rerere.rikkahub.data.wake.WakeTraceGate
import me.rerere.rikkahub.data.wake.WakeTraceMode
import me.rerere.rikkahub.data.wake.WakeTraceStore
import kotlin.uuid.Uuid

/**
 * 哨兵的一次检查：看有没有该醒的规则。
 *
 * 三条规矩按顺序过：
 *   1. 她在场就不打扰（A3）
 *   2. 该醒的合成一条（A4）
 *   3. 不打扰的决定也留痕（A2）
 */
object SentinelTicker {

    data class Wake(val rule: SentinelRule, val text: String)

    /** 这次被跳过的原因，用来记流水。 */
    data class Skip(val rule: SentinelRule, val reason: String)

    data class Evaluation(
        val wakes: List<Wake>,
        val skips: List<Skip>,
        val masterEnabled: Boolean,
    )

    suspend fun evaluate(context: Context, assistantId: Uuid): Evaluation = withContext(Dispatchers.IO) {
        val state = SentinelStore.load(context, assistantId)
        if (!state.masterEnabled) {
            return@withContext Evaluation(emptyList(), emptyList(), false)
        }

        val facts = SentinelEngine.facts(context, assistantId)
        val presenceMs = state.presenceWindowMinutes.coerceAtLeast(1) * 60_000L
        val sheIsHere = facts.lastUserMessageMs > 0L && facts.nowMs - facts.lastUserMessageMs < presenceMs

        val wakes = mutableListOf<Wake>()
        val skips = mutableListOf<Skip>()

        state.rules.filter { it.enabled }.forEach { rule ->
            when (SentinelEngine.evaluate(rule, facts)) {
                SentinelCondition.DUE -> {
                    if (sheIsHere) {
                        skips += Skip(rule, "她刚还在说话（${state.presenceWindowMinutes} 分钟内）")
                    } else if (SentinelEngine.roll(rule)) {
                        wakes += Wake(rule, rule.prompt.ifBlank { defaultText(rule) })
                    } else {
                        skips += Skip(rule, "这次概率没掷中")
                    }
                }
                SentinelCondition.WAITING -> Unit
                SentinelCondition.DONE -> Unit
            }
        }

        Evaluation(wakes, skips, true)
    }

    /**
     * 检查、把该醒的真的说出来。返回这次醒了没。
     *
     * [speak] 不为空时，先试着让它真的往对话里写一句；
     * 写不进去（没有对话、模型失败）再退回通知。
     */
    suspend fun tick(
        context: Context,
        assistantId: Uuid,
        speak: (suspend (title: String, text: String) -> Boolean)? = null,
    ): Int = withContext(Dispatchers.IO) {
        val result = evaluate(context, assistantId)
        if (result.skips.isNotEmpty()) {
            SentinelStore.recordSkips(context, assistantId, result.skips.map { it.rule.name.ifBlank { "规则" } to it.reason })
        }
        val wakes = result.wakes
        if (wakes.isEmpty()) return@withContext 0

        // A4：多条合成一条，不连轰
        val merged = wakes.take(3)
        val title = if (merged.size == 1) {
            merged.first().rule.name.ifBlank { "助手" }
        } else {
            "助手"
        }
        val text = if (merged.size == 1) {
            merged.first().text
        } else {
            merged.joinToString("\n") { it.text }
        }

        // Wake-Trace 三态：静默、上限、间隔在它开着时按它自己的数判，并决定这一下最多醒到哪一档
        val trace = WakeTraceGate.check(context)
        if (trace.managed && trace.outcome == WakeTraceMode.SILENT) {
            val why = trace.reason.ifBlank { "按设置只记录，不打扰" }
            SentinelStore.recordSkips(context, assistantId, listOf("醒来" to why))
            WakeTraceStore.record(
                context,
                WakeTrace.silent(source = "规则", ruleName = title, reason = why, fact = text),
            )
            return@withContext 0
        }

        // 全局克制规则：总闸、暂停、她正在聊天、同日重复内容（静默、上限、间隔交给 Wake-Trace 时不再重复判）
        // 被拦下时不标记 markFired，规则保持「该醒」状态，下次（15 分钟后）再试
        val gate = ActiveRuleGate.check(context = context, assistantId = assistantId, text = text, ignoreRateLimits = trace.managed)
        if (!gate.allowed) {
            SentinelStore.recordSkips(context, assistantId, listOf("主动消息规则" to gate.reason))
            WakeTraceStore.record(
                context,
                WakeTrace.silent(source = "规则", ruleName = title, reason = gate.reason, fact = text),
            )
            return@withContext 0
        }

        // 只留痕：规则算已经醒过（免得 15 分钟后又来一遍），但这一下不通知、不写对话
        if (trace.managed && trace.outcome == WakeTraceMode.TRACE) {
            merged.forEach { wake -> SentinelStore.markFired(context, assistantId, wake.rule, wake.text) }
            WakeTraceStore.record(
                context,
                WakeTrace.trace(source = "规则", ruleName = title, content = text, fact = text),
            )
            return@withContext 0
        }

        // 先试着真的开口；它自己会发通知
        val spoken = speak?.let { runCatching { it(title, text) }.getOrDefault(false) } ?: false
        if (!spoken) {
            HeartbeatNotifier.show(context = context, assistantId = assistantId, title = title, text = text)
        }
        merged.forEach { wake -> SentinelStore.markFired(context, assistantId, wake.rule, wake.text) }
        ActiveRuleGate.markSent(context, assistantId, gate)
        if (trace.managed) {
            WakeTraceStore.markMessage(context)
            WakeTraceStore.record(
                context,
                WakeTrace.message(source = "规则", ruleName = title, content = text, fact = text),
            )
        }
        merged.size
    }

    fun setMaster(context: Context, assistantId: Uuid, enabled: Boolean) {
        SentinelStore.update(context, assistantId) { it.copy(masterEnabled = enabled) }
        HeartbeatStore.setEnabled(context, assistantId, enabled)
        if (enabled) HeartbeatWorker.ensureScheduled(context, assistantId)
        else HeartbeatWorker.cancel(context, assistantId)
    }

    fun defaultText(rule: SentinelRule): String = when (rule.type) {
        SentinelType.DAILY -> "时间到了。"
        SentinelType.CHAT_IDLE -> "你有一会儿没说话了。"
        SentinelType.INTERVAL -> "在想你。"
        SentinelType.ONCE -> "说好的时间到了。"
    }
}
