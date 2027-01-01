package me.rerere.rikkahub.ui.pages.garden

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import me.rerere.rikkahub.data.garden.DailyQa
import me.rerere.rikkahub.data.garden.DailyQaStore
import kotlin.uuid.Uuid

/**
 * 后花园里的「每日一问」小卡片：
 * 每天一个温柔的问题，愿意的话写一句收下；不追问、不提醒。
 * 默认收起成一行标题，点一下展开原有内容；展开状态用 rememberSaveable 记住。
 */
@Composable
internal fun DailyQaCard(assistantId: Uuid) {
    val context = LocalContext.current
    val today = remember { LocalDate.now() }
    val dateKey = remember(today) { today.toString() }
    val question = remember(today) { DailyQaStore.questionFor(today) }

    var expanded by rememberSaveable { mutableStateOf(false) }
    var records by remember(assistantId) { mutableStateOf(DailyQaStore.history(context, assistantId)) }
    var todayRecord by remember { mutableStateOf(records.firstOrNull { it.date == dateKey }) }
    var draft by rememberSaveable { mutableStateOf(todayRecord?.answer.orEmpty()) }
    var editing by remember { mutableStateOf(todayRecord == null) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var expandedDate by remember { mutableStateOf<String?>(null) }

    fun save() {
        val saved = DailyQaStore.save(context, assistantId, dateKey, question, draft) ?: return
        records = DailyQaStore.history(context, assistantId)
        todayRecord = saved
        draft = saved.answer
        editing = false
    }

    // 今天的那条已经在上面显示了，历史里只看以前的，最多 30 条。
    val past = records.filter { it.date != dateKey }.take(30)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(3.dp, RoundedCornerShape(24.dp), spotColor = MoonPurple.copy(alpha = 0.18f))
            .clip(RoundedCornerShape(24.dp))
            .background(GlassFill)
            .border(1.dp, GlassStroke, RoundedCornerShape(24.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(if (expanded) 10.dp else 0.dp),
    ) {
        // 标题行：默认只露出这一行；整行可点，展开后显示问题、输入框与历史。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "今天的问题",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MoonPurpleDeep,
            )
            Spacer(Modifier.weight(1f))
            if (expanded) {
                Text(
                    text = formatQaDate(dateKey),
                    fontSize = 11.sp,
                    color = GardenMuted,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = if (todayRecord != null) "已回答" else "未回答",
                fontSize = 11.sp,
                color = if (todayRecord != null) MoonPurpleDeep else GardenMuted,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (expanded) "收起" else "展开",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = MoonPurpleDeep,
            )
        }

        if (expanded) {
            Text(
                text = question,
                fontSize = 15.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.Medium,
                color = GardenInk,
            )

            if (todayRecord != null && !editing) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MoonPurpleSoft)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Text(
                        text = todayRecord?.answer.orEmpty(),
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = GardenInk,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "改一下",
                        fontSize = 12.sp,
                        color = MoonPurpleDeep,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                draft = todayRecord?.answer.orEmpty()
                                editing = true
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(2.dp, RoundedCornerShape(18.dp), spotColor = MoonPurple.copy(alpha = 0.12f))
                        .clip(RoundedCornerShape(18.dp))
                        .background(GlassFill)
                        .border(1.dp, GlassStroke, RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp),
                    ) {
                        BasicTextField(
                            value = draft,
                            onValueChange = { if (it.length <= 2000) draft = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp),
                            textStyle = TextStyle(
                                fontSize = 14.sp,
                                lineHeight = 22.sp,
                                color = GardenInk,
                            ),
                            cursorBrush = SolidColor(MoonPurpleDeep),
                            decorationBox = { inner ->
                                if (draft.isEmpty()) {
                                    Text(
                                        text = "想说什么就写一句，不想说也没关系",
                                        fontSize = 14.sp,
                                        lineHeight = 22.sp,
                                        color = GardenMuted.copy(alpha = 0.6f),
                                    )
                                }
                                inner()
                            },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (todayRecord != null) {
                        Text(
                            text = "取消",
                            fontSize = 13.sp,
                            color = GardenMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    draft = todayRecord?.answer.orEmpty()
                                    editing = false
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    val canSave = draft.isNotBlank()
                    Text(
                        text = "收下这句话",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (canSave) Color.White else GardenMuted.copy(alpha = 0.7f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (canSave) MoonPurple else Color.White.copy(alpha = 0.6f))
                            .clickable(enabled = canSave) { save() }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            Text(
                text = if (showHistory) "收起翻过的" else "翻翻以前的",
                fontSize = 12.sp,
                color = GardenMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { showHistory = !showHistory }
                    .padding(vertical = 4.dp),
            )

            if (showHistory) {
                if (past.isEmpty()) {
                    Text(
                        text = "还没有翻过的问题。",
                        fontSize = 12.sp,
                        color = GardenMuted,
                    )
                } else {
                    past.forEach { record ->
                        HistoryRow(
                            record = record,
                            expanded = expandedDate == record.date,
                            onToggle = {
                                expandedDate = if (expandedDate == record.date) null else record.date
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(
    record: DailyQa,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.6f))
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = formatQaDate(record.date),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = MoonPurpleDeep,
        )
        Text(
            text = record.question,
            fontSize = 13.sp,
            color = GardenInk,
        )
        Text(
            text = record.answer,
            fontSize = 13.sp,
            lineHeight = 21.sp,
            color = GardenMuted,
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!expanded && record.answer.length > 30) {
            Text(
                text = "点开看全文",
                fontSize = 11.sp,
                color = MoonPurpleDeep,
            )
        }
    }
}

/** 2026-12-15 → 12月15日；不是今年的带上年份。解析失败就原样显示。 */
private fun formatQaDate(date: String): String {
    val parsed = runCatching { LocalDate.parse(date) }.getOrNull() ?: return date
    return if (parsed.year == LocalDate.now().year) {
        "${parsed.monthValue}月${parsed.dayOfMonth}日"
    } else {
        "${parsed.year}年${parsed.monthValue}月${parsed.dayOfMonth}日"
    }
}
