package me.rerere.rikkahub.ui.pages.homestead

import me.rerere.rikkahub.ui.theme.MoonlightTokens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.homestead.KitchenBook
import me.rerere.rikkahub.data.homestead.KitchenHit
import me.rerere.rikkahub.data.homestead.KitchenRecipe
import me.rerere.rikkahub.data.homestead.KitchenStore
import kotlin.uuid.Uuid
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField

// 颜色借鉴 munch-kitchenette 的暖纸 + 墨棕 + 番茄红配色（只借配色思路，数值按可读性微调）。
private val KitchenInk = MoonlightTokens.Ink
private val KitchenMuted = MoonlightTokens.MutedInk
private val KitchenPaper = MoonlightTokens.CardBg
private val KitchenWarm = MoonlightTokens.BgTop
private val KitchenAccent = Color(0xFFB83A28)
private val KitchenTomato = Color(0xFFE0563F)
private val KitchenAccentSoft = Color(0xFFFCECE5)
private val KitchenAccentSoftShadow = Color(0xFFF3C9BF)
private val KitchenLine = MoonlightTokens.SoftBorder
private val KitchenOk = Color(0xFF4A7D45)
private val KitchenShadow = MoonlightTokens.SoftBorder
private val KitchenVeil = MoonlightTokens.GlassFillTop

/**
 * 小厨房：一页里有两个部分——「冰箱 + 今天做什么」和「食谱库」。
 *
 * 页面自己的返回键会先退子页（食谱库 / 一道菜的详情），最后才叫 [onClose] 关掉整页。
 * 页面上所有数据都来自 [KitchenStore]：冰箱清单在 `filesDir/homestead/kitchen.json`，
 * 食谱在 assets 里，全程不需要网络。
 */
@Composable
fun KitchenView(assistantId: Uuid, onClose: () -> Unit) {
    val context = LocalContext.current

    // 冰箱清单：进来读一次，之后每次改都由 KitchenStore 返回新列表
    var pantry by remember { mutableStateOf(KitchenStore.items(context, assistantId)) }

    // 食谱库在 assets 里，约 300 KB，放到 IO 线程读；读不到就是空书，页面走空态
    val book by produceState<KitchenBook>(initialValue = KitchenBook(), key1 = context, key2 = assistantId) {
        value = withContext(Dispatchers.IO) { KitchenStore.book(context, assistantId) }
    }

    var bookOpen by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<KitchenRecipe?>(null) }

    // 先退子页，再关整页：和家园里其他子页的手感一致
    BackHandler {
        when {
            detail != null -> detail = null
            bookOpen -> bookOpen = false
            else -> onClose()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KitchenWarm)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        val openDetail = detail
        when {
            openDetail != null -> RecipeDetailScreen(
                recipe = openDetail,
                pantry = pantry,
                onBack = { detail = null },
            )

            bookOpen -> RecipeBookScreen(
                book = book,
                pantry = pantry,
                onBack = { bookOpen = false },
                onOpen = { detail = it },
            )

            else -> KitchenHome(
                assistantId = assistantId,
                book = book,
                pantry = pantry,
                onPantryChange = { pantry = it },
                onOpenBook = { bookOpen = true },
                onOpen = { detail = it },
                onClose = onClose,
            )
        }
    }
}

