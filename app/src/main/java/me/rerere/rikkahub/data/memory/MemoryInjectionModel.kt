package me.rerere.rikkahub.data.memory

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * #220 云端记忆分类与注入预算：纯数据模型 / 默认档位 / trace（不依赖 Android，可 JVM 直编自测）。
 *
 * 设计口径（与 handoff-memory-budget.md 对应）：
 * - 固定类型顺序：[MemoryType.ORDERED] = 身份 → 工作流 → 语气 → 指令 → 近期事项 → 其他。
 * - 必带区：用户钉住（云端 pinned/protected 或标签「置顶/钉住/钉决/pinned」）与身份核心
 *   （deep 层或标签「核心/身份核心/core」）给**完整全文**，独立预算与条数上限，不截断；
 *   超限/超预算的必带条目进入「暂存」并提示用户腾位，不静默丢弃。
 * - 常规区：每类只给摘要/节选（优先 cloud summary，否则正文节选），每类有单独条数与 token 上限，
 *   全局常规区 ≤ regularTokens；未展开条目计入提示，完整原文用 memory_search 取回。
 * - 总预算：最终渲染文本（含固定说明、区头、未展开与暂存提示）的保守估算 ≤ totalTokens。
 * - 关闭某类型是硬过滤：该类型所有条目（含必带）都不注入，原因记为「类型已关闭」。
 * - 估算 token 是**保守估算，不是真分词器**；UI 与注入说明都明示。
 */

enum class MemoryType(val id: String, val label: String) {
    IDENTITY("identity", "身份"),
    WORKFLOW("workflow", "工作流"),
    VOICE("voice", "语气"),
    INSTRUCTION("instruction", "指令"),
    RECENT("recent", "近期事项"),
    OTHER("other", "其他");

    companion object {
        /** 固定输出/统计顺序。 */
        val ORDERED: List<MemoryType> = values().toList()

        fun fromId(raw: String): MemoryType? {
            val v = raw.trim()
            if (v.isEmpty()) return null
            return values().firstOrNull { it.id.equals(v, ignoreCase = true) || it.label == v }
        }
    }
}

/** 作用域：本角色记忆 / 他者旧笔（foreign）/ 待整理素材（尚未写成记忆）。 */
enum class MemoryScope(val id: String, val label: String) {
    OWN("own", "本角色"),
    FOREIGN("foreign", "他者旧笔"),
    MATERIAL("material", "待整理素材"),
}

/** 条目来自云端块的哪一段。 */
enum class MemorySection(val id: String, val label: String) {
    HIT("hit", "检索命中"),
    RECENT("recent", "最近发生"),
    CANDIDATE("candidate", "刚捞到的素材"),
    SNAPSHOT_ONLY("snapshot_only", "本地快照必带(未在云端命中里)"),
}

/** 类型判定依据，写进 trace 供解释与排查。 */
enum class MemoryTypeSource(val label: String) {
    TAG("显式类型标签"),
    LAYER("记忆层（deep=身份）"),
    HEURISTIC("标题/正文启发式"),
    SECTION("云端区块"),
    MATERIAL("素材默认"),
    DEFAULT("默认其他"),
}

/**
 * 纯逻辑输入的一条记忆元数据（由 `CloudMemory` 映射，不直接依赖 Android / 序列化）。
 * 没有本地快照时，规划器只能解析云端渲染块（此时 pinned/core 仅能靠标签信号识别）。
 */
data class MemoryRecord(
    val id: String,
    val layer: String = "",
    val title: String = "",
    val content: String = "",
    val tags: List<String> = emptyList(),
    val at: Long = 0L,
    val importance: Int? = null,
    val summary: String = "",
    val pinned: Boolean = false,
    val protected: Boolean = false,
    val foreign: Boolean = false,
    val happenedAt: String = "",
    val source: String = "",
)

/**
 * 预算档位。默认值：#220 文档的 2000 总预算 / 900 常规命中 / 最多 7 条常驻；
 * 钉住全文 800、身份核心全文 350 是按「必带不截断」单独划出的上限（Orbis 的钉住是摘要、上限 350；
 * 这里钉住给全文，所以单独放宽；两者相加可能超过总预算，由全局裁剪保证最终 ≤ totalTokens）。
 * 常规区的每类条数/ token 上限用于防止单一类型吃满 900。
 */
