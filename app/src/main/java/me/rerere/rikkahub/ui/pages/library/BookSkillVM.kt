package me.rerere.rikkahub.ui.pages.library

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.data.datastore.SettingsStore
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
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import org.koin.core.context.GlobalContext

/**
 * 页面侧的书籍类型别名：BookSkillPage 的公开签名仍写 `Book`，
 * 但页面文件不需要直接 import data 层的类。
 */
internal typealias Book = me.rerere.rikkahub.data.library.Book

/** 技能卡详情的只读展示模型，页面不再接触 BookSkillCard。 */
data class SkillCardUi(
    val sourceLabel: String,
    val fingerprint: String,
    val overview: String,
    val keyPoints: List<String>,
    val reusableTips: List<String>,
    val quotes: List<String>,
)

private enum class SkillActionKind { CACHED, GENERATED, OCR_REQUIRED, FAILED }

private data class SkillActionOutcome(
    val kind: SkillActionKind,
    val card: BookSkillCard? = null,
    val message: String = "",
)

/**
 * 书 → 技能卡页面的状态持有者：页面只保留 Compose 渲染与瞬时输入，
 * 读正文/切章/读缓存/生成草稿/模型总结/云端记忆写入都在这里。
 * 用页面传入的 [CoroutineScope]（rememberCoroutineScope）承载协程，
 * 页面离开组合时工作随之取消；不新增 Koin 绑定，模型服务与设置从现有 Koin 取。
 */
class BookSkillVM(
    private val appContext: Context,
    private val scope: CoroutineScope,
    book: Book,
) {
    private var book: Book = book
    var loaded by mutableStateOf(false)
        private set
    var loadError by mutableStateOf("")
        private set
    var message by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var selected by mutableStateOf<Int?>(null)
        private set
    var card by mutableStateOf<SkillCardUi?>(null)
        private set

    private var chapters by mutableStateOf<List<Chapter>>(emptyList())
    private var cachedCards by mutableStateOf<Map<Int, BookSkillCard>>(emptyMap())
    private var currentCard: BookSkillCard? = null

    // 模型服务与设置已有 Koin 绑定；只在页面实际用到时才取，取不到时按原有文案报错。
    private val providerManager: ProviderManager? by lazy {
        runCatching { GlobalContext.get().get<ProviderManager>() }.getOrNull()
    }
    private val settingsStore: SettingsStore? by lazy {
        runCatching { GlobalContext.get().get<SettingsStore>() }.getOrNull()
    }

    init {
        load()
    }

    val chapterTitles: List<String>
        get() = chapters.map { it.title }

    /** 书对象刷新（阅读进度、书名等）后保持后续操作使用最新的书信息。 */
    fun updateBook(value: Book) {
        if (book != value) book = value
    }

    fun load() {
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val content = BookStore.content(appContext, book.id)
                val cache = BookSkillStore.load(appContext, book.id)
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
    }

    fun cachedLabel(index: Int): String? = cachedCards[index]?.let { cardSourceLabel(it.source) }

    fun chapterTitle(index: Int): String = titleFor(index)

    private fun titleFor(index: Int): String =
        if (index < 0) "整本书" else chapters.getOrNull(index)?.title ?: "第 ${index + 1} 章"

    private fun textFor(index: Int): String? =
        if (index < 0) {
            if (chapters.isEmpty()) null else chapters.joinToString("\n\n") { it.text }
        } else {
            chapters.getOrNull(index)?.text
        }

    private fun showCard(value: BookSkillCard?) {
        currentCard = value
        card = value?.toUi()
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
        showCard(usable)
        message = when {
            cached == null -> "还没有技能卡：可以先「生成草稿」（不调用模型），或「让模型总结」。"
            usable != null -> "已显示缓存的技能卡（内容没有变化，没有重复生成）。"
            else -> "这一章的内容变了，旧技能卡已失效，请重新生成。"
        }
    }

    fun backToChapters() {
        selected = null
        showCard(null)
        message = ""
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
                val cached = BookSkillStore.load(appContext, book.id).getOrNull()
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
                            val saved = BookSkillStore.save(appContext, built.card)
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
                        showCard(found)
                        cachedCards = cachedCards + (index to found)
                    }
                    message = "用了缓存：这一章的内容没有变化，没有重复生成。"
                }

                SkillActionKind.GENERATED -> {
                    outcome.card?.let { created ->
                        showCard(created)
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
        val currentSettings = settingsStore?.settingsFlow?.value
        if (currentSettings == null || currentSettings.assistants.isEmpty()) {
            message = "设置还没准备好（没有助手），稍后再试。"
            return
        }
        val manager = providerManager
        if (manager == null) {
            message = "让模型总结失败：模型服务还没准备好，请稍后再试。"
            return
        }
        busy = true
        message = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                BookSkillModelGateway.summarize(
                    settings = currentSettings,
                    providerManager = manager,
                    bookId = book.id,
                    bookTitle = book.title,
                    chapterIndex = index,
                    chapterTitle = chapterTitle,
                    text = text,
                ).mapCatching { generated ->
                    val saved = BookSkillStore.save(appContext, generated)
                    if (saved.isFailure) {
                        throw IllegalStateException(saved.exceptionOrNull()?.message ?: "技能卡缓存保存失败。")
                    }
                    generated
                }
            }
            busy = false
            result.onSuccess { generated ->
                showCard(generated)
                cachedCards = cachedCards + (index to generated)
                message = "模型总结好了，已保存到技能卡缓存。"
            }.onFailure { error ->
                message = "让模型总结失败：${error.message ?: "未知原因"}"
            }
        }
    }

    fun saveToMemory() {
        val current = currentCard
        if (current == null) {
            message = "先生成或查看技能卡，再点「一键收入记忆」。"
            return
        }
        if (!MemoryCloudClient.isConfigured()) {
            message = "收入云端记忆失败：还没有配置云端记忆地址或口令。"
            return
        }
        val title = "读书技能卡 · " + current.chapterTitle.ifBlank { current.bookTitle }
        val content = BookSkillMarkdown.content(current)
        val settings = settingsStore?.settingsFlow?.value
        val assistant = settings?.assistants?.firstOrNull { it.id == settings.assistantId }
        if (assistant == null) {
            message = "未选择助手，不能写入归属不明的记忆。"
            return
        }
        busy = true
        message = ""
        scope.launch {
            try {
                MemoryCloudClient.write(
                    content = content,
                    layer = "note",
                    title = title,
                    tags = listOf("读书", "技能卡", current.bookTitle),
                    importance = 3,
                    source = "reader",
                    character = CloudMemoryIdentity.memoryCharacterFor(assistant),
                )
                message = "已收入云端记忆：$title。之后的聊天会按需检索到它。"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "收入云端记忆失败：${e.message ?: "网络错误"}"
            } finally {
                busy = false
            }
        }
    }
}

private fun BookSkillCard.toUi(): SkillCardUi = SkillCardUi(
    sourceLabel = cardSourceLabel(source),
    fingerprint = fingerprint,
    overview = overview,
    keyPoints = keyPoints,
    reusableTips = reusableTips,
    quotes = quotes,
)

private fun cardSourceLabel(source: String): String =
    if (source == "model") "模型总结" else "离线草稿"