@Composable
private fun KitchenHome(
    assistantId: Uuid,
    book: KitchenBook,
    pantry: List<String>,
    onPantryChange: (List<String>) -> Unit,
    onOpenBook: () -> Unit,
    onOpen: (KitchenRecipe) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current

    val hits = remember(book, pantry) { KitchenStore.hits(book, pantry, limit = 8) }
    val todayPick = remember(book, pantry) { KitchenStore.today(book, pantry) }

    // 先生第一次说今天做什么；点「换一道」就在能做的菜里往后轮
    var pickIndex by rememberSaveable { mutableStateOf(-1) }
    val pick: KitchenHit? = when {
        hits.isEmpty() -> null
        pickIndex in hits.indices -> hits[pickIndex]
        else -> todayPick ?: hits.first()
    }

    var addOpen by remember { mutableStateOf(false) }
    var addText by remember { mutableStateOf("") }

    // 添加弹层开着时，先收弹层（返回键手感与旧弹窗一致）
    BackHandler(enabled = addOpen) { addOpen = false }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BackPill(label = "‹ 回去", onClick = onClose)
                Spacer(Modifier.width(10.dp))
                Column {
                    KitchenEyebrow("厨房手账")
                    Text(
                        text = "小厨房",
                        color = KitchenInk,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "冰箱里有什么就写什么，我帮你看看今天能做什么。",
                color = KitchenMuted,
                fontSize = 13.sp,
            )

            Spacer(Modifier.height(14.dp))

            // ---------------- 冰箱 ----------------
            KitchenCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KitchenEyebrow("冰箱")
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "现在有 ${pantry.size} 样",
                        color = KitchenMuted,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.weight(1f))
                    if (pantry.isNotEmpty()) {
                        Text(
                            text = "清空",
                            color = KitchenMuted,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onPantryChange(KitchenStore.clear(context, assistantId)) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))

                if (pantry.isEmpty()) {
                    Text(
                        text = "还空着。想到什么就添什么——鸡蛋、西红柿、一把青菜都行。\n不用记是谁买的，也不记做过几次，只是个备忘录。",
                        color = KitchenMuted,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                    )
                } else {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pantry.forEach { item ->
                            PantryChip(
                                name = item,
                                onRemove = { onPantryChange(KitchenStore.remove(context, assistantId, item)) },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill(
                        text = "＋ 添一样",
                        onClick = {
                            addText = ""
                            addOpen = true
                        },
                    )
                    if (pantry.size >= KitchenStore.MAX_ITEMS) {
                        Spacer(Modifier.width(8.dp))
                        Text("冰箱满了（${KitchenStore.MAX_ITEMS} 样）", color = KitchenMuted, fontSize = 11.sp)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // ---------------- 先生看看冰箱 ----------------
            KitchenCard(
                modifier = Modifier.fillMaxWidth(),
                background = KitchenAccentSoft,
                shadowColor = KitchenAccentSoftShadow,
            ) {
                KitchenEyebrow("厨房建议")
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(KitchenAccent.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("先", color = KitchenAccent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "先生看看冰箱",
                        color = KitchenInk,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Crossfade(
                    targetState = pick,
                    animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
                    label = "todayPick",
                ) { shownPick ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = KitchenStore.advice(pantry, shownPick),
                            color = KitchenInk,
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        if (shownPick != null) {
                            Spacer(Modifier.height(10.dp))
                            HitRow(hit = shownPick, onClick = { onOpen(shownPick.recipe) })
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (hits.size > 1) {
                                    Text(
                                        text = "换一道",
                                        color = KitchenAccent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                val at = hits.indexOf(pick).coerceAtLeast(0)
                                                pickIndex = (at + 1) % hits.size
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = "点开看做法 ›",
                                    color = KitchenMuted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            // ---------------- 今天做什么 ----------------
            KitchenEyebrow("今日菜单")
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "今天做什么",
                    color = KitchenInk,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "翻食谱 ›",
                    color = KitchenAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onOpenBook)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))

            when {
                book.recipes.isEmpty() -> {
                    EmptyHint("食谱库还没装好，先看看冰箱也行。")
                }

                pantry.isEmpty() -> {
                    EmptyHint("冰箱还是空的。先添几样东西，我就知道能做什么了。")
                }

                hits.isEmpty() -> {
                    EmptyHint("这些食材还凑不出一整道菜。可以去食谱里翻翻，看看还差什么。")
                }

                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        hits.take(6).forEach { hit ->
                            HitRow(hit = hit, onClick = { onOpen(hit.recipe) })
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            Text(
                text = "共 ${book.recipes.size} 道食谱 · 来自 HowToCook（公共领域）· 找菜不用联网",
                color = KitchenMuted,
                fontSize = 11.sp,
            )
            Spacer(Modifier.height(10.dp))
        }

        // 淡纸色纱幕 + 从屏幕上方落下的纸片弹层：输入框留在上半屏，键盘不会挡住
        AnimatedVisibility(
            visible = addOpen,
            enter = fadeIn(animationSpec = tween(durationMillis = 180)),
            exit = fadeOut(animationSpec = tween(durationMillis = 140)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(KitchenVeil)
                    .clickable(onClick = { addOpen = false }),
            )
        }
        AnimatedVisibility(
            visible = addOpen,
            enter = slideInVertically(
                animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
                initialOffsetY = { -it },
            ) + fadeIn(animationSpec = tween(durationMillis = 220)),
            exit = slideOutVertically(
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                targetOffsetY = { -it },
            ) + fadeOut(animationSpec = tween(durationMillis = 160)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            AddToFridgeSheet(
                text = addText,
                onTextChange = { addText = it },
                onDismiss = { addOpen = false },
                onConfirm = {
                    onPantryChange(KitchenStore.add(context, assistantId, addText))
                    addText = ""
                    addOpen = false
                },
            )
        }
    }
}

@Composable
private fun RecipeBookScreen(
    book: KitchenBook,
    pantry: List<String>,
    onBack: () -> Unit,
    onOpen: (KitchenRecipe) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var tag by rememberSaveable { mutableStateOf("") }

    // 标签按出现次数从多到少排，只给前 12 个，免得一排全是生僻标签
    val tags = remember(book) {
        book.recipes.flatMap { it.tags }
            .groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }
            .map { it.key }
            .take(12)
    }
    val filtered = remember(book, query, tag) {
        val q = query.trim()
        book.recipes.filter { r ->
            (tag.isEmpty() || tag in r.tags) &&
                (q.isEmpty() || r.name.contains(q) || r.ingredients.any { it.contains(q) })
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackPill(label = "‹ 小厨房", onClick = onBack)
            Spacer(Modifier.width(10.dp))
            Text("食谱库", color = KitchenInk, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.weight(1f))
            Text("${filtered.size} 道", color = KitchenMuted, fontSize = 12.sp)
        }

        Spacer(Modifier.height(10.dp))
        MoonlightOutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text("搜菜名，或者搜食材（比如：鸡蛋）") },
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        if (tags.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TagChip(label = "全部", selected = tag.isEmpty()) { tag = "" }
                tags.forEach { t ->
                    TagChip(label = t, selected = tag == t) { tag = if (tag == t) "" else t }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        if (book.recipes.isEmpty()) {
            EmptyHint("食谱还没装好，等会儿再翻。")
        } else if (filtered.isEmpty()) {
            EmptyHint("没找到相关的菜谱。换个说法试试，或者清掉标签看全部。")
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.id }) { r ->
                    val hit = remember(r, pantry) { KitchenStore.hitOf(r, pantry) }
                    KitchenCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpen(r) },
                        padding = 12.dp,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = r.name,
                                color = KitchenInk,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            r.minutes?.let {
                                Spacer(Modifier.width(6.dp))
                                Text("$it 分钟", color = KitchenMuted, fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = ingredientsPreview(r),
                            color = KitchenMuted,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (pantry.isNotEmpty() && hit.total > 0) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (hit.complete) "食材齐了，能做" else "有 ${hit.matched}/${hit.total} 样，还差 ${hit.missing.joinToString("、")}",
                                color = if (hit.complete) KitchenOk else KitchenMuted,
                                fontSize = 11.sp,
                            )
                            Spacer(Modifier.height(6.dp))
                            KitchenProgress(
                                matched = hit.matched,
                                total = hit.total,
                                color = if (hit.complete) KitchenOk else KitchenTomato,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecipeDetailScreen(
    recipe: KitchenRecipe,
    pantry: List<String>,
    onBack: () -> Unit,
) {
    val hit = remember(recipe, pantry) { KitchenStore.hitOf(recipe, pantry) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackPill(label = "‹ 回去", onClick = onBack)
            Spacer(Modifier.weight(1f))
            recipe.minutes?.let {
                Text("大概 $it 分钟", color = KitchenMuted, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(10.dp))
        KitchenEyebrow("一道菜")
        Spacer(Modifier.height(4.dp))
        Text(
            text = recipe.name,
            color = KitchenInk,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 32.sp,
            letterSpacing = 1.sp,
        )

        if (recipe.tags.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                recipe.tags.forEach { t ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(KitchenAccentSoft)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(t, color = KitchenAccent, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // ---------------- 食材 ----------------
        KitchenCard(padding = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("要准备的", color = KitchenInk, fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(Modifier.weight(1f))
                if (pantry.isNotEmpty() && hit.total > 0) {
                    Text(
                        text = if (hit.complete) "食材齐了" else "还差 ${hit.missing.joinToString("、")}",
                        color = if (hit.complete) KitchenOk else KitchenMuted,
                        fontSize = 12.sp,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            DashedDivider(color = KitchenShadow)
            Spacer(Modifier.height(4.dp))
            recipe.ingredients.forEachIndexed { index, ing ->
                val have = pantry.isNotEmpty() && pantry.any { KitchenStore.covers(it, ing) }
                Row(
                    modifier = Modifier.padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = when {
                            pantry.isEmpty() -> "·"
                            have -> "✓"
                            else -> "○"
                        },
                        color = if (have) KitchenOk else KitchenMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.width(18.dp),
                    )
                    Text(
                        text = ing,
                        color = if (pantry.isNotEmpty() && !have) KitchenMuted else KitchenInk,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                }
                if (index != recipe.ingredients.lastIndex) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(KitchenLine),
                    )
                }
            }
            if (pantry.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "✓ 表示冰箱里有，○ 表示还没有；调味料也算在里面，但不算「差一样」。",
                    color = KitchenMuted,
                    fontSize = 11.sp,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---------------- 做法 ----------------
        KitchenCard(padding = 14.dp) {
            Text("怎么做", color = KitchenInk, fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.height(8.dp))
            DashedDivider(color = KitchenShadow)
            Spacer(Modifier.height(4.dp))
            if (recipe.steps.isEmpty()) {
                Text("这道菜没写步骤，可以去搜一下。", color = KitchenMuted, fontSize = 13.sp)
            } else {
                recipe.steps.forEachIndexed { index, step ->
                    Row(modifier = Modifier.padding(vertical = 5.dp)) {
                        Text(
                            text = "${index + 1}.",
                            color = KitchenTomato,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.width(22.dp),
                        )
                        Text(
                            text = step,
                            color = KitchenInk,
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "这道菜来自 HowToCook（公共领域）。配料和火候按自己口味来，不用太较真。",
            color = KitchenMuted,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(12.dp))
    }
}

// ---------------- 小零件 ----------------

/** 纸片卡：偏移实色阴影 + 墨色细边 + 纸底（参照 munch-kitchenette 的 Paper 卡片写法重写）。 */
@Composable
private fun KitchenCard(
    modifier: Modifier = Modifier,
    padding: Dp = 14.dp,
    background: Color = KitchenPaper,
    shadowColor: Color = KitchenShadow,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier.padding(end = 3.dp, bottom = 3.dp),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .offset(x = 3.dp, y = 3.dp)
                .clip(shape)
                .background(shadowColor),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(background)
                .border(1.dp, KitchenInk.copy(alpha = 0.65f), shape)
                .padding(padding),
        ) {
            Column { content() }
        }
    }
}

@Composable
private fun BackPill(label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(modifier = Modifier.padding(end = 2.dp, bottom = 2.dp)) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .offset(x = 2.dp, y = 2.dp)
                .clip(shape)
                .background(KitchenShadow),
        )
        Box(
            modifier = Modifier
                .clip(shape)
                .background(KitchenPaper)
                .border(1.dp, KitchenInk.copy(alpha = 0.6f), shape)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(label, color = KitchenInk, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun Pill(text: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Box(modifier = Modifier.padding(end = 2.dp, bottom = 2.dp)) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .offset(x = 2.dp, y = 2.dp)
                .clip(shape)
                .background(KitchenAccentSoftShadow),
        )
        Box(
            modifier = Modifier
                .clip(shape)
                .background(KitchenPaper)
                .border(1.5.dp, KitchenAccent, shape)
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(text, color = KitchenAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
        }
    }
}

@Composable
private fun TagChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) KitchenAccent else KitchenPaper)
            .border(1.dp, if (selected) KitchenAccent else KitchenLine, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else KitchenInk,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun PantryChip(name: String, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(KitchenWarm)
            .border(1.dp, KitchenLine, RoundedCornerShape(16.dp))
            .padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, color = KitchenInk, fontSize = 13.sp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = "×",
            color = KitchenMuted,
            fontSize = 15.sp,
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onRemove)
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

/** 票据式一条匹配结果：左侧首字色块 + 虚线分隔 + 菜名/差什么 + 凑齐进度条（借鉴 munch 的 ticket 卡布局重写）。 */
@Composable
private fun HitRow(hit: KitchenHit, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val progressColor = if (hit.complete) KitchenOk else KitchenTomato
    val stripTextColor = if (hit.complete) KitchenOk else KitchenAccent
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 3.dp, bottom = 3.dp),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .offset(x = 3.dp, y = 3.dp)
                .clip(shape)
                .background(KitchenShadow),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clip(shape)
                .background(KitchenPaper)
                .border(1.dp, KitchenInk.copy(alpha = 0.65f), shape)
                .clickable(onClick = onClick),
        ) {
            Box(
                modifier = Modifier
                    .width(46.dp)
                    .fillMaxHeight()
                    .background(KitchenAccentSoft)
                    .drawBehind {
                        val dash = 3.dp.toPx()
                        val gap = 3.dp.toPx()
                        var y = 0f
                        while (y < size.height) {
                            drawLine(
                                color = KitchenInk.copy(alpha = 0.18f),
                                start = Offset(size.width, y),
                                end = Offset(size.width, minOf(y + dash, size.height)),
                                strokeWidth = 1.dp.toPx(),
                            )
                            y += dash + gap
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = hit.recipe.name.take(1).ifBlank { "菜" },
                    color = stripTextColor,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = hit.recipe.name,
                        color = KitchenInk,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    hit.recipe.minutes?.let {
                        Spacer(Modifier.width(8.dp))
                        Text("$it 分钟", color = KitchenMuted, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                KitchenProgress(matched = hit.matched, total = hit.total, color = progressColor)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (hit.complete) {
                            "食材齐了"
                        } else {
                            "还差 ${hit.missing.joinToString("、")}"
                        },
                        color = if (hit.complete) KitchenOk else KitchenMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("${hit.matched}/${hit.total} 样", color = KitchenMuted, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun EmptyHint(text: String) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 2.dp, bottom = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .offset(x = 2.dp, y = 2.dp)
                .clip(shape)
                .background(KitchenShadow.copy(alpha = 0.6f)),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(KitchenPaper)
                .border(1.dp, KitchenLine, shape)
                .padding(horizontal = 14.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = KitchenMuted,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
        }
    }
}

/** 添加弹层的纸片：虚线页脚 + 下划线输入框，整体从上方落下（参照 munch 的 SheetFrame 交互重写）。 */
@Composable
private fun AddToFridgeSheet(
    text: String,
    onTextChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .offset(x = 4.dp, y = 4.dp)
                .clip(shape)
                .background(KitchenShadow),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(KitchenPaper)
                .border(1.dp, KitchenInk.copy(alpha = 0.8f), shape)
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "添一样进冰箱",
                    color = KitchenInk,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "先不了",
                    color = KitchenMuted,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "写常用的叫法就行，不用很准。",
                color = KitchenMuted,
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(12.dp))
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = KitchenInk,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(KitchenAccent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onConfirm() }),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    ) {
                        if (text.isEmpty()) {
                            Text(
                                text = "比如：鸡蛋、西红柿、一条鱼",
                                color = KitchenMuted.copy(alpha = 0.55f),
                                fontSize = 16.sp,
                            )
                        }
                        innerTextField()
                    }
                },
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(KitchenInk.copy(alpha = 0.35f)),
            )
            Spacer(Modifier.height(16.dp))
            DashedDivider(color = KitchenShadow)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "最多 ${KitchenStore.MAX_ITEMS} 样 · 只是个备忘录",
                    color = KitchenMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
                PaperButton(text = "放进冰箱", onClick = onConfirm)
            }
        }
    }
}

/** 纸片主按钮：透明纸底 + 番茄红边线 + 浅红偏移阴影（参照 munch 的 SheetBtn 重写）。 */
@Composable
private fun PaperButton(text: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(modifier = Modifier.padding(end = 2.dp, bottom = 2.dp)) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .offset(x = 2.dp, y = 2.dp)
                .clip(shape)
                .background(KitchenAccentSoftShadow),
        )
        Box(
            modifier = Modifier
                .clip(shape)
                .background(KitchenPaper)
                .border(1.5.dp, KitchenAccent, shape)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 9.dp),
        ) {
            Text(text, color = KitchenAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        }
    }
}

@Composable
private fun KitchenEyebrow(text: String, color: Color = KitchenMuted) {
    Text(
        text = text,
        color = color,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 2.5.sp,
    )
}

@Composable
private fun KitchenProgress(matched: Int, total: Int, color: Color, modifier: Modifier = Modifier) {
    val fraction = if (total > 0) (matched.toFloat() / total).coerceIn(0f, 1f) else 0f
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.dp)
            .clip(RoundedCornerShape(1.dp))
            .background(KitchenLine),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .height(2.dp)
                .background(color),
        )
    }
}

@Composable
private fun DashedDivider(color: Color, modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp),
    ) {
        val dash = 4.dp.toPx()
        val gap = 4.dp.toPx()
        var x = 0f
        while (x < size.width) {
            drawLine(
                color = color,
                start = Offset(x, 0f),
                end = Offset(minOf(x + dash, size.width), 0f),
                strokeWidth = size.height,
            )
            x += dash + gap
        }
    }
}

private fun ingredientsPreview(recipe: KitchenRecipe): String =
    recipe.ingredients.take(4).joinToString(" · ") +
        if (recipe.ingredients.size > 4) " 等 ${recipe.ingredients.size} 样" else ""
