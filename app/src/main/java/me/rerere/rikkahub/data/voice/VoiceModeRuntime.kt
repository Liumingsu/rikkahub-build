package me.rerere.rikkahub.data.voice

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

/** 36 声学语气摘要 / 82 私密模式：通话当前的声音状态（音量、音高、语速、回响、私密开关）。 */
data class VoiceTone(
    /** 0..1 的「当前音量」。 */
    val volume: Float = 0.5f,
    /** true 表示 volume 取自麦克风里用户实际说话的音量（私密模式），否则取系统媒体音量。 */
    val volumeFromMic: Boolean = false,
    val pitch: Float = 1.0f,
    val speed: Float = 1.0f,
    /** 0..1 的回响强度。 */
    val reverb: Float = 0f,
    val privateMode: Boolean = false,
)

/**
 * 语音通话模式的「正在通话」标记与声学语气状态。
 *
 * 设计要点（保缓存）：
 * - 提示词只注入到请求的系统消息里（稳定前缀），不写进消息历史，也不每条消息重复追加；
 * - 通话期间连续几轮的请求前缀保持不变，可以命中提示词缓存；
 * - 声学语气只在「音量分档变化 / 音效参数变化 / 私密模式切换」时追加，平常不变；
 * - 80 韵律特征同理：只保存「这一句」的分档摘要（覆盖，不按句追加），档位组合不变时提示词逐字不变；
 * - 通话结束（语音会话回到 Off/Error）时清掉标记、语气和韵律摘要，提示词自动消失。
 */
object VoiceModeRuntime {
    private val activeConversations: MutableMap<Uuid, Boolean> = ConcurrentHashMap()
    private val tones: MutableMap<Uuid, VoiceTone> = ConcurrentHashMap()
    /** 80 韵律特征：当前会话「这一句」的档位摘要；没有可用数据时不保存。 */
    private val prosodies: MutableMap<Uuid, UserProsody> = ConcurrentHashMap()

    fun setActive(conversationId: Uuid, active: Boolean) {
        if (active) {
            activeConversations[conversationId] = true
        } else {
            activeConversations.remove(conversationId)
            tones.remove(conversationId)
            prosodies.remove(conversationId)
        }
    }

    fun isActive(conversationId: Uuid): Boolean = activeConversations.containsKey(conversationId)

    /** 是否有任意会话正处于语音通话/语音模式中；用于主动来电的「已有通话」守卫。 */
    fun hasActiveVoiceCall(): Boolean = activeConversations.isNotEmpty()

    fun setTone(conversationId: Uuid, tone: VoiceTone?) {
        if (tone == null) tones.remove(conversationId) else tones[conversationId] = tone
    }

    fun toneFor(conversationId: Uuid): VoiceTone? = tones[conversationId]

    /**
     * 80 韵律特征：按「这一句」的档位覆盖保存；null 表示没测到声学数据，直接清空不注入。
     * 同档位重复写入不会改变 promptFor 的输出（保缓存）。
     */
    fun setProsody(conversationId: Uuid, prosody: UserProsody?) {
        if (prosody == null || !prosody.hasData) {
            prosodies.remove(conversationId)
        } else {
            prosodies[conversationId] = prosody
        }
    }

    fun prosodyFor(conversationId: Uuid): UserProsody? = prosodies[conversationId]

    /** 本次请求要追加到系统提示词末尾的语音模式说明；不在通话中返回 null。 */
    fun promptFor(conversationId: Uuid): String? {
        if (!isActive(conversationId)) return null
        val tone = tones[conversationId]
        val prosody = prosodies[conversationId]?.summary()
        if (tone == null && prosody == null) return PROMPT
        return buildString {
            append(PROMPT)
            if (tone != null) {
                append("\n\n")
                append(tonePrompt(tone))
            }
            if (prosody != null) {
                append("\n\n")
                append(prosody)
            }
        }
    }

    /** 把当前声音状态压成一句中文摘要，让模型自己调整说话方式（36 声学语气摘要）。 */
    fun tonePrompt(tone: VoiceTone): String = buildString {
        val volumePercent = (tone.volume.coerceIn(0f, 1f) * 100).toInt()
        val volumeWord = when {
            tone.volume < 0.34f -> "轻声"
            tone.volume < 0.67f -> "正常"
            else -> "响亮"
        }
        append("【当前声学语气】")
        append("用户当前音量：$volumeWord（约 $volumePercent%，")
        append(if (tone.volumeFromMic) "取麦克风说话音量" else "取系统媒体音量")
        append("）；你的声音参数：音高 ")
        append(String.format(Locale.US, "%.2f", tone.pitch))
        append("、语速 ")
        append(String.format(Locale.US, "%.2f", tone.speed))
        if (tone.reverb > 0.05f) {
            append("、回响 ")
            append((tone.reverb.coerceIn(0f, 1f) * 100).toInt())
            append("%")
        }
        append("。")
        when (volumeWord) {
            "轻声" -> append("请放轻声量、放慢语速、句子更短，像在耳边说话。")
            "响亮" -> append("对方那边比较嘈杂/音量偏大，你的语气可以更笃定有力，但不要喊。")
            else -> append("保持自然交谈的语气。")
        }
        if (tone.privateMode) {
            append("\n【私密模式】现在是私密通话：只回应对方需要的那一句，语气放低放柔；")
            append("不要提及设备状态、环境声或其他人，不念旁白。")
        }
    }

    const val PROMPT: String =
        "【语音通话模式】\n" +
            "用户正在用语音和你通话。凡是希望用户「听到」的话，请单独成行、且该行以〔说〕开头（例如：〔说〕今天辛苦啦。）；" +
            "其余文字（旁白、动作、表情、解释、代码等）不要加〔说〕，用户听不到，但会显示在屏幕上。" +
            "回复要口语化、句子短，一次只说完一层意思。" +
            "若下面附有【当前声学语气】或【用户这一句的韵律】，按那个音量、语速、停顿和语气调整你的回复。"
}
