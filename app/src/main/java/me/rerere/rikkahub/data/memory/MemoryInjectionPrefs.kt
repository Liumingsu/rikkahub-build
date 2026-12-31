package me.rerere.rikkahub.data.memory

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * #220 注入预算档位（本地持久化在独立 SharedPreferences，不改 Settings.kt）。
 *
 * 三档都沿用「固定顺序 + 必带全文不截断 + 摘要优先」同一套算法，只改数字；
 * 默认 [BALANCED] 即文档要求的 2000 总预算 / 900 常规命中 / 最多 7 条常驻（钉住 + 核心同池上限口径见 planner）。
 * 钉住全文 800 / 核心全文 350 是必带的独立预算；全量裁剪仍保证最终文本 ≤ totalTokens。
 */
enum class MemoryInjectionBudgetMode(
    val id: Int,
    val label: String,
    val summary: String,
    val budget: MemoryInjectionBudget,
) {
    COMPACT(
        id = 0,
        label = "精简",
        summary = "总 1200 · 常规 520 · 钉住 ≤5 条",
        budget = MemoryInjectionBudget(
            totalTokens = 1200,
            regularTokens = 520,
            pinTokens = 460,
            coreTokens = 220,
            maxPinned = 5,
            maxCore = 3,
            maxRegularPerType = mapOf(
                MemoryType.IDENTITY to 1,
                MemoryType.WORKFLOW to 1,
                MemoryType.VOICE to 1,
                MemoryType.INSTRUCTION to 2,
                MemoryType.RECENT to 2,
                MemoryType.OTHER to 2,
            ),
            typeTokenBudget = mapOf(
                MemoryType.IDENTITY to 200,
                MemoryType.WORKFLOW to 170,
                MemoryType.VOICE to 150,
                MemoryType.INSTRUCTION to 190,
                MemoryType.RECENT to 200,
                MemoryType.OTHER to 200,
            ),
            maxMaterials = 2,
            materialTokens = 140,
            summaryMaxChars = 100,
            materialSummaryMaxChars = 60,
        ),
    ),
    BALANCED(
        id = 1,
        label = "均衡（默认）",
        summary = "总 2000 · 常规 900 · 钉住 ≤7 条",
        budget = MemoryInjectionBudget.DEFAULT,
    ),
    RELAXED(
        id = 2,
        label = "宽松",
        summary = "总 3200 · 常规 1600 · 钉住 ≤10 条",
        budget = MemoryInjectionBudget(
            totalTokens = 3200,
            regularTokens = 1600,
            pinTokens = 1200,
            coreTokens = 550,
            maxPinned = 10,
            maxCore = 6,
            maxRegularPerType = mapOf(
                MemoryType.IDENTITY to 3,
                MemoryType.WORKFLOW to 3,
                MemoryType.VOICE to 3,
                MemoryType.INSTRUCTION to 4,
                MemoryType.RECENT to 4,
                MemoryType.OTHER to 5,
            ),
            typeTokenBudget = mapOf(
                MemoryType.IDENTITY to 520,
                MemoryType.WORKFLOW to 480,
                MemoryType.VOICE to 420,
                MemoryType.INSTRUCTION to 480,
                MemoryType.RECENT to 500,
                MemoryType.OTHER to 520,
            ),
            maxMaterials = 5,
            materialTokens = 420,
            summaryMaxChars = 180,
            materialSummaryMaxChars = 100,
        ),
    ),
    ;

    companion object {
        fun fromId(raw: Int): MemoryInjectionBudgetMode = values().firstOrNull { it.id == raw } ?: BALANCED
    }
}

/**
 * 记忆注入开关与最近一轮 trace 的本地存储（独立 SharedPreferences `elowen_memory_injection_v1`）。
 *
 * - 不改 `Settings.kt`，避免和共享字段的其他代理冲突；开关只影响云端记忆注入，不影响记忆库本身。
 * - 类型开关：每类默认开；关闭 = 硬过滤（含该类的必带与素材，素材归「其他」）。
 * - 预算档位：默认 [MemoryInjectionBudgetMode.BALANCED]。
 * - `last_trace` 为上一轮云端记忆注入的 [MemoryInjectionTrace] JSON（只含标题/id/类型/token/原因，不含正文原文）；
 *   聊天侧每轮写入，记忆库页读取展示。
 */
object MemoryInjectionPrefs {
    private const val PREFS_NAME = "elowen_memory_injection_v1"
    private const val KEY_TYPE_PREFIX = "type_enabled_"
    private const val KEY_BUDGET_MODE = "budget_mode"
    private const val KEY_INCLUDE_INTIMATE = "include_intimate"
    private const val KEY_TRACE = "last_trace"
    private const val KEY_TRACE_AT = "last_trace_at"

    private fun prefs(context: Context): SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isTypeEnabled(context: Context, type: MemoryType): Boolean =
        prefs(context).getBoolean(KEY_TYPE_PREFIX + type.id, true)

    /** 当前开启的类型；按固定顺序返回。 */
    fun enabledTypes(context: Context): Set<MemoryType> {
        val p = prefs(context)
        return MemoryType.ORDERED.filter { p.getBoolean(KEY_TYPE_PREFIX + it.id, true) }.toSet()
    }

