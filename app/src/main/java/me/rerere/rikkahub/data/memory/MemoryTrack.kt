package me.rerere.rikkahub.data.memory

import me.rerere.rikkahub.data.archive.EmotionTagger

/**
 * 记忆的双轨：
 * - [FACT] 事实轨：客观事实（时间、地点、事件、稳定偏好），默认轨。
 * - [EMOTION] 情绪轨：用户当时的感受与强度，附带愉悦度/唤醒度坐标。
 */
enum class MemoryTrack(val id: String, val label: String) {
    FACT("fact", "事实轨"),
    EMOTION("emotion", "情绪轨");

    /** 情绪轨按正文自动粗标情感坐标；事实轨恒为 0/0。 */
    fun signalFor(text: String): EmotionSignal =
        if (this == EMOTION) {
            val (valence, arousal) = EmotionTagger.tag(text)
            EmotionSignal(valence, arousal)
        } else {
            EmotionSignal(0f, 0f)
        }

    companion object {
        val ALL: List<MemoryTrack> get() = listOf(FACT, EMOTION)

        /** 旧数据没有 track 字段或写了未知值时归到事实轨。 */
        fun parse(value: String?): MemoryTrack = when (value?.trim()?.lowercase()) {
            EMOTION.id -> EMOTION
            else -> FACT
        }
    }
}

/** 情绪轨的坐标：valence -1..1，arousal 0..1；标签复用归档的情绪粗标。 */
data class EmotionSignal(val valence: Float, val arousal: Float) {
    val label: String get() = EmotionTagger.label(valence, arousal)
}
