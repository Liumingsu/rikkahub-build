package me.rerere.rikkahub.ui.pages.story

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderManager
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import me.rerere.rikkahub.data.story.STORY_TARGET_ALL
import me.rerere.rikkahub.data.story.StoryBook
import me.rerere.rikkahub.data.story.StoryCloud
import me.rerere.rikkahub.data.story.StoryPhase
import me.rerere.rikkahub.data.story.StorySeat
import me.rerere.rikkahub.data.story.StorySeatKind
import me.rerere.rikkahub.data.story.StorySeatModel
import me.rerere.rikkahub.data.story.defaultStorySeats
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightCircularProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightLinearProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

@Serializable
private data class StoryBookSummary(
    val bookId: String = "",
    val title: String = "",
    val type: String = "manual",
    val players: Int = 0,
    val roles: List<String> = emptyList(),
    val roleIds: List<String> = emptyList(),
    val acts: Int = 0,
    val zipSize: Long = 0L,
    val updatedAt: String = "",
)

@Serializable
private data class StoryIndex(val books: List<StoryBookSummary> = emptyList())

private val storyIndexJson = Json { ignoreUnknownKeys = true }

private sealed interface StoryMode {
    data object Books : StoryMode
    data object Setup : StoryMode
    data object Play : StoryMode
}

private data class ModelChoice(
    val providerId: String,
    val modelUuid: String,
    val label: String,
)

/**
 * 剧本杀：云端书单 → 选角/分配模型 → 群聊游玩（先生与其它席位由模型按席位提示词发言，DM 走引擎校验）→ 复盘。
 *
 * 引擎（data/story）负责防剧透与状态机；本页只做界面与模型调用编排（StoryGameController）。
 */
@Composable
fun StoryPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsStore: SettingsStore = koinInject()
    val providerManager: ProviderManager = koinInject()
    val usageRecorder: UsageRecorder = koinInject()
    val settings = settingsStore.settingsFlow.value
    val controller = remember { StoryGameController(context.applicationContext, providerManager, usageRecorder) }

    var mode by remember { mutableStateOf<StoryMode>(StoryMode.Books) }
    var activeBookId by remember { mutableStateOf("") }
    var books by remember { mutableStateOf<List<StoryBookSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }

    suspend fun loadBooks() {
        loading = true
        error = ""
        runCatching {
            val raw = MemoryCloudClient.storyIndexRaw().toString()
            storyIndexJson.decodeFromString<StoryIndex>(raw).books
        }.onSuccess {
            books = it
        }.onFailure {
            error = it.message ?: "云端书单暂时拿不到"
        }
        loading = false
    }

    LaunchedEffect(Unit) {
        if (books.isEmpty()) loadBooks()
    }

    BackHandler(enabled = mode != StoryMode.Books) {
        if (!controller.busy) mode = StoryMode.Books
    }

    when (mode) {
        StoryMode.Books -> StoryBooksContent(
            books = books,
            loading = loading,
            error = error,
            hasSaved = controller.saved != null,
            onRefresh = { scope.launch { loadBooks() } },
            onPick = { id ->
                activeBookId = id
                mode = StoryMode.Setup
            },
        )

        StoryMode.Setup -> StorySetupContent(
            controller = controller,
            settings = settings,
            activeBookId = activeBookId,
            onBack = { mode = StoryMode.Books },
            onPlay = { mode = StoryMode.Play },
        )

        StoryMode.Play -> StoryPlayContent(
            controller = controller,
            settings = settings,
            onBack = { if (!controller.busy) mode = StoryMode.Books },
        )
    }
}

