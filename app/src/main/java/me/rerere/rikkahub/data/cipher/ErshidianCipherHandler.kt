package me.rerere.rikkahub.data.cipher

import android.content.Context
import me.rerere.rikkahub.data.ershidian.ErshidianStore

/**
 * 24 点示范处理器：页面答对后在她的那句话里放 `[算对/24-<局数>-<开始时间>]`。
 *
 * 处理器只核对本地存档（局数、开始时间、这局是否真的答对），不重复计分——
 * 计分在页面提交答案时已经完成；校验通过才发回执，对不上就给失败话术。
 */
class ErshidianCipherHandler(private val context: Context) : CipherHandler {
    override val action: String = ACTION

    override fun handle(event: CipherEvent): CipherOutcome {
        val id = event.id
            ?: return CipherOutcome(false, "缺少事件 ID，无法核对是哪一局，没有记分。")
        val parts = id.split("-")
        if (parts.size != 3 || parts[0] != "24") {
            return CipherOutcome(false, "事件 ID 格式不对（应形如 24-局数-开始时间），没有记分。")
        }
        val rounds = parts[1].toIntOrNull()
        val startedAt = parts[2].toLongOrNull()
        if (rounds == null || startedAt == null) {
            return CipherOutcome(false, "事件 ID 里的局数或时间看不懂，没有记分。")
        }
        ErshidianStore.ensureRound(context)
        val state = ErshidianStore.state.value
        if (state.rounds != rounds || state.startedAt != startedAt) {
            return CipherOutcome(false, "这条回执对应的是旧的一局，不是当前的题，已忽略。")
        }
        if (!state.herSolved) {
            return CipherOutcome(false, "本地存档显示她这一局还没答对，这条「算对」没有得到确认。")
        }
        return CipherOutcome(
            true,
            "她这局答对了（第 ${state.rounds} 局），本地算式 ${state.herAnswer} = 24。页面已计分，不要再加一次。",
        )
    }

    companion object {
        const val ACTION = "算对"
    }
}
