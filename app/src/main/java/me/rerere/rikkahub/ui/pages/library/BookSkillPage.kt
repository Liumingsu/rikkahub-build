package me.rerere.rikkahub.ui.pages.library

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 书 → 章节技能卡（读书笔记）→ 收入记忆。
 *
 * 流程：选章（或整本）→ 生成离线草稿 / 让模型总结（可选）→ 查看 → 一键收入云端记忆。
 * 读盘、构建、保存与云端请求都在 BookSkillVM 里；页面只负责渲染和把点击交给 VM。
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
    val vm = remember(context, scope, book.id) {
        BookSkillVM(context.applicationContext, scope, book)
    }
    SideEffect { vm.updateBook(book) }

    val sel = vm.selected
    if (sel == null) {
        MoonlightPageScaffold(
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
                    navigationIcon = { MoonlightTextButtonCompat(onClick = onClose) { Text("返回") } },
                    colors = MoonlightTopBarColors,
                )
            },
            containerColor = Color.Transparent,
        ) { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                if (vm.message.isNotBlank()) {
                    Text(
                        vm.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                }
                when {
                    !vm.loaded -> Text(
                        "正在读…",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(20.dp),
                    )

                    vm.loadError.isNotBlank() -> Text(
                        vm.loadError,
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
                            MoonlightTextButtonCompat(
                                onClick = { vm.open(-1) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                ChapterRow(
                                    title = "整本书（全部章节）",
                                    cachedLabel = vm.cachedLabel(-1),
                                    hint = "",
                                )
                            }
                        }
                        items(vm.chapterTitles.size) { i ->
                            MoonlightTextButtonCompat(
                                onClick = { vm.open(i) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                ChapterRow(
                                    title = vm.chapterTitles[i],
                                    cachedLabel = vm.cachedLabel(i),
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

    val chapterTitle = vm.chapterTitle(sel)
    MoonlightPageScaffold(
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
                    MoonlightTextButtonCompat(onClick = { vm.backToChapters() }) { Text("章节") }
                },
                actions = { MoonlightTextButtonCompat(onClick = onClose) { Text("关闭") } },
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            if (vm.message.isNotBlank()) {
                Text(
                    vm.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
            }
            val current = vm.card
            if (current == null) {
                Text(
                    "还没有技能卡。先生成草稿（不调用模型），需要更细的总结再让模型试试。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    "生成方式：${current.sourceLabel} · 内容指纹 ${current.fingerprint}",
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
                MoonlightTextButtonCompat(enabled = !vm.busy, onClick = { vm.generateDraft(sel) }) {
                    Text(if (vm.card == null) "生成草稿" else "重新生成草稿")
                }
                MoonlightTextButtonCompat(enabled = !vm.busy, onClick = { vm.summarizeWithModel(sel) }) {
                    Text("让模型总结")
                }
            }
            MoonlightTextButtonCompat(
                enabled = !vm.busy && vm.card != null,
                onClick = { vm.saveToMemory() },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("一键收入记忆") }
            if (vm.busy) {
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
    cachedLabel: String?,
    hint: String,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(
            hint + if (cachedLabel != null) "已有技能卡：$cachedLabel" else "还没有技能卡",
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
