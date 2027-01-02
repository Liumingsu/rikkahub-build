package me.rerere.rikkahub.ui.pages.gallery

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.uuid.Uuid
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.ImageAdd01
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity
import me.rerere.rikkahub.data.gallery.GalleryImport
import me.rerere.rikkahub.data.gallery.GalleryImportResult
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.repository.FilesRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightCircularProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilterChip
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButtonCompat
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

private enum class GalleryFilter(val label: String, val folder: String?) {
    All("全部", null),
    His("他留的", "his"),
    Mine("我发的", "upload"),
    Made("创作的", "media_creation"),
    Tools("工具", "tool_outputs"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryPage() {
    val context = LocalContext.current
    val repository: FilesRepository = koinInject()
    val chatService: ChatService = koinInject()
    val conversationRepository: me.rerere.rikkahub.data.repository.ConversationRepository = koinInject()
    val settingsStore: me.rerere.rikkahub.data.datastore.SettingsStore = koinInject()
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var filter by remember { mutableStateOf(GalleryFilter.All) }
    var viewing by remember { mutableStateOf<ManagedFileEntity?>(null) }
    var hisUrls by remember { mutableStateOf<Set<String>>(emptySet()) }
    var exportNote by remember { mutableStateOf("") }
    var composing by remember { mutableStateOf<ManagedFileEntity?>(null) }
    var draft by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var groupByFolder by remember { mutableStateOf(false) }

    fun showToast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    // 从手机添加图片：系统选图（单张），复制到 filesDir/gallery_imported/ 并写索引
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !importing) {
            importing = true
            scope.launch {
                val result = runCatching { GalleryImport.importUri(context, uri) }
                    .getOrElse { e -> GalleryImportResult.Failed(e.message ?: "未知错误") }
                importing = false
                when (result) {
                    is GalleryImportResult.Added -> {
                        // 切回「全部」，免得当前筛选下看不到刚加的图
                        filter = GalleryFilter.All
                        showToast("已添加到相册")
                    }
                    is GalleryImportResult.Failed -> showToast("添加失败：${result.reason}")
                }
            }
        }
    }

