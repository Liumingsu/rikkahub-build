package me.rerere.rikkahub.ui.pages.rolephone

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Eye
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.Message02
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Time02
import me.rerere.rikkahub.data.rolephone.RolePhoneContent
import me.rerere.rikkahub.data.rolephone.RolePhoneStore
import me.rerere.rikkahub.ui.pages.homestead.sceneArt
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import me.rerere.rikkahub.ui.components.moonlight.moonlightGlass

private val ROLE_PHONE_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm")

private val ROLE_PHONE_DATE_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)

private val ROLE_PHONE_UPDATED_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)

private fun formatRolePhoneUpdatedAt(millis: Long): String =
    runCatching {
        Instant.ofEpochMilli(millis)
            .atZone(ZoneId.systemDefault())
            .format(ROLE_PHONE_UPDATED_FORMATTER)
    }.getOrDefault("刚刚")

private enum class RolePhoneApp {
    Calls,
    Messages,
    Photos,
}

private fun RolePhoneApp.title(): String = when (this) {
    RolePhoneApp.Calls -> "通话记录"
    RolePhoneApp.Messages -> "短信"
    RolePhoneApp.Photos -> "相册"
}

private fun RolePhoneApp.icon(): ImageVector = when (this) {
    RolePhoneApp.Calls -> HugeIcons.Time02
    RolePhoneApp.Messages -> HugeIcons.Message02
    RolePhoneApp.Photos -> HugeIcons.Image01
}

private fun RolePhoneApp.artName(): String = when (this) {
    RolePhoneApp.Calls -> "icon_calls"
    RolePhoneApp.Messages -> "icon_messages"
    RolePhoneApp.Photos -> "icon_photos"
}

private fun RolePhoneApp.hint(content: RolePhoneContent): String = when (this) {
    RolePhoneApp.Calls -> "共 ${content.calls.size} 条"
    RolePhoneApp.Messages -> "${content.threads.size} 个会话"
    RolePhoneApp.Photos -> "${content.photos.size} 张照片"
}

/**
 * 角色手机入口：先生那一侧的日常，可由先生通过 role_phone 工具更新。
 *
 * 三个小 App 都是本地存档（没有存档时用内置示例），不联网；页面不写回任何聊天或相册。
 */
@Composable
fun RolePhonePage() {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val content by RolePhoneStore.contentFlow(assistantId).collectAsStateWithLifecycle()
    AssistantScopeBar(settings = settings, selectedAssistantId = assistantId, onSelectAssistant = { scopeState.value = it })
    LifecycleResumeEffect(assistantId) {
        RolePhoneStore.refresh(context, assistantId)
        onPauseOrDispose {}
    }
    var openApp by rememberSaveable { mutableStateOf<RolePhoneApp?>(null) }
    val hazeState = rememberHazeState()

    BackHandler(enabled = openApp != null) {
        openApp = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .hazeSource(hazeState),
    ) {
        when (openApp) {
            RolePhoneApp.Calls -> RolePhoneCallsPage(
                content = content,
                onBack = { openApp = null },
            )
            RolePhoneApp.Messages -> RolePhoneMessagesPage(
                content = content,
                onBack = { openApp = null },
            )
            RolePhoneApp.Photos -> RolePhonePhotosPage(
                content = content,
                onBack = { openApp = null },
            )
            null -> RolePhoneHome(
                content = content,
                hazeState = hazeState,
                onOpen = { openApp = it },
            )
        }
    }
}

