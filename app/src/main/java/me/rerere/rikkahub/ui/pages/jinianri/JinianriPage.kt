package me.rerere.rikkahub.ui.pages.jinianri

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.rikkahub.data.jinianri.Jinianri
import me.rerere.rikkahub.data.jinianri.JinianriStatus
import me.rerere.rikkahub.data.jinianri.JinianriStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPrimaryButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButton
import me.rerere.rikkahub.ui.theme.MoonlightTokens

/**
 * 纪念日页：列出记下的重要日子，今天命中的用主色卡片高亮。
 * 数据都存在本机 filesDir/jinianri/state.json，不上传。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JinianriPage() {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val today = LocalDate.now()
    var state by remember(context) { mutableStateOf(JinianriStore.load(context, assistantId)) }

    var adding by remember { mutableStateOf(false) }
    var pickingDate by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf("") }
    var draftDate by remember { mutableStateOf("") }
    var draftRepeat by remember { mutableStateOf(false) }
    var draftError by remember { mutableStateOf("") }

    // 今天命中的排最前；其余按距离今天的远近排（未来在前，过去按近到远）
    val rows = remember(state, today) {
        state.entries
            .map { it to JinianriStore.statusOf(it, today) }
            .sortedWith(
                compareBy(
                    { !it.second.isToday },
                    { if (it.second.distanceDays >= 0) 0 else 1 },
                    { abs(it.second.distanceDays) },
                )
            )
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AssistantScopeBar(settings = settings, selectedAssistantId = assistantId, onSelectAssistant = { scopeState.value = it })
            LargeFlexibleTopAppBar(
                title = { Text("纪念日") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    draftName = ""
                    draftDate = today.toString()
                    draftRepeat = false
                    draftError = ""
                    pickingDate = false
                    adding = true
                },
                shape = RoundedCornerShape(16.dp),
                containerColor = MoonlightTokens.AccentDeep,
                contentColor = Color.White,
            ) {
                Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("添加", modifier = Modifier.padding(start = 6.dp))
            }
        },
    ) { paddingValues ->
        if (rows.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "还没有记下什么日子。\n点右下角的「添加」，把想记住的那一天写下来。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = paddingValues.calculateTopPadding() + 8.dp,
                    bottom = paddingValues.calculateBottomPadding() + 120.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(rows, key = { it.first.id }) { (entry, status) ->
                    JinianriCard(
                        entry = entry,
                        status = status,
                        onDelete = {
                            JinianriStore.remove(context, assistantId, entry.id)
                            state = JinianriStore.load(context, assistantId)
                        },
                    )
                }
            }
        }
    }

    if (adding) {
        AlertDialog(
            onDismissRequest = {
                adding = false
                pickingDate = false
            },
            containerColor = Color(0xFFFCFAFE),
            shape = RoundedCornerShape(MoonlightTokens.CornerCard),
            titleContentColor = MoonlightTokens.HeadInk,
            textContentColor = MoonlightTokens.Ink,
            title = { Text("添加纪念日") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = draftName,
                        onValueChange = { text ->
                            if (text.length <= JinianriStore.MAX_NAME_LENGTH) {
                                draftName = text
                                draftError = ""
                            }
                        },
                        label = { Text("名称") },
                        placeholder = { Text("比如：在一起的那天") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                    )
                    OutlinedTextField(
                        value = draftDate,
                        onValueChange = { text ->
                            draftDate = text.filter { it.isDigit() || it == '-' }.take(10)
                            draftError = ""
                        },
                        label = { Text("日期") },
                        placeholder = { Text("2026-12-15") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        trailingIcon = {
                            MoonlightIconButton(
                                icon = HugeIcons.Calendar03,
                                contentDescription = "从日历选",
                                onClick = { pickingDate = true },
                            )
                        },
                        isError = draftError.isNotEmpty(),
                        supportingText = if (draftError.isNotEmpty()) {
                            { Text(draftError) }
                        } else {
                            null
                        },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("每年重复", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "每年同月同日都提醒一次",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = draftRepeat,
                            onCheckedChange = { draftRepeat = it },
                        )
                    }
                }
            },
            confirmButton = {
                MoonlightPrimaryButton(
                    text = "加上",
                    onClick = {
                        val parsed = JinianriStore.parseDate(draftDate)
                        if (draftName.isBlank()) {
                            draftError = "先写个名字"
                        } else if (parsed == null) {
                            draftError = "日期要像 2026-12-15 这样"
                        } else {
                            JinianriStore.add(context, assistantId, draftName, parsed.toString(), draftRepeat)
                            state = JinianriStore.load(context, assistantId)
                            adding = false
                            pickingDate = false
                        }
                    },
                )
            },
            dismissButton = {
                MoonlightTextButton(
                    text = "算了",
                    onClick = {
                        adding = false
                        pickingDate = false
                    },
                )
            },
        )
    }

    if (pickingDate) {
        val pickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val picked = pickerState.selectedDateMillis
                        if (picked != null) {
                            // 日期选择器给的是所选日期在 UTC 零点，按 UTC 取年月日才不会差一天
                            val date = Instant.ofEpochMilli(picked)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                            draftDate = date.toString()
                            draftError = ""
                        }
                        pickingDate = false
                    },
                ) { Text("就这天") }
            },
            dismissButton = {
                TextButton(onClick = { pickingDate = false }) { Text("算了") }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }
}

@Composable
private fun JinianriCard(
    entry: Jinianri,
    status: JinianriStatus,
    onDelete: () -> Unit,
) {
    val today = status.isToday
    val container = if (today) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val onContainer = if (today) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = container,
            contentColor = onContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (today) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ) {
                            Text(
                                text = "今天",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = entry.date + if (entry.repeatYearly) " · 每年重复" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = onContainer.copy(alpha = 0.7f),
                )
                Text(
                    text = status.text,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (today) onContainer else MaterialTheme.colorScheme.onSurface,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = HugeIcons.Delete01,
                    contentDescription = "删掉",
                    tint = onContainer.copy(alpha = 0.55f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}
