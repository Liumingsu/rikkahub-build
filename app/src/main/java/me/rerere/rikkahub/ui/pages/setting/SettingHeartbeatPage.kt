package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Favourite
import me.rerere.hugeicons.stroke.Home01
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.Message01
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.NotificationOff01
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Sun01
import me.rerere.hugeicons.stroke.Touch01
import me.rerere.hugeicons.stroke.Zap
import me.rerere.rikkahub.data.heartbeat.HeartbeatTriggers
import me.rerere.rikkahub.data.heartbeat.HeartbeatWorker
import me.rerere.rikkahub.data.heartbeat.SentinelEngine
import me.rerere.rikkahub.data.heartbeat.SentinelIcons
import me.rerere.rikkahub.data.heartbeat.SentinelPatrol
import me.rerere.rikkahub.data.heartbeat.SentinelPatrolConfig
import me.rerere.rikkahub.data.heartbeat.SentinelRule
import me.rerere.rikkahub.data.heartbeat.SentinelStore
import me.rerere.rikkahub.data.heartbeat.SentinelTicker
import me.rerere.rikkahub.data.heartbeat.SentinelType
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.pages.setting.components.FollowUpCard
import me.rerere.rikkahub.ui.pages.setting.components.ProactiveLifeCard
import me.rerere.rikkahub.ui.pages.setting.components.SentinelChevron
import me.rerere.rikkahub.ui.pages.setting.components.SentinelGlassCard
import me.rerere.rikkahub.ui.pages.setting.components.SentinelGlassDivider
import me.rerere.rikkahub.ui.pages.setting.components.SentinelGlassRow
import me.rerere.rikkahub.ui.pages.setting.components.SentinelGlassSwitch
import me.rerere.rikkahub.ui.pages.setting.components.SentinelSectionLabel
import me.rerere.rikkahub.ui.pages.setting.components.SentinelStatusPill
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.pages.home.HomeDefaultBackdrop
import me.rerere.rikkahub.ui.pages.home.HomeSkin
import me.rerere.rikkahub.ui.pages.home.LocalHomeEdgeFlow
import me.rerere.rikkahub.ui.pages.home.homeGlassPanel
import me.rerere.rikkahub.ui.pages.home.homeGlassPill
import me.rerere.rikkahub.ui.pages.home.homeSkin
import me.rerere.rikkahub.ui.pages.home.rememberHomeArtwork
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.MaterialPolicyProvider
import me.rerere.rikkahub.ui.theme.MoonlightTokens
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSecondaryButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilterChip
import me.rerere.rikkahub.ui.components.moonlight.MoonlightModalBottomSheet
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSwitch
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

@OptIn(ExperimentalMaterial3Api::class)
/** 哨兵页专用月光紫皮肤：复用 HomeSkin 的玻璃结构，色值全部来自共享 MoonlightTokens。 */
private fun sentinelMoonlightSkin(): HomeSkin = homeSkin(false).copy(
    dark = false,
    bgTop = MoonlightTokens.BgTop,
    bgMid = Color(0xFFF3EEFA),
    bgBottom = MoonlightTokens.BgBottom,
    warmGlow = Color(0xFFFBF3FF),
    coolGlow = Color(0xFFEDE4FB),
    roseGlow = Color(0xFFF3E8FA),
    moonGlow = Color.White,
    vignette = MoonlightTokens.Accent.copy(alpha = 0.05f),
    textPrimary = MoonlightTokens.Ink,
    textSecondary = MoonlightTokens.HeadInk,
    textTertiary = MoonlightTokens.MutedInk,
    gold = MoonlightTokens.AccentInk,
    hairline = MoonlightTokens.CardBorder,
    heroTint = MoonlightTokens.GlassFillTop,
    heroBorder = MoonlightTokens.GlassBorder,
    tileFillTop = Color.White.copy(alpha = 0.88f),
    tileFillBottom = Color(0xFFF0EAF9).copy(alpha = 0.78f),
    tileBorder = MoonlightTokens.CardBorder,
    tileHighlight = MoonlightTokens.GlassHighlight,
    tileIcon = MoonlightTokens.AccentDeep,
    tileLabel = MoonlightTokens.HeadInk,
    panelFillTop = MoonlightTokens.GlassFillTop,
    panelFillBottom = MoonlightTokens.GlassFillBottom,
    panelBorder = MoonlightTokens.GlassBorder,
    pillFill = MoonlightTokens.ChipBg,
    pillFillActive = Color(0xFFE9E0F9),
    pillBorder = MoonlightTokens.ChipBorder,
    pillText = MoonlightTokens.Ink,
    pillTextActive = MoonlightTokens.AccentInk,
    avatarHalo = MoonlightTokens.Accent.copy(alpha = 0.20f),
    avatarPlateTop = Color(0xFFEDE5FA),
    avatarPlateBottom = Color(0xFFDCD0F4),
    avatarInitial = MoonlightTokens.AccentInk,
    avatarRing = MoonlightTokens.Accent.copy(alpha = 0.45f),
    badgeFill = Color(0xEBFFFFFF),
    badgeIcon = MoonlightTokens.AccentInk,
    edgeGlint = Color.White,
    edgeBase = MoonlightTokens.GlassBorder,
    starDust = Color.White,
)

