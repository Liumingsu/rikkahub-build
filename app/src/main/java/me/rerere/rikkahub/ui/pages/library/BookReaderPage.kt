package me.rerere.rikkahub.ui.pages.library

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.uuid.Uuid
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.library.Book
import me.rerere.rikkahub.data.library.BookEditOutcome
import me.rerere.rikkahub.data.library.BookStore
import me.rerere.rikkahub.data.library.Chapter
import me.rerere.rikkahub.data.library.ReadGateStore
import me.rerere.rikkahub.data.library.ReadingAnnotation
import me.rerere.rikkahub.data.library.ReadingBagItem
import me.rerere.rikkahub.data.library.ReadingBagStore
import me.rerere.rikkahub.data.library.anchorLabel
import me.rerere.rikkahub.data.library.companionName
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.writeClipboardText
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilterChip
import me.rerere.rikkahub.ui.components.moonlight.MoonlightLinearProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookReaderPage(
    book: Book,
    onClose: () -> Unit,
    onBookChanged: (Book) -> Unit = {},
) {
    val context = LocalContext.current
    val chatService: ChatService = koinInject()
    // 本页自己的最新书快照：人类改书名/章节后立刻反映到标题栏；父级若持有书架列表也同步刷新。
    var liveBook by remember(book.id) { mutableStateOf(book) }
    val companion = remember { companionName() }
    var chapters by remember { mutableStateOf<List<Chapter>>(emptyList()) }
    var index by remember { mutableStateOf(book.progressChapter.coerceAtLeast(0)) }
    var showNote by remember { mutableStateOf(false) }
    var noteText by remember { mutableStateOf("") }
    var toast by remember { mutableStateOf("") }
    var showSkill by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // 借鉴阅读前端：目录、回看（书签 + 收纳袋）、批注筛选、页锚点跳转与进度条
    var showToc by remember { mutableStateOf(false) }
    var showReturn by remember { mutableStateOf(false) }
    var returnTab by remember { mutableStateOf(0) }
    var bookmarks by remember(book.id) { mutableStateOf(book.bookmarks) }
    var showBagAdd by remember { mutableStateOf(false) }
    var bagItems by remember { mutableStateOf<List<ReadingBagItem>>(emptyList()) }
    var bagQuote by remember { mutableStateOf("") }
    var bagNote by remember { mutableStateOf("") }
    var bagChapter by remember { mutableStateOf(0) }
    var bagOffset by remember { mutableStateOf(0) }
    var bagMessage by remember { mutableStateOf("") }
    var annotationFilter by remember { mutableStateOf("all") }
    var jumpTarget by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var readFraction by remember { mutableStateOf(0f) }
    // 当前章是否已经滚回开头并等过一帧布局：没就绪前不急着标「读到哪儿」
    var readyIndex by remember { mutableStateOf(-1) }
    // 共读：批注线程列表、正在回复哪一条、总开关
    var annotations by remember { mutableStateOf<List<ReadingAnnotation>>(emptyList()) }
    var showAnnotations by remember { mutableStateOf(false) }
    var replyTo by remember { mutableStateOf<ReadingAnnotation?>(null) }
    var discoveryEnabled by remember { mutableStateOf(ReadGateStore.discoveryEnabled(context)) }
    var dwellSeconds by remember { mutableStateOf(ReadGateStore.dwellSeconds(context)) }
    // 当前读到哪儿（章内偏移），供写批注时当锚点
    var readOffset by remember { mutableStateOf(0) }
    // 长按选句：摘录预填（可改）与它的章内锚点
    var quoteText by remember { mutableStateOf("") }
    var quoteAnchor by remember { mutableStateOf<Int?>(null) }
    var selectedSentence by remember { mutableStateOf<SelectedSentence?>(null) }
    // 人类编辑：菜单、正在填的弹窗、正在保存/报错；AI 不能走这些入口
    var showEditMenu by remember { mutableStateOf(false) }
    var editDialog by remember { mutableStateOf("") }
    var editBusy by remember { mutableStateOf(false) }
    var editError by remember { mutableStateOf("") }
    var editChapterIndex by remember { mutableStateOf(0) }
    var editInitialTitle by remember { mutableStateOf("") }
    var editInitialText by remember { mutableStateOf("") }
    // 排版结果和它对应的正文绑在一起；onTextLayout 只在重新排版时回调，不能主动清空后指望它再填回来
    val bodyLayout = remember { mutableStateOf<Pair<String, TextLayoutResult>?>(null) }
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(book.id) {
        val loaded = withContext(Dispatchers.IO) { BookStore.chapters(context, book.id) }
        chapters = loaded
        // 进度可能越界（书被换过、章数变了），夹回范围内
        if (loaded.isNotEmpty()) {
            index = index.coerceIn(0, loaded.lastIndex)
        }
    }

    val prefs = remember {
        context.getSharedPreferences("book_reader", android.content.Context.MODE_PRIVATE)
    }
    var fontSize by remember { mutableStateOf(prefs.getFloat("font_size", 17f)) }

    val chapter = chapters.getOrNull(index)

    // 批注：打开列表时刷新（先生通过工具回的也能看到）
    LaunchedEffect(book.id, chapters.size, showAnnotations, showNote) {
        if (chapters.isNotEmpty()) {
            annotations = withContext(Dispatchers.IO) {
                ReadGateStore.annotations(context, book.id)
            }
        }
    }

    // 她写了批注：给最近一次对话里的先生发一条运行时通知，让它接着回（有会话才发）
    fun notifyReading(text: String, anchor: String, key: String) {
        val conversationId = GamePrefs.lastConversationId(context)
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            ?: return
        chatService.postNotice(
            conversationId = conversationId,
            key = "readgate:$key",
            notice = UIMessagePart.Notice(
                title = "共读批注",
                text = "她在《${liveBook.title}》$anchor 写了一条批注：「$text」。先调 book_annotations（pending_only=true）看上下文，再用 book_reply 回一句；只看她翻到的部分，别剧透。",
            ),
        )
    }

    // 收纳袋/书签打开时从盘上重读，避免别处写过看不到
    LaunchedEffect(book.id, showReturn, showBagAdd) {
        if (showReturn || showBagAdd) {
            val loaded = withContext(Dispatchers.IO) {
                val items = ReadingBagStore.all(context)
                val latestBook = BookStore.all(context).firstOrNull { it.id == book.id }
                items to latestBook
            }
            bagItems = loaded.first
            loaded.second?.let { bookmarks = it.bookmarks }
            if (ReadingBagStore.lastLoadFailed) {
                toast = "收纳袋存档读坏了，已另存一份，先按空的来。"
            }
        }
    }

    fun jumpTo(targetChapter: Int, offset: Int) {
        if (chapters.isEmpty()) return
        val safeChapter = targetChapter.coerceIn(0, chapters.lastIndex)
        index = safeChapter
        jumpTarget = safeChapter to offset.coerceAtLeast(0)
        showToc = false
        showReturn = false
        showAnnotations = false
    }

    fun addBookmarkNow() {
        val atChapter = index
        val snippet = chapter?.text.orEmpty().take(60)
        if (snippet.isBlank()) {
            toast = "这一章没有可记的内容"
            return
        }
        scope.launch {
            val refreshed = withContext(Dispatchers.IO) {
                BookStore.addBookmark(context, book.id, atChapter, snippet)
                BookStore.all(context).firstOrNull { it.id == book.id }?.bookmarks.orEmpty()
            }
            bookmarks = refreshed
            toast = "加了个书签"
        }
    }

    fun saveBag() {
        val quote = bagQuote.trim()
        if (quote.isEmpty()) {
            bagMessage = "没有可收的原文，先回去选一句。"
            return
        }
        val item = ReadingBagItem(
            bookId = book.id,
            bookTitle = liveBook.title,
            chapter = bagChapter,
            offset = bagOffset.coerceAtLeast(0),
            page = anchorLabel(bagChapter, bagOffset.coerceAtLeast(0)),
            quote = quote,
            note = bagNote.trim(),
        )
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                ReadingBagStore.add(context, item)
            }
            outcome.onSuccess { allItems ->
                bagItems = allItems
                bagMessage = ""
                showBagAdd = false
                returnTab = 1
                showReturn = true
                toast = "收进袋子了"
            }.onFailure { error ->
                bagMessage = "没收进去：${error.message ?: "存档写不进去"}"
            }
        }
    }

    // ---------- 人类编辑：写回 BookStore，版本号由 BookStore 自己 +1 ----------
    val bookId = book.id

    fun refreshAfterBookChange(updated: Book, jumpToLast: Boolean = false, removedIndex: Int = -1) {
        liveBook = updated
        bookmarks = updated.bookmarks
        selectedSentence = null
        quoteText = ""
        quoteAnchor = null
        onBookChanged(updated)
        scope.launch {
            val latestChapters = withContext(Dispatchers.IO) {
                BookStore.chapters(context, updated.id)
            }
            chapters = latestChapters
            val shifted = if (removedIndex >= 0 && index > removedIndex) index - 1 else index
            index = when {
                latestChapters.isEmpty() -> 0
                jumpToLast -> latestChapters.lastIndex
                else -> shifted.coerceIn(0, latestChapters.lastIndex)
            }
            annotations = withContext(Dispatchers.IO) {
                ReadGateStore.annotations(context, updated.id)
            }
        }
    }

    fun handleEditConflict(current: Book, what: String, closeDialog: Boolean) {
        editBusy = false
        liveBook = current
        bookmarks = current.bookmarks
        onBookChanged(current)
        if (closeDialog) {
            editDialog = ""
            editError = ""
            toast = "这本书刚被改过（现在 r${current.libraryRevision}），已重新载入最新内容，请看过章节再操作。"
        } else {
            editError = "手慢了：这本书刚被改过（现在 r${current.libraryRevision}）。已重新载入最新内容；" +
                "你的草稿还在，核对和最新内容不冲突后，再点一次「$what」就会按最新版本保存。"
            toast = "书刚被改过，已重新载入最新内容"
        }
        scope.launch {
            val latest = withContext(Dispatchers.IO) {
                val fresh = BookStore.all(context).firstOrNull { it.id == current.id } ?: current
                fresh to BookStore.chapters(context, current.id)
            }
            liveBook = latest.first
            bookmarks = latest.first.bookmarks
            chapters = latest.second
            index = if (latest.second.isEmpty()) 0 else index.coerceIn(0, latest.second.lastIndex)
            annotations = withContext(Dispatchers.IO) {
                ReadGateStore.annotations(context, current.id)
            }
        }
    }

    fun submitEdit(
        what: String,
        closeOnConflict: Boolean,
        jumpToLast: Boolean = false,
        removedIndex: Int = -1,
        call: () -> BookEditOutcome,
        okToast: (Book) -> String,
    ) {
        editBusy = true
        editError = ""
        scope.launch {
            when (val outcome = withContext(Dispatchers.IO) { call() }) {
                is BookEditOutcome.Ok -> {
                    editBusy = false
                    editDialog = ""
                    editError = ""
                    toast = okToast(outcome.book)
                    refreshAfterBookChange(outcome.book, jumpToLast = jumpToLast, removedIndex = removedIndex)
                }
                is BookEditOutcome.Conflict -> handleEditConflict(outcome.current, what, closeOnConflict)
                is BookEditOutcome.Failed -> {
                    editBusy = false
                    editError = outcome.message
                }
            }
        }
    }

    fun openEditDialog(kind: String) {
        if (chapters.isEmpty() && liveBook.chapterCount > 0) {
            toast = "还在载入这本书，稍等一下再编辑"
            return
        }
        when (kind) {
            "chapter", "delete" -> {
                val current = chapters.getOrNull(index)
                if (current == null) {
                    toast = "这一章还没载入，稍等一下再试"
                    return
                }
                editChapterIndex = index
                editInitialTitle = if (kind == "chapter") current.title else ""
                editInitialText = if (kind == "chapter") current.text else ""
            }
            "rename" -> {
                editChapterIndex = index
                editInitialTitle = liveBook.title
                editInitialText = ""
            }
            "append" -> {
                editChapterIndex = chapters.size
                editInitialTitle = "第${chapters.size + 1}章"
                editInitialText = ""
            }
        }
        editBusy = false
        editError = ""
        showEditMenu = false
        editDialog = kind
    }

    if (showSkill) {
        BookSkillPage(book = liveBook, initialChapter = index, onClose = { showSkill = false })
        return
    }

    MoonlightPageScaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(liveBook.title, style = MaterialTheme.typography.titleMedium)
                        if (chapter != null) {
                            Text(
                                chapter.title,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = { MoonlightTextButtonCompat(onClick = onClose) { Text("返回") } },
                actions = {
                    MoonlightTextButtonCompat(onClick = { showEditMenu = true }) { Text("编辑") }
                    MoonlightTextButtonCompat(onClick = { showSkill = true }) { Text("技能卡") }
                    MoonlightTextButtonCompat(onClick = {
                        if (fontSize > 13f) {
                            fontSize -= 1f
                            prefs.edit().putFloat("font_size", fontSize).apply()
                        }
                    }) { Text("A-") }
                    MoonlightTextButtonCompat(onClick = {
                        if (fontSize < 28f) {
                            fontSize += 1f
                            prefs.edit().putFloat("font_size", fontSize).apply()
                        }
                    }) { Text("A+") }
                },
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // 换章时把滚动位置归零，否则新章节会停在上一章的偏移处（短章直接被顶到底部）
            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val viewport = constraints.maxHeight
                val chapterScroll = rememberScrollState()
                val text = chapter?.text.orEmpty()
                // 读到哪儿：以屏幕 80% 处为「读到线」，整章塞得下时算读到结尾
                // 没量过 / 没滚回开头前先算 0，避免把整章误标成「已读」而剧透
                val currentOffset = if (readyIndex != index || chapter == null || text.isEmpty()) {
                    0
                } else if (chapterScroll.maxValue <= 0) {
                    text.length
                } else {
                    (((chapterScroll.value + viewport * 0.8f) / (chapterScroll.maxValue + viewport))
                        .coerceIn(0f, 1f) * text.length).toInt()
                }
                val latestOffset by rememberUpdatedState(currentOffset)
                val anchor = anchorLabel(index, currentOffset)

                LaunchedEffect(index, currentOffset, chapterScroll.maxValue, readyIndex) {
                    readOffset = currentOffset
                    readFraction = when {
                        text.isEmpty() || readyIndex != index -> 0f
                        chapterScroll.maxValue <= 0 -> 1f
                        else -> (chapterScroll.value.toFloat() / chapterScroll.maxValue)
                            .coerceIn(0f, 1f)
                    }
                }

                LaunchedEffect(index, chapters.size) {
                    chapterScroll.scrollTo(0)
                    withFrameNanos { }
                    readyIndex = index
                    // 换章时只清上一章的长按选区，避免高亮落到新章错误的字上。
                    // 不要清 bodyLayout：onTextLayout 只在重新排版时回调，清空后长按会一直拿不到布局。
                    selectedSentence = null
                }

                // 点了目录、书签、批注里的「去这一句」或收纳袋后，等这一章量好布局再滚到对应锚点
                LaunchedEffect(index, readyIndex, jumpTarget, chapterScroll.maxValue, text) {
                    val target = jumpTarget ?: return@LaunchedEffect
                    if (target.first != index || readyIndex != index || text.isEmpty()) {
                        return@LaunchedEffect
                    }
                    if (chapterScroll.maxValue > 0) {
                        val fraction = (target.second.toFloat() / text.length).coerceIn(0f, 1f)
                        chapterScroll.scrollTo((fraction * chapterScroll.maxValue).toInt())
                    }
                    jumpTarget = null
                }

                // 进度与门控：只标「她真的翻到哪儿」，每 100 字存一次，减少写盘
                val coarseOffset = (currentOffset / 100) * 100
                LaunchedEffect(index, chapters.size, coarseOffset, readyIndex) {
                    if (chapters.isNotEmpty() && readyIndex == index) {
                        withContext(Dispatchers.IO) {
                            BookStore.progress(context, book.id, index, coarseOffset)
                            ReadGateStore.markSeen(context, book.id, index, coarseOffset)
                        }
                    }
                }

                // 停留发现（S）：在同一章停够 N 秒，从已经读到的内容里找一句给个提示，只冒一次
                LaunchedEffect(index, discoveryEnabled, dwellSeconds, chapters.size) {
                    if (!discoveryEnabled || chapter == null) return@LaunchedEffect
                    while (true) {
                        delay(dwellSeconds * 1000L)
                        val ch = chapters.getOrNull(index) ?: break
                        val found = withContext(Dispatchers.IO) {
                            ReadGateStore.tryDiscovery(
                                context = context,
                                bookId = book.id,
                                chapter = index,
                                offset = latestOffset,
                                text = ch.text,
                            )
                        }
                        if (found != null) {
                            annotations = annotations + found
                            toast = "先生发现了一句，点「批注」看看"
                            break
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(chapterScroll)
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    if (chapters.isEmpty()) {
                        Text("正在读…", style = MaterialTheme.typography.bodyMedium)
                    } else if (chapter != null) {
                        val bodyText = chapter.text
                        val highlighted = remember(
                            bodyText,
                            annotations,
                            index,
                            selectedSentence,
                            scheme.tertiaryContainer,
                            scheme.primaryContainer,
                            scheme.secondaryContainer,
                        ) {
                            buildReadingHighlight(
                                body = bodyText,
                                annotations = annotations.filter { it.chapter == index },
                                selected = selectedSentence,
                                scheme = scheme,
                            )
                        }
                        Text(
                            highlighted,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = fontSize.sp,
                                lineHeight = (fontSize * 1.65f).sp,
                            ),
                            onTextLayout = { result -> bodyLayout.value = bodyText to result },
                            // 长按选一句：按下后自己计时，不消费按下和拖动，轻点、纵向滚动照常
                            modifier = Modifier.pointerInput(bodyText) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val moveSlop = viewConfiguration.touchSlop
                                    // 超时前手指抬起、移出阈值或被父级滚动消费，都不算长按
                                    val cancelledBeforeLongPress = withTimeoutOrNull(
                                        viewConfiguration.longPressTimeoutMillis,
                                    ) {
                                        var cancelled = false
                                        while (!cancelled) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id }
                                            if (change == null || !change.pressed || change.isConsumed) {
                                                cancelled = true
                                            } else if ((change.position - down.position).getDistance() > moveSlop) {
                                                cancelled = true
                                            }
                                        }
                                        true
                                    }
                                    if (cancelledBeforeLongPress == null) {
                                        val entry = bodyLayout.value
                                        if (bodyText.isEmpty()) {
                                            toast = "这一章还没有正文"
                                        } else if (entry == null || entry.first != bodyText) {
                                            toast = "正文还在排版，稍等一下再长按"
                                        } else {
                                            val offset = entry.second
                                                .getOffsetForPosition(down.position)
                                                .coerceIn(0, bodyText.length)
                                            val range = sentenceRangeAt(bodyText, offset)
                                            if (!range.isEmpty()) {
                                                selectedSentence = SelectedSentence(
                                                    start = range.first,
                                                    end = range.last + 1,
                                                    quote = bodyText.substring(range.first, range.last + 1),
                                                )
                                            }
                                        }
                                    }
                                }
                            },
                        )
                    } else {
                        Text("这一章不存在", style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(40.dp))
                }

                // 读到哪儿（位置锚点），旁边是共读陪伴提示：先生待回几条
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "读到 $anchor",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val pendingCount = annotations.count { it.pending }
                    if (pendingCount > 0) {
                        Surface(
                            onClick = {
                                annotationFilter = "all"
                                showAnnotations = true
                            },
                            shape = RoundedCornerShape(50),
                            color = scheme.secondaryContainer,
                            contentColor = scheme.onSecondaryContainer,
                        ) {
                            Text(
                                "先生待回 $pendingCount 条",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            if (chapters.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MoonlightLinearProgressIndicator(
                        progress = { readFraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "第 ${index + 1} / ${chapters.size} 章 · ${(readFraction.coerceIn(0f, 1f) * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (toast.isNotBlank()) {
                Text(
                    toast,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MoonlightTextButtonCompat(
                    enabled = index > 0,
                    onClick = { index -= 1 },
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) { Text("上一章") }

                MoonlightTextButtonCompat(
                    onClick = { showToc = true },
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) { Text("目录") }

                MoonlightTextButtonCompat(
                    onClick = {
                        if (annotations.isEmpty()) {
                            replyTo = null
                            noteText = ""
                            quoteText = ""
                            quoteAnchor = null
                            showNote = true
                        } else {
                            annotationFilter = "all"
                            showAnnotations = true
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    val pending = annotations.count { it.pending }
                    Text(if (pending > 0) "批注($pending)" else "批注")
                }

                MoonlightTextButtonCompat(
                    onClick = {
                        returnTab = 0
                        showReturn = true
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) { Text("回看") }

                MoonlightTextButtonCompat(
                    enabled = index < chapters.lastIndex,
                    onClick = { index += 1 },
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) { Text("下一章") }
            }
        }
    }

    // 长按选中了一句：给「复制 / 写批注 / 收进袋子」三个入口
    selectedSentence?.let { selected ->
        MoonlightAlertDialog(
            onDismissRequest = { selectedSentence = null },
            title = { Text("选中了一句") },
            text = {
                Text(
                    selected.quote,
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Row {
                    MoonlightTextButtonCompat(
                        onClick = {
                            context.writeClipboardText(selected.quote)
                            toast = "复制了"
                            selectedSentence = null
                        },
                    ) { Text("复制") }
                    MoonlightTextButtonCompat(
                        onClick = {
                            replyTo = null
                            noteText = ""
                            quoteText = selected.quote
                            quoteAnchor = selected.start
                            selectedSentence = null
                            showNote = true
                        },
                    ) { Text("写批注") }
                    MoonlightTextButtonCompat(
                        onClick = {
                            bagQuote = selected.quote
                            bagNote = ""
                            bagChapter = index
                            bagOffset = selected.start
                            bagMessage = ""
                            selectedSentence = null
                            showBagAdd = true
                        },
                    ) { Text("收进袋子") }
                }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { selectedSentence = null }) { Text("算了") }
            },
        )
    }

    if (showAnnotations) {
        val pending = annotations.count { it.pending }
        val filtered = when (annotationFilter) {
            "pending" -> annotations.filter { it.pending }
            "mine" -> annotations.filter { it.who == "user" }
            "teacher" -> annotations.filter { it.who != "user" }
            else -> annotations
        }
        MoonlightAlertDialog(
            onDismissRequest = { showAnnotations = false },
            title = {
                Text(if (pending > 0) "批注 · 待回复 $pending" else "批注")
            },
            text = {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            "all" to "全部 ${annotations.size}",
                            "pending" to "待回 ${annotations.count { it.pending }}",
                            "mine" to "我的 ${annotations.count { it.who == "user" }}",
                            "teacher" to "$companion ${annotations.count { it.who != "user" }}",
                        ).forEach { (key, label) ->
                            MoonlightFilterChip(
                                selected = annotationFilter == key,
                                onClick = { annotationFilter = key },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    when {
                        annotations.isEmpty() -> Text("还没写批注。")
                        filtered.isEmpty() -> Text(
                            "这个筛选下还没有批注，换一个看看。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        else -> Column(
                            modifier = Modifier
                                .heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            filtered.forEach { annotation ->
                                val isUser = annotation.who == "user"
                                val container = if (isUser) scheme.tertiaryContainer else scheme.primaryContainer
                                val contentColor = if (isUser) scheme.onTertiaryContainer else scheme.onPrimaryContainer
                                val borderColor = if (isUser) scheme.tertiary else scheme.primary
                                // 来源一眼分清：我手写的批注 / AI 经宿主确认后写的批注（署名固定为伙伴名）/ 停留发现
                                val authorLabel = when {
                                    annotation.isAiAnnotation ->
                                        "AI 批注 · 署名 ${annotation.author.ifBlank { companion }}"
                                    annotation.origin == "discovery" -> "$companion 的发现"
                                    annotation.who == "user" -> "我 · 人类手写"
                                    else -> companion
                                }
                                Surface(
                                    onClick = {
                                        replyTo = annotation
                                        noteText = ""
                                        quoteText = ""
                                        quoteAnchor = null
                                        showAnnotations = false
                                        showNote = true
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    shape = RoundedCornerShape(18.dp),
                                    color = container.copy(alpha = 0.55f),
                                    contentColor = contentColor,
                                    border = BorderStroke(1.dp, borderColor.copy(alpha = 0.5f)),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Text(
                                            authorLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = borderColor,
                                        )
                                        if (annotation.quote.isNotBlank()) {
                                            Text(
                                                "「${annotation.quote}」",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = contentColor.copy(alpha = 0.75f),
                                                modifier = Modifier.padding(top = 2.dp),
                                            )
                                        }
                                        Text(
                                            annotation.text,
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                        annotation.replies.forEach { reply ->
                                            val replyIsUser = reply.who == "user"
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(
                                                        start = if (replyIsUser) 20.dp else 0.dp,
                                                        end = if (replyIsUser) 0.dp else 20.dp,
                                                        top = 4.dp,
                                                    ),
                                                horizontalArrangement = if (replyIsUser) {
                                                    Arrangement.End
                                                } else {
                                                    Arrangement.Start
                                                },
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(12.dp),
                                                    color = if (replyIsUser) {
                                                        scheme.tertiaryContainer
                                                    } else {
                                                        scheme.primaryContainer
                                                    },
                                                    contentColor = if (replyIsUser) {
                                                        scheme.onTertiaryContainer
                                                    } else {
                                                        scheme.onPrimaryContainer
                                                    },
                                                ) {
                                                    Text(
                                                        "${if (replyIsUser) "我" else companion}：${reply.text}",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        modifier = Modifier.padding(
                                                            horizontal = 10.dp,
                                                            vertical = 5.dp,
                                                        ),
                                                    )
                                                }
                                            }
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 4.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                annotation.page +
                                                    if (annotation.pending) " · 待回复" else "",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = contentColor.copy(alpha = 0.7f),
                                                modifier = Modifier.weight(1f),
                                            )
                                            MoonlightTextButtonCompat(
                                                onClick = {
                                                    jumpTo(annotation.chapter, annotation.offset)
                                                },
                                                contentPadding = PaddingValues(
                                                    horizontal = 8.dp,
                                                    vertical = 0.dp,
                                                ),
                                            ) {
                                                Text(
                                                    "去这一句",
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        showAnnotations = false
                        annotationFilter = "all"
                        replyTo = null
                        noteText = ""
                        quoteText = ""
                        quoteAnchor = null
                        showNote = true
                    },
                ) { Text("写批注") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { showAnnotations = false }) { Text("关上") }
            },
        )
    }

    if (showNote) {
        val replying = replyTo
        MoonlightAlertDialog(
            onDismissRequest = {
                showNote = false
                replyTo = null
            },
            title = { Text(if (replying != null) "回复批注" else "写批注") },
            text = {
                Column {
                    if (replying != null) {
                        Text(
                            "${if (replying.who == "user") "我" else "先生"}：${replying.text}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (replying.who == "user") scheme.tertiary else scheme.primary,
                        )
                        Spacer(Modifier.height(8.dp))
                    } else {
                        MoonlightOutlinedTextField(
                            value = quoteText,
                            onValueChange = { quoteText = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("摘录（可改）") },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    MoonlightOutlinedTextField(
                        value = noteText,
                        onValueChange = { noteText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (replying != null) "回一句" else "想到什么") },
                    )
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    enabled = noteText.isNotBlank(),
                    onClick = {
                        if (replying != null) {
                            val updated = ReadGateStore.replyToAnnotation(
                                context = context,
                                annotationId = replying.id,
                                who = "user",
                                text = noteText,
                            )
                            if (updated != null) {
                                annotations = annotations.map {
                                    if (it.id == updated.id) updated else it
                                }
                            }
                            toast = "记下了"
                            notifyReading(
                                text = noteText,
                                anchor = replying.page.ifBlank { anchorLabel(index, readOffset) },
                                key = "reply:${replying.id}:${updated?.replies?.size ?: 0}",
                            )
                        } else {
                            val text = chapter?.text.orEmpty()
                            val anchorOffset = (quoteAnchor ?: readOffset).coerceIn(0, text.length)
                            val quote = quoteText.trim().ifEmpty {
                                text.substring(
                                    (anchorOffset - 60).coerceAtLeast(0),
                                    (anchorOffset + 60).coerceAtMost(text.length),
                                )
                            }
                            val saved = ReadGateStore.addUserAnnotation(
                                context = context,
                                bookId = book.id,
                                chapter = index,
                                offset = anchorOffset,
                                quote = quote,
                                text = noteText,
                            )
                            annotations = annotations + saved
                            toast = "记下了"
                            notifyReading(
                                text = noteText,
                                anchor = anchorLabel(index, anchorOffset),
                                key = "note:${saved.id}",
                            )
                            quoteText = ""
                            quoteAnchor = null
                        }
                        showNote = false
                        replyTo = null
                    },
                ) { Text("记下") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = {
                    showNote = false
                    replyTo = null
                }) { Text("算了") }
            },
        )
    }

    // 目录：章列表，当前章高亮，点一下跳过去（借鉴 reading-nook 的 ☰ 目录与 read-along 的目录抽屉）
    if (showToc) {
        MoonlightAlertDialog(
            onDismissRequest = { showToc = false },
            title = { Text("目录") },
            text = {
                if (chapters.isEmpty()) {
                    Text("这本书还没有可读章节。")
                } else {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        chapters.forEachIndexed { i, item ->
                            Surface(
                                onClick = { jumpTo(i, 0) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                shape = RoundedCornerShape(14.dp),
                                color = if (i == index) {
                                    scheme.secondaryContainer
                                } else {
                                    scheme.surfaceVariant.copy(alpha = 0.45f)
                                },
                                contentColor = if (i == index) {
                                    scheme.onSecondaryContainer
                                } else {
                                    scheme.onSurfaceVariant
                                },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "${i + 1}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = scheme.primary,
                                        modifier = Modifier.width(28.dp),
                                    )
                                    Text(
                                        item.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = { showToc = false }) { Text("关上") }
            },
        )
    }

    // 回看：书签 + 收纳袋（借鉴 screening-room 的「回看」抽屉与 read-along 的收藏袋）
    if (showReturn) {
        MoonlightAlertDialog(
            onDismissRequest = { showReturn = false },
            title = { Text(if (returnTab == 0) "回看 · 书签" else "回看 · 收纳袋") },
            text = {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MoonlightFilterChip(
                            selected = returnTab == 0,
                            onClick = { returnTab = 0 },
                            label = {
                                Text(
                                    "书签 ${bookmarks.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                        )
                        MoonlightFilterChip(
                            selected = returnTab == 1,
                            onClick = { returnTab = 1 },
                            label = {
                                Text(
                                    "收纳袋 ${bagItems.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    if (returnTab == 0) {
                        MoonlightTextButtonCompat(
                            onClick = { addBookmarkNow() },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        ) { Text("给这一页加书签") }
                        if (bookmarks.isEmpty()) {
                            Text(
                                "还没书签。读到想留的地方，点上面加一个。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = 340.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                bookmarks.sortedByDescending { it.createdAt }.forEach { mark ->
                                    Surface(
                                        onClick = { jumpTo(mark.chapter, 0) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp),
                                        shape = RoundedCornerShape(14.dp),
                                        color = scheme.secondaryContainer.copy(alpha = 0.5f),
                                        contentColor = scheme.onSecondaryContainer,
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                        ) {
                                            Text(
                                                mark.snippet.ifBlank { "（这一页没摘到字）" },
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                "第 ${mark.chapter + 1} 章 · 点一下跳过去",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSecondaryContainer.copy(alpha = 0.7f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        if (bagItems.isEmpty()) {
                            Text(
                                "袋子里还空着。长按正文选一句，点「收进袋子」。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = 360.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                bagItems.forEach { item ->
                                    Surface(
                                        onClick = { jumpTo(item.chapter, item.offset) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp),
                                        shape = RoundedCornerShape(14.dp),
                                        color = scheme.tertiaryContainer.copy(alpha = 0.5f),
                                        contentColor = scheme.onTertiaryContainer,
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                        ) {
                                            Text(
                                                "《${item.bookTitle.ifBlank { "这本书" }}》${item.page}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.tertiary,
                                            )
                                            Text(
                                                "「${item.quote}」",
                                                style = MaterialTheme.typography.bodySmall,
                                                modifier = Modifier.padding(top = 2.dp),
                                            )
                                            if (item.note.isNotBlank()) {
                                                Text(
                                                    "备注：${item.note}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    modifier = Modifier.padding(top = 2.dp),
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    "点一下跳过去",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = scheme.onTertiaryContainer.copy(alpha = 0.7f),
                                                )
                                                MoonlightTextButtonCompat(
                                                    onClick = {
                                                        scope.launch {
                                                            val outcome = withContext(Dispatchers.IO) {
                                                                ReadingBagStore.remove(context, item.id)
                                                            }
                                                            outcome.onSuccess { rest ->
                                                                bagItems = rest
                                                                toast = "从袋子里拿出来了"
                                                            }.onFailure { error ->
                                                                toast = "没拿出来：${error.message ?: "存档写不进去"}"
                                                            }
                                                        }
                                                    },
                                                    contentPadding = PaddingValues(0.dp),
                                                ) {
                                                    Text(
                                                        "拿出来",
                                                        style = MaterialTheme.typography.labelSmall,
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
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = { showReturn = false }) { Text("关上") }
            },
        )
    }

    // 收进袋子：摘录可改，可写一句备注；存到 filesDir/readui/state.json（非 Room）
    if (showBagAdd) {
        MoonlightAlertDialog(
            onDismissRequest = { showBagAdd = false },
            title = { Text("收进袋子") },
            text = {
                Column {
                    MoonlightOutlinedTextField(
                        value = bagQuote,
                        onValueChange = { bagQuote = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("摘录（可改）") },
                    )
                    Spacer(Modifier.height(8.dp))
                    MoonlightOutlinedTextField(
                        value = bagNote,
                        onValueChange = { bagNote = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("留一句备注（可不写）") },
                    )
                    if (bagMessage.isNotBlank()) {
                        Text(
                            bagMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    enabled = bagQuote.isNotBlank(),
                    onClick = { saveBag() },
                ) { Text("收进去") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = {
                    showBagAdd = false
                    bagMessage = ""
                }) { Text("算了") }
            },
        )
    }

    // ---------- 人类编辑入口：改书名 / 改本章 / 追加章节 / 删章节 ----------

    if (showEditMenu) {
        BookEditMenuDialog(
            book = liveBook,
            chapterIndex = index,
            chapterCount = chapters.size,
            chapterTitle = chapter?.title.orEmpty(),
            onDismiss = { showEditMenu = false },
            onEditChapter = { openEditDialog("chapter") },
            onRenameBook = { openEditDialog("rename") },
            onAppendChapter = { openEditDialog("append") },
            onDeleteChapter = { openEditDialog("delete") },
        )
    }

    if (editDialog == "chapter") {
        BookTextEditDialog(
            title = "改第 ${editChapterIndex + 1} 章",
            nameLabel = "章节名",
            initialName = editInitialTitle,
            textLabel = "这一章的正文",
            initialText = editInitialText,
            hint = "保存后会写回这台手机里的书，书库版本号加 1；AI 拿旧版本号提交的批注会被拒绝，需要重读。",
            confirmLabel = "保存这一章",
            busy = editBusy,
            error = editError,
            onDismiss = {
                if (!editBusy) {
                    editDialog = ""
                    editError = ""
                }
            },
            onConfirm = { name, text ->
                val target = editChapterIndex
                val expected = liveBook.libraryRevision
                if (name.isBlank()) {
                    editError = "章节名不能为空"
                } else if (text.isBlank()) {
                    editError = "这一章的正文不能为空"
                } else {
                    submitEdit(
                        what = "保存这一章",
                        closeOnConflict = false,
                        call = { BookStore.saveChapter(context, bookId, target, expected, name, text) },
                        okToast = { "第 ${target + 1} 章已保存 · 书库版本 r${it.libraryRevision}" },
                    )
                }
            },
        )
    }

    if (editDialog == "rename") {
        BookTextEditDialog(
            title = "改书名",
            nameLabel = "书名",
            initialName = editInitialTitle,
            hint = "只改书名，正文和章节不动；书库版本号会加 1。",
            confirmLabel = "保存书名",
            busy = editBusy,
            error = editError,
            onDismiss = {
                if (!editBusy) {
                    editDialog = ""
                    editError = ""
                }
            },
            onConfirm = { name, _ ->
                val expected = liveBook.libraryRevision
                if (name.isBlank()) {
                    editError = "书名不能为空"
                } else {
                    submitEdit(
                        what = "改书名",
                        closeOnConflict = false,
                        call = { BookStore.renameBook(context, bookId, expected, name) },
                        okToast = { "书名改成《${it.title}》了 · 书库版本 r${it.libraryRevision}" },
                    )
                }
            },
        )
    }

    if (editDialog == "append") {
        val fallbackTitle = editInitialTitle.ifBlank { "第${chapters.size + 1}章" }
        BookTextEditDialog(
            title = "往后追加一章",
            nameLabel = "新章节名",
            initialName = editInitialTitle,
            namePlaceholder = "不填就叫「第${chapters.size + 1}章」",
            textLabel = "新章节正文",
            textPlaceholder = "写下新一章的正文…",
            hint = "接在最后一章后面；原来的章节、书签、阅读进度都不动。保存后书库版本号加 1。",
            confirmLabel = "加进这本书",
            busy = editBusy,
            error = editError,
            onDismiss = {
                if (!editBusy) {
                    editDialog = ""
                    editError = ""
                }
            },
            onConfirm = { name, text ->
                val expected = liveBook.libraryRevision
                if (text.isBlank()) {
                    editError = "新章节的正文不能为空"
                } else {
                    submitEdit(
                        what = "追加一章",
                        closeOnConflict = false,
                        jumpToLast = true,
                        call = {
                            BookStore.appendChapter(
                                context = context,
                                id = bookId,
                                expectedRevision = expected,
                                title = name.ifBlank { fallbackTitle },
                                text = text,
                            )
                        },
                        okToast = { "已追加第 ${it.chapterCount} 章 · 书库版本 r${it.libraryRevision}" },
                    )
                }
            },
        )
    }

    if (editDialog == "delete") {
        BookDeleteChapterDialog(
            bookTitle = liveBook.title,
            chapterIndex = editChapterIndex,
            chapterTitle = chapters.getOrNull(editChapterIndex)?.title.orEmpty(),
            chapterCount = chapters.size,
            busy = editBusy,
            error = editError,
            onDismiss = {
                if (!editBusy) {
                    editDialog = ""
                    editError = ""
                }
            },
            onConfirm = {
                val target = editChapterIndex
                val expected = liveBook.libraryRevision
                submitEdit(
                    what = "删掉这一章",
                    closeOnConflict = true,
                    removedIndex = target,
                    call = { BookStore.deleteChapter(context, bookId, target, expected) },
                    okToast = { "删掉了第 ${target + 1} 章 · 书库版本 r${it.libraryRevision}" },
                )
            },
        )
    }
}

// ---------- 长按选句 ----------

/** 长按选中的一段文字（半开区间 [start, end)）及其摘录。 */
private data class SelectedSentence(
    val start: Int,
    val end: Int,
    val quote: String,
)

private val sentenceBreaks = charArrayOf('。', '！', '？', '!', '?', '…', '\n')

/**
 * 取长按位置所在的那一句（到句末标点或换行为止）。
 * 找不到句末标点时整段取；最长 240 字，与批注摘录上限一致。
 */
private fun sentenceRangeAt(text: String, rawOffset: Int): IntRange {
    if (text.isEmpty()) return IntRange.EMPTY
    val pos = rawOffset.coerceIn(0, text.length - 1)
    var start = pos
    while (start > 0 && text[start - 1] !in sentenceBreaks) start--
    var end = pos
    while (end < text.length && text[end] !in sentenceBreaks) end++
    // 吃掉句末的标点，但不跨换行
    while (end < text.length && text[end] != '\n' && text[end] in sentenceBreaks) end++
    while (start < end && text[start].isWhitespace()) start++
    while (end > start && text[end - 1].isWhitespace()) end--
    if (end <= start) return IntRange.EMPTY
    if (end - start > 240) end = start + 240
    return start until end
}

/**
 * 阅读正文着色：已有批注的摘录铺底色（我暖色、先生冷色），长按选中的句子再叠一层。
 * 摘录在正文里找不到（例如先生写的是转述）就跳过，不影响阅读。
 */
private fun buildReadingHighlight(
    body: String,
    annotations: List<ReadingAnnotation>,
    selected: SelectedSentence?,
    scheme: ColorScheme,
): AnnotatedString {
    if (body.isEmpty()) return AnnotatedString(body)
    return buildAnnotatedString {
        append(body)
        annotations.forEach { annotation ->
            val quote = annotation.quote.trim()
            if (quote.isEmpty()) return@forEach
            val start = findQuoteStart(body, quote, annotation.offset)
            if (start < 0) return@forEach
            val end = (start + quote.length).coerceAtMost(body.length)
            if (end <= start) return@forEach
            val background = if (annotation.who == "user") {
                scheme.tertiaryContainer.copy(alpha = 0.55f)
            } else {
                scheme.primaryContainer.copy(alpha = 0.55f)
            }
            addStyle(SpanStyle(background = background), start, end)
        }
        if (selected != null) {
            val end = selected.end.coerceAtMost(body.length)
            if (selected.start >= 0 && end > selected.start) {
                addStyle(
                    SpanStyle(
                        background = scheme.secondaryContainer,
                        textDecoration = TextDecoration.Underline,
                    ),
                    selected.start,
                    end,
                )
            }
        }
    }
}

/** 在正文里找摘录位置；同一句出现多次时取离批注锚点最近的那一处。 */
private fun findQuoteStart(body: String, quote: String, nearOffset: Int): Int {
    var index = body.indexOf(quote)
    if (index < 0) return -1
    var best = index
    var bestDistance = kotlin.math.abs(index - nearOffset)
    while (true) {
        index = body.indexOf(quote, index + 1)
        if (index < 0) break
        val distance = kotlin.math.abs(index - nearOffset)
        if (distance < bestDistance) {
            best = index
            bestDistance = distance
        }
    }
    return best
}
