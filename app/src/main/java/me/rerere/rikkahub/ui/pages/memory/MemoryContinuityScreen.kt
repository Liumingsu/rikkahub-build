package me.rerere.rikkahub.ui.pages.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.data.repository.CloudContinuity
import me.rerere.rikkahub.data.repository.CloudContinuitySection
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity

/*
 * 连续记忆查看页：只读展示云端整理好的三段全文（久远的记忆 → 近期的记忆 → 最近的记忆）。
 * 月光紫配色与 MemoryCloudPage 同一套；三段按由远到近的顺序放在一个 LazyColumn 里，
 * 不嵌套滚动，每段正文完整展示（不截断、不折叠、保留段落空行），可用 SelectionContainer 选中复制。
 */

private val ContinuityBgTop = Color(0xFFF7F3FB)
private val ContinuityBgBottom = Color(0xFFEFE9F8)
private val ContinuityAccent = Color(0xFF8B6FCE)
private val ContinuityAccentDeep = Color(0xFF7A5FC0)
private val ContinuityAccentInk = Color(0xFF6B53A8)
private val ContinuityInk = Color(0xFF2F2742)
private val ContinuityHeadInk = Color(0xFF3A2F52)
private val ContinuityHelper = Color(0xFF6B53A8)
private val ContinuityCardBg = Color(0xEBFFFDFF)
private val ContinuityCardBorder = Color(0x298B6FCE)
private val ContinuityChipBorder = Color(0x388B6FCE)
private val ContinuityTagBg = Color(0x1A8B6FCE)
private val ContinuityHairline = Color(0x1F8B6FCE)
private val ContinuityFarDot = Color(0xFF7D86A8)
private val ContinuityRecentDot = Color(0xFFD98A5C)

private data class ContinuityBlock(
    val key: String,
    val stage: String,
    val dotColor: Color,
    val section: CloudContinuitySection,
)

private fun fmtContinuityTime(at: Long): String =
    if (at <= 0L) "—" else SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(at))

@Composable
fun MemoryContinuityScreen(onBack: () -> Unit) {
    var data by remember { mutableStateOf<CloudContinuity?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val selectedAssistantId = scopeState.value
    val scope = CloudMemoryIdentity.scopeFor(selectedAssistantId)
    var reloadKey by remember { mutableIntStateOf(0) }

    AssistantScopeBar(settings = settings, selectedAssistantId = selectedAssistantId, onSelectAssistant = { scopeState.value = it })
    LaunchedEffect(reloadKey, scope) {
        loading = true
        error = null
        try {
            data = MemoryCloudClient.continuity(scope)
            loading = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "网络错误"
            loading = false
        }
    }

    val snapshot = data
    val blocks = remember(snapshot) {
        snapshot?.let { value ->
            listOf(
                ContinuityBlock("far", "久远的记忆", ContinuityFarDot, value.far),
                ContinuityBlock("near", "近期的记忆", ContinuityAccent, value.near),
                ContinuityBlock("recent", "最近的记忆", ContinuityRecentDot, value.recent),
            )
        }.orEmpty()
    }
    val allEmpty = snapshot != null && blocks.all { it.section.text.isBlank() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(ContinuityBgTop, ContinuityBgBottom)))
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ContinuityBack(onClick = onBack)
                Text(
                    text = "连续记忆",
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 4.dp),
                    fontSize = 16.sp,
                    fontFamily = FontFamily.Serif,
                    color = ContinuityHeadInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.width(48.dp))
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "header") {
                    ContinuityHeader(
                        updatedAt = snapshot?.updatedAt ?: 0L,
                        loading = loading && snapshot == null,
                    )
                }
                when {
                    loading -> item(key = "loading") { ContinuityLoading() }

                    error != null -> item(key = "error") {
                        ContinuityError(
                            detail = error,
                            onRetry = { reloadKey += 1 },
                        )
                    }

                    snapshot == null || allEmpty -> item(key = "empty") { ContinuityEmpty() }

                    else -> items(blocks, key = { it.key }) { block ->
                        ContinuityCard(
                            dotColor = block.dotColor,
                            stage = block.stage,
                            section = block.section,
                        )
                    }
                }
                if (!loading && error == null && snapshot != null) {
                    item(key = "notes") { ContinuityNotes() }
                }
            }
        }
    }
}