    fun setTypeEnabled(context: Context, type: MemoryType, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TYPE_PREFIX + type.id, enabled).apply()
    }

    /**
     * 隐私层（intimate 层 /「私密记忆」）是否允许自动注入。**默认 false**：
     * 未手动开启时，隐私层条目（含钉住/身份核心）一律不进预算，只在 trace 里记 PRIVACY_LAYER。
     * 这是独立开关，不与「类型开关」混用；memory_search 等按需工具不受此开关影响。
     */
    fun includeIntimate(context: Context): Boolean =
        prefs(context).getBoolean(KEY_INCLUDE_INTIMATE, false)

    fun setIncludeIntimate(context: Context, include: Boolean) {
        prefs(context).edit().putBoolean(KEY_INCLUDE_INTIMATE, include).apply()
    }

    /** 恢复默认：全部类型开启、隐私层关闭、档位回到均衡。 */
    fun resetToDefaults(context: Context) {
        val e = prefs(context).edit()
        MemoryType.ORDERED.forEach { e.putBoolean(KEY_TYPE_PREFIX + it.id, true) }
        e.putInt(KEY_BUDGET_MODE, MemoryInjectionBudgetMode.BALANCED.id)
        e.putBoolean(KEY_INCLUDE_INTIMATE, false)
        e.apply()
    }

    fun budgetMode(context: Context): MemoryInjectionBudgetMode =
        MemoryInjectionBudgetMode.fromId(prefs(context).getInt(KEY_BUDGET_MODE, MemoryInjectionBudgetMode.BALANCED.id))

    fun setBudgetMode(context: Context, mode: MemoryInjectionBudgetMode) {
        prefs(context).edit().putInt(KEY_BUDGET_MODE, mode.id).apply()
    }

    /** 写入最近一轮 trace（编码失败则忽略，不影响聊天）。 */
    fun saveTrace(context: Context, trace: MemoryInjectionTrace) {
        runCatching {
            val encoded = MemoryInjectionTraceCodec.encode(trace)
            prefs(context).edit()
                .putString(KEY_TRACE, encoded)
                .putLong(KEY_TRACE_AT, trace.atMillis.takeIf { it > 0 } ?: System.currentTimeMillis())
                .apply()
        }
    }

    fun loadTrace(context: Context): MemoryInjectionTrace? {
        val raw = runCatching { prefs(context).getString(KEY_TRACE, null) }.getOrNull() ?: return null
        return runCatching { MemoryInjectionTraceCodec.decode(raw) }.getOrNull()
    }

    fun clearTrace(context: Context) {
        prefs(context).edit().remove(KEY_TRACE).remove(KEY_TRACE_AT).apply()
    }
}

/**
 * [MemoryInjectionTrace] 的 org.json 编解码（SharedPreferences 用，不为 trace 新增序列化依赖）。
 *
 * 持久化时限制明细条数（注入 40 / 未注入 80），计数字段（unexpandedCount / pendingCount / regularInjected 等）
 * 保持完整，因此提示文案「另有 N 条」与真实数量一致；只影响明细列表在页面上的展示长度。
 * 任何字段缺失/损坏都回退 null，页面显示「暂无记录」，不影响聊天。
 */
object MemoryInjectionTraceCodec {
    const val MAX_STORED_INJECTED = 40
    const val MAX_STORED_OMITTED = 80

    fun encode(trace: MemoryInjectionTrace): String {
        val o = JSONObject()
        o.put("atMillis", trace.atMillis)
        o.put("status", trace.status.name)
        o.put("note", trace.note)
        o.put("totalBudget", trace.totalBudget)
        o.put("estimatedTokens", trace.estimatedTokens)
        o.put("regularBudget", trace.regularBudget)
        o.put("regularTokens", trace.regularTokens)
        o.put("pinBudget", trace.pinBudget)
        o.put("pinTokens", trace.pinTokens)
        o.put("coreBudget", trace.coreBudget)
        o.put("coreTokens", trace.coreTokens)
        o.put("pinnedInjected", trace.pinnedInjected)
        o.put("coreInjected", trace.coreInjected)
        o.put("regularInjected", trace.regularInjected)
        o.put("unexpandedCount", trace.unexpandedCount)
        o.put("pendingCount", trace.pendingCount)
        o.put("privacyLayerEnabled", trace.privacyLayerEnabled)
        o.put("privacyOmitted", trace.privacyOmitted)
        o.put("snapshotUsed", trace.snapshotUsed)
        trace.snapshotSyncedAt?.let { o.put("snapshotSyncedAt", it) }
        o.put("enabledTypes", JSONArray(trace.enabledTypes.map { it.id }))

        o.put("injected", JSONArray().apply {
            trace.injected.take(MAX_STORED_INJECTED).forEach { m ->
                put(JSONObject().apply {
                    put("id", m.id)
                    put("title", m.title)
                    put("type", m.type.id)
                    put("scope", m.scope.id)
                    put("mandatory", m.mandatory)
                    put("tier", m.tier)
                    put("estimatedTokens", m.estimatedTokens)
                    put("isSummary", m.isSummary)
                })
            }
        })
        o.put("omitted", JSONArray().apply {
            trace.omitted.take(MAX_STORED_OMITTED).forEach { m ->
                put(JSONObject().apply {
                    put("id", m.id)
                    put("title", m.title)
                    put("type", m.type.id)
                    put("scope", m.scope.id)
                    put("mandatory", m.mandatory)
                    put("reason", m.reason.name)
                })
            }
        })
        o.put("typeStats", JSONArray().apply {
            trace.typeStats.forEach { st ->
                put(JSONObject().apply {
                    put("type", st.type.id)
                    put("enabled", st.enabled)
                    put("injectedCount", st.injectedCount)
                    put("estimatedTokens", st.estimatedTokens)
                    put("omittedCount", st.omittedCount)
                })
            }
        })
        o.put("hitIds", JSONArray(trace.hitIds))
        o.put("recentIds", JSONArray(trace.recentIds))
        o.put("candidateIds", JSONArray(trace.candidateIds))
        return o.toString()
    }

