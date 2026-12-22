package me.rerere.rikkahub.ui.pages.moments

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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.ai.UsageSource
import me.rerere.rikkahub.data.ai.UsageTag
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import me.rerere.rikkahub.data.moments.MomentPost
import me.rerere.rikkahub.data.moments.MomentsStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

private fun formatMomentTime(createdAt: Long): String {
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(createdAt).atZone(zone)
    val now = LocalDate.now(zone)
    val date = time.toLocalDate()
    val hm = "%02d:%02d".format(time.hour, time.minute)
    return when {
        date == now -> "今天 $hm"
        date == now.minusDays(1) -> "昨天 $hm"
        date.year == now.year -> "%d月%d日 %02d:%02d".format(date.monthValue, date.dayOfMonth, time.hour, time.minute)
        else -> "%d年%d月%d日 %02d:%02d".format(date.year, date.monthValue, date.dayOfMonth, time.hour, time.minute)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MomentsPage() {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val settingsStore: SettingsStore = koinInject()
    val providerManager: ProviderManager = koinInject()
    val usageRecorder: UsageRecorder = koinInject()

    var state by remember { mutableStateOf(MomentsStore.load(context)) }
    var generating by remember { mutableStateOf(false) }
    var showComposer by remember { mutableStateOf(false) }
    var posting by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf("") }
    var draftImages by remember { mutableStateOf(listOf<String>()) }
    var composerError by remember { mutableStateOf<String?>(null) }
    var viewingImage by remember { mutableStateOf<String?>(null) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val rel = withContext(Dispatchers.IO) {
                    runCatching { MomentsStore.importImage(context, uri) }.getOrNull()
                }
                if (rel != null) {
                    draftImages = (draftImages + rel).distinct().take(MomentsStore.MAX_IMAGES)
                } else {
                    toaster.show("这张图片没能加进来，换一张试试", ToastType.Error)
                }
            }
        }
    }

    fun launchHimPost() {
        if (generating) return
        val settings = settingsStore.settingsFlow.value
        if (settings.getCurrentChatModel() == null) {
            toaster.show("还没有可用的聊天模型，请先到设置里选一个模型", ToastType.Warning)
            return
        }
        generating = true
        scope.launch {
            runCatching {
                val text = generateHimMomentText(
                    settings = settings,
                    providerManager = providerManager,
                    usageRecorder = usageRecorder,
                    posts = MomentsStore.load(context).posts,
                )
                val saved = MomentsStore.addPost(context, MomentsStore.AUTHOR_HIM, text)
                    ?: error("内容为空")
                saved
            }.onSuccess {
                state = MomentsStore.load(context)
                toaster.show("先生发了一条朋友圈", ToastType.Success)
            }.onFailure {
                toaster.show("没能发出来：${it.message?.take(60) ?: "未知错误"}", ToastType.Error)
            }
            generating = false
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("朋友圈") },
                navigationIcon = { BackButton() },
                actions = {
                    TextButton(
                        onClick = { launchHimPost() },
                        enabled = !generating,
                    ) {
                        if (generating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("在写…")
                        } else {
                            Text("让他发一条")
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    draftText = ""
                    draftImages = emptyList()
                    composerError = null
                    showComposer = true
                },
                icon = { Icon(HugeIcons.Add01, contentDescription = null) },
                text = { Text("发一条") },
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        if (state.posts.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("朋友圈还是空的", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.size(8.dp))
                Text(
                    "先点右下角写一条，或者点上面的「让他发一条」。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = innerPadding.calculateTopPadding() + 16.dp,
                    bottom = innerPadding.calculateBottomPadding() + 96.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.posts.asReversed(), key = { it.id }) { post ->
                    MomentCard(
                        post = post,
                        onLike = {
                            val updated = MomentsStore.toggleLike(context, post.id)
                            if (updated == null) {
                                toaster.show("这条朋友圈已经找不到了", ToastType.Warning)
                            }
                            state = MomentsStore.load(context)
                        },
                        onImageClick = { rel -> viewingImage = rel },
                    )
                }
            }
        }
    }

    if (showComposer) {
        AlertDialog(
            onDismissRequest = { if (!posting) showComposer = false },
            shape = RoundedCornerShape(28.dp),
            title = { Text("发一条朋友圈") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it.take(MomentsStore.MAX_TEXT_LENGTH) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("想说的话") },
                        placeholder = { Text("今天想记下点什么…") },
                        minLines = 3,
                        maxLines = 6,
                        shape = RoundedCornerShape(16.dp),
                    )
                    if (draftImages.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            draftImages.forEach { rel ->
                                Box(Modifier.size(56.dp)) {
                                    AsyncImage(
                                        model = File(context.filesDir, rel),
                                        contentDescription = "选中的图片",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(56.dp)
                                            .clip(RoundedCornerShape(12.dp)),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surface)
                                            .clickable {
                                                draftImages = draftImages.filter { it != rel }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("×", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = {
                            imagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = draftImages.size < MomentsStore.MAX_IMAGES && !posting,
                    ) {
                        Text("添加图片（${draftImages.size}/${MomentsStore.MAX_IMAGES}）")
                    }
                    composerError?.let { message ->
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        "最多 ${MomentsStore.MAX_TEXT_LENGTH} 字、${MomentsStore.MAX_IMAGES} 张图。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (posting) return@TextButton
                        if (draftText.isBlank() && draftImages.isEmpty()) {
                            composerError = "写句话或放张图再发"
                            return@TextButton
                        }
                        posting = true
                        composerError = null
                        val text = draftText
                        val images = draftImages
                        scope.launch {
                            val saved = withContext(Dispatchers.IO) {
                                runCatching {
                                    MomentsStore.addPost(
                                        context = context,
                                        author = MomentsStore.AUTHOR_ME,
                                        text = text,
                                        images = images,
                                    )
                                }.getOrNull()
                            }
                            posting = false
                            if (saved == null) {
                                composerError = "没保存成功，请稍后再试"
                            } else {
                                state = MomentsStore.load(context)
                                showComposer = false
                                draftText = ""
                                draftImages = emptyList()
                                toaster.show("已发到朋友圈", ToastType.Success)
                            }
                        }
                    },
                    enabled = !posting,
                ) {
                    Text(if (posting) "发出中…" else "发出")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showComposer = false },
                    enabled = !posting,
                ) {
                    Text("先不发")
                }
            },
        )
    }

    viewingImage?.let { rel ->
        Dialog(onDismissRequest = { viewingImage = null }) {
            Card(shape = RoundedCornerShape(24.dp)) {
                AsyncImage(
                    model = File(context.filesDir, rel),
                    contentDescription = "朋友圈图片",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(24.dp))
                        .clickable { viewingImage = null },
                )
            }
        }
    }
}

