package me.rerere.rikkahub.data.archive

/**
 * 情绪坐标的本地粗标：只按关键词/标点规则打标，不调模型、不联网。
 *
 * valence（愉悦度）：-1（难受）.. 1（开心），0 表示没打标 / 中性。
 * arousal（唤醒度）：0（平静）.. 1（激动），0 表示没打标 / 平静。
 *
 * 老数据没有这两个字段时走默认值 0/0；文本里没有任何信号时也返回 0/0。
 */
object EmotionTagger {
    private val POSITIVE = listOf(
        "开心", "高兴", "喜欢", "爱", "幸福", "温暖", "太好了", "哈哈", "满足", "安心",
        "放心", "期待", "想你", "抱抱", "谢谢", "好吃", "好玩", "舒服", "顺利", "成功",
    )
    private val NEGATIVE = listOf(
        "难过", "伤心", "哭", "讨厌", "害怕", "焦虑", "崩溃", "生气", "气死", "失望",
        "孤独", "累", "疼", "痛", "委屈", "烦", "糟糕", "失败", "难受", "担心",
    )
    private val HIGH_AROUSAL = listOf(
        "！", "!", "激动", "兴奋", "炸", "急", "生气", "害怕", "崩溃", "哭", "笑死", "哈哈", "气死",
    )
    private val LOW_AROUSAL = listOf("平静", "安心", "放心", "困", "睡", "安静")

    // 语气用的关键词分组：和上面的情绪坐标分开，语气是「怎么说」而不是「多开心」
    private val TONE_ANGRY = listOf("生气", "气死", "火大", "烦", "讨厌", "过分")
    private val TONE_ANXIOUS = listOf("害怕", "焦虑", "担心", "紧张", "不安", "心慌")
    private val TONE_SAD = listOf("难过", "伤心", "哭", "委屈", "失望", "低落", "难受")
    private val TONE_HAPPY = listOf("开心", "高兴", "喜欢", "太好了", "哈哈", "笑死", "幸福", "期待", "兴奋")
    private val TONE_WARM = listOf("谢谢", "抱抱", "温暖", "安心", "放心", "舒服", "想你")
    private val TONE_SLEEPY = listOf("困", "想睡", "晚安", "睡觉")

    /** 返回 (valence, arousal)，都保留两位小数；空文本或没有信号时返回 (0f, 0f)。 */
    fun tag(text: String): Pair<Float, Float> {
        if (text.isBlank()) return 0f to 0f
        val lower = text.lowercase()
        var pos = 0
        var neg = 0
        var high = 0
        var low = 0
        POSITIVE.forEach { if (lower.contains(it)) pos++ }
        NEGATIVE.forEach { if (lower.contains(it)) neg++ }
        HIGH_AROUSAL.forEach { if (lower.contains(it)) high++ }
        LOW_AROUSAL.forEach { if (lower.contains(it)) low++ }

        val signals = pos + neg
        val valence = if (signals == 0) 0f else ((pos - neg).toFloat() / signals.toFloat()).coerceIn(-1f, 1f)
        val arousal = when {
            high + low > 0 -> {
                val base = high.toFloat() / (high + low).toFloat() * 0.6f
                (base + 0.2f * maxOf(pos, neg)).coerceIn(0f, 1f)
            }
            signals > 0 -> (0.2f * maxOf(pos, neg)).coerceIn(0f, 1f)
            else -> 0f
        }
        return round2(valence) to round2(arousal)
    }

    /** 给界面/提示词用的中文标签。 */
    fun label(valence: Float, arousal: Float): String = when {
        valence == 0f && arousal == 0f -> "未标注"
        valence >= 0.25f && arousal >= 0.5f -> "明快"
        valence >= 0.25f -> "温暖"
        valence <= -0.25f && arousal >= 0.5f -> "激动"
        valence <= -0.25f -> "低落"
        arousal >= 0.5f -> "起伏"
        else -> "平静"
    }

    /**
     * 语气标注（不是情绪坐标）：先看关键词，再看情绪坐标兜底。
     * 旧数据没有 tone 字段时用它现算一个中文语气，不写盘。
     */
    fun tone(text: String, valence: Float, arousal: Float): String {
        if (text.isBlank()) return if (valence == 0f && arousal == 0f) "未标注" else label(valence, arousal)
        val lower = text.lowercase()
        return when {
            TONE_ANGRY.any { lower.contains(it) } -> "有点冲"
            TONE_ANXIOUS.any { lower.contains(it) } -> "不安"
            TONE_SAD.any { lower.contains(it) } -> "低落"
            TONE_HAPPY.any { lower.contains(it) } -> "轻快"
            TONE_WARM.any { lower.contains(it) } -> "温和"
            TONE_SLEEPY.any { lower.contains(it) } -> "困倦"
            else -> label(valence, arousal)
        }
    }

    private fun round2(value: Float): Float = kotlin.math.round(value * 100f) / 100f
}
