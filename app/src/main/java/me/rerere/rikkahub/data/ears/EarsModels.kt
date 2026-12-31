package me.rerere.rikkahub.data.ears

import kotlinx.serialization.Serializable

/**
 * 六段能量/明亮度里的一段。字段都用 Int/Float，便于写进 JSON 存档。
 */
@Serializable
data class EarsSegment(
    /** 这一段开始时间（毫秒） */
    val startMs: Int = 0,
    /** 这一段结束时间（毫秒） */
    val endMs: Int = 0,
    /** 这一段的平均响度（dBFS，安静段可能接近 -120） */
    val meanDb: Float = 0f,
    /** 这一段的峰值响度（dBFS） */
    val peakDb: Float = 0f,
    /** 过零率粗估的「明亮度」（次/秒），不是严格频谱质心 */
    val brightness: Int = 0,
)

/**
 * 一次「听声音」的结果。全部由本地解码 + 简单信号处理得到，不联网、不依赖模型。
 *
 * 字段都用 Int/Float 存，方便直接写进 JSON 存档；envelope 是给页面上画响度曲线用的
 * 相对值（0..1，已做开方放大），不是原始波形。
 *
 * 后半部分字段参考 ocean-listen（MIT）的浅听字段做了离线规则粗估：
 * 节拍 BPM、声音类型粗判、六段能量/亮度走势、停顿占比、语调起伏、能量动态范围、
 * 说话段落规律性。旧存档没有这些字段时按默认值读入，不会崩。
 */
@Serializable
data class EarsResult(
    /** 本机生成的记录 id（页面/存档去重用） */
    val id: String = "",
    /** 分析时间（毫秒时间戳） */
    val at: Long = 0L,
    /** 展示名：一般是文件名 */
    val label: String = "",
    /** 声音总时长（毫秒） */
    val durationMs: Int = 0,
    /** 检测到的「在说话」时长（毫秒） */
    val activeMs: Int = 0,
    /** 分析时用的采样率（已降采样，不是原文件采样率） */
    val sampleRate: Int = 0,
    /** 中位基频（Hz）；0 = 没听出稳定音高 */
    val pitchHz: Int = 0,
    /** 有声帧基频的下界（约 10% 分位） */
    val pitchLowHz: Int = 0,
    /** 有声帧基频的上界（约 90% 分位） */
    val pitchHighHz: Int = 0,
    /** 粗估的音节数（响度峰计数） */
    val syllables: Int = 0,
    /** 粗估语速（音节/分钟，按说话时长算） */
    val syllablesPerMinute: Int = 0,
    /** 中间明显停顿（>= 250ms）的次数 */
    val pauseCount: Int = 0,
    /** 最长一次停顿（毫秒） */
    val longestPauseMs: Int = 0,
    /** 说话时段的平均响度（dBFS） */
    val meanDb: Float = 0f,
    /** 峰值响度（dBFS） */
    val peakDb: Float = 0f,
    /** 响度曲线（0..1），最多 160 根 */
    val envelope: List<Float> = emptyList(),
    /** 声音太长时只分析了前面一段（最多 5 分钟） */
    val truncated: Boolean = false,

    // ---- 以下为 ocean-listen 浅听思路的离线规则粗估（旧记录为默认空值） ----

    /** 节拍粗估（BPM）；0 = 没听出稳定节拍 */
    val bpm: Int = 0,
    /** 节拍明显程度（0..100，起音能量自相关峰） */
    val beatStrength: Int = 0,
    /** 声音类型粗判：music / mixed / voice / solo；空 = 旧记录没算过 */
    val soundKind: String = "",
    /** 类型粗判的把握（0..100） */
    val soundKindConfidence: Int = 0,
    /** 类型粗判的中文理由（给人/模型看的一句话） */
    val soundKindReason: String = "",
    /** 说话/有声段占比（0..100） */
    val vocalCoveragePercent: Int = 0,
    /** 把声音平均分成 6 段后的能量与明亮度 */
    val segments: List<EarsSegment> = emptyList(),
    /** 整体能量走势：rising / falling / flat（前两段→后两段） */
    val energyTrend: String = "",
    /** 明亮度走势（过零率粗估）：rising / falling / flat */
    val brightnessTrend: String = "",
    /** 说话段落之间的停顿占比（0..100） */
    val pauseRatioPercent: Int = 0,
    /** 停顿模式：frequent_pauses / natural_pauses / continuous */
    val pauseLabel: String = "",
    /** 语调起伏：expressive / varied / monotone / flat */
    val intonationLabel: String = "",
    /** 基频 10%–90% 分位跨度（半音） */
    val pitchRangeSemitones: Float = 0f,
    /** 说话时段响度 10%–90% 分位的动态范围（dB） */
    val energyDynamicRangeDb: Float = 0f,
    /** 说话段落长短规律性：regular / irregular */
    val rhythmRegularityLabel: String = "",
)
