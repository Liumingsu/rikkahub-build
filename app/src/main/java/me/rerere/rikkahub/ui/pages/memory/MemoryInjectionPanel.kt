package me.rerere.rikkahub.ui.pages.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.rikkahub.data.memory.MemoryInjectionBudgetMode
import me.rerere.rikkahub.data.memory.MemoryInjectionPrefs
import me.rerere.rikkahub.data.memory.MemoryInjectionStatus
import me.rerere.rikkahub.data.memory.MemoryInjectionTrace
import me.rerere.rikkahub.data.memory.MemoryInjectionTraceCodec
import me.rerere.rikkahub.data.memory.MemoryType
import me.rerere.rikkahub.data.memory.TypeInjectionStat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * #220 记忆注入预算面板：放在记忆库页（MemoryCloudPage）云端开关下方。
 * 只读展示「最近一轮云端记忆注入」的类型、条数、token 估算（保守估算，不是真分词器）、
 * 命中与未注入原因；提供按类型开关与预算档位（独立 SharedPreferences，不改 Settings.kt）。
 * 开关与档位从下一轮聊天生效；本面板不改记忆库的本地优先 / 同步 / 筛选 / 分页逻辑。
 */

private val MiCardBg = Color(0xEBFFFDFF)
private val MiCardBorder = Color(0x298B6FCE)
private val MiAccent = Color(0xFF8B6FCE)
private val MiAccentDeep = Color(0xFF7A5FC0)
private val MiHeadInk = Color(0xFF3A2F52)
private val MiDim = Color(0xB37A5FC0)
private val MiBodyInk = Color(0xCC463769)
private val MiChipBg = Color(0x99FFFFFF)
private val MiChipBorder = Color(0x388B6FCE)
private val MiTagBg = Color(0x1A8B6FCE)
private val MiWarnInk = Color(0xFF9A5B2E)
private val MiWarnBg = Color(0x1AF59E0B)
private val MiWarnBorder = Color(0x33D97706)

