package me.rerere.rikkahub.ui.pages.moments

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.rikkahub.data.moments.MomentComment
import me.rerere.rikkahub.data.moments.MomentPost
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.toast.ToastType
import org.koin.androidx.compose.koinViewModel
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightCircularProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightExtendedFAB
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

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

private fun actorName(actor: String): String = when (actor) {
    MomentsVM.AUTHOR_HIM -> "先生"
    MomentsVM.AUTHOR_ME -> "诉诉"
    else -> actor
}

private fun actorGlyph(actor: String): String = when (actor) {
    MomentsVM.AUTHOR_HIM -> "先"
    MomentsVM.AUTHOR_ME -> "诉"
    else -> "·"
}

/** 按作者区分名字/描边配色：先生用主色（暖金/墨），诉诉用第三色（紫/暖棕），都取自主题，深浅色自适应。 */
@Composable
private fun actorColor(actor: String): Color = when (actor) {
    MomentsVM.AUTHOR_HIM -> MaterialTheme.colorScheme.primary
    MomentsVM.AUTHOR_ME -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun ActorAvatar(actor: String, size: Dp) {
    val container = when (actor) {
        MomentsVM.AUTHOR_HIM -> MaterialTheme.colorScheme.primaryContainer
        MomentsVM.AUTHOR_ME -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when (actor) {
        MomentsVM.AUTHOR_HIM -> MaterialTheme.colorScheme.onPrimaryContainer
        MomentsVM.AUTHOR_ME -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = actorGlyph(actor),
            color = contentColor,
            style = if (size >= 32.dp) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MomentsPage() {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val vm: MomentsVM = koinViewModel()
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val ui by vm.ui.collectAsStateWithLifecycle()

    LaunchedEffect(assistantId) { vm.setAssistantId(assistantId) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    LaunchedEffect(vm) {
        vm.events.collect { event ->
            when (event) {
                is MomentsEvent.Toast -> toaster.show(
                    event.message,
                    when (event.type) {
                        MomentsToastType.Success -> ToastType.Success
                        MomentsToastType.Warning -> ToastType.Warning
                        MomentsToastType.Error -> ToastType.Error
                    },
                )
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            vm.importImage(uri)
        }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AssistantScopeBar(
                settings = settings,
                selectedAssistantId = assistantId,
                onSelectAssistant = { scopeState.value = it },
                label = "正在查看朋友圈",
            )
            LargeFlexibleTopAppBar(
                title = { Text("朋友圈") },
                navigationIcon = { BackButton() },
                actions = {
                    MoonlightTextButtonCompat(
                        onClick = { vm.generateHimPost() },
                        enabled = !ui.generating,
                    ) {
                        if (ui.generating) {
                            MoonlightCircularProgressIndicator(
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
                colors = MoonlightTopBarColors,
            )
        },
        floatingActionButton = {
            MoonlightExtendedFAB(
                onClick = { vm.openComposer() },
                icon = { Icon(HugeIcons.Add01, contentDescription = null) },
                text = { Text("发一条") },
            )
        },
        containerColor = Color.Transparent,
    ) { innerPadding ->
        if (ui.posts.isEmpty()) {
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
                    "这里只有你和先生能看到。先点右下角写一条，或者点上面的「让他发一条」。",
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
                items(ui.posts.asReversed(), key = { it.id }) { post ->
                    MomentCard(
                        post = post,
                        commentState = ui.comments,
                        onLike = { vm.toggleMyLike(post.id) },
                        onDelete = { vm.requestDelete(post) },
                        onImageClick = { rel -> vm.showImage(rel) },
                        onToggleComment = { vm.toggleComment(post.id) },
                        onCommentDraftChange = { value -> vm.updateCommentDraft(post.id, value) },
                        onReply = { commentId -> vm.replyToComment(post.id, commentId) },
                        onClearReply = { vm.clearReplyTarget(post.id) },
                        onSendComment = { vm.sendComment(post.id) },
                        onToggleThread = { rootId -> vm.toggleThread(post.id, rootId) },
                    )
                }
            }
        }
    }

    if (ui.composerVisible) {
        MoonlightAlertDialog(
            onDismissRequest = { vm.dismissComposer() },
            title = { Text("发一条朋友圈") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MoonlightOutlinedTextField(
                        value = ui.draftText,
                        onValueChange = { vm.updateDraftText(it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("想说的话") },
                        placeholder = { Text("今天想记下点什么…") },
                        minLines = 3,
                        maxLines = 6,
                        shape = RoundedCornerShape(16.dp),
                    )
                    if (ui.draftImages.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ui.draftImages.forEach { rel ->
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
                                                vm.removeDraftImage(rel)
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("×", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                    MoonlightTextButtonCompat(
                        onClick = {
                            imagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = ui.draftImages.size < MomentsVM.MAX_IMAGES && !ui.posting,
                    ) {
                        Text("添加图片（${ui.draftImages.size}/${MomentsVM.MAX_IMAGES}）")
                    }
                    ui.composerError?.let { message ->
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        "最多 ${MomentsVM.MAX_TEXT_LENGTH} 字、${MomentsVM.MAX_IMAGES} 张图。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = { vm.submitPost() },
                    enabled = !ui.posting,
                ) {
                    Text(if (ui.posting) "发出中…" else "发出")
                }
            },
            dismissButton = {
                MoonlightTextButtonCompat(
                    onClick = { vm.dismissComposer() },
                    enabled = !ui.posting,
                ) {
                    Text("先不发")
                }
            },
        )
    }

    ui.pendingDelete?.let { target ->
        MoonlightAlertDialog(
            onDismissRequest = { vm.dismissDelete() },
            title = { Text("删掉这条朋友圈？") },
            text = {
                Text(
                    if (target.author == MomentsVM.AUTHOR_HIM) {
                        "这是先生发的动态。删掉之后就找不回来了，下面的评论和图片也会一起删掉。"
                    } else {
                        "删掉之后就找不回来了，下面的评论和图片也会一起删掉。"
                    }
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = { vm.confirmDelete() },
                    enabled = !ui.deleting,
                ) {
                    Text("删掉", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                MoonlightTextButtonCompat(
                    onClick = { vm.dismissDelete() },
                    enabled = !ui.deleting,
                ) {
                    Text("留着")
                }
            },
        )
    }

    ui.viewingImage?.let { rel ->
        Dialog(onDismissRequest = { vm.dismissImage() }) {
            Card(shape = RoundedCornerShape(24.dp)) {
                AsyncImage(
                    model = File(context.filesDir, rel),
                    contentDescription = "朋友圈图片",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(24.dp))
                        .clickable { vm.dismissImage() },
                )
            }
        }
    }
}

@Composable
private fun MomentCard(
    post: MomentPost,
    commentState: MomentsCommentUiState,
    onLike: () -> Unit,
    onDelete: () -> Unit,
    onImageClick: (String) -> Unit,
    onToggleComment: () -> Unit,
    onCommentDraftChange: (String) -> Unit,
    onReply: (String) -> Unit,
    onClearReply: () -> Unit,
    onSendComment: () -> Unit,
    onToggleThread: (String) -> Unit,
) {
    val context = LocalContext.current
    val commentOpen = post.id in commentState.openPostIds
    val replyTargetId = commentState.replyTargets[post.id]
    val commentDraft = commentState.drafts[post.id].orEmpty()
    val expandedThreads = commentState.expandedThreads[post.id].orEmpty()
    val sendingComment = post.id in commentState.sendingPostIds

    val isHim = post.author == MomentsVM.AUTHOR_HIM
    val likedByMe = post.isLikedBy(MomentsVM.AUTHOR_ME)
    val likeActors = listOf(MomentsVM.AUTHOR_ME, MomentsVM.AUTHOR_HIM).filter { it in post.likedBy }
    val threads = remember(post.comments) { buildCommentThreads(post.comments) }
    val replyTargetComment = replyTargetId?.let { id -> post.comments.firstOrNull { it.id == id } }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (isHim) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
            } else {
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.22f)
            },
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
                ActorAvatar(actor = post.author, size = 38.dp)
                Column(Modifier.weight(1f)) {
                    Text(
                        actorName(post.author),
                        style = MaterialTheme.typography.titleSmall,
                        color = actorColor(post.author),
                    )
                    Text(
                        formatMomentTime(post.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (post.text.isNotEmpty()) {
                Text(
                    post.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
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

            // 操作行：赞只用诉诉身份切换；删除走确认弹窗。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                MoonlightTextButtonCompat(onClick = onLike) {
                    Text(
                        text = if (likedByMe) "已赞 · ${post.likeCount}" else "赞 · ${post.likeCount}",
                        color = if (likedByMe) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = if (likedByMe) FontWeight.SemiBold else null,
                    )
                }
                MoonlightTextButtonCompat(onClick = onToggleComment) {
                    Text(
                        text = if (commentOpen) {
                            if (replyTargetComment != null) "取消回复" else "取消评论"
                        } else {
                            "评论 · ${post.comments.size}"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                MoonlightTextButtonCompat(onClick = onDelete) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            }

            // 点赞与评论放在同一块柔和的内嵌底上，像一页小留言板。
            if (post.likeCount > 0 || threads.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (post.likeCount > 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            likeActors.forEach { actor ->
                                ActorAvatar(actor = actor, size = 20.dp)
                            }
                            val names = likeActors.joinToString("、") { actorName(it) }
                            val summary = buildString {
                                if (names.isNotEmpty()) append("$names 赞了")
                                if (post.legacyLikes > 0) {
                                    if (isNotEmpty()) append(" · ")
                                    append("早先的 ${post.legacyLikes} 个赞")
                                }
                            }
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    if (threads.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            threads.forEach { thread ->
                                val rootId = thread.root.id
                                val rootReplyTarget = thread.root.replyTo?.let { targetId ->
                                    post.comments.firstOrNull { it.id == targetId }
                                }
                                CommentRow(
                                    comment = thread.root,
                                    replyTarget = rootReplyTarget,
                                    nested = false,
                                    onReply = { onReply(thread.root.id) },
                                )
                                if (thread.replies.isNotEmpty()) {
                                    val expanded = rootId in expandedThreads
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 34.dp),
                                    ) {
                                        MoonlightTextButtonCompat(onClick = { onToggleThread(rootId) }) {
                                            Text(
                                                text = if (expanded) "收起回复" else "展开 ${thread.replies.size} 条回复",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                    if (expanded) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                                .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            thread.replies.forEach { reply ->
                                                val target = reply.replyTo?.let { targetId ->
                                                    post.comments.firstOrNull { it.id == targetId }
                                                }
                                                CommentRow(
                                                    comment = reply,
                                                    replyTarget = target,
                                                    nested = true,
                                                    onReply = { onReply(reply.id) },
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

            if (commentOpen) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    replyTargetComment?.let { target ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f))
                                .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "回复 ${actorName(target.author)}：${target.text}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            MoonlightTextButtonCompat(onClick = onClearReply) {
                                Text("换一条", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MoonlightOutlinedTextField(
                            value = commentDraft,
                            onValueChange = onCommentDraftChange,
                            modifier = Modifier.weight(1f),
                            placeholder = {
                                Text(
                                    if (replyTargetComment != null) {
                                        "回复 ${actorName(replyTargetComment.author)}…"
                                    } else {
                                        "说点什么…"
                                    }
                                )
                            },
                            shape = RoundedCornerShape(14.dp),
                            maxLines = 4,
                            enabled = !sendingComment,
                        )
                        MoonlightTextButtonCompat(
                            onClick = onSendComment,
                            enabled = !sendingComment && commentDraft.isNotBlank(),
                        ) {
                            Text(if (sendingComment) "发送中…" else if (replyTargetComment != null) "回复" else "发送")
                        }
                    }
                    Text(
                        "评论最多 ${MomentsVM.MAX_COMMENT_LENGTH} 字；回复某条评论会收进楼中楼，点「展开回复」才显示。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun CommentRow(
    comment: MomentComment,
    replyTarget: MomentComment?,
    nested: Boolean,
    onReply: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        ActorAvatar(actor = comment.author, size = if (nested) 24.dp else 28.dp)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    actorName(comment.author),
                    style = MaterialTheme.typography.labelLarge,
                    color = actorColor(comment.author),
                )
                Text(
                    formatMomentTime(comment.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val replyPrefix = replyTarget?.let { "回复 ${actorName(it.author)}：" }.orEmpty()
            Text(
                text = replyPrefix + comment.text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            MoonlightTextButtonCompat(onClick = onReply) {
                Text(
                    "回复",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