data class MemoryInjectionBudget(
    val totalTokens: Int = 2000,
    val regularTokens: Int = 900,
    val pinTokens: Int = 800,
    val coreTokens: Int = 350,
    val maxPinned: Int = 7,
    val maxCore: Int = 4,
    val maxRegularPerType: Map<MemoryType, Int> = DEFAULT_MAX_REGULAR_PER_TYPE,
    val typeTokenBudget: Map<MemoryType, Int> = DEFAULT_TYPE_TOKEN_BUDGET,
    val maxMaterials: Int = 3,
    val materialTokens: Int = 220,
    val summaryMaxChars: Int = 140,
    /** 素材只截取引文前若干字，保证 220 token 内至少能放下 2 条素材摘录。 */
    val materialSummaryMaxChars: Int = 80,
) {
    companion object {
        val DEFAULT_MAX_REGULAR_PER_TYPE: Map<MemoryType, Int> = mapOf(
            MemoryType.IDENTITY to 2,
            MemoryType.WORKFLOW to 2,
            MemoryType.VOICE to 2,
            MemoryType.INSTRUCTION to 2,
            MemoryType.RECENT to 3,
            MemoryType.OTHER to 4,
        )

        val DEFAULT_TYPE_TOKEN_BUDGET: Map<MemoryType, Int> = mapOf(
            MemoryType.IDENTITY to 260,
            MemoryType.WORKFLOW to 300,
            MemoryType.VOICE to 260,
            MemoryType.INSTRUCTION to 300,
            MemoryType.RECENT to 340,
            MemoryType.OTHER to 320,
        )

        val DEFAULT = MemoryInjectionBudget()
    }
}

/** 规划请求。[snapshot] 为 null 表示本地全量快照不可用（仍可按云端块注入，只是钉住/核心识别受限）。 */
data class MemoryInjectionRequest(
    val block: String,
    val snapshot: List<MemoryRecord>? = null,
    val snapshotSyncedAt: Long? = null,
    val enabledTypes: Set<MemoryType> = MemoryType.ORDERED.toSet(),
    /** 隐私层（云端记忆 layer = intimate，即「私密记忆」）默认不自动注入；仅在用户在记忆页手动开启后为 true。 */
    val includeIntimate: Boolean = false,
    val budget: MemoryInjectionBudget = MemoryInjectionBudget.DEFAULT,
    val atMillis: Long = 0L,
    val recalledIds: List<String> = emptyList(),
    val candidateIds: List<String> = emptyList(),
    val snapshotError: String = "",
)

/** 规划结果：[block] 为最终注入文本；云端块为空时为 null（调用方走原回退）；trace 供页面解释。 */
data class MemoryInjectionResult(
    val block: String?,
    val trace: MemoryInjectionTrace,
)

enum class MemoryInjectionStatus(val label: String) {
    INJECTED("已注入"),
    EMPTY("云端返回空块，走原回退"),
    FALLBACK("云端超时/失败，走原回退"),
    SKIPPED("本轮没有正常用户消息，未请求"),
    DISABLED("云端记忆总开关已关闭"),
    RAW_PASSTHROUGH("未解析到记忆条目，按云端原文附加"),
    BUDGET_TOO_SMALL("预算过小，本轮不注入"),
}

enum class MemoryOmissionReason(val label: String) {
    TYPE_DISABLED("所属类型已关闭"),
    /** 隐私层（intimate）默认不注入；用户未在记忆页「本轮记忆注入」里手动开启时的原因。不计入未展开/暂存。 */
    PRIVACY_LAYER("隐私层（私密记忆）默认不自动注入，可在「本轮记忆注入」里手动开启"),
    DUPLICATE("重复命中，已合并到首次出现"),
    PIN_LIMIT("钉住条数超出上限，暂存待腾位"),
    PIN_BUDGET("钉住全文超出钉住预算，暂存待腾位"),
    CORE_LIMIT("身份核心条数超出上限，暂存待腾位"),
    CORE_BUDGET("身份核心全文超出核心预算，暂存待腾位"),
    TOTAL_BUDGET("总预算不足，被全局裁剪"),
    REGULAR_LIMIT("超出该类型常规条数上限"),
    REGULAR_TYPE_BUDGET("超出该类型常规 token 上限"),
    REGULAR_BUDGET("常规区 token 预算已用尽"),
    MATERIAL_LIMIT("超出素材条数上限"),
    MATERIAL_BUDGET("超出素材 token 上限"),
    ;

    /** 计入「暂存待腾位」的必带溢出原因。 */
    val isPending: Boolean
        get() = this == PIN_LIMIT || this == PIN_BUDGET || this == CORE_LIMIT || this == CORE_BUDGET ||
            this == TOTAL_BUDGET
}

data class InjectedMemory(
    val id: String,
    val title: String,
    val type: MemoryType,
    val scope: MemoryScope,
    val mandatory: Boolean,
    /** pin / core / regular / material */
    val tier: String,
    val estimatedTokens: Int,
    val isSummary: Boolean,
)

data class OmittedMemory(
    val id: String,
    val title: String,
    val type: MemoryType,
    val scope: MemoryScope,
    val mandatory: Boolean,
    val reason: MemoryOmissionReason,
)

data class TypeInjectionStat(
    val type: MemoryType,
    val enabled: Boolean,
    val injectedCount: Int,
    val estimatedTokens: Int,
    val omittedCount: Int,
)