/** 云端记忆注入预算与解释卡片；放在 MemoryCloudPage 云端开关下方。 */
@Composable
fun MemoryInjectionPanel(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(MemoryInjectionPrefs.enabledTypes(context)) }
    var mode by remember { mutableStateOf(MemoryInjectionPrefs.budgetMode(context)) }
    var includeIntimate by remember { mutableStateOf(MemoryInjectionPrefs.includeIntimate(context)) }
    var trace by remember { mutableStateOf(MemoryInjectionPrefs.loadTrace(context)) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshKey) {
        enabled = MemoryInjectionPrefs.enabledTypes(context)
        mode = MemoryInjectionPrefs.budgetMode(context)
        includeIntimate = MemoryInjectionPrefs.includeIntimate(context)
        trace = MemoryInjectionPrefs.loadTrace(context)
    }
    fun reload() {
        refreshKey += 1
    }

    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(shape)
            .background(MiCardBg)
            .border(1.dp, MiCardBorder, shape)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "本轮记忆注入",
                        fontSize = 14.sp,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Medium,
                        color = MiHeadInk,
                    )
                    Spacer(Modifier.width(6.dp))
                    InjectionStatusPill(trace)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = injectionSummaryLine(trace, mode, enabled),
                    fontSize = 11.5.sp,
                    color = MiDim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (expanded) "收起 ▴" else "展开 ▾",
                fontSize = 11.5.sp,
                color = MiAccentDeep,
            )
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 340.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
            ) {
                trace?.let { t ->
                    if (t.note.isNotBlank()) {
                        Text(
                            text = "说明：${t.note}",
                            fontSize = 11.5.sp,
                            color = if (t.status == MemoryInjectionStatus.INJECTED) MiDim else MiWarnInk,
                            lineHeight = 16.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    if (t.atMillis > 0L) {
                        Text(
                            text = "记录时间：${fmtTraceTime(t.atMillis)}" +
                                " · 估算 token ${t.estimatedTokens} / ${t.totalBudget}" +
                                "（常规 ${t.regularTokens}/${t.regularBudget} · 钉住 ${t.pinTokens}/${t.pinBudget} · 核心 ${t.coreTokens}/${t.coreBudget}）",
                            fontSize = 10.5.sp,
                            color = MiDim,
                            lineHeight = 15.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                } ?: Text(
                    text = "还没有本轮记录：去聊天发一轮后回到这里点「刷新」查看本轮注入的类型、条数与未注入原因。",
                    fontSize = 11.5.sp,
                    color = MiDim,
                    lineHeight = 16.sp,
                )

                val current = trace
                if (current != null && (current.pendingCount > 0 || current.unexpandedCount > 0 || current.privacyOmitted > 0)) {
                    Spacer(Modifier.height(6.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiWarnBg)
                            .border(1.dp, MiWarnBorder, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (current.pendingCount > 0) {
                            Text(
                                text = "暂存待腾位 ${current.pendingCount} 条：钉住 / 身份核心这类必带条目超出条数或独立预算，本轮不注入、也不会截断。" +
                                    "取消部分钉住 / 核心、关闭部分类型或调高预算档位后再试。",
                                fontSize = 11.sp,
                                color = MiWarnInk,
                                lineHeight = 15.5.sp,
                            )
                        }
                        if (current.unexpandedCount > 0) {
                            Text(
                                text = "另有 ${current.unexpandedCount} 条相关记忆未展开（只注入了摘要或未注入）：需要完整原文时让助手用 memory_search 按主题取回。",
                                fontSize = 11.sp,
                                color = MiWarnInk,
                                lineHeight = 15.5.sp,
                            )
                        }
                        if (current.privacyOmitted > 0) {
                            Text(
                                text = "隐私层（私密记忆，intimate 层）默认不自动注入：本轮跳过 ${current.privacyOmitted} 条，不计入未展开、也不会截断；" +
                                    "如确需自动注入，请展开后在下方手动开启，或让助手用 memory_search 按需取回。",
                                fontSize = 11.sp,
                                color = MiBodyInk,
                                lineHeight = 15.5.sp,
                            )
                        }
                    }
                }

                InjectionSectionTitle("类型开关（固定输出顺序：身份 → 工作流 → 语气 → 指令 → 近期事项 → 其他）")
                MemoryType.ORDERED.forEach { type ->
                    val stat = trace?.typeStats?.firstOrNull { it.type == type }
                    InjectionTypeRow(
                        type = type,
                        enabled = type in enabled,
                        stat = stat,
                        onToggle = { checked ->
                            MemoryInjectionPrefs.setTypeEnabled(context, type, checked)
                            enabled = MemoryInjectionPrefs.enabledTypes(context)
                            reload()
                        },
                    )
                }

                InjectionSectionTitle("隐私层（私密记忆，intimate 层）")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "允许自动注入隐私层",
                            fontSize = 12.5.sp,
                            color = if (includeIntimate) MiHeadInk else MiDim,
                        )
                        Text(
                            text = if (includeIntimate) {
                                "已由你手动开启：intimate 层记忆按普通类型规则参与预算（钉住/核心仍必带）。关闭后下一轮恢复默认不注入。"
                            } else {
                                "默认关闭：intimate 层记忆（含钉住/核心）不自动注入，也不计入未展开；" +
                                    "如确需自动注入请手动开启，否则仅按需用 memory_search 取回。" +
                                    if ((trace?.privacyOmitted ?: 0) > 0) " 本轮跳过 ${trace?.privacyOmitted} 条。" else ""
                            },
                            fontSize = 10.5.sp,
                            color = MiDim,
                            lineHeight = 14.5.sp,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = includeIntimate,
                        onCheckedChange = { checked ->
                            MemoryInjectionPrefs.setIncludeIntimate(context, checked)
                            includeIntimate = MemoryInjectionPrefs.includeIntimate(context)
                            reload()
                        },
                        modifier = Modifier.scale(0.78f),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = MiAccent,
                            checkedBorderColor = MiAccent,
                            uncheckedThumbColor = Color.White,
                            uncheckedTrackColor = MiChipBg,
                            uncheckedBorderColor = MiChipBorder,
                        ),
                    )
                }

                InjectionSectionTitle("预算档位（总预算 / 常规命中预算 / 常驻上限）")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MemoryInjectionBudgetMode.values().forEach { m ->
                        val selected = m == mode
                        val chipShape = RoundedCornerShape(50)
                        Text(
                            text = if (m == MemoryInjectionBudgetMode.BALANCED) "均衡·默认" else m.label,
                            modifier = Modifier
                                .clip(chipShape)
                                .background(if (selected) MiAccent else MiChipBg)
                                .border(1.dp, if (selected) MiAccent else MiChipBorder, chipShape)
                                .clickable {
                                    MemoryInjectionPrefs.setBudgetMode(context, m)
                                    mode = m
                                    reload()
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            fontSize = 11.5.sp,
                            color = if (selected) Color.White else MiAccentDeep,
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${mode.summary}。${mode.summaryNote()}",
                    fontSize = 10.5.sp,
                    color = MiDim,
                    lineHeight = 15.sp,
                )

                trace?.let { t ->
                    val details = t.status == MemoryInjectionStatus.INJECTED ||
                        t.status == MemoryInjectionStatus.RAW_PASSTHROUGH ||
                        t.status == MemoryInjectionStatus.BUDGET_TOO_SMALL
                    if (details) {
                        if (t.injected.isNotEmpty()) {
                            InjectionSectionTitle("本轮注入明细（共 ${t.pinnedInjected + t.coreInjected + t.regularInjected} 条）")
                            t.injected.forEach { m ->
                                Text(
                                    text = "【${m.type.label} · ${tierLabel(m.tier)}】${m.title.ifBlank { "(无标题 ${m.id})" }}" +
                                        "  ~${m.estimatedTokens} token" +
                                        (if (m.isSummary) " · 摘要" else " · 全文") +
                                        " · ${m.scope.label}",
                                    fontSize = 11.sp,
                                    color = MiBodyInk,
                                    lineHeight = 16.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Spacer(Modifier.height(4.dp))
                            Text("本轮没有注入任何记忆条目。", fontSize = 11.sp, color = MiDim)
                        }

                        if (t.omitted.isNotEmpty()) {
                            InjectionSectionTitle("未注入原因（明细 ${t.omitted.size} 条）")
                            t.omitted
                                .groupBy { it.reason }
                                .entries
                                .sortedBy { it.key.ordinal }
                                .forEach { (reason, list) ->
                                    val names = list.take(3).joinToString("、") { "「${it.title.ifBlank { it.id }}」" }
                                    val more = if (list.size > 3) " 等" else ""
                                    Text(
                                        text = "• ${reason.label} ×${list.size}：$names$more",
                                        fontSize = 11.sp,
                                        color = if (reason.isPending) MiWarnInk else MiBodyInk,
                                        lineHeight = 16.sp,
                                    )
                                }
                            if (t.omitted.size >= MemoryInjectionTraceCodec.MAX_STORED_OMITTED) {
                                Text(
                                    text = "（未注入明细最多保留 ${MemoryInjectionTraceCodec.MAX_STORED_OMITTED} 条；上方计数为准）",
                                    fontSize = 10.sp,
                                    color = MiDim,
                                )
                            }
                        }

                        val cloudHits = t.hitIds.size + t.recentIds.size + t.candidateIds.size
                        if (cloudHits > 0 || t.snapshotUsed) {
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = "云端命中：检索 ${t.hitIds.size} 条 / 最近 ${t.recentIds.size} 条 / 素材 ${t.candidateIds.size} 条；" +
                                    if (t.snapshotUsed) {
                                        "本地全量快照可用" + (t.snapshotSyncedAt?.takeIf { it > 0 }?.let { "（同步于 ${fmtTraceTime(it)}）" }.orEmpty())
                                    } else {
                                        "本地全量快照不可用：钉住 / 核心只能按云端块识别，全文可能不完整（到记忆库页点「同步」后下一轮生效）"
                                    },
                                fontSize = 10.5.sp,
                                color = MiDim,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TraceAction("刷新", on = { reload() })
                    Spacer(Modifier.width(12.dp))
                    TraceAction("恢复默认开关", on = {
                        MemoryInjectionPrefs.resetToDefaults(context)
                        reload()
                    })
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "开关/档位下一轮生效",
                        fontSize = 10.sp,
                        color = MiDim,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "token 为保守估算值（不是真分词器）；完整原文不自动注入，按需用 memory_search 取回；必带条目（钉住/身份核心）给全文、不截断。" +
                        "若关闭某类型，该类型条目（含必带）本轮不注入；隐私层（intimate）默认不注入，仅在下方手动开启后才参与预算。",
                    fontSize = 10.sp,
                    color = MiDim,
                    lineHeight = 14.5.sp,
                )
            }
        }
    }
}

@Composable
private fun InjectionStatusPill(trace: MemoryInjectionTrace?) {
    val (label, fg, bg) = when (trace?.status) {
        null -> Triple("暂无记录", MiDim, MiChipBg)
        MemoryInjectionStatus.INJECTED -> Triple("已注入", MiAccentDeep, MiTagBg)
        MemoryInjectionStatus.FALLBACK, MemoryInjectionStatus.EMPTY -> Triple("回退", MiWarnInk, MiWarnBg)
        MemoryInjectionStatus.SKIPPED -> Triple("本轮跳过", MiDim, MiChipBg)
        MemoryInjectionStatus.DISABLED -> Triple("未启用", MiDim, MiChipBg)
        MemoryInjectionStatus.RAW_PASSTHROUGH -> Triple("原文透传", MiWarnInk, MiWarnBg)
        MemoryInjectionStatus.BUDGET_TOO_SMALL -> Triple("预算过小", MiWarnInk, MiWarnBg)
    }
    Text(
        text = label,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 1.dp),
        fontSize = 10.sp,
        color = fg,
    )
}

private fun injectionSummaryLine(
    trace: MemoryInjectionTrace?,
    mode: MemoryInjectionBudgetMode,
    enabled: Set<MemoryType>,
): String {
    val modeLabel = "档位 ${mode.label}"
    if (trace == null) {
        return "还没有本轮记录；当前 $modeLabel，开启 ${enabled.size}/${MemoryType.ORDERED.size} 类。展开可调开关与档位"
    }
    val enabledCount = trace.enabledTypes.size
    return when (trace.status) {
        MemoryInjectionStatus.INJECTED, MemoryInjectionStatus.RAW_PASSTHROUGH, MemoryInjectionStatus.BUDGET_TOO_SMALL -> buildString {
            append("估算 ").append(trace.estimatedTokens).append(" / ").append(trace.totalBudget).append(" token")
            append(" · 注入 ").append(trace.pinnedInjected + trace.coreInjected + trace.regularInjected).append(" 条")
            append(" · 未展开 ").append(trace.unexpandedCount).append(" 条")
            if (trace.pendingCount > 0) append(" · 暂存 ").append(trace.pendingCount).append(" 条")
            if (trace.privacyOmitted > 0) append(" · 隐私层跳过 ").append(trace.privacyOmitted).append(" 条")
            append(" · 开启 ").append(enabledCount).append("/").append(MemoryType.ORDERED.size).append(" 类")
        }
        else -> buildString {
            append(trace.note.ifBlank { trace.status.label })
            append(" · 开启 ").append(enabledCount).append("/").append(MemoryType.ORDERED.size).append(" 类")
        }
    }
}

@Composable
private fun InjectionSectionTitle(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
        fontSize = 11.5.sp,
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        color = MiHeadInk,
        lineHeight = 16.sp,
    )
}

@Composable
private fun InjectionTypeRow(
    type: MemoryType,
    enabled: Boolean,
    stat: TypeInjectionStat?,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = type.label,
                fontSize = 12.5.sp,
                color = if (enabled) MiHeadInk else MiDim,
            )
            Text(
                text = typeStatLine(type, enabled, stat),
                fontSize = 10.5.sp,
                color = MiDim,
                lineHeight = 14.5.sp,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            modifier = Modifier.scale(0.78f),
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = MiAccent,
                checkedBorderColor = MiAccent,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = MiChipBg,
                uncheckedBorderColor = MiChipBorder,
            ),
        )
    }
}

