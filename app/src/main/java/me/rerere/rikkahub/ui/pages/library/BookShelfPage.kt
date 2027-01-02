package me.rerere.rikkahub.ui.pages.library

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.library.Book
import me.rerere.rikkahub.data.library.BookEditOutcome
import me.rerere.rikkahub.data.library.BookImport
import me.rerere.rikkahub.data.library.BookStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.pages.homestead.sceneArt
import me.rerere.rikkahub.ui.components.moonlight.MoonlightExtendedFAB
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

@Composable
fun BookShelfPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var books by remember { mutableStateOf(BookStore.all(context)) }
    var message by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf<Book?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var createBusy by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.contentResolver.openInputStream(uri)?.use { BookImport.read(it) }
                        ?: error("book_unreadable")
                    BookStore.import(context, displayName(context, uri), text)
                }.getOrElse { Result.failure(it) }
            }
            result.onSuccess {
                books = BookStore.all(context)
                message = "收进来了：${it.title}"
            }.onFailure {
                message = BookImport.errorMessage(it as? Exception ?: Exception(it.message))
            }
        }
    }

    reading?.let { book ->
        BookReaderPage(
            book = book,
            onBookChanged = { updated -> reading = updated },
            onClose = {
                reading = null
                books = BookStore.all(context)
            },
        )
        return
    }

    val openBookArt = remember { sceneArt(context, "book_open_blank") }
    val importArt = remember { sceneArt(context, "btn_import_book") }
    val bgArt = remember { sceneArt(context, "bg_books") }
    val launchPicker = { picker.launch(arrayOf("text/plain", "text/markdown", "*/*")) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF6EFE0)),
    ) {
        if (bgArt != null) {
            Image(
                bitmap = bgArt,
                contentDescription = "藏书阁背景",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFF6EFE0).copy(alpha = 0.30f)),
            )
        }
        MoonlightPageScaffold(
        floatingActionButton = {
            if (importArt != null) {
                Image(
                    bitmap = importArt,
                    contentDescription = "导入书",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(92.dp)
                        .clickable(role = Role.Button, onClick = launchPicker),
                )
            } else {
                MoonlightExtendedFAB(onClick = launchPicker) { Text("导入书") }
            }
        },
        containerColor = Color.Transparent,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BackButton()
                Text(
                    text = "藏书阁",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF5B4A34),
                )
                Spacer(Modifier.weight(1f))
                MoonlightTextButtonCompat(onClick = {
                    createError = ""
                    createBusy = false
                    showCreate = true
                }) { Text("新建书") }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (message.isNotBlank()) {
                    item {
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF8A7A62),
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }

                if (books.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (openBookArt != null) {
                                Image(
                                    bitmap = openBookArt,
                                    contentDescription = "摊开的空白书",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxWidth(0.72f),
                                )
                            }
                            Text(
                                "书架是空的",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color(0xFF5B4A34),
                            )
                            Text(
                                "支持 TXT 和 Markdown，单本最多 32 MB",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF8A7A62),
                            )
                        }
                    }
                } else {
                    item {
                        CardGroup(title = { Text("在架") }) {
                            books.forEachIndexed { index, book ->
                                item(
                                    onClick = { reading = book },
                                    leadingContent = {
                                        val cover = remember(book.id) {
                                            sceneArt(context, "book_closed_${(index % 3) + 1}")
                                        }
                                        if (cover != null) {
                                            Image(
                                                bitmap = cover,
                                                contentDescription = null,
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier.size(52.dp),
                                            )
                                        }
                                    },
                                    headlineContent = { Text(book.title) },
                                    supportingContent = {
                                        val percent = if (book.chapterCount > 0) {
                                            (book.progressChapter * 100 / book.chapterCount)
                                        } else 0
                                        Text("${book.chapterCount} 章 · 读到 $percent% · ${book.bookmarks.size} 个书签")
                                    },
                                )
        }
    }
}
                }
            }
        }
    }
    }

    // 人类新建书：只在回复弹窗里收集书名和第一章正文，写盘由 BookStore.createBook 负责（仅本机）
    if (showCreate) {
        BookTextEditDialog(
            title = "新建一本书",
            nameLabel = "书名",
            initialName = "",
            namePlaceholder = "给这本书起个名字",
            textLabel = "第一章正文",
            textPlaceholder = "从这里开始写…",
            hint = "书只存在这台手机里，不会上传云端。建好后还能改书名、编辑正文、追加章节；也可以让伙伴来共读。",
            confirmLabel = "建好了",
            busy = createBusy,
            error = createError,
            onDismiss = {
                if (!createBusy) {
                    showCreate = false
                    createError = ""
                }
            },
            onConfirm = { name, text ->
                createBusy = true
                createError = ""
                scope.launch {
                    when (val outcome = withContext(Dispatchers.IO) {
                        BookStore.createBook(context, name, "第一章", text)
                    }) {
                        is BookEditOutcome.Ok -> {
                            createBusy = false
                            showCreate = false
                            books = BookStore.all(context)
                            message = "写好了一本新书：《${outcome.book.title}》"
                        }
                        is BookEditOutcome.Conflict -> {
                            createBusy = false
                            createError = "保存时撞上了别的写入，请再点一次「建好了」。"
                        }
                        is BookEditOutcome.Failed -> {
                            createBusy = false
                            createError = outcome.message
                        }
                    }
                }
            },
        )
    }
}


/** 从 content:// 里问真实文件名，别拿数字当书名。 */
private fun displayName(context: android.content.Context, uri: android.net.Uri): String {
    val projection = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
    runCatching {
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    val name = cursor.getString(index)
                    if (!name.isNullOrBlank()) {
                        return name.substringBeforeLast('.').trim().ifBlank { name }
                    }
                }
            }
        }
    }
    return "未命名"
}