// ------------------------------------------------------------------------------------------ 书单

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StoryBooksContent(
    books: List<StoryBookSummary>,
    loading: Boolean,
    error: String,
    hasSaved: Boolean,
    onRefresh: () -> Unit,
    onPick: (String) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("剧本杀") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "hero") { StoryHero() }

            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "云端书单",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (books.isEmpty()) "还没有本子" else "${books.size} 本 · 选一本开局",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (loading) {
                        Text(
                            text = "正在取书单…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        MoonlightTextButtonCompat(onClick = onRefresh) {
                            Icon(
                                imageVector = HugeIcons.Refresh01,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.size(6.dp))
                            Text("刷新")
                        }
                    }
                }
            }

            if (error.isNotBlank() && books.isEmpty()) {
                item(key = "error") {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("书单没拿到", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            MoonlightTextButtonCompat(onClick = onRefresh) { Text("再试一次") }
                        }
                    }
                }
            } else if (books.isEmpty() && !loading) {
                item(key = "empty") {
                    Text(
                        text = "云端的书架上还没有本子。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            } else {
                items(books, key = { it.bookId }) { book ->
                    StoryBookCard(book = book, onClick = { onPick(book.bookId) })
                }
            }

            item(key = "howto") {
                Card(
                    shape = RoundedCornerShape(26.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text("开始了会是什么样", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        StoryStep("1", "点一本本子，你挑一个角色，先生挑另一个；再给先生、DM 和 NPC 各挑一个模型。")
                        StoryStep("2", "先生在戏里演他的角色，但心里知道自己是先生，只是在陪你玩。")
                        StoryStep("3", "只有主持人看得到真相与流程；进行中谁都不读取记忆库，也不能提前透底。")
                        StoryStep("4", "复盘之后，才由先生写一条【游玩】记忆（layer=play，来源=家机）。")
                        if (hasSaved) {
                            Text(
                                text = "你上次开过的局有存档，点开那本可以继续。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryStep(number: String, text: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.padding(end = 8.dp, top = 1.dp),
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StoryHero() {
    Card(
        shape = RoundedCornerShape(30.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.fillMaxWidth().height(190.dp)) {
            Image(
                painter = painterResource(R.drawable.story_hero),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                        )
                    )
                )
            )
            Column(
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "剧本杀",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "和先生一起，进一个别人的故事里",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StoryBookCard(book: StoryBookSummary, onClick: () -> Unit) {
    val typeLabel = when (book.type) {
        "classic" -> "经典推理"
        "manual" -> "手册式"
        else -> book.type
    }
    val sizeText = when {
        book.zipSize >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", book.zipSize / 1024.0 / 1024.0)
        book.zipSize > 0L -> "${book.zipSize / 1024L} KB"
        else -> ""
    }
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = book.title.ifBlank { "没名字的本" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    Text(
                        text = typeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
            }
            Text(
                text = buildString {
                    append("${book.players} 人本")
                    if (book.acts > 0) append(" · ${book.acts} 幕")
                    if (sizeText.isNotEmpty()) append(" · $sizeText")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (book.roles.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    book.roles.take(6).forEach { role ->
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Text(
                                text = role,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
            Text(
                text = "点开选角，开局 →",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

// ------------------------------------------------------------------------------------------ 选角与模型

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StorySetupContent(
    controller: StoryGameController,
    settings: Settings,
    activeBookId: String,
    onBack: () -> Unit,
    onPlay: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    LaunchedEffect(activeBookId) {
        if (controller.book?.id != activeBookId) controller.openBook(activeBookId)
    }
    val book = controller.book

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(book?.title?.ifBlank { "选角" } ?: "选角") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        if (book == null) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (controller.loading) {
                    MoonlightCircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("正在从云端取这本本子…", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text("这本本子没拿下来", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = controller.loadError.ifBlank { "云端没有返回内容" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(12.dp))
                    MoonlightOutlinedButton(onClick = { scope.launch { controller.openBook(activeBookId, force = true) } }) { Text("再试一次") }
                }
            }
            return@MoonlightPageScaffold
        }

        val roles = book.roles
        var humanRoleId by remember(book.id) { mutableStateOf(roles.firstOrNull()?.id.orEmpty()) }
        var xsRoleId by remember(book.id) {
            mutableStateOf(roles.firstOrNull { it.id != roles.firstOrNull()?.id }?.id ?: roles.firstOrNull()?.id.orEmpty())
        }
        val seats = remember(book.id, xsRoleId) { defaultStorySeats(book, xsRoleId.ifBlank { null }) }
        val picks = remember(book.id, xsRoleId) { mutableStateMapOf<String, String>() }
        var pickerFor by remember { mutableStateOf<StorySeat?>(null) }
        var starting by remember { mutableStateOf(false) }

        val choices = remember(settings.providers) {
            settings.providers.flatMap { provider ->
                provider.models.filter { it.type == ModelType.CHAT }.map { model ->
                    ModelChoice(
                        providerId = provider.id.toString(),
                        modelUuid = model.id.toString(),
                        label = model.displayName.ifBlank { model.modelId }.ifBlank { model.id.toString() },
                    )
                }
            }
        }

        val aiSeats = seats.filter { it.kind != StorySeatKind.HOST }
            .filter { it.id != "player:$humanRoleId" }

        Column(modifier = Modifier.fillMaxSize().padding(padding).imePadding()) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "intro") {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = buildString {
                                    append("${book.players} 人本")
                                    if (book.meta.author.isNotBlank()) append(" · ${book.meta.author}")
                                    if (book.meta.source.isNotBlank()) append(" · ${book.meta.source}")
                                    append(" · ${book.typesLabel()}")
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            if (book.meta.note.isNotBlank()) {
                                Text(
                                    text = book.meta.note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                )
                            }
                        }
                    }
                }

                if (controller.saved != null) {
                    item(key = "saved") {
                        Card(
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("有上一局的存档", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "接着上次的进度继续，选角与模型分配都会沿用存档里的。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    MoonlightButton(onClick = {
                                        controller.resume()
                                        if (controller.engine != null) onPlay()
                                    }) { Text("继续上一局") }
                                    MoonlightOutlinedButton(onClick = { controller.forgetSaved() }) { Text("删掉存档") }
                                }
                            }
                        }
                    }
                }

                item(key = "roles") {
                    SectionTitle("谁来演谁", "你和先生别选到同一个角色")
                }
                items(roles, key = { "role-${it.id}" }) { role ->
                    val isHuman = role.id == humanRoleId
                    val isXs = role.id == xsRoleId
                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isHuman || isXs) MaterialTheme.colorScheme.surfaceContainerHighest
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                        border = BorderStroke(
                            1.dp,
                            if (isHuman || isXs) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = role.name.ifBlank { role.id },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (isHuman) RoleTag("你演", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                                if (isXs) RoleTag("先生演", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                            }
                            if (role.brief.isNotBlank()) {
                                Text(
                                    text = role.brief,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MoonlightOutlinedButton(
                                    onClick = {
                                        humanRoleId = role.id
                                        if (xsRoleId == role.id) {
                                            xsRoleId = roles.firstOrNull { it.id != role.id }?.id.orEmpty()
                                        }
                                    },
                                    enabled = !starting,
                                ) { Text(if (isHuman) "已选：你演" else "我来演") }
                                MoonlightOutlinedButton(
                                    onClick = {
                                        xsRoleId = role.id
                                        if (humanRoleId == role.id) {
                                            humanRoleId = roles.firstOrNull { it.id != role.id }?.id.orEmpty()
                                        }
                                    },
                                    enabled = !starting,
                                ) { Text(if (isXs) "已选：先生演" else "让先生演") }
                            }
                        }
                    }
                }

                item(key = "assign-header") {
                    SectionTitle("模型分配", "每个席位单独选模型；不选就跟随当前聊天模型")
                }
                if (aiSeats.isEmpty()) {
                    item(key = "assign-none") {
                        Text(
                            text = "这本书除了你以外没有别的角色或 NPC 席位。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(aiSeats, key = { "ai-${it.id}" }) { seat ->
                        val chosen = picks[seat.id]
                        val chosenLabel = choices.firstOrNull { it.modelUuid == chosen }?.label
                        SeatModelRow(
                            title = buildString {
                                if (seat.isXiansheng) append("先生 · ")
                                append(seat.name.ifBlank { seat.id })
                            },
                            subtitle = when (seat.kind) {
                                StorySeatKind.PLAYER -> "玩家席位（由模型扮演）"
                                StorySeatKind.NPC -> "NPC 席位"
                                else -> ""
                            },
                            modelLabel = chosenLabel ?: "跟随当前聊天模型",
                            enabled = !starting,
                            onClick = { pickerFor = seat },
                        )
                    }
                }

                item(key = "tip") {
                    Text(
                        text = "游戏进行中不会读取记忆库，也不会把本子里的内容写进记忆；这些等复盘后由先生来写【游玩】。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (starting) {
                        MoonlightLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = controller.busyLabel.ifBlank { "正在开局…" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MoonlightButton(
                        onClick = {
                            if (starting) return@MoonlightButton
                            starting = true
                            scope.launch {
                                val mapped = picks.mapValues { (seatId, modelUuid) ->
                                    val ch = choices.firstOrNull { it.modelUuid == modelUuid }
                                    StorySeatModel(
                                        provider = ch?.providerId ?: "",
                                        model = modelUuid,
                                        reasoningEffort = "",
                                    )
                                }
                                controller.startNew(settings, humanRoleId, xsRoleId, mapped)
                                starting = false
                                if (controller.engine != null) onPlay()
                            }
                        },
                        enabled = !starting && humanRoleId.isNotBlank() && xsRoleId.isNotBlank() && humanRoleId != xsRoleId,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (controller.saved != null) "开新的一局（覆盖存档）" else "开始这一局")
                    }
                }
            }
        }

        val editingSeat = pickerFor
        if (editingSeat != null) {
            ModelPickerDialog(
                title = "${editingSeat.name.ifBlank { editingSeat.id }} 用哪个模型",
                choices = choices,
                current = picks[editingSeat.id],
                onDismiss = { pickerFor = null },
                onPick = { choice ->
                    if (choice == null) picks.remove(editingSeat.id) else picks[editingSeat.id] = choice.modelUuid
                    pickerFor = null
                },
            )
        }
    }
}

@Composable
private fun RoleTag(text: String, container: Color, content: Color) {
    Surface(shape = RoundedCornerShape(50), color = container, modifier = Modifier.padding(start = 8.dp)) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun SectionTitle(title: String, subtitle: String = "") {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (subtitle.isNotBlank()) {
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SeatModelRow(
    title: String,
    subtitle: String,
    modelLabel: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (subtitle.isNotBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    text = "模型：$modelLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text("换", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ModelPickerDialog(
    title: String,
    choices: List<ModelChoice>,
    current: String?,
    onDismiss: () -> Unit,
    onPick: (ModelChoice?) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (choices.isEmpty()) {
                    Text(
                        text = "设置里还没有可用的聊天模型，先去把供应商和模型配好。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(choices, key = { it.providerId + "/" + it.modelUuid }) { choice ->
                            val selected = choice.modelUuid == current
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth().clickable { onPick(choice) },
                            ) {
                                Text(
                                    text = choice.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    MoonlightOutlinedButton(onClick = { onPick(null) }) { Text("跟随当前聊天模型") }
                    Spacer(Modifier.width(8.dp))
                    MoonlightTextButtonCompat(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}

private fun StoryBook.typesLabel(): String = when (type) {
    "manual" -> "手册式"
    "classic" -> "经典推理"
    else -> type
}

// ------------------------------------------------------------------------------------------ 游玩与复盘

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StoryPlayContent(
    controller: StoryGameController,
    settings: Settings,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val book = controller.book
    val listState = rememberLazyListState()
    var showHandbook by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    val phase = controller.phase
    val actNo = controller.currentActNumber
    val actTitle = controller.currentActTitle
    val transcript = controller.transcript
    val busy = controller.busy

    LaunchedEffect(transcript.size, busy) {
        val count = transcript.size
        if (count > 0) {
            runCatching { listState.animateScrollToItem(count - 1) }
        }
    }

    MoonlightPageScaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = book?.title?.ifBlank { "剧本杀" } ?: "剧本杀",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (phase == StoryPhase.REVIEW) "复盘" else "第 $actNo 幕${if (actTitle.isNotBlank()) " · $actTitle" else ""}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = { BackButton() },
                actions = {
                    MoonlightTextButtonCompat(onClick = { showHandbook = true }) { Text("手册") }
                },
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (busy) {
                MoonlightLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = controller.busyLabel.ifBlank { "正在等大家说话…" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(transcript) { _, line ->
                    StoryLineBubble(line)
                }
                if (phase == StoryPhase.REVIEW) {
                    item(key = "review") {
                        StoryReviewCard(controller = controller, settings = settings, scope = scope)
                    }
                }
            }

            if (phase == StoryPhase.PLAYING) {
                Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MoonlightOutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            modifier = Modifier.weight(1f),
                            maxLines = 4,
                            enabled = !busy,
                            placeholder = { Text("在群里说点什么…", style = MaterialTheme.typography.bodyMedium) },
                        )
                        MoonlightButton(
                            onClick = {
                                val text = input.trim()
                                if (text.isEmpty() || busy) return@MoonlightButton
                                input = ""
                                scope.launch { controller.sendPlayer(text, settings) }
                            },
                            enabled = !busy && input.isNotBlank(),
                        ) { Text("发送") }
                    }
                }
            } else {
                Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "这一局结束啦，复盘阶段",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        MoonlightOutlinedButton(onClick = onBack, enabled = !busy) { Text("回书单") }
                    }
                }
            }
        }

        if (showHandbook) {
            StoryHandbookDialog(controller = controller, onDismiss = { showHandbook = false })
        }
    }
}

@Composable
private fun StoryLineBubble(line: me.rerere.rikkahub.data.story.StoryChatLine) {
    when (line.kind) {
        "player" -> Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.widthIn(max = 300.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "你 · ${line.name}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    )
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }

        "xiansheng" -> Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            Surface(
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 6.dp, bottomEnd = 18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)),
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "先生 · ${line.name}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        "other" -> Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            Surface(
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 6.dp, bottomEnd = 18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = line.name,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        "dm" -> Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.widthIn(max = 360.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "主持人",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                    )
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }

        else -> Text(
            text = line.text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
    }
}

@Composable
private fun StoryReviewCard(
    controller: StoryGameController,
    settings: Settings,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val engine = controller.engine ?: return
    val archive = remember(controller.rev) { engine.toArchive() }
    val endingName = archive.ending?.name?.ifBlank { archive.ending?.id.orEmpty() }.orEmpty()
    val status = controller.memoryStatus
    Card(
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("复盘与记忆", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                text = "本局结局：${endingName.ifBlank { "还没定" }}。复盘时先生才看得到真相和这一局的完整经过；他会以先生本人的口吻写一条【游玩】记忆，记进小黑屋之外的「游玩」层（来源：家机）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when {
                status == "writing" -> {
                    MoonlightLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("先生正在想这一局…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                status == "ok" -> {
                    Text(
                        text = "✅ 【游玩】记忆已经写好了，可以在记忆库的「游玩」层看到。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                else -> {
                    if (status.startsWith("err:")) {
                        Text(
                            text = "写入没成功：${status.removePrefix("err:")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    MoonlightButton(
                        onClick = { scope.launch { controller.writePlayMemory(settings) } },
                        enabled = status != "writing",
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (status.startsWith("err:")) "再试一次" else "让先生写一条【游玩】记忆") }
                    MoonlightTextButtonCompat(
                        onClick = { scope.launch { controller.writePlayMemory(settings, useDraftOnly = true) } },
                        enabled = status != "writing",
                    ) { Text("先生那边没接上？用引擎草稿直接写入") }
                }
            }
        }
    }
}

@Composable
private fun StoryHandbookDialog(controller: StoryGameController, onDismiss: () -> Unit) {
    val book = controller.book ?: return
    val engine = controller.engine ?: return
    val rev = controller.rev
    val roleId = controller.humanRoleId
    val role = book.findRole(roleId)
    val pages = remember(rev, roleId) { engine.state.revealedPages[roleId].orEmpty().sorted() }
    val props = remember(rev, roleId) {
        engine.state.releasedProps
            .filter { it.to == STORY_TARGET_ALL || it.to == roleId || it.to == "player:$roleId" }
            .mapNotNull { book.findProp(it.propId) }
            .distinctBy { it.id }
    }
    val clues = remember(rev, roleId) {
        engine.state.revealedClues
            .filter { it.to == STORY_TARGET_ALL || it.to == roleId || it.to == "player:$roleId" }
            .mapNotNull { book.findClue(it.clueId) }
            .distinctBy { it.id }
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "我的手册 · ${role?.name ?: "角色"}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    MoonlightTextButtonCompat(onClick = onDismiss) { Text("关闭") }
                }
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (props.isNotEmpty()) {
                        item(key = "props") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("道具", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                props.forEach { prop ->
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(prop.name.ifBlank { prop.id }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                            if (prop.text.isNotBlank()) {
                                                Text(prop.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (clues.isNotEmpty()) {
                        item(key = "clues") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("线索", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                clues.forEach { clue ->
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(clue.title.ifBlank { clue.id }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                            if (clue.text.isNotBlank()) {
                                                Text(clue.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (pages.isEmpty()) {
                        item(key = "empty") {
                            Text(
                                text = "还没有翻开的页。等主持人把手册页发给你，这里就会显示。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        items(pages, key = { "page-$it" }) { pageNo ->
                            val page = role?.book?.firstOrNull { it.n == pageNo }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "第 $pageNo 页",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                if (page?.image?.isNotBlank() == true) {
                                    CloudImage(bookId = book.id, path = page.image)
                                }
                                if (page?.text?.isNotBlank() == true) {
                                    Text(
                                        text = page.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudImage(bookId: String, path: String) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = bookId, key2 = path) {
        value = runCatching { StoryCloud.loadBitmap(context, bookId, path) }.getOrNull()
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = null,
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
    }
}