private fun typeStatLine(type: MemoryType, enabled: Boolean, stat: TypeInjectionStat?): String {
    if (stat == null) {
        return if (enabled) "本轮没有该类型记录" else "已关闭：本轮不会注入该类型（含必带）"
    }
    if (!enabled) {
        return "已关闭（跳过 ${stat.omittedCount} 条，含必带）"
    }
    return "注入 ${stat.injectedCount} 条 · 估算 ${stat.estimatedTokens} token" +
        if (stat.omittedCount > 0) " · 未注入 ${stat.omittedCount} 条" else ""
}

@Composable
private fun TraceAction(text: String, on: () -> Unit) {
    Text(
        text = text,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable { on() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        fontSize = 11.sp,
        color = MiAccentDeep,
    )
}

private fun tierLabel(tier: String): String = when (tier) {
    "pin" -> "钉住·全文"
    "core" -> "身份核心·全文"
    "material" -> "素材摘录"
    else -> "指纹摘要"
}

private fun MemoryInjectionBudgetMode.summaryNote(): String =
    "每类另有限条数与 token 上限；钉住全文 ${budget.pinTokens} / 核心全文 ${budget.coreTokens} 为独立预算"

private fun fmtTraceTime(millis: Long): String = runCatching {
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(millis))
}.getOrDefault("")