@Composable
private fun MomentCard(
    post: MomentPost,
    onLike: () -> Unit,
    onImageClick: (String) -> Unit,
) {
    val context = LocalContext.current
    val isHim = post.author == MomentsStore.AUTHOR_HIM
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (isHim) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.tertiaryContainer
                            }
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (isHim) "先" else "诉",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (isHim) "先生" else "诉诉",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        formatMomentTime(post.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (post.text.isNotEmpty()) {
                Text(post.text, style = MaterialTheme.typography.bodyMedium)
            }
            if (post.images.isNotEmpty()) {
                if (post.images.size == 1) {
                    AsyncImage(
                        model = File(context.filesDir, post.images.first()),
                        contentDescription = "朋友圈图片",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 10f)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onImageClick(post.images.first()) },
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        post.images.chunked(2).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { rel ->
                                    AsyncImage(
                                        model = File(context.filesDir, rel),
                                        contentDescription = "朋友圈图片",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .weight(1f)
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable { onImageClick(rel) },
                                    )
                                }
                                if (row.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onLike) {
                    Text(if (post.likedByMe) "已赞 · ${post.likes}" else "赞 · ${post.likes}")
                }
            }
        }
    }
}

private fun buildHimMomentPrompt(posts: List<MomentPost>): String = buildString {
    appendLine("你是「先生」，正在给你和「诉诉」（她）之间的小朋友圈写一条动态。")
    appendLine("用第一人称、口语、自然一点，1 到 3 句，40 到 120 字；像平常说话，不要标题、不要堆 emoji、不要用引号把整句包起来。")
    appendLine("不要编造具体发生过的对话，不要提到自己是 AI，也不要向用户要回复。")
    appendLine("只输出这条朋友圈的正文，其他什么都不要写。")
    if (posts.isNotEmpty()) {
        appendLine()
        appendLine("最近的朋友圈（只用来保持语气一致，不要照抄，也不要重复）：")
        posts.takeLast(5).forEach { post ->
            val who = if (post.author == MomentsStore.AUTHOR_ME) "诉诉" else "先生"
            appendLine("- $who：${post.text.replace('\n', ' ').take(80)}")
        }
    }
}

private suspend fun generateHimMomentText(
    settings: Settings,
    providerManager: ProviderManager,
    usageRecorder: UsageRecorder,
    posts: List<MomentPost>,
): String {
    val model = settings.getCurrentChatModel()
        ?: error("还没有可用的聊天模型，请先到设置里选一个模型")
    val provider = model.findProvider(settings.providers)
        ?: error("找不到这个模型所属的供应商配置")
    val assistant = settings.getCurrentAssistant()
    val providerHandler = usageRecorder.wrap(
        providerManager.getProviderByType(provider),
        UsageTag(source = UsageSource.CHAT, assistantId = assistant.id),
    )
    val result = withContext(Dispatchers.IO) {
        providerHandler.generateText(
            providerSetting = provider,
            messages = listOf(UIMessage.user(buildHimMomentPrompt(posts))),
            params = backgroundTextGenerationParams(model, Uuid.random()),
        )
    }
    return result.message.toText().trim().trim('"', '“', '”', '「', '」')
}
