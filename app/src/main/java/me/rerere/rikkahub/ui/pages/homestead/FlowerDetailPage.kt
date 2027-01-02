package me.rerere.rikkahub.ui.pages.homestead

import me.rerere.rikkahub.ui.theme.MoonlightTokens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.data.homestead.CollectionStage
import me.rerere.rikkahub.data.homestead.CollectionStore
import me.rerere.rikkahub.data.homestead.Garden
import me.rerere.rikkahub.data.homestead.Species
import kotlin.math.roundToInt
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId

private val Ink = MoonlightTokens.Ink
private val Quiet = MoonlightTokens.MutedInk
private val Paper = MoonlightTokens.BgTop
private val Leaf = Color(0xFF5F7F4E)

/**
 * 图鉴 · 一朵花的整页详情。
 *
 * 从花谱里点进来：上面是花本身，下面才是一句一句的说明。
 * 页面自己不存状态，开没开过、种子袋里有没有都由调用方传进来。
 */
@Composable
fun FlowerDetailPage(
    sp: Species,
    unlocked: Boolean,
    seedCount: Int,
    onBack: () -> Unit,
    onSow: () -> Unit,
) {
    val accent = petalColorOf(sp)
    // 花谱没给颜色时不画圆点：灰点旁边写「说不清」会像出了故障
    val petalDot = if (sp.petalColor.isNotBlank()) accent else null
    val context = LocalContext.current
    val scopeId = LocalAssistantScopeId.current
    val stage = remember(sp.id, unlocked) {
        CollectionStore.stageOf(context, scopeId, sp.id, unlocked)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFFDFAF2)),
    ) {
        // 顶栏：只有返回和名字，右边空着
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 8.dp, end = 20.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = HugeIcons.ArrowLeft01,
                    contentDescription = "返回",
                    tint = Ink,
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = sp.name,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
                maxLines = 1,
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            HeroCard(sp = sp, unlocked = unlocked)

            // 一行小字：长在哪 · 收没收进来
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = sp.habitat.ifBlank { "别处" },
                    style = MaterialTheme.typography.labelMedium,
                    color = Ink.copy(alpha = 0.72f),
                )
                Text(
                    text = "·",
                    style = MaterialTheme.typography.labelMedium,
                    color = Quiet,
                )
                Text(
                    text = if (unlocked) "已收录" else "还没种过",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (unlocked) Leaf else Quiet,
                )
            }

            // 藏品：这条花在五态里走到哪一阶、上一阶怎么来的、下一阶怎么走
            CollectionStatus(stage = stage, isTarget = sp.bred && !sp.bridge)

            // 三个等宽的小卡：花色 / 花期 / 性情
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FactCard(
                    label = "花色",
                    value = colorNameOf(sp.petalColor),
                    dot = petalDot,
                    modifier = Modifier.weight(1f),
                )
                FactCard(
                    label = "花期",
                    value = bloomLabelOf(sp.bloomHours),
                    modifier = Modifier.weight(1f),
                )
                FactCard(
                    label = "出身",
                    value = if (sp.bred) "配出来的" else if (sp.bridge) "过桥花" else "野外原生",
                    modifier = Modifier.weight(1f),
                )
            }

            // 花语：左边一根竖条，颜色跟着花瓣走
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFFFFFFFF).copy(alpha = 0.92f))
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(38.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(accent),
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    text = "「${sp.word.ifBlank { "还没留下一句话" }}」",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink,
                    lineHeight = 22.sp,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle("图鉴介绍")
                Text(
                    text = sp.intro.ifBlank { "还没给它写介绍。" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.copy(alpha = 0.86f),
                    lineHeight = 23.sp,
                )
                if (sp.form.isNotBlank()) {
                    Text(
                        text = sp.form,
                        style = MaterialTheme.typography.labelSmall,
                        color = Quiet,
                        lineHeight = 18.sp,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle("养护要点")
                Text(
                    text = careTextOf(sp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.copy(alpha = 0.86f),
                    lineHeight = 23.sp,
                )
            }

            Spacer(Modifier.height(2.dp))
        }

        // 底部：一整个宽按钮
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 14.dp),
        ) {
            val canSow = unlocked && seedCount > 0
            val label = when {
                !unlocked -> "还不能种"
                seedCount <= 0 -> "种子袋里没有它"
                else -> "去花圃种一株"
            }
            Button(
                onClick = onSow,
                enabled = canSow,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Leaf,
                    contentColor = Color.White,
                    disabledContainerColor = Color(0xFFE4DED2),
                    disabledContentColor = Quiet,
                ),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * 藏品卡：一条五格进度条 + 当前这一阶的来历 + 下一步怎么走。
 *
 * 只读图鉴，不提供按钮：阶位由种花、浇水、摘花、收籽这些日常动作自己推进。
 */
@Composable
private fun CollectionStatus(stage: CollectionStage, isTarget: Boolean) {
    val accent = stage.accent()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFFFFFFFF).copy(alpha = 0.92f))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "藏品",
                style = MaterialTheme.typography.labelSmall,
                color = Quiet,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stage.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = accent,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            CollectionStage.ALL.forEach { step ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (step.level <= stage.level) accent else Color(0xFFE9E3D8)),
                )
            }
        }
        Text(
            text = stage.hint,
            style = MaterialTheme.typography.labelSmall,
            color = Quiet,
            lineHeight = 17.sp,
        )
        if (stage != CollectionStage.LEGEND) {
            Text(
                text = nextStepOf(stage, isTarget),
                style = MaterialTheme.typography.labelSmall,
                color = accent.copy(alpha = 0.9f),
                lineHeight = 17.sp,
            )
        }
    }
}

