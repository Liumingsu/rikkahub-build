package me.rerere.rikkahub.ui.pages.chat

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.ocg.OcgAccount
import me.rerere.rikkahub.data.ocg.OcgUsage
import me.rerere.rikkahub.data.ocg.OcgUsageClient
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

/**
 * 对话页的 OCG 余量悬浮球。
 *
 * 只在开启开关且有可用 OCG 账户时出现；小球可拖动，位置按屏幕比例记住，
 * 点一下在球旁边展开小浮窗，分别显示每个账户的 5 小时 / 本周 / 本月已用或剩余比例。
 */
@Composable
fun OcgFloatingBall(
    setting: Settings,
    modifier: Modifier = Modifier,
) {
    val accounts = remember(setting.ocgAccounts) {
        setting.ocgAccounts.filter { it.enabled && it.apiKey.isNotBlank() }
    }
    if (!setting.ocgFloatingBallEnabled || accounts.isEmpty()) return

    val context = LocalContext.current
    val httpClient: OkHttpClient = koinInject()
    val client = remember(httpClient) { OcgUsageClient(httpClient) }
    val prefs = remember(context) {
        context.getSharedPreferences("ocg_floating_ball", Context.MODE_PRIVATE)
    }

    var expanded by remember { mutableStateOf(false) }
    var usageByAccount by remember { mutableStateOf<Map<Uuid, OcgUsage>>(emptyMap()) }
    var errorByAccount by remember { mutableStateOf<Map<Uuid, String>>(emptyMap()) }
    var refreshing by remember { mutableStateOf(false) }
    var lastUpdated by remember { mutableStateOf<Long?>(null) }
    var refreshTick by remember { mutableStateOf(0) }
    val accountKey = remember(accounts) {
        accounts.joinToString("|") { "${it.id}:${it.apiKey}" }
    }

    LaunchedEffect(expanded, refreshTick, accountKey) {
        if (!expanded) return@LaunchedEffect
        refreshing = true
        try {
            val results = coroutineScope {
                accounts.map { account ->
                    async { account.id to client.fetchUsage(account.apiKey) }
                }.awaitAll()
            }
            val usages = mutableMapOf<Uuid, OcgUsage>()
            val errors = mutableMapOf<Uuid, String>()
            results.forEach { (id, result) ->
                result.onSuccess { usages[id] = it }
                    .onFailure { errors[id] = it.message ?: "查询失败" }
            }
            usageByAccount = usages
            errorByAccount = errors
        } finally {
            lastUpdated = System.currentTimeMillis()
            refreshing = false
        }
    }

    val dark = LocalDarkMode.current
    val textColor = if (dark) Color(0xFFE8E8E8) else Color(0xFF1B1F2A)
    val subTextColor = if (dark) Color(0xB3FFFFFF) else Color(0xFF1B1F2A).copy(alpha = 0.62f)
    val panelColor = if (dark) Color(0xEE090E1E) else Color(0xCCD3E2FF)
    val borderColor = if (dark) Color(0x66F3D697) else Color(0x559EADCC)
    val ballColor = if (dark) Color(0xE6090E1E) else Color(0xD9D3E2FF)
    val errorColor = if (dark) Color(0xFFE07A72) else Color(0xFFB42318)
    val warnColor = Color(0xFFDBA857)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val ballSizeDp = 42.dp
        val ballPx = with(density) { ballSizeDp.toPx() }
        val marginPx = with(density) { 10.dp.toPx() }
        val gapPx = with(density) { 10.dp.toPx() }
        val cardWidth = 236.dp
        val cardWidthPx = with(density) { cardWidth.toPx() }
        val maxX = (widthPx - ballPx - marginPx).coerceAtLeast(0f)
        val maxY = (heightPx - ballPx - marginPx).coerceAtLeast(0f)
        var position by remember { mutableStateOf<Offset?>(null) }
        var cardHeightPx by remember { mutableStateOf(0) }

        LaunchedEffect(widthPx, heightPx) {
            if (widthPx <= 0f || heightPx <= 0f) return@LaunchedEffect
            val current = position
            position = if (current == null) {
                val savedX = prefs.getFloat("x_frac", Float.NaN)
                val savedY = prefs.getFloat("y_frac", Float.NaN)
                if (!savedX.isNaN() && !savedY.isNaN()) {
                    Offset(
                        (savedX * maxX).coerceIn(0f, maxX),
                        (savedY * maxY).coerceIn(0f, maxY),
                    )
                } else {
                    Offset(maxX, (heightPx * 0.32f).coerceIn(0f, maxY))
                }
            } else {
                Offset(current.x.coerceIn(0f, maxX), current.y.coerceIn(0f, maxY))
            }
        }

        val point = position
        if (point != null) {
            val cardX = if (point.x + ballPx + gapPx + cardWidthPx <= widthPx) {
                (point.x + ballPx + gapPx).coerceAtMost((widthPx - cardWidthPx).coerceAtLeast(0f))
            } else {
                (point.x - gapPx - cardWidthPx).coerceIn(0f, (widthPx - cardWidthPx).coerceAtLeast(0f))
            }
            val cardY = if (cardHeightPx > 0) {
                (point.y + ballPx / 2f - cardHeightPx / 2f)
                    .coerceIn(0f, (heightPx - cardHeightPx).coerceAtLeast(0f))
            } else {
                point.y.coerceIn(0f, maxY)
            }

            if (expanded) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { expanded = false }
                        },
                )
                Surface(
                    modifier = Modifier
                        .offset { IntOffset(cardX.roundToInt(), cardY.roundToInt()) }
                        .width(cardWidth)
                        .onSizeChanged { cardHeightPx = it.height }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                    shape = RoundedCornerShape(22.dp),
                    color = panelColor,
                    border = BorderStroke(1.dp, borderColor),
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp,
                ) {
                    OcgFloatingCard(
                        accounts = accounts,
                        usageByAccount = usageByAccount,
                        errorByAccount = errorByAccount,
                        refreshing = refreshing,
                        lastUpdated = lastUpdated,
                        percentMode = setting.ocgPercentMode,
                        textColor = textColor,
                        subTextColor = subTextColor,
                        errorColor = errorColor,
                        warnColor = warnColor,
                        onRefresh = { refreshTick++ },
                    )
                }
            }

            Box(
                modifier = Modifier
                    .offset { IntOffset(point.x.roundToInt(), point.y.roundToInt()) }
                    .size(ballSizeDp)
                    .background(ballColor, CircleShape)
                    .border(1.dp, borderColor, CircleShape)
                    .pointerInput(maxX, maxY) {
                        detectDragGestures(
                            onDragEnd = {
                                val current = position
                                if (current != null) {
                                    prefs.edit()
                                        .putFloat("x_frac", if (maxX > 0f) current.x / maxX else 0f)
                                        .putFloat("y_frac", if (maxY > 0f) current.y / maxY else 0f)
                                        .apply()
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val current = position
                                if (current != null) {
                                    position = Offset(
                                        (current.x + dragAmount.x).coerceIn(0f, maxX),
                                        (current.y + dragAmount.y).coerceIn(0f, maxY),
                                    )
                                }
                            },
                        )
                    }
                    .clickable { expanded = !expanded },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "OCG",
                    color = textColor,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.2.sp,
                )
            }
        }
    }
}