    // 他发过的图：扫最近的对话，只认 assistant 那一侧
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching {
                val assistantId = settingsStore.settingsFlow.value.assistantId
                val convs = conversationRepository.getRecentConversations(assistantId, 120)
                val urls = mutableSetOf<String>()
                convs.forEach { conv ->
                    conv.currentMessages.forEach { msg ->
                        if (msg.role == MessageRole.ASSISTANT) {
                            msg.parts.filterIsInstance<UIMessagePart.Image>().forEach { part ->
                                urls.add(part.url)
                            }
                        }
                    }
                }
                hisUrls = urls
            }
        }
    }

    // 从手机添加的图：单独一份索引，不进聊天附件查询
    val importedIndex by GalleryImport.state().collectAsState()
    LaunchedEffect(Unit) {
        GalleryImport.ensureLoaded(context)
    }

    val images by remember { repository.listImages() }
        .collectAsState(initial = emptyList<ManagedFileEntity>())

    val imported = remember(importedIndex, context) {
        GalleryImport.asGalleryEntities(context, importedIndex)
    }

    val shown = remember(images, imported, filter, hisUrls) {
        val merged = (images + imported).sortedByDescending { it.createdAt }
        when (filter.folder) {
            null -> merged
            "his" -> merged.filter { entity ->
                hisUrls.contains(File(context.filesDir, entity.relativePath).toUri().toString())
            }
            else -> merged.filter { it.folder == filter.folder }
        }
    }

    // 按月或按来源分节
    val sections = remember(shown, groupByFolder) {
        if (groupByFolder) {
            val labels = mapOf(
                "upload" to "我发的",
                "his" to "他留的",
                "chat" to "聊天里的",
                "media_creation" to "创作的",
                "tool_outputs" to "工具",
                "gallery_imported" to "从手机添加",
            )
            shown.groupBy { entity -> labels[entity.folder] ?: entity.folder.ifBlank { "其他" } }.toList()
        } else {
            val fmt = DateTimeFormatter.ofPattern("yyyy 年 M 月")
            shown.groupBy { entity ->
                Instant.ofEpochMilli(entity.createdAt)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate()
                    .format(fmt)
            }.toList()
        }
    }

    fun sendToHim(entity: ManagedFileEntity, text: String) {
        val convId = GamePrefs.lastConversationId(context) ?: return
        val file = File(context.filesDir, entity.relativePath)
        if (!file.exists()) return
        val id = runCatching { Uuid.parse(convId) }.getOrNull() ?: return
        val parts = buildList {
            val said = text.trim()
            if (said.isNotEmpty()) add(UIMessagePart.Text(said))
            add(UIMessagePart.Image(url = file.toUri().toString()))
        }
        scope.launch {
            chatService.sendMessage(id, parts)
        }
        draft = ""
        composing = null
        viewing = null
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("相册") },
                navigationIcon = { BackButton() },
                actions = {
                    if (importing) {
                        MoonlightCircularProgressIndicator(
                            modifier = Modifier.padding(end = 12.dp).size(22.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        MoonlightIconButtonCompat(onClick = {
                            imagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }) {
                            Icon(
                                imageVector = HugeIcons.ImageAdd01,
                                contentDescription = "从手机添加图片",
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GalleryFilter.entries.forEach { f ->
                    MoonlightFilterChip(
                        selected = filter == f,
                        onClick = { filter = f },
                        label = { Text(f.label) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "分组",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MoonlightFilterChip(
                    selected = !groupByFolder,
                    onClick = { groupByFolder = false },
                    label = { Text("按月") },
                )
                MoonlightFilterChip(
                    selected = groupByFolder,
                    onClick = { groupByFolder = true },
                    label = { Text("按来源") },
                )
            }

            if (shown.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            HugeIcons.Image01,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        )
                        Text(
                            "还没有图",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "聊天里发的图、创作出来的图，或点右上角从手机添加的图，都会进这里",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        )
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    sections.forEach { (month, list) ->
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                "$month · ${list.size} 张",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 2.dp),
                            )
                        }
                        items(list.size) { i ->
                            val entity = list[i]
                            val file = remember(entity.id) {
                                File(context.filesDir, entity.relativePath)
                            }
                            AsyncImage(
                                model = file,
                                contentDescription = entity.displayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                    .clickable { viewing = entity },
                            )
                        }
                    }
                }
            }
        }
    }

    viewing?.let { entity ->
        val file = remember(entity.id) { File(context.filesDir, entity.relativePath) }
        Dialog(onDismissRequest = { viewing = null }) {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    AsyncImage(
                        model = file,
                        contentDescription = entity.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(16.dp)),
                    )
                    Text(
                        entity.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp, start = 4.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        MoonlightTextButtonCompat(onClick = {
                            val target = File(context.filesDir, entity.relativePath)
                            scope.launch {
                                val r = withContext(Dispatchers.IO) {
                                    me.rerere.rikkahub.data.gallery.GalleryExport
                                        .export(context, target, entity.displayName)
                                }
                                exportNote = r.getOrElse { it.message ?: "存不进去" }
                            }
                        }) { Text("存到相册") }
                        MoonlightTextButtonCompat(onClick = { viewing = null }) { Text("关掉") }
                        MoonlightTextButtonCompat(onClick = {
                            draft = ""
                            composing = entity
                        }) { Text("跟他说说这张") }
                    }
                }
            }
        }
    }

    composing?.let { entity ->
        val file = remember(entity.id) { File(context.filesDir, entity.relativePath) }
        Dialog(onDismissRequest = { composing = null }) {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    AsyncImage(
                        model = file,
                        contentDescription = entity.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1.4f)
                            .clip(RoundedCornerShape(16.dp)),
                    )
                    MoonlightOutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        placeholder = { Text("想跟他说点什么") },
                        minLines = 2,
                        shape = RoundedCornerShape(16.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        MoonlightTextButtonCompat(onClick = { composing = null }) { Text("算了") }
                        MoonlightTextButtonCompat(
                            onClick = { sendToHim(entity, draft) },
                        ) { Text("发给他") }
                    }
                }
            }
        }
    }
}