@Composable
fun SettingHeartbeatPage() {
    val context = LocalContext.current
    val nav = LocalNavController.current

    val settingsStore = org.koin.compose.koinInject<me.rerere.rikkahub.data.datastore.SettingsStore>()
    val heartbeatSettings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    var selectedAssistantId by rememberSaveable {
        mutableStateOf(heartbeatSettings.assistants.firstOrNull { it.id == heartbeatSettings.assistantId }?.id
            ?: heartbeatSettings.assistants.firstOrNull()?.id
            ?: kotlin.uuid.Uuid.random())
    }
    val assistantId = selectedAssistantId
    var state by remember(assistantId) { mutableStateOf(SentinelStore.load(context, assistantId)) }
    var sensesVersion by remember { mutableStateOf(0) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var editingPatrol by remember { mutableStateOf(false) }
    var patrolStatus by remember(assistantId) { mutableStateOf(SentinelPatrol.runtimeStatus(context, assistantId)) }
    var lastWakeText by remember { mutableStateOf("") }
    var showIngress by remember { mutableStateOf(false) }
    var showWakes by remember { mutableStateOf(false) }
    var showSkips by remember { mutableStateOf(false) }

    val now = System.currentTimeMillis()
    val senses = remember(sensesVersion, assistantId) {
        HeartbeatTriggers.senses.map { it to HeartbeatTriggers.isOn(context, assistantId, it) }
    }
    val ingressToken = remember(assistantId) { SentinelStore.ingressToken(context, assistantId) }

    // ELO-003：哨兵页作为首页独立应用，使用共享「白 + 月光紫」皮肤，不改首页 HomeSkin 本身
    val skin = remember { sentinelMoonlightSkin() }
    val hazeState = rememberHazeState()
    val artwork = rememberHomeArtwork(false)
    val edgeFlow = rememberInfiniteTransition(label = "sentinel_glass_edge").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 9000, easing = LinearEasing)),
        label = "sentinel_edge_angle",
    )
    val settings = LocalSettings.current

    fun refresh() {
        state = SentinelStore.load(context, assistantId)
        patrolStatus = SentinelPatrol.runtimeStatus(context, assistantId)
    }

    CompositionLocalProvider(LocalHomeEdgeFlow provides edgeFlow) {
        MaterialPolicyProvider(settings.displaySetting) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(skin.bgBottom),
            ) {
                SentinelBackdrop(skin = skin, artwork = artwork, hazeState = hazeState)
                me.rerere.rikkahub.ui.components.ai.AssistantScopeBar(
                    settings = heartbeatSettings,
                    selectedAssistantId = selectedAssistantId,
                    onSelectAssistant = { selectedAssistantId = it },
                    label = "哨兵与查岗归属助手",
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding(),
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "sentinel_topbar") {
                        SentinelTopBar(
                            skin = skin,
                            hazeState = hazeState,
                            enabled = state.masterEnabled,
                            onBack = { nav.popBackStack() },
                        )
                    }

                    item(key = "sentinel_hero") {
                        SentinelHeroGlass(
                            enabled = state.masterEnabled,
                            state = state,
                            lastWakeText = lastWakeText,
                            skin = skin,
                            hazeState = hazeState,
                            onToggle = { SentinelTicker.setMaster(context, assistantId, it); refresh() },
                            onTest = {
                                HeartbeatWorker.runOnceNow(context, assistantId, "")
                                lastWakeText = "已经叫过先生了，稍等一下看对话或通知"
                            },
                        )
                    }

                    item(key = "sentinel_rules") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SentinelSectionLabel(
                                title = "值班规则",
                                skin = skin,
                                hint = if (state.rules.isEmpty()) "还没有" else "${state.rules.size} 条",
                            )
                            SentinelGlassCard(skin = skin, hazeState = hazeState) {
                                if (state.rules.isEmpty()) {
                                    SentinelGlassRow(
                                        skin = skin,
                                        icon = HugeIcons.Clock01,
                                        title = "还没有哨兵",
                                        subtitle = "可以自己加一条，也可以跟先生说「晚上十一点叫我睡觉」",
                                    )
                                    SentinelGlassDivider(skin)
                                } else {
                                    state.rules.forEach { rule ->
                                        val fired = rule.firedByDay[SentinelStore.dayKey(now)] ?: 0
                                        val chance = if (rule.probabilityPercent in 1..99) " · 概率 ${rule.probabilityPercent}%" else ""
                                        SentinelGlassRow(
                                            skin = skin,
                                            icon = sentinelIconVector(rule.icon),
                                            title = rule.name.ifBlank { "未命名哨兵" },
                                            subtitle = "${ruleWhenText(rule)}$chance · 今天醒了 $fired 次",
                                            onClick = { editingId = rule.id },
                                            trailingContent = {
                                                SentinelGlassSwitch(
                                                    checked = rule.enabled,
                                                    onCheckedChange = {
                                                        SentinelStore.setEnabled(context, assistantId, rule.id, it)
                                                        refresh()
                                                    },
                                                    skin = skin,
                                                )
                                            },
                                        )
                                        SentinelGlassDivider(skin)
                                    }
                                }
                                SentinelGlassRow(
                                    skin = skin,
                                    icon = HugeIcons.Add01,
                                    title = "添加哨兵",
                                    subtitle = "自己定名字、图标、什么时候叫、说什么",
                                    onClick = { creating = true },
                                )
                            }
                        }
                    }

                    item(key = "sentinel_senses") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SentinelSectionLabel(title = "什么能叫醒先生", skin = skin)
                            SentinelGlassCard(skin = skin, hazeState = hazeState) {
                                senses.forEachIndexed { index, (reason, on) ->
                                    SentinelGlassRow(
                                        skin = skin,
                                        icon = senseIcon(reason),
                                        title = HeartbeatTriggers.label(reason),
                                        subtitle = senseHint(reason),
                                        trailingContent = {
                                            SentinelGlassSwitch(
                                                checked = on,
                                                onCheckedChange = {
                                                    HeartbeatTriggers.setOn(context, assistantId, reason, it)
                                                    sensesVersion++
                                                },
                                                skin = skin,
                                            )
                                        },
                                    )
                                    if (index != senses.lastIndex) {
                                        SentinelGlassDivider(skin)
                                    }
                                }
                            }
                        }
                    }

                    item(key = "sentinel_companionship_label") {
                        SentinelSectionLabel(
                            title = "主动陪伴",
                            skin = skin,
                            modifier = Modifier.padding(top = 6.dp),
                            hint = "都由你决定要不要打开",
                        )
                    }

                    item(key = "sentinel_patrol") {
                        SentinelPatrolGlassCard(
                            status = patrolStatus,
                            now = now,
                            skin = skin,
                            hazeState = hazeState,
                            onOpen = { editingPatrol = true },
                        )
                    }

                    item(key = "sentinel_proactive") {
                        ProactiveLifeCard(skin = skin, hazeState = hazeState, assistantId = assistantId)
                    }

                    item(key = "sentinel_followup") {
                        FollowUpCard(skin = skin, hazeState = hazeState, assistantId = assistantId)
                    }

                    item(key = "sentinel_advanced_label") {
                        SentinelSectionLabel(
                            title = "进阶与记录",
                            skin = skin,
                            modifier = Modifier.padding(top = 6.dp),
                            hint = "不常用，收在这里",
                        )
                    }

                    item(key = "sentinel_ingress") {
                        SentinelGlassCard(skin = skin, hazeState = hazeState) {
                            SentinelGlassRow(
                                skin = skin,
                                icon = HugeIcons.Notification01,
                                title = "外部口令",
                                subtitle = "别的程序也能叫醒先生 · 点开查看口令和用法",
                                onClick = { showIngress = !showIngress },
                                trailingContent = { SentinelChevron(expanded = showIngress, skin = skin) },
                            )
                            if (showIngress) {
                                SentinelGlassDivider(skin)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    SelectionContainer {
                                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(
                                                text = "口令",
                                                color = skin.gold.copy(alpha = 0.9f),
                                                fontSize = 10.sp,
                                                lineHeight = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                letterSpacing = 0.6.sp,
                                            )
                                            Text(
                                                text = ingressToken,
                                                color = skin.textPrimary,
                                                fontSize = 12.sp,
                                                lineHeight = 18.sp,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                        }
                                    }
                                    SelectionContainer {
                                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(
                                                text = "怎么用",
                                                color = skin.gold.copy(alpha = 0.9f),
                                                fontSize = 10.sp,
                                                lineHeight = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                letterSpacing = 0.6.sp,
                                            )
                                            Text(
                                                text = "adb shell am broadcast -a me.rerere.rikkahub.SENTINEL_INGRESS " +
                                                    "--es token $ingressToken --es title 通知 --es text \"她刚到家\"",
                                                color = skin.textSecondary,
                                                fontSize = 10.sp,
                                                lineHeight = 15.sp,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.recentWakes.isNotEmpty()) {
                        item(key = "sentinel_wakes") {
                            SentinelGlassCard(skin = skin, hazeState = hazeState) {
                                SentinelGlassRow(
                                    skin = skin,
                                    icon = HugeIcons.Clock01,
                                    title = "最近醒来",
                                    subtitle = if (showWakes) {
                                        "显示最近 ${minOf(5, state.recentWakes.size)} 次，点开收起"
                                    } else {
                                        "共 ${state.recentWakes.size} 次，点开看看先生什么时候醒过"
                                    },
                                    onClick = { showWakes = !showWakes },
                                    trailingContent = { SentinelChevron(expanded = showWakes, skin = skin) },
                                )
                                if (showWakes) {
                                    state.recentWakes.takeLast(5).reversed().forEach { record ->
                                        SentinelGlassDivider(skin)
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 10.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = record.ruleName.ifBlank { "醒来" },
                                                    color = skin.textPrimary,
                                                    fontSize = 12.5.sp,
                                                    lineHeight = 16.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Text(
                                                    text = SentinelEngine.nowText(record.atMs),
                                                    color = skin.textTertiary,
                                                    fontSize = 10.sp,
                                                    lineHeight = 13.sp,
                                                )
                                            }
                                            Text(
                                                text = record.text,
                                                color = skin.textSecondary,
                                                fontSize = 11.sp,
                                                lineHeight = 15.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.recentSkips.isNotEmpty()) {
                        item(key = "sentinel_skips") {
                            SentinelGlassCard(skin = skin, hazeState = hazeState) {
                                SentinelGlassRow(
                                    skin = skin,
                                    icon = HugeIcons.NotificationOff01,
                                    title = "最近没打扰",
                                    subtitle = if (showSkips) {
                                        "显示最近 ${minOf(5, state.recentSkips.size)} 次，点开收起"
                                    } else {
                                        "共 ${state.recentSkips.size} 次被挡下，点开看看原因"
                                    },
                                    onClick = { showSkips = !showSkips },
                                    trailingContent = { SentinelChevron(expanded = showSkips, skin = skin) },
                                )
                                if (showSkips) {
                                    state.recentSkips.takeLast(5).reversed().forEach { record ->
                                        SentinelGlassDivider(skin)
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 10.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = record.ruleName.ifBlank { "规则" },
                                                    color = skin.textPrimary,
                                                    fontSize = 12.5.sp,
                                                    lineHeight = 16.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Text(
                                                    text = SentinelEngine.nowText(record.atMs),
                                                    color = skin.textTertiary,
                                                    fontSize = 10.sp,
                                                    lineHeight = 13.sp,
                                                )
                                            }
                                            Text(
                                                text = record.reason,
                                                color = skin.textSecondary,
                                                fontSize = 11.sp,
                                                lineHeight = 15.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "sentinel_footer") {
                        Text(
                            text = "点「添加哨兵」可以自己排一条；先生也能自己排、改名、换图标、关掉。这里你随时能看能改。",
                            color = skin.textTertiary.copy(alpha = 0.88f),
                            fontSize = 10.sp,
                            lineHeight = 14.5.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }

    if (creating) {
        SentinelRuleEditorSheet(
            rule = null,
            existingRules = state.rules,
            onDismiss = { creating = false },
            onSave = { draft ->
                var added = false
                SentinelStore.update(context, assistantId) { s ->
                    val duplicate = s.rules.any {
                        it.id == draft.id || it.name.trim().equals(draft.name, ignoreCase = true)
                    }
                    if (duplicate) {
                        added = false
                        s
                    } else {
                        added = true
                        s.copy(rules = s.rules + draft)
                    }
                }
                if (added) {
                    creating = false
                    refresh()
                }
                added
            },
        )
    }

    val editing = state.rules.firstOrNull { it.id == editingId }
    if (editing != null) {
        val editingRuleId = editing.id
        SentinelRuleEditorSheet(
            rule = editing,
            existingRules = state.rules,
            onDismiss = { editingId = null },
            onSave = { updated ->
                val clash = state.rules.any {
                    it.id != updated.id && it.name.trim().equals(updated.name, ignoreCase = true)
                }
                if (clash) {
                    false
                } else {
                    SentinelStore.replaceRule(context, assistantId, updated)
                    editingId = null
                    refresh()
                    true
                }
            },
            onDelete = {
                // 只按 id 删：旧数据里可能有同名规则，按名字删会误伤
                SentinelStore.update(context, assistantId) { s ->
                    s.copy(rules = s.rules.filterNot { it.id == editingRuleId })
                }
                editingId = null
                refresh()
            },
        )
    }

    if (editingPatrol) {
        SentinelPatrolEditorDialog(
            status = patrolStatus,
            onDismiss = { editingPatrol = false },
            onSave = { config ->
                SentinelPatrol.updateConfig(context, assistantId) { config }
                refresh()
                editingPatrol = false
            },
        )
    }
}

/** 和首页默认底图同源，让液态玻璃有真实的画面可透；额外压一点暗角/亮角，保证小字可读。 */
@Composable
private fun SentinelBackdrop(
    skin: HomeSkin,
    artwork: ImageBitmap?,
    hazeState: HazeState,
) {
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (material.pageRealtime) Modifier.hazeSource(hazeState) else Modifier),
    ) {
        HomeDefaultBackdrop(skin = skin, artwork = artwork)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (skin.dark) {
                        Color(0xFF03050B).copy(alpha = 0.30f)
                    } else {
                        Color.White.copy(alpha = 0.22f)
                    },
                ),
        )
    }
}

@Composable
private fun SentinelTopBar(
    skin: HomeSkin,
    hazeState: HazeState,
    enabled: Boolean,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .homeGlassPill(shape = RoundedCornerShape(14.dp), skin = skin, hazeState = hazeState)
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.ArrowLeft01,
                contentDescription = "返回",
                tint = skin.textPrimary,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "哨兵",
                color = skin.textPrimary,
                fontSize = 21.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 2.sp,
            )
            Text(
                text = "安静守着，只在需要时叫醒先生",
                color = skin.textTertiary,
                fontSize = 10.sp,
                lineHeight = 13.sp,
            )
        }
        SentinelStatusPill(
            text = if (enabled) "值守中" else "已休息",
            skin = skin,
            highlighted = enabled,
        )
    }
}

@Composable
private fun SentinelHeroGlass(
    enabled: Boolean,
    state: me.rerere.rikkahub.data.heartbeat.SentinelState,
    lastWakeText: String,
    skin: HomeSkin,
    hazeState: HazeState,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
) {
    val today = state.recentWakes.count { SentinelStore.dayKey(it.atMs) == SentinelStore.dayKey(System.currentTimeMillis()) }
    val last = state.recentWakes.lastOrNull()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .homeGlassPanel(shape = RoundedCornerShape(30.dp), skin = skin, hazeState = hazeState)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .homeGlassPill(
                        shape = RoundedCornerShape(15.dp),
                        skin = skin,
                        hazeState = hazeState,
                        active = enabled,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (enabled) HugeIcons.Notification01 else HugeIcons.NotificationOff01,
                    contentDescription = null,
                    tint = if (enabled) skin.gold else skin.textTertiary,
                    modifier = Modifier.size(21.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (enabled) "哨兵在值班" else "哨兵在休息",
                    color = skin.textPrimary,
                    fontSize = 19.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.6.sp,
                )
                Text(
                    text = if (enabled) {
                        "今天醒过 $today 次" + (last?.let { " · 最近 ${SentinelEngine.nowText(it.atMs)}" } ?: "")
                    } else {
                        "打开总开关，哨兵就会按规则叫醒先生"
                    },
                    color = skin.textTertiary,
                    fontSize = 10.5.sp,
                    lineHeight = 14.5.sp,
                )
            }
            SentinelGlassSwitch(checked = enabled, onCheckedChange = onToggle, skin = skin)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(skin.hairline.copy(alpha = 0.55f)),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .homeGlassPill(
                        shape = RoundedCornerShape(50),
                        skin = skin,
                        hazeState = hazeState,
                        active = true,
                    )
                    .clickable(onClick = onTest)
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Pulse01,
                    contentDescription = null,
                    tint = skin.gold,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "叫先生一次",
                    color = skin.gold,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Text(
                text = lastWakeText.ifBlank { "立刻试一次，看通知或对话" },
                color = skin.textTertiary,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun senseIcon(reason: String): ImageVector = when (reason) {
    HeartbeatTriggers.UNLOCK -> HugeIcons.Touch01
    HeartbeatTriggers.BATTERY -> HugeIcons.SmartPhone01
    HeartbeatTriggers.CHARGE -> HugeIcons.Zap
    HeartbeatTriggers.OPEN -> HugeIcons.SmartPhone01
    HeartbeatTriggers.TOUCH -> HugeIcons.Touch01
    HeartbeatTriggers.INGRESS -> HugeIcons.Message01
    else -> HugeIcons.Pulse01
}

@Composable
private fun SentinelPatrolGlassCard(
    status: SentinelPatrol.PatrolStatusSnapshot,
    now: Long,
    skin: HomeSkin,
    hazeState: HazeState,
    onOpen: () -> Unit,
) {
    val patrol = status.config
    val patrolState = status.state
    val todayCount = patrolState.firedByDay[SentinelStore.dayKey(now)] ?: 0
    SentinelGlassCard(skin = skin, hazeState = hazeState) {
        SentinelGlassRow(
            skin = skin,
            icon = HugeIcons.Pulse01,
            title = "自主查岗",
            subtitle = if (patrol.enabled) {
                "看行为信号主动来看看；每 ${patrol.cooldownMinutes} 分钟最多一次，每天最多 ${patrol.maxPerDay} 次。点这里调整规则与开关。"
            } else {
                "现在关着，不会主动查岗；点这里可以打开和调整规则。"
            },
            onClick = onOpen,
            trailingContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SentinelStatusPill(
                        text = if (patrol.enabled) "已开启" else "已关闭",
                        skin = skin,
                        highlighted = patrol.enabled,
                    )
                    SentinelChevron(expanded = false, skin = skin)
                }
            },
        )
        SentinelGlassDivider(skin)
        SentinelGlassRow(
            skin = skin,
            icon = HugeIcons.Clock01,
            title = "今日已查岗",
            subtitle = buildString {
                append("$todayCount / ${patrol.maxPerDay} 次 · ")
                append(
                    if (patrolState.lastFiredAtMs > 0L) {
                        "最近查岗 ${SentinelEngine.nowText(patrolState.lastFiredAtMs)}"
                    } else {
                        "还没查过"
                    },
                )
            },
        )
        SentinelGlassDivider(skin)
        SentinelGlassRow(
            skin = skin,
            icon = HugeIcons.Message01,
            title = "最近观察",
            subtitle = if (patrolState.lastObservationAtMs > 0L) {
                val summary = patrolObservationText(patrolState.lastObservationSummary)
                "${SentinelEngine.nowText(patrolState.lastObservationAtMs)} · $summary"
            } else {
                "还没有观察记录；到点后先看信号，再决定要不要来"
            },
        )
        SentinelGlassDivider(skin)
        SentinelGlassRow(
            skin = skin,
            icon = HugeIcons.Zap,
            title = "最近跳过",
            subtitle = if (patrolState.lastSkipReason.isNotBlank()) {
                val whenText = if (patrolState.lastSkipAtMs > 0L) {
                    "${SentinelEngine.nowText(patrolState.lastSkipAtMs)} · "
                } else {
                    ""
                }
                whenText + patrolState.lastSkipReason
            } else {
                "没有跳过记录"
            },
        )
        if (!status.masterEnabled) {
            SentinelGlassDivider(skin)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "当前提醒",
                    color = skin.gold,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "哨兵总开关现在关着；即使这里开着，自主查岗也不会行动。",
                    color = skin.textTertiary,
                    fontSize = 10.5.sp,
                    lineHeight = 14.5.sp,
                )
            }
        }
    }
}


@Composable
private fun SentinelHero(
    enabled: Boolean,
    state: me.rerere.rikkahub.data.heartbeat.SentinelState,
    lastWakeText: String,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(
                            if (enabled) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (enabled) HugeIcons.Notification01 else HugeIcons.NotificationOff01,
                        contentDescription = null,
                        tint = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (enabled) "哨兵在值班" else "哨兵在休息",
                        style = MaterialTheme.typography.titleMediumEmphasized,
                    )
                    val today = state.recentWakes.count { SentinelStore.dayKey(it.atMs) == SentinelStore.dayKey(System.currentTimeMillis()) }
                    val last = state.recentWakes.lastOrNull()
                    Text(
                        text = if (enabled) {
                            "今天醒过 $today 次" + (last?.let { " · 最近 ${SentinelEngine.nowText(it.atMs)}" } ?: "")
                        } else {
                            "打开总开关，哨兵就会按规则叫醒先生"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MoonlightSwitch(checked = enabled, onCheckedChange = onToggle)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MoonlightTextButtonCompat(onClick = onTest) {
                    Icon(HugeIcons.Pulse01, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("叫先生一次")
                }
                Text(
                    text = lastWakeText.ifBlank { "立刻试一次，看通知或对话" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SentinelIconBadge(key: String) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = sentinelIconVector(key),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(20.dp),
        )
    }
}

private data class SentinelRuleForm(
    val name: String = "",
    val icon: String = "bell",
    val type: SentinelType = SentinelType.DAILY,
    val prompt: String = "",
    val minutesText: String = "",
    val intervalText: String = "60",
    val idleText: String = "30",
    val dailyAt: String = "23:00",
    val quietStart: String = "",
    val quietEnd: String = "",
    val maxPerDayText: String = "3",
    val cooldownText: String = "30",
    val probabilityText: String = "100",
    val enabled: Boolean = true,
) {
    companion object {
        fun from(rule: SentinelRule?): SentinelRuleForm {
            if (rule == null) return SentinelRuleForm()
            return SentinelRuleForm(
                name = rule.name,
                icon = SentinelIcons.normalize(rule.icon),
                type = rule.type,
                prompt = rule.prompt,
                intervalText = ((rule.intervalMs ?: 0L).coerceAtLeast(0L) / 60_000L).takeIf { it > 0L }?.toString().orEmpty(),
                idleText = ((rule.thresholdMs ?: 0L).coerceAtLeast(0L) / 60_000L).takeIf { it > 0L }?.toString().orEmpty(),
                dailyAt = rule.dailyAt.orEmpty(),
                quietStart = rule.quietStart.orEmpty(),
                quietEnd = rule.quietEnd.orEmpty(),
                maxPerDayText = rule.maxPerDay.toString(),
                cooldownText = (rule.cooldownMs.coerceAtLeast(0L) / 60_000L).toString(),
                probabilityText = rule.probabilityPercent.toString(),
                enabled = rule.enabled,
            )
        }
    }
}

private val sentinelStrictTimeRegex = Regex("""^([01]\d|2[0-3]):[0-5]\d$""")
private val sentinelCompactTimeRegex = Regex("""^([01]\d|2[0-3])[0-5]\d$""")

/** 把 "23:30" 或 "2330" 统一成 HH:mm；不是合法时刻返回 null。 */
private fun parseSentinelTime(raw: String): String? {
    val text = raw.trim()
    if (sentinelStrictTimeRegex.matches(text)) return text
    if (sentinelCompactTimeRegex.matches(text)) return "${text.substring(0, 2)}:${text.substring(2, 4)}"
    return null
}

/** 校验新建/编辑表单；返回第一条能说给用户听的问题，null 表示可以保存。 */
private fun SentinelRuleForm.validate(
    original: SentinelRule?,
    existing: List<SentinelRule>,
): String? {
    val trimmedName = name.trim()
    if (trimmedName.isEmpty()) return "先给这条哨兵起个名字"
    if (existing.any { it.id != original?.id && it.name.trim().equals(trimmedName, ignoreCase = true) }) {
        return "已经有一条叫「$trimmedName」的哨兵了，换个名字吧"
    }
    if (prompt.trim().length > 500) return "「醒来说什么 / 做什么」最多 500 个字"
    when (type) {
        SentinelType.ONCE -> {
            if (minutesText.isNotBlank()) {
                val minutes = minutesText.toLongOrNull()
                if (minutes == null || minutes !in 1L..43200L) return "「多少分钟后」要填 1–43200 的整数"
            } else if (original == null || original.type != SentinelType.ONCE || original.dueAtMs == null) {
                return "一次性哨兵要填多少分钟后，比如 30"
            }
        }
        SentinelType.INTERVAL -> {
            val minutes = intervalText.toLongOrNull()
            if (minutes == null || minutes !in 1L..10080L) return "「每隔多少分钟」要填 1–10080 的整数"
        }
        SentinelType.CHAT_IDLE -> {
            val minutes = idleText.toLongOrNull()
            if (minutes == null || minutes !in 1L..10080L) return "「她安静多少分钟后」要填 1–10080 的整数"
        }
        SentinelType.DAILY -> {
            if (dailyAt.isBlank()) return "「每天几点」还没填，比如 23:30"
            if (parseSentinelTime(dailyAt) == null) return "「每天几点」要写成 HH:mm，比如 23:30"
        }
    }
    val maxPerDay = maxPerDayText.toIntOrNull()
    if (maxPerDay == null || maxPerDay !in 1..99) return "「每天最多几次」要填 1–99 的整数"
    val cooldownMinutes = cooldownText.toLongOrNull()
    if (cooldownMinutes == null || cooldownMinutes !in 0L..1440L) return "「最少隔几分钟」要填 0–1440 的整数"
    val probability = probabilityText.toIntOrNull()
    if (probability == null || probability !in 1..100) return "「触发概率」要填 1–100 的整数"
    val quietStartText = quietStart.trim()
    val quietEndText = quietEnd.trim()
    if (quietStartText.isEmpty() && quietEndText.isEmpty()) return null
    if (quietStartText.isEmpty() || quietEndText.isEmpty()) return "免打扰要开始和结束都填，或者两格都留空"
    val start = parseSentinelTime(quietStartText) ?: return "「免打扰开始」要写成 HH:mm，比如 23:30"
    val end = parseSentinelTime(quietEndText) ?: return "「免打扰结束」要写成 HH:mm，比如 07:30"
    if (start == end) return "免打扰开始和结束不能是同一时刻"
    return null
}

/** 把通过校验的表单落成现有 [SentinelRule] 字段；与类型无关的旧字段会被清掉。 */
private fun SentinelRuleForm.toRule(original: SentinelRule?, now: Long): SentinelRule {
    val base = original ?: SentinelRule(createdAtMs = now)
    val minutes = minutesText.toLongOrNull()
    // 一次性哨兵重填分钟数 = 重新排期：清掉上一轮的已响记录，否则引擎会一直当它已完成
    val rescheduleOnce = type == SentinelType.ONCE && minutes != null
    val quietStartValue = parseSentinelTime(quietStart)
    val quietEndValue = parseSentinelTime(quietEnd)
    val hasQuiet = quietStartValue != null && quietEndValue != null
    return base.copy(
        name = name.trim(),
        icon = SentinelIcons.normalize(icon),
        type = type,
        prompt = prompt.trim(),
        enabled = enabled,
        dueAtMs = when {
            type != SentinelType.ONCE -> null
            minutes != null -> now + minutes * 60_000L
            else -> base.dueAtMs
        },
        intervalMs = if (type == SentinelType.INTERVAL) intervalText.toLongOrNull()?.times(60_000L) else null,
        thresholdMs = if (type == SentinelType.CHAT_IDLE) idleText.toLongOrNull()?.times(60_000L) else null,
        dailyAt = if (type == SentinelType.DAILY) parseSentinelTime(dailyAt) else null,
        quietStart = if (hasQuiet) quietStartValue else null,
        quietEnd = if (hasQuiet) quietEndValue else null,
        maxPerDay = maxPerDayText.toIntOrNull() ?: base.maxPerDay,
        cooldownMs = cooldownText.toLongOrNull()?.times(60_000L) ?: base.cooldownMs,
        probabilityPercent = probabilityText.toIntOrNull() ?: base.probabilityPercent,
        lastFiredAtMs = if (rescheduleOnce) null else base.lastFiredAtMs,
        firedByDay = if (rescheduleOnce) base.firedByDay - SentinelStore.dayKey(now) else base.firedByDay,
    )
}

/**
 * 新建 / 编辑哨兵的底部表单。
 *
 * [rule] 为 null 是新建；否则编辑并显示「删掉」。表单内部可滚，标题和按钮固定，
 * 配合 imePadding，小屏或键盘弹出时输入区让位、保存按钮不被盖住。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SentinelRuleEditorSheet(
    rule: SentinelRule?,
    existingRules: List<SentinelRule>,
    onDismiss: () -> Unit,
    onSave: (SentinelRule) -> Boolean,
    onDelete: (() -> Unit)? = null,
) {
    val isNew = rule == null
    val formKey = rule?.id ?: "new"
    var form by remember(formKey) { mutableStateOf(SentinelRuleForm.from(rule)) }
    var formError by remember(formKey) { mutableStateOf<String?>(null) }
    var confirmingDelete by remember(formKey) { mutableStateOf(false) }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    MoonlightModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (isNew) "添加哨兵" else "改这条哨兵",
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
                Text(
                    text = if (isNew) {
                        "自己定个时间，到点让先生来找你。"
                    } else {
                        "保存后马上生效；一次性哨兵填了新的分钟数会重新计时。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MoonlightOutlinedTextField(
                    value = form.name,
                    onValueChange = {
                        form = form.copy(name = it.take(30))
                        formError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("名字") },
                    placeholder = { Text("比如：晚安提醒") },
                    singleLine = true,
                )

                Text("图标", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SentinelIcons.choices.forEach { key ->
                        val selected = key == form.icon
                        Surface(
                            onClick = {
                                form = form.copy(icon = key)
                                formError = null
                            },
                            shape = CircleShape,
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = sentinelIconVector(key),
                                    contentDescription = SentinelIcons.label(key),
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
                Text(
                    text = "已选图标：${SentinelIcons.label(form.icon)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text("什么时候叫", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        SentinelType.ONCE to "一次",
                        SentinelType.INTERVAL to "每隔一会",
                        SentinelType.CHAT_IDLE to "她安静时",
                        SentinelType.DAILY to "每天",
                    ).forEach { (t, label) ->
                        MoonlightFilterChip(
                            selected = form.type == t,
                            onClick = {
                                form = form.copy(type = t)
                                formError = null
                            },
                            label = { Text(label) },
                        )
                    }
                }
                when (form.type) {
                    SentinelType.ONCE -> {
                        val existingDue = rule?.takeIf { it.type == SentinelType.ONCE }?.dueAtMs
                        val alreadyFired = rule != null && rule.type == SentinelType.ONCE && rule.lastFiredAtMs != null
                        MoonlightOutlinedTextField(
                            value = form.minutesText,
                            onValueChange = {
                                form = form.copy(minutesText = it.filter { c -> c.isDigit() }.take(5))
                                formError = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(if (existingDue != null) "改到多少分钟后（留空不改）" else "多少分钟后") },
                            placeholder = { Text("比如 30") },
                            supportingText = {
                                Text(
                                    when {
                                        existingDue != null && alreadyFired ->
                                            "已经响过（原定 ${SentinelEngine.nowText(existingDue)}）；填新的分钟数会重新计时"
                                        existingDue != null ->
                                            "现在是 ${SentinelEngine.nowText(existingDue)}；填了就从现在重新计时"
                                        else -> "填 1–43200 分钟（最长 30 天）"
                                    }
                                )
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    SentinelType.INTERVAL -> MoonlightOutlinedTextField(
                        value = form.intervalText,
                        onValueChange = {
                            form = form.copy(intervalText = it.filter { c -> c.isDigit() }.take(5))
                            formError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("每隔多少分钟") },
                        placeholder = { Text("比如 60") },
                        supportingText = { Text("填 1–10080 分钟（最长 7 天）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    SentinelType.CHAT_IDLE -> MoonlightOutlinedTextField(
                        value = form.idleText,
                        onValueChange = {
                            form = form.copy(idleText = it.filter { c -> c.isDigit() }.take(5))
                            formError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("她安静多少分钟后") },
                        placeholder = { Text("比如 30") },
                        supportingText = { Text("填 1–10080 分钟（最长 7 天）；她一直没说话才叫") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    SentinelType.DAILY -> MoonlightOutlinedTextField(
                        value = form.dailyAt,
                        onValueChange = {
                            form = form.copy(dailyAt = it.filter { c -> c.isDigit() || c == ':' }.take(5))
                            formError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("每天几点（HH:mm）") },
                        placeholder = { Text("比如 23:30") },
                        supportingText = { Text("24 小时制，比如 23:30；写 2330 也认") },
                        singleLine = true,
                    )
                }

                MoonlightOutlinedTextField(
                    value = form.prompt,
                    onValueChange = {
                        form = form.copy(prompt = it.take(500))
                        formError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("醒来说什么 / 做什么") },
                    placeholder = { Text("比如：夜深了，该睡了，明天再玩。") },
                    supportingText = { Text("不写也可以，留空会用默认的一句话") },
                    minLines = 3,
                    maxLines = 6,
                )

                Text("免打扰时段", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MoonlightOutlinedTextField(
                        value = form.quietStart,
                        onValueChange = {
                            form = form.copy(quietStart = it.filter { c -> c.isDigit() || c == ':' }.take(5))
                            formError = null
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text("开始") },
                        placeholder = { Text("23:30") },
                        singleLine = true,
                    )
                    MoonlightOutlinedTextField(
                        value = form.quietEnd,
                        onValueChange = {
                            form = form.copy(quietEnd = it.filter { c -> c.isDigit() || c == ':' }.take(5))
                            formError = null
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text("结束") },
                        placeholder = { Text("07:30") },
                        singleLine = true,
                    )
                }
                Text(
                    text = "这段时间里不叫；可以跨午夜（23:30 到 07:30）。不用就两格都留空。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text("次数与概率", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MoonlightOutlinedTextField(
                        value = form.maxPerDayText,
                        onValueChange = {
                            form = form.copy(maxPerDayText = it.filter { c -> c.isDigit() }.take(2))
                            formError = null
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text("每天最多几次") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    MoonlightOutlinedTextField(
                        value = form.cooldownText,
                        onValueChange = {
                            form = form.copy(cooldownText = it.filter { c -> c.isDigit() }.take(4))
                            formError = null
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text("最少隔几分钟") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
                Text(
                    text = "「最少隔几分钟」填 0 表示不冷却；每天最多 1–99 次。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MoonlightOutlinedTextField(
                    value = form.probabilityText,
                    onValueChange = {
                        form = form.copy(probabilityText = it.filter { c -> c.isDigit() }.take(3))
                        formError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("触发概率（%）") },
                    supportingText = { Text("填 100 就是每次都响；填 60 就是约六成机会响") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("启用这条哨兵", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = if (form.enabled) "保存后就会按上面设的来" else "先存着，不叫",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        MoonlightSwitch(
                            checked = form.enabled,
                            onCheckedChange = {
                                form = form.copy(enabled = it)
                                formError = null
                            },
                        )
                    }
                }
            }

            formError?.let { message ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }

            if (confirmingDelete && onDelete != null) {
                val deleteAction = onDelete
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "删掉就找不回了",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    MoonlightTextButtonCompat(onClick = { confirmingDelete = false }) { Text("再想想") }
                    MoonlightSecondaryButton(
                        text = "确定删掉",
                        onClick = deleteAction,
                        danger = true,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (onDelete != null) {
                        MoonlightTextButtonCompat(
                            onClick = {
                                confirmingDelete = true
                                formError = null
                            },
                        ) {
                            Text("删掉", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    MoonlightTextButtonCompat(onClick = onDismiss) { Text("取消") }
                    MoonlightButton(
                        onClick = save@{
                            val now = System.currentTimeMillis()
                            val message = form.validate(rule, existingRules)
                            if (message != null) {
                                formError = message
                                return@save
                            }
                            val candidate = form.toRule(rule, now)
                            if (onSave(candidate)) {
                                formError = null
                            } else {
                                formError = "没保存上：可能已经有一条同名哨兵了，换一个名字再试"
                            }
                        },
                    ) {
                        Text(if (isNew) "添加" else "保存")
                    }
                }
            }
        }
    }
}

private fun ruleWhenText(rule: SentinelRule): String = when (rule.type) {
    SentinelType.DAILY -> "每天 ${rule.dailyAt.orEmpty()}"
    SentinelType.INTERVAL -> "每 ${(rule.intervalMs ?: 0) / 60_000} 分钟"
    SentinelType.CHAT_IDLE -> "她安静 ${(rule.thresholdMs ?: 0) / 60_000} 分钟后"
    SentinelType.ONCE -> rule.dueAtMs?.let { "在 ${SentinelEngine.nowText(it)}" } ?: "一次"
}

private fun sentinelIconVector(key: String): ImageVector = when (SentinelIcons.normalize(key)) {
    "moon" -> HugeIcons.Moon02
    "sun" -> HugeIcons.Sun01
    "star" -> HugeIcons.Sparkles
    "heart" -> HugeIcons.Favourite
    "clock" -> HugeIcons.Clock01
    "home" -> HugeIcons.Home01
    "zap" -> HugeIcons.Zap
    "idea" -> HugeIcons.Idea01
    "chat" -> HugeIcons.Message01
    "phone" -> HugeIcons.SmartPhone01
    "hand" -> HugeIcons.Touch01
    else -> HugeIcons.Notification01
}

private fun senseHint(reason: String): String = when (reason) {
    HeartbeatTriggers.UNLOCK -> "她解锁手机后，有机会叫先生一次"
    HeartbeatTriggers.BATTERY -> "她手机电量低的时候"
    HeartbeatTriggers.CHARGE -> "她把充电器插上时"
    HeartbeatTriggers.OPEN -> "她打开 Elowen 时"
    HeartbeatTriggers.TOUCH -> "她碰一下手机屏幕（默认关）"
    HeartbeatTriggers.INGRESS -> "外部口令：别的程序或快捷指令传来一件事"
    else -> ""
}

@Composable
private fun SentinelPatrolCard(
    status: SentinelPatrol.PatrolStatusSnapshot,
    now: Long,
    onOpen: () -> Unit,
) {
    val patrol = status.config
    val patrolState = status.state
    val todayCount = patrolState.firedByDay[SentinelStore.dayKey(now)] ?: 0
    CardGroup(title = { Text("自主查岗") }) {
        item(
            onClick = onOpen,
            leadingContent = {
                CardGroupIcon(
                    icon = HugeIcons.Pulse01,
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            },
            headlineContent = { Text("规则与开关") },
            supportingContent = {
                Text(
                    if (patrol.enabled) {
                        "看行为信号主动来看看；每 ${patrol.cooldownMinutes} 分钟最多一次，每天最多 ${patrol.maxPerDay} 次"
                    } else {
                        "现在关着，不会主动查岗；点这里可以打开和调整规则"
                    }
                )
            },
            trailingContent = { CardGroupValue(text = if (patrol.enabled) "已开启" else "已关闭") },
        )
        item(
            headlineContent = { Text("今日已查岗") },
            supportingContent = {
                val last = if (patrolState.lastFiredAtMs > 0L) {
                    "最近查岗 ${SentinelEngine.nowText(patrolState.lastFiredAtMs)}"
                } else {
                    "还没查过"
                }
                Text("${todayCount} / ${patrol.maxPerDay} 次 · $last")
            },
        )
        item(
            headlineContent = { Text("最近观察") },
            supportingContent = {
                if (patrolState.lastObservationAtMs > 0L) {
                    val summary = patrolObservationText(patrolState.lastObservationSummary)
                    Text("${SentinelEngine.nowText(patrolState.lastObservationAtMs)} · $summary")
                } else {
                    Text("还没有观察记录；到点后先看信号，再决定要不要来")
                }
            },
        )
        item(
            headlineContent = { Text("最近跳过") },
            supportingContent = {
                if (patrolState.lastSkipReason.isNotBlank()) {
                    val whenText = if (patrolState.lastSkipAtMs > 0L) {
                        "${SentinelEngine.nowText(patrolState.lastSkipAtMs)} · "
                    } else {
                        ""
                    }
                    Text(whenText + patrolState.lastSkipReason)
                } else {
                    Text("没有跳过记录")
                }
            },
        )
        if (!status.masterEnabled) {
            item(
                headlineContent = { Text("当前提醒") },
                supportingContent = { Text("哨兵总开关现在关着；即使这里开着，自主查岗也不会行动。") },
            )
        }
    }
}

private fun patrolObservationText(raw: String): String {
    if (raw.isBlank()) return "还没有观察记录"
    val parts = raw.split(';').mapNotNull { part ->
        val key = part.substringBefore('=', "").trim()
        val value = part.substringAfter('=', "").trim()
        if (key.isEmpty() || value.isEmpty()) null else key to value
    }
    if (parts.isEmpty()) return raw
    val lines = parts.mapNotNull { (key, value) ->
        when (key) {
            "usage" -> when (value) {
                "ok" -> "使用情况：能读到"
                "no_permission" -> "使用情况：还没给权限"
                else -> "使用情况：$value"
            }
            "health" -> when (value) {
                "ok" -> "手环：正常"
                "disabled" -> "手环：没开"
                "no_source" -> "手环：没找到数据源"
                "no_data" -> "手环：还没有数据"
                "stale" -> "手环：数据太久没更新"
                "read_failed" -> "手环：读取失败"
                else -> "手环：$value"
            }
            "goodnight" -> when (value) {
                "seen" -> "晚安：说过了"
                "none" -> "晚安：没看到"
                else -> "晚安：$value"
            }
            "signals" -> {
                val names = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (names.isEmpty() || names == listOf("none")) {
                    "信号：没有异常"
                } else {
                    "信号：" + names.joinToString("、") { signal ->
                        when (signal) {
                            "health_anomaly" -> "手环数据异常"
                            "goodnight_scroll" -> "道晚安后亮屏"
                            "late_night" -> "深夜用机"
                            "app_overuse" -> "应用用太久"
                            else -> signal
                        }
                    }
                }
            }
            else -> "$key=$value"
        }
    }
    return lines.joinToString("；").ifBlank { raw }
}

@Composable
private fun SentinelPatrolEditorDialog(
    status: SentinelPatrol.PatrolStatusSnapshot,
    onDismiss: () -> Unit,
    onSave: (SentinelPatrolConfig) -> Unit,
) {
    var form by remember { mutableStateOf(SentinelPatrolForm.from(status.config)) }
    var formError by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = CustomColors.topBarColors.containerColor,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "自主查岗",
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "让哨兵按行为信号主动来看看",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MoonlightTextButtonCompat(onClick = onDismiss) { Text("关闭") }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(top = 8.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (!status.masterEnabled) {
                        PatrolNotice(
                            text = "哨兵总开关现在是关的：即使把自主查岗打开，也还不会行动。先去「哨兵」把总开关打开。",
                            emphasize = true,
                        )
                    }

                    PatrolSection(
                        title = "总开关",
                        hint = "自主查岗要生效，哨兵总开关和这里都得打开；任意一个关着都不会自动来。",
                    ) {
                        PatrolSwitchRow(
                            title = "允许自主查岗",
                            supporting = if (form.enabled) {
                                "打开着；下面设好的信号和阈值会按规则生效"
                            } else {
                                "关着；不会自主查岗，已有的哨兵、触发条件和外部口令照旧"
                            },
                            checked = form.enabled,
                            onCheckedChange = {
                                form = form.copy(enabled = it)
                                formError = null
                            },
                        )
                    }

                    PatrolSection(
                        title = "克制规则",
                        hint = "先守住分寸：别太频繁，一天也别查太多次，同一个原因刚查过不会马上再来。",
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PatrolNumberField(
                                value = form.cooldownText,
                                onValueChange = {
                                    form = form.copy(cooldownText = it)
                                    formError = null
                                },
                                label = "最少间隔（分）",
                                supporting = "15–360，默认 90",
                                modifier = Modifier.weight(1f),
                            )
                            PatrolNumberField(
                                value = form.maxPerDayText,
                                onValueChange = {
                                    form = form.copy(maxPerDayText = it)
                                    formError = null
                                },
                                label = "每天最多（次）",
                                supporting = "1–6，默认 3",
                                modifier = Modifier.weight(1f),
                            )
                        }
                        PatrolNumberField(
                            value = form.signalCooldownText,
                            onValueChange = {
                                form = form.copy(signalCooldownText = it)
                                formError = null
                            },
                            label = "同一信号间隔（分）",
                            supporting = "30–720，默认 180；同一个信号刚查过，这段时间内不会因为同一个原因再来",
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Column(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "看哪些信号",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "四类可以分别开关、分别调阈值；关掉的那类不会触发查岗。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (!status.usageAccess) {
                        PatrolNotice("还没给「使用情况访问」权限：道晚安后亮屏、深夜用机、应用玩太久这三类信号现在会先跳过，去系统设置里给 Elowen 开后才会生效。")
                    }
                    if (!status.healthSourceAvailable) {
                        PatrolNotice("没检测到手环数据源（Gadgetbridge）：手环数据异常这一类现在会先跳过，同步好手环数据后才会生效。")
                    }

                    PatrolSignalSection(
                        title = "手环数据异常",
                        hint = "心率在夜里偏高，或压力、血氧不对劲时来看看；只读本机 Gadgetbridge 的数据，采样过期就先不判。",
                        enabled = form.healthEnabled,
                        onEnabledChange = {
                            form = form.copy(healthEnabled = it)
                            formError = null
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PatrolNumberField(
                                value = form.healthHeartRateText,
                                onValueChange = {
                                    form = form.copy(healthHeartRateText = it)
                                    formError = null
                                },
                                label = "心率达到",
                                supporting = "80–200，默认 115",
                                modifier = Modifier.weight(1f),
                            )
                            PatrolNumberField(
                                value = form.healthStressText,
                                onValueChange = {
                                    form = form.copy(healthStressText = it)
                                    formError = null
                                },
                                label = "压力达到",
                                supporting = "40–100，默认 80",
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PatrolNumberField(
                                value = form.healthSpo2Text,
                                onValueChange = {
                                    form = form.copy(healthSpo2Text = it)
                                    formError = null
                                },
                                label = "血氧不高于",
                                supporting = "70–99%，默认 90",
                                modifier = Modifier.weight(1f),
                            )
                            PatrolNumberField(
                                value = form.healthFreshText,
                                onValueChange = {
                                    form = form.copy(healthFreshText = it)
                                    formError = null
                                },
                                label = "采样时效（分）",
                                supporting = "5–60，默认 20；超过算过期",
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Text(
                            text = "心率阈值只在夜里 22:00–07:00 生效，压力和血氧按阈值全天看；采样超过「采样时效」分钟数没更新时，这轮先不判手环异常。压力值按 Gadgetbridge 的 0–100 算。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    PatrolSignalSection(
                        title = "道晚安后还在亮屏",
                        hint = "只认先生在当地时间 20:00–次日 05:00 主动说的「晚安」「睡了」这类话，且要在 8 小时内。",
                        enabled = form.goodnightEnabled,
                        onEnabledChange = {
                            form = form.copy(goodnightEnabled = it)
                            formError = null
                        },
                    ) {
                        PatrolNumberField(
                            value = form.goodnightGraceText,
                            onValueChange = {
                                form = form.copy(goodnightGraceText = it)
                                formError = null
                            },
                            label = "晚安后宽限（分钟）",
                            supporting = "10–120，默认 20；说完晚安后，还在用手机累计达到这么久才算异常",
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    PatrolSignalSection(
                        title = "深夜还在用手机",
                        hint = "深夜里最近一段时间累计亮屏太久，就来看看；按本地时间整点算。",
                        enabled = form.lateNightEnabled,
                        onEnabledChange = {
                            form = form.copy(lateNightEnabled = it)
                            formError = null
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PatrolNumberField(
                                value = form.lateNightStartText,
                                onValueChange = {
                                    form = form.copy(lateNightStartText = it)
                                    formError = null
                                },
                                label = "开始整点",
                                supporting = "0–23，默认 0",
                                modifier = Modifier.weight(1f),
                            )
                            PatrolNumberField(
                                value = form.lateNightEndText,
                                onValueChange = {
                                    form = form.copy(lateNightEndText = it)
                                    formError = null
                                },
                                label = "结束整点",
                                supporting = "0–23，默认 5",
                                modifier = Modifier.weight(1f),
                            )
                        }
                        PatrolNumberField(
                            value = form.lateNightMinutesText,
                            onValueChange = {
                                form = form.copy(lateNightMinutesText = it)
                                formError = null
                            },
                            label = "累计亮屏（分钟）",
                            supporting = "10–240，默认 40；这段时间里累计用手机达到这么久才算",
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "开始和结束相同视为关闭；可以跨午夜，比如 23 到 5。开始整点包含在内，结束整点不包含；最多只回看最近 2 小时，桌面和 Elowen 自己不算。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    PatrolSignalSection(
                        title = "玩某个应用有点久",
                        hint = "回看最近一段时间，同一个应用在前台用得太久，就来看看。",
                        enabled = form.appOveruseEnabled,
                        onEnabledChange = {
                            form = form.copy(appOveruseEnabled = it)
                            formError = null
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PatrolNumberField(
                                value = form.appOveruseText,
                                onValueChange = {
                                    form = form.copy(appOveruseText = it)
                                    formError = null
                                },
                                label = "玩多久（分）",
                                supporting = "10–240，默认 45",
                                modifier = Modifier.weight(1f),
                            )
                            PatrolNumberField(
                                value = form.appOveruseWindowText,
                                onValueChange = {
                                    form = form.copy(appOveruseWindowText = it)
                                    formError = null
                                },
                                label = "回看多久（分）",
                                supporting = "15–360，默认 60",
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Text(
                            text = "「回看多久」不能小于「玩多久」：比如回看 60 分钟里，某个应用在前台用满 45 分钟才会提醒。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    PatrolSection(
                        title = "查岗时怎么做",
                        hint = "截屏和拉回对话都只是尝试；没权限或不支持时会自动降级，不会硬来。",
                    ) {
                        PatrolSwitchRow(
                            title = "尝试后台截屏",
                            supporting = "只有 GitHub 版、Android 11 以上，且无障碍「Phone Use」已开启并连接时才会试；支付、银行和 Elowen 自己的界面不截，失败就只用文字。",
                            checked = form.screenshotEnabled,
                            onCheckedChange = {
                                form = form.copy(screenshotEnabled = it)
                                formError = null
                            },
                        )
                        if (form.screenshotEnabled && !status.screenshotSupported) {
                            PatrolNotice("当前版本或系统不支持后台截屏；这一项会自动跳过，查岗仍会继续。")
                        } else if (form.screenshotEnabled && !status.screenshotPermission) {
                        PatrolNotice("无障碍「Phone Use」还没连接；现在即使打开，截屏也会先跳过，连接后才会生效。")
                        }
                        PatrolSwitchRow(
                            title = "用全屏通知拉回对话",
                            supporting = "查到异常时用全屏通知把你拉回对话；关掉就只投进对话或走普通通知，不主动拉回。",
                            checked = form.pullToApp,
                            onCheckedChange = {
                                form = form.copy(pullToApp = it)
                                formError = null
                            },
                        )
                    }
                }

                formError?.let { message ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MoonlightTextButtonCompat(onClick = onDismiss) { Text("取消") }
                        Spacer(Modifier.weight(1f))
                        MoonlightButton(
                            onClick = save@{
                                val message = form.validate()
                                if (message != null) {
                                    formError = message
                                    return@save
                                }
                                onSave(form.toConfig(status.config))
                            },
                        ) {
                            Text("保存")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PatrolSection(
    title: String,
    hint: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

@Composable
private fun PatrolSignalSection(
    title: String,
    hint: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MoonlightSwitch(checked = enabled, onCheckedChange = onEnabledChange)
            }
            if (enabled) {
                content()
            } else {
                Text(
                    text = "这一类信号现在关着，不会触发查岗。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PatrolSwitchRow(
    title: String,
    supporting: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = supporting,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        MoonlightSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun PatrolNumberField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    supporting: String,
    modifier: Modifier = Modifier,
    maxDigits: Int = 4,
) {
    MoonlightOutlinedTextField(
        value = value,
        onValueChange = { raw ->
            onValueChange(raw.filter { c -> c.isDigit() }.take(maxDigits))
        },
        modifier = modifier,
        label = { Text(label) },
        supportingText = { Text(supporting) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
private fun PatrolNotice(
    text: String,
    emphasize: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (emphasize) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (emphasize) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

private data class SentinelPatrolForm(
    val enabled: Boolean,
    val cooldownText: String,
    val maxPerDayText: String,
    val signalCooldownText: String,
    val healthEnabled: Boolean,
    val healthHeartRateText: String,
    val healthStressText: String,
    val healthSpo2Text: String,
    val healthFreshText: String,
    val goodnightEnabled: Boolean,
    val goodnightGraceText: String,
    val lateNightEnabled: Boolean,
    val lateNightStartText: String,
    val lateNightEndText: String,
    val lateNightMinutesText: String,
    val appOveruseEnabled: Boolean,
    val appOveruseText: String,
    val appOveruseWindowText: String,
    val screenshotEnabled: Boolean,
    val pullToApp: Boolean,
) {
    companion object {
        fun from(config: SentinelPatrolConfig) = SentinelPatrolForm(
            enabled = config.enabled,
            cooldownText = config.cooldownMinutes.toString(),
            maxPerDayText = config.maxPerDay.toString(),
            signalCooldownText = config.signalCooldownMinutes.toString(),
            healthEnabled = config.healthEnabled,
            healthHeartRateText = config.healthHighHeartRate.toString(),
            healthStressText = config.healthHighStress.toString(),
            healthSpo2Text = config.healthLowSpo2.toString(),
            healthFreshText = config.healthFreshMinutes.toString(),
            goodnightEnabled = config.goodnightEnabled,
            goodnightGraceText = config.goodnightGraceMinutes.toString(),
            lateNightEnabled = config.lateNightEnabled,
            lateNightStartText = config.lateNightStartHour.toString(),
            lateNightEndText = config.lateNightEndHour.toString(),
            lateNightMinutesText = config.lateNightMinutes.toString(),
            appOveruseEnabled = config.appOveruseEnabled,
            appOveruseText = config.appOveruseMinutes.toString(),
            appOveruseWindowText = config.appOveruseWindowMinutes.toString(),
            screenshotEnabled = config.screenshotEnabled,
            pullToApp = config.pullToApp,
        )
    }

    fun validate(): String? {
        validatePatrolInt(cooldownText, "最少间隔（分）", 15..360)?.let { return it }
        validatePatrolInt(maxPerDayText, "每天最多（次）", 1..6)?.let { return it }
        validatePatrolInt(signalCooldownText, "同一信号间隔（分）", 30..720)?.let { return it }
        if (healthEnabled) {
            validatePatrolInt(healthHeartRateText, "心率达到", 80..200)?.let { return it }
            validatePatrolInt(healthStressText, "压力达到", 40..100)?.let { return it }
            validatePatrolInt(healthSpo2Text, "血氧不高于", 70..99)?.let { return it }
            validatePatrolInt(healthFreshText, "采样时效（分）", 5..60)?.let { return it }
        }
        if (goodnightEnabled) {
            validatePatrolInt(goodnightGraceText, "晚安后宽限（分钟）", 10..120)?.let { return it }
        }
        if (lateNightEnabled) {
            validatePatrolInt(lateNightStartText, "开始整点", 0..23)?.let { return it }
            validatePatrolInt(lateNightEndText, "结束整点", 0..23)?.let { return it }
            validatePatrolInt(lateNightMinutesText, "累计亮屏（分钟）", 10..240)?.let { return it }
        }
        if (appOveruseEnabled) {
            validatePatrolInt(appOveruseText, "玩多久（分）", 10..240)?.let { return it }
            validatePatrolInt(appOveruseWindowText, "回看多久（分）", 15..360)?.let { return it }
            val overuse = appOveruseText.trim().toIntOrNull()
            val window = appOveruseWindowText.trim().toIntOrNull()
            if (overuse != null && window != null && window < overuse) {
                return "「回看多久（分）」不能小于「玩多久（分）」：现在回看 $window 分钟，门槛是 $overuse 分钟"
            }
        }
        return null
    }

    fun toConfig(base: SentinelPatrolConfig): SentinelPatrolConfig = SentinelPatrolConfig(
        enabled = enabled,
        pullToApp = pullToApp,
        cooldownMinutes = cooldownText.trim().toIntOrNull() ?: base.cooldownMinutes,
        maxPerDay = maxPerDayText.trim().toIntOrNull() ?: base.maxPerDay,
        signalCooldownMinutes = signalCooldownText.trim().toIntOrNull() ?: base.signalCooldownMinutes,
        appOveruseEnabled = appOveruseEnabled,
        appOveruseMinutes = appOveruseText.trim().toIntOrNull() ?: base.appOveruseMinutes,
        appOveruseWindowMinutes = appOveruseWindowText.trim().toIntOrNull() ?: base.appOveruseWindowMinutes,
        goodnightEnabled = goodnightEnabled,
        goodnightGraceMinutes = goodnightGraceText.trim().toIntOrNull() ?: base.goodnightGraceMinutes,
        lateNightEnabled = lateNightEnabled,
        lateNightStartHour = lateNightStartText.trim().toIntOrNull() ?: base.lateNightStartHour,
        lateNightEndHour = lateNightEndText.trim().toIntOrNull() ?: base.lateNightEndHour,
        lateNightMinutes = lateNightMinutesText.trim().toIntOrNull() ?: base.lateNightMinutes,
        healthEnabled = healthEnabled,
        healthFreshMinutes = healthFreshText.trim().toIntOrNull() ?: base.healthFreshMinutes,
        healthHighHeartRate = healthHeartRateText.trim().toIntOrNull() ?: base.healthHighHeartRate,
        healthHighStress = healthStressText.trim().toIntOrNull() ?: base.healthHighStress,
        healthLowSpo2 = healthSpo2Text.trim().toIntOrNull() ?: base.healthLowSpo2,
        screenshotEnabled = screenshotEnabled,
    )
}

private fun validatePatrolInt(text: String, label: String, range: IntRange): String? {
    val value = text.trim().toIntOrNull()
        ?: return "「$label」要填 ${range.first}–${range.last} 之间的整数"
    if (value !in range) {
        return "「$label」要在 ${range.first}–${range.last} 之间，现在是 $value"
    }
    return null
}
