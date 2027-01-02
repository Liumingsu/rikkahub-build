package me.rerere.rikkahub.ui.pages.sticker

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.sticker.Sticker
import me.rerere.rikkahub.data.sticker.StickerImportResult
import me.rerere.rikkahub.data.sticker.StickerStore
import me.rerere.rikkahub.data.sticker.StickerTaggers
import me.rerere.rikkahub.data.sticker.matchesQuery
import me.rerere.rikkahub.data.sticker.normalizeStickerTags
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightCircularProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilterChip
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButtonCompat
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTonalButton

/**
 * 表情包页面：导入、搜索、打标签、删改，以及「发给他」（发到最近一段对话里）。
 *
 * 所有数据都在 filesDir/stickers/，零模型、不联网。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickerPage() {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val chatService: ChatService = koinInject()
    val filesManager: FilesManager = koinInject()

    val index by StickerStore.state().collectAsState()
    var query by remember { mutableStateOf("") }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<Sticker?>(null) }
    var editing by remember { mutableStateOf<Sticker?>(null) }
    var editName by remember { mutableStateOf("") }
    var editTags by remember { mutableStateOf("") }
    var suggesting by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        StickerStore.ensureLoaded(context)
    }

    fun report(results: List<StickerImportResult>) {
        if (results.isEmpty()) return
        val added = results.count { it is StickerImportResult.Added }
        val dup = results.count { it is StickerImportResult.Duplicate }
        val failed = results.count { it is StickerImportResult.Failed }
        val msg = buildString {
            append("导入完成：新增 $added 张")
            if (dup > 0) append("，重复跳过 $dup 张")
            if (failed > 0) append("，失败 $failed 张")
        }
        toaster.show(msg, if (added > 0) ToastType.Success else ToastType.Info)
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            importing = true
            scope.launch {
                val results = runCatching { StickerStore.importUris(context, uris) }
                    .getOrElse { e ->
                        toaster.show("导入失败：" + (e.message ?: "未知错误"), ToastType.Error)
                        emptyList()
                    }
                importing = false
                report(results)
            }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            importing = true
            scope.launch {
                val results = runCatching { StickerStore.importFolder(context, uri) }
                    .getOrElse { e ->
                        toaster.show("导入文件夹失败：" + (e.message ?: "未知错误"), ToastType.Error)
                        emptyList()
                    }
                importing = false
                report(results)
            }
        }
    }

    fun sendToChat(sticker: Sticker) {
        val convId = GamePrefs.lastConversationId(context)
        if (convId.isNullOrBlank()) {
            toaster.show("还没有和先生说上话：先去聊天页开一段对话，再回来发。", ToastType.Warning)
            return
        }
        val conversationId = runCatching { Uuid.parse(convId) }.getOrNull()
        if (conversationId == null) {
            toaster.show("找不到最近的对话", ToastType.Warning)
            return
        }
        val file = StickerStore.originalFile(context, sticker)
        if (!file.exists()) {
            toaster.show("这张表情的原图不见了", ToastType.Warning)
            return
        }
        scope.launch {
            try {
                val uris = withContext(Dispatchers.IO) {
                    filesManager.createChatFilesByContents(listOf(file.toUri()))
                }
                val uri = uris.firstOrNull()
                if (uri == null) {
                    toaster.show("发图失败：附件保存没成功", ToastType.Error)
                } else {
                    chatService.sendMessage(conversationId, listOf(UIMessagePart.Image(uri.toString())))
                    runCatching { StickerStore.recordUse(context, sticker.id) }
                    viewing = null
                    toaster.show("已发给先生：${sticker.name}", ToastType.Success)
                }
            } catch (e: Exception) {
                toaster.show("发图失败：" + (e.message ?: "未知错误"), ToastType.Error)
            }
        }
    }

    fun startEdit(sticker: Sticker) {
        editName = sticker.name
        editTags = sticker.tags.joinToString("、")
        viewing = null
        editing = sticker
    }

    fun saveEdit(sticker: Sticker) {
        val updated = sticker.copy(
            name = editName.trim().ifEmpty { sticker.name },
            tags = normalizeStickerTags(listOf(editTags)),
        )
        scope.launch {
            runCatching { StickerStore.update(context, updated) }
                .onSuccess {
                    editing = null
                    viewing = updated
                    toaster.show("已保存", ToastType.Success)
                }
                .onFailure { toaster.show("保存失败：" + (it.message ?: "未知错误"), ToastType.Error) }
        }
    }

    fun deleteSticker(sticker: Sticker) {
        scope.launch {
            runCatching { StickerStore.delete(context, setOf(sticker.id)) }
                .onSuccess {
                    viewing = null
                    editing = null
                    toaster.show("已删除：${sticker.name}", ToastType.Success)
                }
                .onFailure { toaster.show("删除失败：" + (it.message ?: "未知错误"), ToastType.Error) }
        }
    }

    fun suggestTags(sticker: Sticker) {
        val tagger = StickerTaggers.current()
        if (tagger == null) {
            toaster.show("还没接视觉打标，手动写标签就行", ToastType.Info)
            return
        }
        suggesting = true
        scope.launch {
            val bytes = StickerStore.readBytes(context, sticker)
            val suggested = if (bytes == null) emptyList() else {
                runCatching { tagger.suggestTags(bytes, sticker.mime) }.getOrDefault(emptyList())
            }
            suggesting = false
            if (suggested.isEmpty()) {
                toaster.show("没想出来，手动写标签吧", ToastType.Info)
            } else {
                editTags = normalizeStickerTags(listOf(editTags) + suggested).joinToString("、")
            }
        }
    }

    val allTags = remember(index) {
        index.stickers.flatMap { it.tags }.distinct().sorted()
    }
    LaunchedEffect(allTags, selectedTag) {
        if (selectedTag != null && selectedTag !in allTags) selectedTag = null
    }
    val shown = remember(index, query, selectedTag) {
        index.stickers
            .filter { s ->
                (selectedTag == null || s.tags.any { it.equals(selectedTag, ignoreCase = true) }) &&
                    s.matchesQuery(query)
            }
            .sortedByDescending { it.createdAt }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("表情包") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MoonlightTonalButton(
                    onClick = { imagePicker.launch("image/*") },
                    enabled = !importing,
                ) {
                    Icon(HugeIcons.Image01, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("导入图片")
                }
                MoonlightTonalButton(
                    onClick = { folderPicker.launch(null) },
                    enabled = !importing,
                ) {
                    Icon(HugeIcons.Folder01, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("导入文件夹")
                }
                if (importing) {
                    MoonlightCircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }

            MoonlightOutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp),
                placeholder = { Text("搜名字或标签") },
                leadingIcon = { Icon(HugeIcons.Search01, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        MoonlightIconButtonCompat(onClick = { query = "" }) {
                            Icon(HugeIcons.Cancel01, contentDescription = "清空")
                        }
                    }
                },
                singleLine = true,
            )

            if (allTags.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MoonlightFilterChip(
                        selected = selectedTag == null,
                        onClick = { selectedTag = null },
                        label = { Text("全部") },
                    )
                    allTags.forEach { tag ->
                        MoonlightFilterChip(
                            selected = selectedTag == tag,
                            onClick = { selectedTag = if (selectedTag == tag) null else tag },
                            label = { Text(tag) },
                        )
                    }
                }
            }

            if (shown.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (index.stickers.isEmpty()) "表情库还是空的\n点上面的按钮，导入几张表情图或整个文件夹"
                        else "没找到匹配的表情",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = 8.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(shown.size, key = { shown[it].id }) { i ->
                        val sticker = shown[i]
                        val preview = remember(sticker.id, sticker.thumbFileName) {
                            StickerStore.previewFile(context, sticker)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable { viewing = sticker }
                                .padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            AsyncImage(
                                model = preview,
                                contentDescription = sticker.name,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(12.dp)),
                                contentScale = ContentScale.Fit,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = sticker.name,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    viewing?.let { sticker ->
        val preview = StickerStore.previewFile(context, sticker)
        Dialog(onDismissRequest = { viewing = null }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AsyncImage(
                        model = preview,
                        contentDescription = sticker.name,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp),
                        contentScale = ContentScale.Fit,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(sticker.name, style = MaterialTheme.typography.titleMedium)
                    if (sticker.tags.isNotEmpty()) {
                        Text(
                            text = sticker.tags.joinToString("、"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "用过 ${sticker.useCount} 次",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        MoonlightTextButtonCompat(onClick = { sendToChat(sticker) }) { Text("发给他") }
                        MoonlightTextButtonCompat(onClick = { startEdit(sticker) }) { Text("编辑") }
                        MoonlightTextButtonCompat(onClick = { deleteSticker(sticker) }) { Text("删除") }
                    }
                    MoonlightTextButtonCompat(onClick = { viewing = null }) { Text("关闭") }
                }
            }
        }
    }

    editing?.let { sticker ->
        MoonlightAlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("编辑表情") },
            text = {
                Column {
                    MoonlightOutlinedTextField(
                        value = editName,
                        onValueChange = { editName = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("名字") },
                        singleLine = true,
                    )
                    Spacer(Modifier.height(8.dp))
                    MoonlightOutlinedTextField(
                        value = editTags,
                        onValueChange = { editTags = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("标签（用、或逗号分隔）") },
                    )
                    if (StickerTaggers.current() != null) {
                        MoonlightTextButtonCompat(
                            onClick = { suggestTags(sticker) },
                            enabled = !suggesting,
                        ) {
                            Text(if (suggesting) "想标签中…" else "让它帮我想标签")
                        }
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = { saveEdit(sticker) }) { Text("保存") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { editing = null }) { Text("取消") }
            },
        )
    }
}