@Composable
private fun ContinuityBack(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = HugeIcons.ArrowLeft01,
            contentDescription = "返回",
            tint = ContinuityHeadInk,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun ContinuityHeader(
    updatedAt: Long,
    loading: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "从很久以前，到最近这几天。",
            fontFamily = FontFamily.Serif,
            fontSize = 13.sp,
            color = ContinuityHelper,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "最近更新：${if (loading) "读取中…" else fmtContinuityTime(updatedAt)} · 每周自动整理两次",
            fontSize = 11.5.sp,
            lineHeight = 17.sp,
            color = ContinuityHelper,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ContinuityLoading() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 36.dp, bottom = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "正在取回三段记忆…",
            fontSize = 13.sp,
            color = ContinuityHelper,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "久远 · 近期 · 最近",
            fontSize = 11.sp,
            color = ContinuityAccentDeep,
        )
    }
}

@Composable
private fun ContinuityEmpty() {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ContinuityCardBg)
            .border(1.dp, ContinuityCardBorder, shape)
            .padding(horizontal = 20.dp, vertical = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "还没有连续记忆",
            fontFamily = FontFamily.Serif,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = ContinuityHeadInk,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "云端整理出第一版后，这里会出现三段：久远的记忆、近期的记忆、最近的记忆。",
            fontSize = 12.5.sp,
            lineHeight = 20.sp,
            color = ContinuityHelper,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ContinuityError(
    detail: String?,
    onRetry: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ContinuityCardBg)
            .border(1.dp, ContinuityCardBorder, shape)
            .padding(horizontal = 18.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "读取失败",
            fontFamily = FontFamily.Serif,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = ContinuityHeadInk,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "没取到连续记忆，可能是网络不稳或口令过期。",
            fontSize = 12.5.sp,
            lineHeight = 20.sp,
            color = ContinuityHelper,
            textAlign = TextAlign.Center,
        )
        if (!detail.isNullOrBlank()) {
            Text(
                text = "原因：$detail",
                modifier = Modifier.padding(top = 6.dp),
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = ContinuityAccentDeep,
                textAlign = TextAlign.Center,
            )
        }
        Row(
            modifier = Modifier
                .padding(top = 14.dp)
                .height(48.dp)
                .clip(RoundedCornerShape(50))
                .background(ContinuityTagBg)
                .border(1.dp, ContinuityChipBorder, RoundedCornerShape(50))
                .clickable(onClick = onRetry)
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "重试",
                fontSize = 13.sp,
                color = ContinuityAccentDeep,
            )
        }
    }
}

@Composable
private fun ContinuityCard(
    dotColor: Color,
    stage: String,
    section: CloudContinuitySection,
) {
    val title = section.name.ifBlank { stage }
    val chars = if (section.chars > 0) section.chars else section.text.length
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ContinuityCardBg)
            .border(1.dp, ContinuityCardBorder, shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                fontFamily = FontFamily.Serif,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 26.sp,
                color = ContinuityHeadInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "$chars 字",
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(ContinuityTagBg)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
                fontSize = 10.5.sp,
                color = ContinuityAccentInk,
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .height(1.dp)
                .background(ContinuityHairline)
        )
        if (section.text.isNotBlank()) {
            SelectionContainer {
                Text(
                    text = section.text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    fontSize = 15.sp,
                    lineHeight = 27.sp,
                    color = ContinuityInk,
                )
            }
        } else {
            Text(
                text = "这一段还是空的。",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                fontSize = 13.sp,
                lineHeight = 22.sp,
                color = ContinuityHelper,
            )
        }
    }
}

@Composable
private fun ContinuityNotes() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
    ) {
        Text(
            text = "三段按时间由远到近排：先看久远的记忆，再看近期的记忆，最后是最近的记忆。",
            fontSize = 12.sp,
            lineHeight = 19.sp,
            color = ContinuityHelper,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "内容由云端每周自动整理两次；这里只读展示，长按正文可以选中复制。",
            fontSize = 12.sp,
            lineHeight = 19.sp,
            color = ContinuityHelper,
        )
    }
}
