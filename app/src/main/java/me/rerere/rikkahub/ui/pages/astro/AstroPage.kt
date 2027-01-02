package me.rerere.rikkahub.ui.pages.astro

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ProviderManager
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.rikkahub.data.astro.AstroFortune
import me.rerere.rikkahub.data.astro.AstroFortuneGenerator
import me.rerere.rikkahub.data.astro.AstroModelGateway
import me.rerere.rikkahub.data.astro.AstroProfile
import me.rerere.rikkahub.data.astro.AstroStore
import me.rerere.rikkahub.data.astro.AstroZodiacs
import me.rerere.rikkahub.data.astro.zodiacDisplayName
import me.rerere.rikkahub.data.astro.zodiacKey
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilterChip
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButtonCompat
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 今日星盘：按日期 + 生日/星座展示一份好运卡。
 *
 * - 不填生日也不选星座时按「通用」显示，不会空白；
 * - 打开页面先用本地确定性模板（同一天结果固定）占位，随后自动用当前聊天模型生成一次今日文案；
 * - 模型不可用（没配置、没 Key、网络失败、格式不对）时自动落回本地模板并说明原因；
 *   同一天同一星座只会自动试一次，之后可点「让模型写」手动重试。
 * 数据只保存在本机 filesDir/astro/state.json。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AstroPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val today = LocalDate.now()
    val state by AstroStore.state.collectAsState()
    val settings by rememberUserSettingsState()
    val providerManager: ProviderManager = koinInject()
    val scope = rememberCoroutineScope()

    var generating by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }
    var editingProfile by remember { mutableStateOf(false) }

    // 每次进入/回到前台都确认「今天已有一份」；跨天会自动换一份新的
    LifecycleResumeEffect(today) {
        AstroStore.ensureToday(context, today)
        onPauseOrDispose {}
    }

    val fortune = state.today
    val profile = state.profile

    // 手动点按钮和首次自动尝试共用同一段生成逻辑
    fun startGeneration() {
        if (generating) return
        generating = true
        hint = ""
        val todaySnapshot = today
        val profileSnapshot = profile
        val localSnapshot = fortune ?: AstroFortuneGenerator.local(today, profile.zodiacKey)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                AstroModelGateway.generate(
                    settings = settings,
                    providerManager = providerManager,
                    date = todaySnapshot,
                    profile = profileSnapshot,
                    local = localSnapshot,
                )
            }
            result.onSuccess { modelFortune ->
                val saved = AstroStore.saveModelFortune(context, modelFortune, todaySnapshot)
                hint = if (saved) {
                    "已换成模型写的今日运势。"
                } else {
                    "生日或星座刚改过，这份结果没有保存，请再点一次。"
                }
            }.onFailure { error ->
                val fallback = AstroFortuneGenerator.local(todaySnapshot, profileSnapshot.zodiacKey)
                AstroStore.saveLocalFortune(context, fallback, todaySnapshot)
                hint = "${error.message ?: "模型暂时不可用。"}已用本地模板生成今日运势。"
            }
            generating = false
        }
    }

    // 每天/每个星座首次打开时自动请模型写一次；失败已由 store 记录，不会反复发请求
    LaunchedEffect(
        today,
        profile,
        fortune?.date,
        fortune?.zodiacId,
        fortune?.source,
        generating,
    ) {
        val currentFortune = fortune ?: return@LaunchedEffect
        val key = "${currentFortune.date}|${currentFortune.zodiacId}"
        if (currentFortune.source == AstroFortune.SOURCE_LOCAL &&
            state.modelAttemptedKey != key &&
            !generating
        ) {
            startGeneration()
        }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("今日星盘") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { paddingValues ->
        if (fortune == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "正在准备今天的运势…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@MoonlightPageScaffold
        }

        val zodiacName = AstroZodiacs.find(fortune.zodiacId)?.name ?: "通用"

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 日期与星座
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${today.monthValue} 月 ${today.dayOfMonth} 日",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "星座：$zodiacName",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        MoonlightTextButtonCompat(onClick = { editingProfile = true }) { Text("我的信息") }
                    }
                    Text(
                        text = when {
                            profile.zodiacId.isNotBlank() -> "星座是你自己选的"
                            profile.birthday.isNotBlank() -> "按生日 ${profile.birthday} 推算"
                            else -> "还没填生日或选星座，先按通用版看看；填了之后会更贴近你。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 一句话
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "今日一句话",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (fortune.source == AstroFortune.SOURCE_MODEL) "模型写的" else "本地模板",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
                        )
                    }
                    Text(
                        text = fortune.oneLiner,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }

            // 各维度评分
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "各项运势",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    fortune.dimensions.forEach { dimension ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = dimension.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = starsOf(dimension.score),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Text(
                                text = dimension.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // 幸运三件套
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "幸运三件套",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LuckyChip(label = "幸运色", value = fortune.luckyColor)
                        LuckyChip(label = "幸运数字", value = fortune.luckyNumber.toString())
                        LuckyChip(label = "幸运物", value = fortune.luckyItem)
                    }
                }
            }

            // 让模型写一份（覆盖本地模板）；首次打开已自动试过一次，可在这里手动重试
            MoonlightButton(
                onClick = { startGeneration() },
                enabled = !generating,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(27.dp),
            ) {
                if (generating) {
                    Text("正在写…")
                } else {
                    Icon(
                        imageVector = HugeIcons.MagicWand01,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("让模型写今天的星盘")
                }
            }

            if (hint.isNotBlank()) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = "以上内容由本地模板或你配置的模型生成，仅供娱乐参考；生日只保存在本机、不会上传（让模型写时只发送日期和星座）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (editingProfile) {
        AstroProfileDialog(
            profile = state.profile,
            onDismiss = { editingProfile = false },
            onSave = { birthday, zodiacId ->
                if (birthday.isNotBlank() && AstroStore.parseBirthday(birthday) == null) {
                    "生日请写成「年-月-日」的格式，比如 1995-08-16；也可以点右边日历图标选。"
                } else if (!AstroStore.updateProfile(context, birthday, zodiacId)) {
                    "没保存成功：生日或星座填写有误，请检查一下。"
                } else {
                    // 改了信息就按新信息重算今天的本地运势
                    AstroStore.ensureToday(context)
                    hint = ""
                    null
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AstroProfileDialog(
    profile: AstroProfile,
    onDismiss: () -> Unit,
    onSave: (birthday: String, zodiacId: String) -> String?,
) {
    var draftBirthday by remember { mutableStateOf(profile.birthday) }
    var draftZodiac by remember { mutableStateOf(profile.zodiacId) }
    var error by remember { mutableStateOf("") }
    var pickingDate by remember { mutableStateOf(false) }
    val previewName = AstroProfile(birthday = draftBirthday, zodiacId = draftZodiac).zodiacDisplayName

    MoonlightAlertDialog(
        onDismissRequest = { if (!pickingDate) onDismiss() },
        title = { Text("我的信息") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "生日和星座都可以不填；两样都没填时按「通用」显示。生日只存在这台手机上；让模型写文案时只会把日期和星座发给你配置的模型。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MoonlightOutlinedTextField(
                    value = draftBirthday,
                    onValueChange = {
                        draftBirthday = it
                        error = ""
                    },
                    label = { Text("生日（选填）") },
                    placeholder = { Text("例如 1995-08-16") },
                    singleLine = true,
                    isError = error.isNotBlank(),
                    trailingIcon = {
                        MoonlightIconButtonCompat(onClick = { pickingDate = true }) {
                            Icon(imageVector = HugeIcons.Calendar03, contentDescription = "选日期")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "星座（选填；选了就优先于生日推算）",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MoonlightFilterChip(
                        selected = draftZodiac.isBlank(),
                        onClick = {
                            draftZodiac = ""
                            error = ""
                        },
                        label = { Text("按生日自动") },
                    )
                    AstroZodiacs.ALL.forEach { zodiac ->
                        MoonlightFilterChip(
                            selected = draftZodiac == zodiac.id,
                            onClick = {
                                draftZodiac = zodiac.id
                                error = ""
                            },
                            label = { Text(zodiac.name) },
                        )
                    }
                }
                Text(
                    text = "现在会显示：$previewName",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (error.isNotBlank()) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            MoonlightTextButtonCompat(
                onClick = {
                    val message = onSave(draftBirthday, draftZodiac)
                    if (message == null) onDismiss() else error = message
                },
            ) { Text("保存") }
        },
        dismissButton = {
            MoonlightTextButtonCompat(onClick = onDismiss) { Text("取消") }
        },
    )

    if (pickingDate) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = AstroStore.parseBirthday(draftBirthday)
                ?.atStartOfDay(ZoneOffset.UTC)
                ?.toInstant()
                ?.toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        val picked = pickerState.selectedDateMillis
                        if (picked != null) {
                            // 日期选择器给的是所选日期在 UTC 零点，按 UTC 取年月日才不会差一天
                            draftBirthday = Instant.ofEpochMilli(picked)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                                .toString()
                            error = ""
                        }
                        pickingDate = false
                    },
                ) { Text("就这天") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { pickingDate = false }) { Text("算了") }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }
}

@Composable
private fun LuckyChip(label: String, value: String) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

private fun starsOf(score: Int): String {
    val clamped = score.coerceIn(0, 5)
    return "★".repeat(clamped) + "☆".repeat(5 - clamped)
}