/** 下一阶怎么走；非目标花到「珍视」就是顶了，不画走不到的饼。 */
private fun nextStepOf(stage: CollectionStage, isTarget: Boolean): String = when (stage) {
    CollectionStage.UNMET -> "先得到它的种子，种下后第一次开花就是「初见」。"
    CollectionStage.FIRST_SIGHT -> "再种一次，或者给它浇浇水，会走到「熟悉」。"
    CollectionStage.FAMILIAR -> "亲手摘一朵，或者收一次籽，会走到「珍视」。"
    CollectionStage.CHERISHED ->
        if (isTarget) "收下它的种子，会走到「传奇」。" else "它已经是你珍视的花了。"
    CollectionStage.LEGEND -> ""
}

/** 大图：开过的画整株，没开过的只给灰剪影，并且明说为什么看不清。 */
@Composable
private fun HeroCard(sp: Species, unlocked: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(300.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Paper),
        contentAlignment = Alignment.Center,
    ) {
        if (unlocked) {
            FlowerVisual(
                species = sp,
                stage = Garden.Stage.Blooming(0f, sp),
                size = 220.dp,
            )
        } else {
            FlowerIcon(species = sp, unlocked = false, size = 220.dp)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.82f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "种出来过一次才会显影",
                    style = MaterialTheme.typography.labelSmall,
                    color = Quiet,
                )
            }
        }
    }
}

/** 一个小标签卡。dot 不为空时在标签前点一颗颜色。 */
@Composable
private fun FactCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    dot: Color? = null,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFF5EFE3))
            .padding(horizontal = 8.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (dot != null) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(RoundedCornerShape(50))
                        .background(dot),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = Quiet,
            )
        }
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = Ink,
            maxLines = 2,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = Ink,
    )
}

/** 花瓣色：花谱里给了 #RRGGBB 就用，没给就用一根温吞的灰当竖条和圆点。 */
private fun petalColorOf(sp: Species): Color {
    val raw = sp.petalColor.trim().removePrefix("#")
    if (raw.length != 6) return Color(0xFFCFC8BC)
    val rgb = raw.toLongOrNull(16) ?: return Color(0xFFCFC8BC)
    return Color(rgb or 0xFF000000L)
}

/** 花期：只按小时数说人话，不猜品种。 */
private fun bloomLabelOf(hours: Float): String = when {
    hours < 12f -> "半天就开"
    hours < 36f -> "一天"
    else -> "约 ${(hours / 24f).roundToInt()} 天"
}

/**
 * 养护要点：全部从字段拼，拼不出来的地方宁可说少一句。
 *
 * bloomHours 是种下到开花的小时数，seedHours 是开过之后到结籽的小时数，
 * 两个不能混着说，所以这里分开写。
 */
private fun careTextOf(sp: Species): String {
    val bloom = sp.bloomHours.toInt()
    val seed = sp.seedHours.toInt()
    return buildString {
        append("种下之后大约 ")
        append(bloom)
        append(" 小时开花；开过之后再等约 ")
        append(seed)
        append(" 小时结籽。")
        if (sp.bred) {
            val names = sp.parents.mapNotNull { Garden.species(it)?.name }
            // 配种表里可能有商店买的引子（不在花谱里），凑不齐就只说个大概，别报一半配方
            if (names.isNotEmpty() && names.size == sp.parents.size) {
                append("这种是配出来的，得先用 ")
                append(names.joinToString(" 和 "))
                append(" 配一次。")
            } else {
                append("这种是配出来的，得凑齐配种表里的材料配一次。")
            }
        }
        if (sp.bridge) {
            append("它只是隔一代用的中间花。")
        }
    }
}

/**
 * 把 #RRGGBB 说成中文色名。取不到就写「说不清」。
 *
 * 只做很粗的分档：先看饱和度决定是不是白灰，再看色相落在哪一段。
 * 不追求准确命名，够一眼分辨就行。
 */
private fun colorNameOf(hex: String): String {
    val raw = hex.trim().removePrefix("#")
    if (raw.length != 6) return "说不清"
    val rgb = raw.toLongOrNull(16) ?: return "说不清"
    val r = ((rgb shr 16) and 0xFF).toInt()
    val g = ((rgb shr 8) and 0xFF).toInt()
    val b = (rgb and 0xFF).toInt()
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val light = (max + min) / 510f
    val span = (max - min).toFloat()
    val sat = when {
        max == min -> 0f
        light > 0.5f -> span / (510f - max - min)
        else -> span / (max + min).toFloat()
    }
    if (sat < 0.12f) {
        return when {
            light < 0.2f -> "近墨"
            light < 0.45f -> "灰"
            light > 0.9f -> "白"
            else -> "灰白"
        }
    }
    // 色相：0 红、60 黄、120 绿、180 青、240 蓝、300 紫
    val hue = when (max) {
        r -> 60f * ((g - b).toFloat() / span)
        g -> 60f * (2f + (b - r).toFloat() / span)
        else -> 60f * (4f + (r - g).toFloat() / span)
    }.let { if (it < 0f) it + 360f else it }
    return when {
        hue < 12f || hue >= 350f -> if (light > 0.82f) "淡粉" else "红"
        hue < 40f -> if (light < 0.4f) "赭" else "橙"
        hue < 68f -> if (light > 0.85f) "米黄" else "黄"
        hue < 150f -> if (light > 0.85f) "浅绿" else "绿"
        hue < 195f -> "青"
        hue < 250f -> "蓝"
        hue < 290f -> "紫"
        hue < 320f -> "紫红"
        else -> "粉"
    }
}