/** 最近一轮云端记忆注入的可解释快照（不落敏感原文；只含标题、id、类型、token、原因）。 */
data class MemoryInjectionTrace(
    val atMillis: Long = 0L,
    val status: MemoryInjectionStatus = MemoryInjectionStatus.INJECTED,
    val note: String = "",
    val totalBudget: Int = 2000,
    val estimatedTokens: Int = 0,
    val regularBudget: Int = 900,
    val regularTokens: Int = 0,
    val pinBudget: Int = 800,
    val pinTokens: Int = 0,
    val coreBudget: Int = 350,
    val coreTokens: Int = 0,
    val pinnedInjected: Int = 0,
    val coreInjected: Int = 0,
    val regularInjected: Int = 0,
    val unexpandedCount: Int = 0,
    val pendingCount: Int = 0,
    /** 本轮是否由用户主动开启了隐私层（intimate 层）自动注入。 */
    val privacyLayerEnabled: Boolean = false,
    /** 因隐私层默认不注入而跳过的条数（仅在本地页面解释；不会出现在提示文案里）。 */
    val privacyOmitted: Int = 0,
    val injected: List<InjectedMemory> = emptyList(),
    val omitted: List<OmittedMemory> = emptyList(),
    val typeStats: List<TypeInjectionStat> = emptyList(),
    val hitIds: List<String> = emptyList(),
    val recentIds: List<String> = emptyList(),
    val candidateIds: List<String> = emptyList(),
    val snapshotUsed: Boolean = false,
    val snapshotSyncedAt: Long? = null,
    val enabledTypes: List<MemoryType> = emptyList(),
) {
    /** 供 MemoryCloudPage 面板直接展示的多行解释文本（不含原文，不泄隐私）。 */
    fun toDebugText(): String {
        val time = if (atMillis > 0) {
            runCatching { SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(atMillis)) }.getOrDefault("")
        } else ""
        val head = if (time.isNotBlank()) "${status.label}（$time）" else status.label
        val sb = StringBuilder()
        sb.append("本轮注入：").append(head)
        if (note.isNotBlank()) sb.append("｜").append(note)
        when (status) {
            MemoryInjectionStatus.FALLBACK, MemoryInjectionStatus.EMPTY, MemoryInjectionStatus.SKIPPED, MemoryInjectionStatus.DISABLED,
            MemoryInjectionStatus.BUDGET_TOO_SMALL -> {
                return sb.toString()
            }
            else -> Unit
        }
        sb.append('\n').append(
            "估算 token：$estimatedTokens / $totalBudget（常规 $regularTokens/$regularBudget · " +
                "钉住 $pinTokens/$pinBudget · 核心 $coreTokens/$coreBudget）"
        )
        sb.append('\n').append(
            "条目：必带 ${pinnedInjected + coreInjected}（钉住 $pinnedInjected、核心 $coreInjected）· " +
                "常规 $regularInjected；未展开 $unexpandedCount 条；暂存待腾位 $pendingCount 条"
        )
        sb.append('\n').append(
            if (privacyLayerEnabled) {
                "隐私层（私密记忆）：已由用户手动开启，本轮按普通类型规则参与预算"
            } else {
                "隐私层（私密记忆）：默认不自动注入；本轮跳过 $privacyOmitted 条" +
                    if (privacyOmitted > 0) "（如确需自动注入，请在「本轮记忆注入」里手动开启）" else ""
            }
        )
        sb.append('\n').append(
            "云端命中：检索 ${hitIds.size} 条、最近 ${recentIds.size} 条、素材 ${candidateIds.size} 条" +
                if (snapshotUsed) "；本地快照可用" else "；本地快照不可用（钉住/核心仅按标签识别）"
        )
        if (typeStats.isNotEmpty()) {
            sb.append("\n各类型：")
            typeStats.forEach { st ->
                sb.append("\n· ${st.type.label}：")
                if (!st.enabled) {
                    sb.append("已关闭（跳过 ${st.omittedCount} 条）")
                } else {
                    sb.append("注入 ${st.injectedCount} 条（估算 ${st.estimatedTokens} token）")
                    if (st.omittedCount > 0) sb.append("，未注入 ${st.omittedCount} 条")
                }
            }
        }
        if (omitted.isNotEmpty()) {
            sb.append("\n未注入原因：")
            val lines = omitted.take(MAX_DEBUG_OMISSIONS)
            lines.forEach { o ->
                sb.append("\n· ${o.id}「${o.title.take(16)}」[${o.type.label}]：${o.reason.label}")
            }
            if (omitted.size > lines.size) sb.append("\n· …等共 ${omitted.size} 条")
        }
        val pending = omitted.filter { it.mandatory && it.reason.isPending }
        if (pending.isNotEmpty()) {
            sb.append("\n暂存钉住/核心（腾位后下轮自动重试）：")
            pending.take(MAX_DEBUG_PENDING_TITLES).forEach { o ->
                sb.append("\n· ${o.id}「${o.title.take(18)}」：${o.reason.label}")
            }
            if (pending.size > MAX_DEBUG_PENDING_TITLES) sb.append("\n· …等共 ${pending.size} 条")
            sb.append("\n提示：请到记忆库取消部分钉住或缩短内容以腾位。")
        }
        return sb.toString()
    }

    companion object {
        private const val MAX_DEBUG_OMISSIONS = 24
        private const val MAX_DEBUG_PENDING_TITLES = 6
    }
}
