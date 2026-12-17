package me.rerere.rikkahub.ui.pages.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.library.Book
import me.rerere.rikkahub.data.library.BookSkillBuildResult
import me.rerere.rikkahub.data.library.BookSkillCard
import me.rerere.rikkahub.data.library.BookSkillDraftBuilder
import me.rerere.rikkahub.data.library.BookSkillFingerprint
import me.rerere.rikkahub.data.library.BookSkillMarkdown
import me.rerere.rikkahub.data.library.BookSkillModelGateway
import me.rerere.rikkahub.data.library.BookSkillStore
import me.rerere.rikkahub.data.library.BookStore
import me.rerere.rikkahub.data.library.Chapter
import me.rerere.rikkahub.data.library.ChapterSplitter
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject

private enum class SkillActionKind { CACHED, GENERATED, OCR_REQUIRED, FAILED }

private data class SkillActionOutcome(
    val kind: SkillActionKind,
    val card: BookSkillCard? = null,
    val message: String = "",
)

/**
 * 书 → 章节技能卡（读书笔记）→ 收入记忆。
 *
 * 流程：选章（或整本）→ 生成离线草稿 / 让模型总结（可选）→ 查看 → 一键收入记忆（路径 /books/ 下的 .md）。
 * 所有失败路径（读正文、缓存、OCR/乱码、模型无 Key、记忆写入冲突）都落到界面文字，不静默失败。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookSkillPage(
    book: Book,
    initialChapter: Int,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val memoryRepository: MemoryRepository = koinInject()
    val providerManager: ProviderManager = koinInject()
    val settings by rememberUserSettingsState()

    var chapters by remember { mutableStateOf<List<Chapter>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf("") }
    var cachedCards by remember { mutableStateOf<Map<Int, BookSkillCard>>(emptyMap()) }
    var selected by remember { mutableStateOf<Int?>(null) }
    var card by remember { mutableStateOf<BookSkillCard?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(book.id) {
        val outcome = withContext(Dispatchers.IO) {
            val content = BookStore.content(context, book.id)
            val cache = BookSkillStore.load(context, book.id)
            val split = if (content == null) emptyList() else ChapterSplitter.split(content)
            Triple(content != null, split, cache)
        }
        loaded = true
        val (hasContent, list, cache) = outcome
        when {
            !hasContent -> loadError = "读取失败：找不到《${book.title}》的正文文件，不能生成技能卡。"
            list.isEmpty() -> loadError = "解析失败：这本书没有可读章节。"
            else -> {
                chapters = list
                cache.onSuccess { cards ->
                    cachedCards = cards.associateBy { it.chapterIndex }
                }.onFailure { error ->
                    message = "技能卡缓存读取失败：${error.message ?: "未知原因"}。可以点「生成草稿」重建缓存（坏文件会先备份）。"
                }
            }
        }
    }

    fun titleFor(index: Int): String =
        if (index < 0) "整本书" else chapters.getOrNull(index)?.title ?: "第 ${index + 1} 章"

    fun textFor(index: Int): String? =
        if (index < 0) {
            if (chapters.isEmpty()) null else chapters.joinToString("\n\n") { it.text }
        } else {
            chapters.getOrNull(index)?.text
        }

    fun open(index: Int) {
        val text = textFor(index)
        if (text == null) {
            message = "读取失败：这一章不存在。"
            return
        }
        val fingerprint = BookSkillFingerprint.of(book.id, index, text)
        val cached = cachedCards[index]
        val usable = cached?.takeIf { it.fingerprint == fingerprint }
        selected = index
        card = usable
        message = when {
            cached == null -> "还没有技能卡：可以先「生成草稿」（不调用模型），或「让模型总结」。"
            usable != null -> "已显示缓存的技能卡（内容没有变化，没有重复生成）。"
            else -> "这一章的内容变了，旧技能卡已失效，请重新生成。"
        }
    }

    fun generateDraft(index: Int) {
        val text = textFor(index)
        if (text == null) {
            message = "读取失败：这一章不存在。"
            return
        }
        val chapterTitle = titleFor(index)
        busy = true
        message = ""
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val fingerprint = BookSkillFingerprint.of(book.id, index, text)
                val cached = BookSkillStore.load(context, book.id).getOrNull()
                    ?.firstOrNull { it.chapterIndex == index && it.fingerprint == fingerprint }

                if (cached != null) {
                    SkillActionOutcome(kind = SkillActionKind.CACHED, card = cached)
                } else {
                    when (
                        val built = BookSkillDraftBuilder.build(
                            bookId = book.id,
                            bookTitle = book.title,
                            chapterIndex = index,
                            chapterTitle = chapterTitle,
                            text = text,
                        )
                    ) {
                        is BookSkillBuildResult.Success -> {
                            val saved = BookSkillStore.save(context, built.card)
                            if (saved.isSuccess) {
                                SkillActionOutcome(kind = SkillActionKind.GENERATED, card = built.card)
                            } else {
                                SkillActionOutcome(
                                    kind = SkillActionKind.FAILED,
                                    message = saved.exceptionOrNull()?.message ?: "技能卡保存失败。",
                                )
                            }
                        }

                        is BookSkillBuildResult.OcrRequired ->
                            SkillActionOutcome(kind = SkillActionKind.OCR_REQUIRED, message = built.message)

                        is BookSkillBuildResult.Failed ->
                            SkillActionOutcome(kind = SkillActionKind.FAILED, message = built.message)
                    }
                }
            }
            busy = false
            when (outcome.kind) {
                SkillActionKind.CACHED -> {
                    outcome.card?.let { found ->
                        card = found
                        cachedCards = cachedCards + (index to found)
                    }
                    message = "用了缓存：这一章的内容没有变化，没有重复生成。"
                }

                SkillActionKind.GENERATED -> {
                    outcome.card?.let { created ->
                        card = created
                        cachedCards = cachedCards + (index to created)
                    }
                    message = "技能卡草稿生成好了（没有调用模型）。"
                }

                SkillActionKind.OCR_REQUIRED -> message = outcome.message
                SkillActionKind.FAILED -> message = "生成失败：${outcome.message}"
            }
        }
    }

    fun summarizeWithModel(index: Int) {
        val text = textFor(index)
        val chapterTitle = titleFor(index)
        if (text == null) {
            message = "读取失败：这一章不存在。"
            return
        }
        val currentSettings = settings
        if (currentSettings.assistants.isEmpty()) {
            message = "设置还没准备好（没有助手），稍后再试。"
            return
        }
        busy = true
        message = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                BookSkillModelGateway.summarize(
                    settings = currentSettings,
                    providerManager = providerManager,
                    bookId = book.id,
                    bookTitle = book.title,
                    chapterIndex = index,
                    chapterTitle = chapterTitle,
                    text = text,
                ).mapCatching { generated ->
                    val saved = BookSkillStore.save(context, generated)
                    if (saved.isFailure) {
                        throw IllegalStateException(saved.exceptionOrNull()?.message ?: "技能卡缓存保存失败。")
                    }
                    generated
                }
            }
            busy = false
            result.onSuccess { generated ->
                card = generated
                cachedCards = cachedCards + (index to generated)
                message = "模型总结好了，已保存到技能卡缓存。"
            }.onFailure { error ->
                message = "让模型总结失败：${error.message ?: "未知原因"}"
            }
        }
    }

    fun saveToMemory() {
        val currentCard = card
        if (currentCard == null) {
            message = "先生成或查看技能卡，再点「一键收入记忆」。"
            return
        }
        val currentSettings = settings
        if (currentSettings.assistants.isEmpty()) {
            message = "设置还没准备好（没有助手），稍后再试。"
            return
        }
        val assistant = currentSettings.getCurrentAssistant()
        val targetMemoryId = assistant.memoryId
        val path = BookSkillMarkdown.path(currentCard)
        val content = BookSkillMarkdown.content(currentCard)
        busy = true
        message = ""
        scope.launch {
            val existing = memoryRepository.getFile(targetMemoryId, path)
            val result = memoryRepository.writeFile(
                assistantId = targetMemoryId,
                path = path,
                content = content,
                ifVersion = existing?.version ?: MemoryRepository.NEW_FILE_VERSION,
            )
            busy = false
            when (result) {
                is MemoryWriteResult.Success -> {
                    message = if (assistant.enableMemory) {
                        "已收入记忆：$path。助手「${assistant.name}」聊天时能看到这个文件，需要时会读正文。"
                    } else {
                        "已收入记忆：$path。注意：助手「${assistant.name}」现在没开「记忆」，要到助手设置里打开后，聊天才会读到。"
                    }
                }

                is MemoryWriteResult.Conflict ->
                    message = "收入记忆失败：记忆文件刚被别处改过，请再点一次重试。"

                is MemoryWriteResult.Rejected ->
                    message = "收入记忆失败：${result.reason}"
            }
        }
    }

    val sel = selected
    if (sel == null) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(book.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "章节技能卡",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    navigationIcon = { TextButton(onClick = onClose) { Text("返回") } },
                    colors = CustomColors.topBarColors,
                )
            },
            containerColor = CustomColors.topBarColors.containerColor,
        ) { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                if (message.isNotBlank()) {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                }
                when {
                    !loaded -> Text(
                        "正在读…",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(20.dp),
                    )

                    loadError.isNotBlank() -> Text(
                        loadError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(20.dp),
                    )

                    else -> LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        item {
                            TextButton(
                                onClick = { open(-1) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                ChapterRow(
                                    title = "整本书（全部章节）",
                                    cached = cachedCards[-1],
                                    hint = "",
                                )
                            }
                        }
                        items(chapters.size) { i ->
                            TextButton(
                                onClick = { open(i) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                ChapterRow(
                                    title = chapters[i].title,
                                    cached = cachedCards[i],
                                    hint = if (i == initialChapter) "当前阅读 · " else "",
                                )
                            }
                        }
                    }
                }
            }
        }
        return
    }

    val chapterTitle = titleFor(sel)
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(book.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            chapterTitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    TextButton(onClick = {
                        selected = null
                        card = null
                        message = ""
                    }) { Text("章节") }
                },
                actions = { TextButton(onClick = onClose) { Text("关闭") } },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            if (message.isNotBlank()) {
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
            }
            val current = card
            if (current == null) {
                Text(
                    "还没有技能卡。先生成草稿（不调用模型），需要更细的总结再让模型试试。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    "生成方式：${sourceLabel(current.source)} · 内容指纹 ${current.fingerprint}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                if (current.overview.isNotBlank()) {
                    Text(current.overview, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                }
                SkillSection("要点", current.keyPoints)
                SkillSection("可复用技巧", current.reusableTips)
                SkillSection("原文摘录", current.quotes, quote = true)
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = !busy, onClick = { generateDraft(sel) }) {
                    Text(if (card == null) "生成草稿" else "重新生成草稿")
                }
                TextButton(enabled = !busy, onClick = { summarizeWithModel(sel) }) {
                    Text("让模型总结")
                }
            }
            TextButton(
                enabled = !busy && card != null,
                onClick = { saveToMemory() },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("一键收入记忆") }
            if (busy) {
                Text(
                    "正在处理…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ChapterRow(
    title: String,
    cached: BookSkillCard?,
    hint: String,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(
            hint + if (cached != null) "已有技能卡：${sourceLabel(cached.source)}" else "还没有技能卡",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SkillSection(
    title: String,
    items: List<String>,
    quote: Boolean = false,
) {
    if (items.isEmpty()) return
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(4.dp))
    items.forEach { item ->
        Text(
            if (quote) "「$item」" else "· $item",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
}

private fun sourceLabel(source: String): String =
    if (source == "model") "模型总结" else "离线草稿"