@Composable
private fun OcgFloatingCard(
    accounts: List<OcgAccount>,
    usageByAccount: Map<Uuid, OcgUsage>,
    errorByAccount: Map<Uuid, String>,
    refreshing: Boolean,
    lastUpdated: Long?,
    percentMode: String,
    textColor: Color,
    subTextColor: Color,
    errorColor: Color,
    warnColor: Color,
    onRefresh: () -> Unit,
) {
    Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("OCG 余量", color = textColor, style = MaterialTheme.typography.titleSmall)
                if (lastUpdated != null) {
                    Text(
                        "上次刷新 ${formatOcgTime(lastUpdated)}",
                        color = subTextColor,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            IconButton(onClick = onRefresh, modifier = Modifier.size(34.dp)) {
                Icon(
                    HugeIcons.Refresh01,
                    contentDescription = "刷新余额",
                    tint = textColor,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        accounts.forEachIndexed { index, account ->
            val usage = usageByAccount[account.id]
            val error = errorByAccount[account.id]
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    account.label.ifBlank { "OCG 账户 ${index + 1}" },
                    color = textColor,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                when {
                    usage != null -> Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        OcgMiniMetric(
                            label = "5 小时",
                            usedPercent = usage.rolling.percent,
                            percentMode = percentMode,
                            textColor = textColor,
                            subTextColor = subTextColor,
                            errorColor = errorColor,
                            warnColor = warnColor,
                            modifier = Modifier.weight(1f),
                        )
                        OcgMiniMetric(
                            label = "本周",
                            usedPercent = usage.weekly.percent,
                            percentMode = percentMode,
                            textColor = textColor,
                            subTextColor = subTextColor,
                            errorColor = errorColor,
                            warnColor = warnColor,
                            modifier = Modifier.weight(1f),
                        )
                        OcgMiniMetric(
                            label = "本月",
                            usedPercent = usage.monthly.percent,
                            percentMode = percentMode,
                            textColor = textColor,
                            subTextColor = subTextColor,
                            errorColor = errorColor,
                            warnColor = warnColor,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    error != null -> Text(
                        "查询失败：$error",
                        color = errorColor,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    else -> Text(
                        if (refreshing) "正在查询…" else "暂无数据",
                        color = subTextColor,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun OcgMiniMetric(
    label: String,
    usedPercent: Double,
    percentMode: String,
    textColor: Color,
    subTextColor: Color,
    errorColor: Color,
    warnColor: Color,
    modifier: Modifier = Modifier,
) {
    val value = (if (percentMode == "left") 100.0 - usedPercent else usedPercent)
        .coerceIn(0.0, 100.0)
    val valueColor = when {
        usedPercent >= 90.0 -> errorColor
        usedPercent >= 70.0 -> warnColor
        else -> textColor
    }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, color = subTextColor, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        Text(
            String.format(Locale.US, "%.0f%%", value),
            color = valueColor,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private fun formatOcgTime(millis: Long): String {
    val local = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
    return String.format(Locale.US, "%02d:%02d", local.hour, local.minute)
}