@Composable
private fun RolePhoneHome(
    content: RolePhoneContent,
    hazeState: HazeState,
    onOpen: (RolePhoneApp) -> Unit,
) {
    val context = LocalContext.current
    val bgArt = remember { sceneArt(context, "bg_rolephone") }
    val scheme = MaterialTheme.colorScheme
    val wallpaper = remember(scheme.primaryContainer, scheme.surface, scheme.tertiaryContainer) {
        Brush.verticalGradient(
            colors = listOf(
                scheme.primaryContainer,
                scheme.surface,
                scheme.tertiaryContainer.copy(alpha = 0.9f),
            ),
        )
    }
    Box(modifier = Modifier.fillMaxSize()) {
        if (bgArt != null) {
            Image(
                bitmap = bgArt,
                contentDescription = "角色手机背景",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFF6EFE0).copy(alpha = 0.45f)),
            )
        } else {
            Box(modifier = Modifier.fillMaxSize().background(wallpaper))
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { RolePhoneStatusRow() }
            item { RolePhoneClock(onArt = bgArt != null) }
            item { RolePhoneOwnerCard(content, hazeState) }
            item { RolePhoneAppGrid(content, onOpen) }
            item { RolePhoneRecentCard(content, onOpen) }
            item {
                Text(
                    text = "这些记录存在本机，先生可以更新；不会改动聊天或相册。",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (bgArt != null) Color(0xFF5B4A34)
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun RolePhoneStatusRow() {
    val context = LocalContext.current
    val phoneArt = remember { sceneArt(context, "icon_phone") }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = HugeIcons.Eye,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "可更新",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (phoneArt != null) {
                    Image(
                        bitmap = phoneArt,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Icon(
                        imageVector = HugeIcons.SmartPhone01,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "不联网",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RolePhoneClock(onArt: Boolean = false) {
    val now by produceState(initialValue = LocalDateTime.now()) {
        while (true) {
            delay(1_000L)
            value = LocalDateTime.now()
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = now.format(ROLE_PHONE_TIME_FORMATTER),
            style = MaterialTheme.typography.displayLarge,
            fontWeight = FontWeight.Light,
            color = if (onArt) Color(0xFF4A3B2E) else Color.Unspecified,
            maxLines = 1,
        )
        Text(
            text = now.format(ROLE_PHONE_DATE_FORMATTER),
            style = MaterialTheme.typography.bodyLarge,
            color = if (onArt) Color(0xFF5B4A34) else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RolePhoneOwnerCard(content: RolePhoneContent, hazeState: HazeState) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .moonlightGlass(hazeState = hazeState, shape = RoundedCornerShape(28.dp)),
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Text(
                text = "${content.ownerName}的手机",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "从${content.ownerName}那侧看到的一小段日常：通话、短信和相册。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (content.status.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "状态：${content.status}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (content.note.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "签名：${content.note}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (content.updatedAt > 0L) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "上次更新 ${formatRolePhoneUpdatedAt(content.updatedAt)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RolePhoneAppGrid(
    content: RolePhoneContent,
    onOpen: (RolePhoneApp) -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RolePhoneApp.entries.forEach { app ->
            val art = remember(app) { sceneArt(context, app.artName()) }
            Surface(
                onClick = { onOpen(app) },
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                modifier = Modifier.weight(1f),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (art != null) Color.Transparent
                                else MaterialTheme.colorScheme.primaryContainer,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (art != null) {
                            Image(
                                bitmap = art,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                imageVector = app.icon(),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = app.title(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = app.hint(content),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun RolePhoneRecentCard(
    content: RolePhoneContent,
    onOpen: (RolePhoneApp) -> Unit,
) {
    val latestCall = content.calls.firstOrNull()
    val latestThread = content.threads.firstOrNull()
    val latestPhoto = content.photos.firstOrNull()
    if (latestCall == null && latestThread == null && latestPhoto == null) return

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.74f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(vertical = 10.dp)) {
            Text(
                text = "最近",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            latestCall?.let { call ->
                RolePhoneRecentRow(
                    icon = HugeIcons.Time02,
                    artName = "icon_calls",
                    title = "通话 · ${call.name}",
                    summary = "${call.dateLabel} ${call.time}".trim(),
                    onClick = { onOpen(RolePhoneApp.Calls) },
                )
            }
            latestThread?.let { thread ->
                RolePhoneRecentRow(
                    icon = HugeIcons.Message02,
                    artName = "icon_messages",
                    title = "短信 · ${thread.name}",
                    summary = thread.preview,
                    onClick = { onOpen(RolePhoneApp.Messages) },
                )
            }
            latestPhoto?.let { photo ->
                RolePhoneRecentRow(
                    icon = HugeIcons.Image01,
                    artName = "icon_photos",
                    title = "相册 · ${photo.title}",
                    summary = photo.date,
                    onClick = { onOpen(RolePhoneApp.Photos) },
                )
            }
        }
    }
}

@Composable
private fun RolePhoneRecentRow(
    icon: ImageVector,
    title: String,
    summary: String,
    onClick: () -> Unit,
    artName: String? = null,
) {
    val context = LocalContext.current
    val art = remember(artName) { artName?.let { sceneArt(context, it) } }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(
                        if (art != null) Color.Transparent
                        else MaterialTheme.colorScheme.secondaryContainer,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (art != null) {
                    Image(
                        bitmap = art,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = HugeIcons.ArrowRight01,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 角色手机内部页面共用的返回栏。 */
@Composable
internal fun RolePhoneTopBar(
    title: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val backArt = remember { sceneArt(context, "btn_back") }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (backArt != null) {
            Image(
                bitmap = backArt,
                contentDescription = "返回",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(40.dp)
                    .clickable(role = Role.Button, onClick = onBack),
            )
        } else {
            FilledTonalIconButton(
                onClick = onBack,
                shapes = IconButtonDefaults.shapes(),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = CustomColors.listItemColors.containerColor,
                ),
            ) {
                Icon(
                    imageVector = HugeIcons.ArrowLeft01,
                    contentDescription = "返回",
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun RolePhoneEmptyState(message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