    fun decode(raw: String): MemoryInjectionTrace? {
        return runCatching {
            val o = JSONObject(raw)
            val status = MemoryInjectionStatus.values().firstOrNull { it.name == o.optString("status") }
                ?: return@runCatching null
            val injected = o.optJSONArray("injected")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val m = arr.optJSONObject(i) ?: return@mapNotNull null
                    InjectedMemory(
                        id = m.optString("id"),
                        title = m.optString("title"),
                        type = MemoryType.fromId(m.optString("type")) ?: MemoryType.OTHER,
                        scope = scopeOf(m.optString("scope")),
                        mandatory = m.optBoolean("mandatory", false),
                        tier = m.optString("tier", "regular"),
                        estimatedTokens = m.optInt("estimatedTokens", 0),
                        isSummary = m.optBoolean("isSummary", false),
                    )
                }
            }.orEmpty()
            val omitted = o.optJSONArray("omitted")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val m = arr.optJSONObject(i) ?: return@mapNotNull null
                    val reason = MemoryOmissionReason.values().firstOrNull { it.name == m.optString("reason") }
                        ?: return@mapNotNull null
                    OmittedMemory(
                        id = m.optString("id"),
                        title = m.optString("title"),
                        type = MemoryType.fromId(m.optString("type")) ?: MemoryType.OTHER,
                        scope = scopeOf(m.optString("scope")),
                        mandatory = m.optBoolean("mandatory", false),
                        reason = reason,
                    )
                }
            }.orEmpty()
            val typeStats = o.optJSONArray("typeStats")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val m = arr.optJSONObject(i) ?: return@mapNotNull null
                    val type = MemoryType.fromId(m.optString("type")) ?: return@mapNotNull null
                    TypeInjectionStat(
                        type = type,
                        enabled = m.optBoolean("enabled", true),
                        injectedCount = m.optInt("injectedCount", 0),
                        estimatedTokens = m.optInt("estimatedTokens", 0),
                        omittedCount = m.optInt("omittedCount", 0),
                    )
                }
            }.orEmpty()
            MemoryInjectionTrace(
                atMillis = o.optLong("atMillis", 0L),
                status = status,
                note = o.optString("note", ""),
                totalBudget = o.optInt("totalBudget", 2000),
                estimatedTokens = o.optInt("estimatedTokens", 0),
                regularBudget = o.optInt("regularBudget", 900),
                regularTokens = o.optInt("regularTokens", 0),
                pinBudget = o.optInt("pinBudget", 800),
                pinTokens = o.optInt("pinTokens", 0),
                coreBudget = o.optInt("coreBudget", 350),
                coreTokens = o.optInt("coreTokens", 0),
                pinnedInjected = o.optInt("pinnedInjected", 0),
                coreInjected = o.optInt("coreInjected", 0),
                regularInjected = o.optInt("regularInjected", 0),
                unexpandedCount = o.optInt("unexpandedCount", 0),
                pendingCount = o.optInt("pendingCount", 0),
                privacyLayerEnabled = o.optBoolean("privacyLayerEnabled", false),
                privacyOmitted = o.optInt("privacyOmitted", 0),
                injected = injected,
                omitted = omitted,
                typeStats = typeStats,
                hitIds = stringList(o.optJSONArray("hitIds")),
                recentIds = stringList(o.optJSONArray("recentIds")),
                candidateIds = stringList(o.optJSONArray("candidateIds")),
                snapshotUsed = o.optBoolean("snapshotUsed", false),
                snapshotSyncedAt = if (o.has("snapshotSyncedAt")) o.optLong("snapshotSyncedAt", 0L) else null,
                enabledTypes = MemoryType.ORDERED.filter { t -> stringList(o.optJSONArray("enabledTypes")).contains(t.id) },
            )
        }.getOrNull()
    }

    private fun scopeOf(raw: String): MemoryScope =
        MemoryScope.values().firstOrNull { it.id == raw } ?: MemoryScope.OWN

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optString(i, "").takeIf { it.isNotBlank() } }
    }
}
