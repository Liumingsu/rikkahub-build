package me.rerere.rikkahub.data.voice

/**
 * 80 韵律特征（音高/响度/语速/停顿/气声）→ 提示。
 *
 * 这里只存「档位」，不存原始数值：
 * - 同样的档位组合一定得到同样的摘要字符串，档位不变提示词就逐字不变，保住系统提示词前缀缓存；
 * - 每句只有一组值（覆盖保存，不按句追加），语音会话结束时清空；
 * - 任何一个维度都没测到（或分析失败）时 hasData 为 false，运行时不会注入。
 */
data class UserProsody(
    val pitch: PitchBand? = null,
    val volume: VolumeBand? = null,
    val rate: RateBand? = null,
    val pause: PauseBand? = null,
    val breath: BreathBand? = null,
) {
    /** 音高（基频中位数）：低频偏低 / 中频适中 / 高频偏高。 */
    enum class PitchBand(val label: String) { Low("偏低"), Normal("适中"), High("偏高") }

    /** 说话响度（按绝对 dBFS 粗估）：轻声 / 正常 / 响亮。 */
    enum class VolumeBand(val label: String) { Soft("轻声"), Normal("正常"), Loud("响亮") }

    /** 语速（每分钟「音节点」数粗估）：偏慢 / 适中 / 偏快。 */
    enum class RateBand(val label: String) { Slow("偏慢"), Normal("适中"), Fast("偏快") }

    /** 停顿（句内 ≥250ms 空白占总时长的比例）：较少 / 适中 / 较多。 */
    enum class PauseBand(val label: String) { Few("较少"), Normal("适中"), Many("较多") }

    /** 气声（浊音帧的平均周期相关度，越低越「漏气/沙哑」）：少 / 中等 / 明显。 */
    enum class BreathBand(val label: String) { Clear("少"), Normal("中等"), Breathy("明显") }

    val hasData: Boolean
        get() = pitch != null || volume != null || rate != null || pause != null || breath != null

    /**
     * 给模型看的一小段中文摘要；没有任何档位时返回 null（调用方据此不注入）。
     * 输出只由档位决定，是纯函数。
     */
    fun summary(): String? {
        if (!hasData) return null
        val parts = buildList {
            pitch?.let { add("音高：${it.label}") }
            volume?.let { add("音量：${it.label}") }
            rate?.let { add("语速：${it.label}") }
            pause?.let { add("停顿：${it.label}") }
            breath?.let { add("气声：${it.label}") }
        }
        val advice = buildList {
            if (volume == VolumeBand.Soft) add("放轻声量、放慢语速、句子更短")
            if (volume == VolumeBand.Loud) add("语气可以更笃定有力，但不要喊")
            if (rate == RateBand.Slow) add("你的语速也放慢一点，别抢话")
            if (rate == RateBand.Fast) add("你的语速可以稍快些，跟上对方")
            if (pause == PauseBand.Many) add("对方停顿较多，多留一点空白，等对方说完再回应")
            if (breath == BreathBand.Breathy) add("对方声音带气声，你的语气要放柔、别太响亮")
            if (pitch == PitchBand.High) add("对方音高偏高，语气可以轻快柔和些")
            if (pitch == PitchBand.Low) add("对方音高偏低，语气可以沉稳些")
        }
        return buildString {
            append("【用户这一句的韵律】")
            append(parts.joinToString("；"))
            append("。")
            if (advice.isEmpty()) {
                append("请按这个感觉自然回应即可。")
            } else {
                append("请据此调整你的回复：")
                append(advice.joinToString("；"))
                append("。")
            }
        }
    }
}
