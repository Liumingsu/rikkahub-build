package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.ComponentActivity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Book03
import me.rerere.hugeicons.stroke.Target01
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Home01
import me.rerere.hugeicons.stroke.ChartColumn
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.FolderAdd
import me.rerere.hugeicons.stroke.ImageToVideo
import me.rerere.hugeicons.stroke.InLove
import me.rerere.hugeicons.stroke.LookTop
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.Sorting01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.TransactionHistory
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.activeAssistants
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.NewWindowCompressionMode
import me.rerere.rikkahub.ui.components.ai.AssistantPicker
import me.rerere.rikkahub.ui.components.ui.BackupReminderCard
import me.rerere.rikkahub.ui.components.ui.Greeting
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import androidx.compose.ui.draw.clip
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.ui.toast.ToastType
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.readBooleanPreference
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.modifier.onClick
import me.rerere.rikkahub.ui.pages.home.HomeSkin
import me.rerere.rikkahub.ui.pages.home.homeFlowingEdge
import me.rerere.rikkahub.ui.pages.home.homeSkin
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.findPresetTheme
import me.rerere.rikkahub.ui.theme.findThemeById
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.toDp
import me.rerere.ui.components.Tooltip
import org.koin.core.parameter.parametersOf
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

@Composable
fun ChatDrawerContent(
    navController: Navigator,
    vm: ChatVM,
    settings: Settings,
    current: Conversation,
    darkOverride: Boolean? = null,
) {
    DrawerGlassTheme(darkOverride = darkOverride, settings = settings) { skin ->
        ChatDrawerContentImpl(
            navController = navController,
            vm = vm,
            settings = settings,
            current = current,
            skin = skin,
        )
    }
}

/**
 * 首页右滑抽屉使用的对话抽屉：只读当前助手最近的一条已存在会话，不主动创建空对话。
 *
 * - 用 [ConversationRepository.getRecentConversations] 查最近会话（只读），查不到就展示玻璃占位与底部入口；
 * - 只对已存在的会话 id 创建 [ChatVM]，避免 ChatService 因未知 id 调 createIfMissing 写入空会话；
 * - ChatVM 以会话 id 为 key 缓存在当前 ViewModelStore，关闭抽屉只移除组合、不重复创建，重新打开会复用；
 * - 该函数自带 ModalDrawerSheet 与 300dp 宽度，直接放进 ModalNavigationDrawer 的 drawerContent 即可。
 */
@Composable
fun ChatDrawerContentForHome(
    navController: Navigator,
    darkOverride: Boolean? = null,
) {
    val settings by rememberUserSettingsState()
    val repo = koinInject<ConversationRepository>()
    val assistant = settings.getCurrentAssistant()
    // null = 正在查询；Pair(assistantId, conversation?) = 该助手查询完成（conversation 为 null 表示没有会话）
    var loaded by remember { mutableStateOf<Pair<Uuid, Conversation?>?>(null) }

    LaunchedEffect(assistant.id, settings.init) {
        // rememberUserSettingsState 的首帧是 Settings.dummy()（init = true，助手也是默认占位）。
        // 等真实设置加载完再查，避免拿占位助手去建 ChatVM 而改掉当前助手/污染开头。
        if (settings.init) {
            loaded = null
            return@LaunchedEffect
        }
        loaded = null
        val recent = repo.getRecentConversations(assistant.id, 1).firstOrNull()
        loaded = assistant.id to recent
    }

    val loadedForCurrentAssistant = loaded?.takeIf { it.first == assistant.id }
    val conversation = loadedForCurrentAssistant?.second

    DrawerGlassTheme(darkOverride = darkOverride, settings = settings) { skin ->
        if (conversation != null) {
            val vm: ChatVM = koinViewModel(
                key = "home-drawer-${conversation.id}",
                parameters = { parametersOf(conversation.id.toString()) },
            )
            ChatDrawerContentImpl(
                navController = navController,
                vm = vm,
                settings = settings,
                current = conversation,
                skin = skin,
            )
        } else {
            HomeChatDrawerPlaceholder(
                navController = navController,
                skin = skin,
                loading = loadedForCurrentAssistant == null,
            )
        }
    }
}

/**
 * 抽屉的局部主题：按 [darkOverride]（缺省跟随全局 [LocalDarkMode]）选择首页皮肤与 Material 配色，
 * 这样首页手动切深/浅而系统主题相反时，抽屉里的文字、图标、输入框也保持可读。
 * 当抽屉深浅与全局一致时直接沿用当前 colorScheme（保留动态取色/AMOLED 效果）；不一致时按用户主题重算。
 */
@Composable
private fun DrawerGlassTheme(
    darkOverride: Boolean?,
    settings: Settings,
    content: @Composable (HomeSkin) -> Unit,
) {
    val globalDark = LocalDarkMode.current
    val drawerDark = darkOverride ?: globalDark
    // 抽屉专用中性玻璃：深色走黑灰、浅色走灰白，去掉首页夜蓝/雾蓝玻璃的偏蓝；只派生抽屉，不动首页。
    val skin = remember(drawerDark) { drawerNeutralSkin(homeSkin(drawerDark)) }
    val baseScheme = MaterialTheme.colorScheme
    val drawerScheme = remember(drawerDark, globalDark, baseScheme, settings.themeId, settings.customThemes) {
        if (drawerDark == globalDark) {
            baseScheme
        } else {
            val theme = findThemeById(settings.themeId, settings.customThemes)
                ?: findPresetTheme(settings.themeId)
            theme.getColorScheme(dark = drawerDark)
        }
    }
    CompositionLocalProvider(LocalDarkMode provides drawerDark) {
        MaterialTheme(colorScheme = drawerScheme) {
            content(skin)
        }
    }
}

/**
 * 把首页皮肤派生为抽屉用的中性玻璃皮肤：只替换会透出底色的玻璃填充、描边、高光、图标/文字与流光边字段。
 * 深色是黑灰玻璃（面板 #1C1C1E → #0B0B0D、白色低透明度高光），浅色是中性灰白玻璃（白 → #E7E7EA、深灰描边/文字）。
 * 页面底色、文字主色与金色点缀保持首页原值，避免影响其他复用逻辑；首页本身仍用 [homeSkin]。
 */
private fun drawerNeutralSkin(base: HomeSkin): HomeSkin =
    if (base.dark) {
        base.copy(
            hairline = Color.White.copy(alpha = 0.14f),
            tileFillTop = Color.White.copy(alpha = 0.11f),
            tileFillBottom = Color(0xFF9C9CA3).copy(alpha = 0.06f),
            tileBorder = Color.White.copy(alpha = 0.20f),
            tileHighlight = Color.White.copy(alpha = 0.15f),
            tileIcon = Color.White.copy(alpha = 0.95f),
            tileLabel = Color(0xFFF4F4F5).copy(alpha = 0.94f),
            panelFillTop = Color(0xFF1C1C1E).copy(alpha = 0.86f),
            panelFillBottom = Color(0xFF0B0B0D).copy(alpha = 0.90f),
            panelBorder = Color.White.copy(alpha = 0.16f),
            edgeGlint = Color(0xFFF5F5F7),
            edgeBase = Color.White.copy(alpha = 0.14f),
        )
    } else {
        base.copy(
            hairline = Color(0xFF8E8E93).copy(alpha = 0.22f),
            tileFillTop = Color.White.copy(alpha = 0.30f),
            tileFillBottom = Color(0xFFE4E4E7).copy(alpha = 0.18f),
            tileBorder = Color.White.copy(alpha = 0.74f),
            tileHighlight = Color.White.copy(alpha = 0.46f),
            tileIcon = Color(0xFF1F1F22).copy(alpha = 0.92f),
            tileLabel = Color(0xFF1F1F22).copy(alpha = 0.90f),
            panelFillTop = Color.White.copy(alpha = 0.80f),
            panelFillBottom = Color(0xFFE7E7EA).copy(alpha = 0.74f),
            panelBorder = Color.White.copy(alpha = 0.90f),
            edgeGlint = Color.White,
            edgeBase = Color(0xFF8E8E93).copy(alpha = 0.32f),
        )
    }

@Composable
private fun ChatDrawerContentImpl(
    navController: Navigator,
    vm: ChatVM,
    settings: Settings,
    current: Conversation,
    skin: HomeSkin,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val repo = koinInject<ConversationRepository>()
    val chatService = koinInject<ChatService>()

    var showNewWindowDialog by remember { mutableStateOf(false) }
    var newWindowBusy by remember { mutableStateOf(false) }
    var sampleConversations by remember { mutableStateOf<List<Conversation>>(emptyList()) }
    var selectedSampleId by remember { mutableStateOf<Uuid?>(null) }
    LaunchedEffect(showNewWindowDialog) {
        if (showNewWindowDialog && !newWindowBusy) {
            selectedSampleId = null
            sampleConversations = runCatching {
                repo.getRecentConversations(current.assistantId, 5)
            }.getOrDefault(emptyList()).filter { it.id != current.id }.take(4)
        }
    }
    val openCompressedWindow: (NewWindowCompressionMode) -> Unit = { mode ->
        if (!newWindowBusy) {
            newWindowBusy = true
            scope.launch {
                val result = chatService.createWindowFromCompressedHistory(
                    sourceConversationId = current.id,
                    mode = mode,
                    keepRecentRounds = 20,
                    styleSampleConversationIds = listOfNotNull(selectedSampleId),
                )
                newWindowBusy = false
                result.onSuccess { newId ->
                    showNewWindowDialog = false
                    navigateToChatPage(navController, newId)
                }.onFailure { error ->
                    toaster.show(
                        error.message?.takeIf { it.isNotBlank() } ?: "整理旧窗记忆失败",
                        type = ToastType.Error,
                    )
                }
            }
        }
    }

    val activity = context as ComponentActivity
    val drawerVm: ChatDrawerVM = koinViewModel(viewModelStoreOwner = activity)

    val conversations = drawerVm.conversations.collectAsLazyPagingItems()
    val folders by drawerVm.folders.collectAsStateWithLifecycle()
    val selectedFolderId by drawerVm.selectedFolderId.collectAsStateWithLifecycle()
    val conversationListState = rememberLazyListState(
        initialFirstVisibleItemIndex = drawerVm.scrollIndex,
        initialFirstVisibleItemScrollOffset = drawerVm.scrollOffset,
    )

    LaunchedEffect(conversationListState) {
        snapshotFlow {
            conversationListState.firstVisibleItemIndex to
                conversationListState.firstVisibleItemScrollOffset
        }
            .distinctUntilChanged()
            .collectLatest { (index, offset) ->
                drawerVm.saveScrollPosition(index, offset)
            }
    }

    val conversationJobs by vm.conversationJobs.collectAsStateWithLifecycle(
        initialValue = emptyMap(),
    )

    // 昵称编辑状态
    val nicknameEditState = useEditState<String> { newNickname ->
        vm.updateSettings {
            it.copy(
                displaySetting = it.displaySetting.copy(
                    userNickname = newNickname
                )
            )
        }
    }

    // 移动对话状态
    var showMoveToAssistantSheet by remember { mutableStateOf(false) }
    var conversationToMove by remember { mutableStateOf<Conversation?>(null) }
    val bottomSheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)

    // 文件夹相关状态
    var showMoveToFolderSheet by remember { mutableStateOf(false) }
    var conversationToMoveFolder by remember { mutableStateOf<Conversation?>(null) }
    val folderSheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var folderToRename by remember { mutableStateOf<Folder?>(null) }
    var folderToDelete by remember { mutableStateOf<Folder?>(null) }

    // Menu popup 状态
    var showMenuPopup by remember { mutableStateOf(false) }

    val updateCheckDisabledUntil = settings.displaySetting.updateCheckDisabledUntilEpochMillis
    var updateChecksEnabled by remember(updateCheckDisabledUntil) {
        mutableStateOf(updateCheckDisabledUntil <= System.currentTimeMillis())
    }
    LaunchedEffect(updateCheckDisabledUntil) {
        while (true) {
            val remaining = updateCheckDisabledUntil - System.currentTimeMillis()
            if (remaining <= 0) {
                updateChecksEnabled = true
                break
            }
            updateChecksEnabled = false
            delay(minOf(remaining, 60 * 60 * 1_000L))
        }
    }

    // 矮屏（如手表、横屏手机）上顶部固定会把会话列表挤没，改为跟随列表一起滚动
    val windowHeight = LocalWindowInfo.current.containerDpSize.height
    val scrollableHeader = windowHeight < 640.dp

    // 抽屉顶部：更新/备份提醒、用户信息、常用入口和文件夹栏
    val drawerHeader: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (updateChecksEnabled && !BuildConfig.IS_PLAY_STORE) {
                
            }

            BackupReminderCard(
                settings = settings,
                onClick = { navController.navigate(Screen.Backup) },
            )

            // 用户头像和昵称自定义区域
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                UIAvatar(
                    name = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                    value = settings.displaySetting.userAvatar,
                    onUpdate = { newAvatar ->
                        vm.updateSettings {
                            it.copy(
                                displaySetting = it.displaySetting.copy(
                                    userAvatar = newAvatar
                                )
                            )
                        }
                    },
                    modifier = Modifier.size(50.dp),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                            style = MaterialTheme.typography.titleMedium,
                            color = skin.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable {
                                nicknameEditState.open(settings.displaySetting.userNickname)
                            }
                        )

                        Icon(
                            imageVector = HugeIcons.PencilEdit01,
                            contentDescription = "Edit",
                            tint = skin.textPrimary,
                            modifier = Modifier
                                .onClick {
                                    nicknameEditState.open(settings.displaySetting.userNickname)
                                }
                                .size(LocalTextStyle.current.fontSize.toDp())
                        )
                    }
                    // 问候语不跟随 Material 抽屉默认的内容色，显式沿用玻璃皮肤的次级文字色（深色近白），保证深浅底都清晰。
                    CompositionLocalProvider(LocalContentColor provides skin.textSecondary) {
                        Greeting(
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            DrawerActions(
                navController = navController,
                skin = skin,
                onNewChat = { showNewWindowDialog = true },
            )

            if (showNewWindowDialog) {
                AlertDialog(
                    onDismissRequest = { if (!newWindowBusy) showNewWindowDialog = false },
                    title = { Text("怎么开这扇新窗？") },
                    text = {
                        if (newWindowBusy) {
                            Text("先生正在整理旧窗的记忆，整理好就会带进新窗……")
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "普通新开就是一张白纸。也可以让先生把旧窗里的记忆整理好，再带进新窗：",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                TextButton(onClick = { openCompressedWindow(NewWindowCompressionMode.ALL) }) {
                                    Text("压缩全部往昔后新开")
                                }
                                TextButton(onClick = { openCompressedWindow(NewWindowCompressionMode.CONTINUE) }) {
                                    Text("从上一次压缩后继续，带进新窗")
                                }
                                Text(
                                    "两种都会保留最近 20 轮原文；之后的对话照常走 Elowen 的自动压缩。",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (sampleConversations.isNotEmpty()) {
                                    Text(
                                        "可选：带一份旧对话作说话方式样本（只校准语气，不算新内容）",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    sampleConversations.forEach { conv ->
                                        val selected = selectedSampleId == conv.id
                                        Text(
                                            text = "${if (selected) "✓ " else ""}${conv.title.ifBlank { "未命名旧对话" }}",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    selectedSampleId = if (selected) null else conv.id
                                                }
                                                .padding(vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            enabled = !newWindowBusy,
                            onClick = {
                                showNewWindowDialog = false
                                navigateToChatPage(navController)
                            },
                        ) {
                            Text("普通新开")
                        }
                    },
                    dismissButton = {
                        TextButton(
                            enabled = !newWindowBusy,
                            onClick = { showNewWindowDialog = false },
                        ) {
                            Text("取消")
                        }
                    },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FolderBar(
                    folders = folders,
                    selectedFolderId = selectedFolderId,
                    onSelect = { drawerVm.selectFolder(it) },
                    onCreate = { showCreateFolderDialog = true },
                    onRename = { folderToRename = it },
                    onDelete = { folderToDelete = it },
                    modifier = Modifier.weight(1f),
                )

                ConversationSortButton(
                    sortOrder = settings.displaySetting.conversationSortOrder,
                    onSortOrderChange = { sortOrder ->
                        vm.updateSettings {
                            it.copy(
                                displaySetting = it.displaySetting.copy(
                                    conversationSortOrder = sortOrder
                                )
                            )
                        }
                        // 换排序后回到顶部，否则会停留在原来滚动到的位置
                        scope.launch { conversationListState.scrollToItem(0) }
                    },
                )
            }
        }
    }

    val glassShape = RoundedCornerShape(topEnd = 32.dp, bottomEnd = 32.dp)
    ModalDrawerSheet(
        modifier = Modifier
            .width(300.dp)
            .glassDrawerSheet(glassShape, skin),
        drawerContainerColor = Color.Transparent,
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!scrollableHeader) {
                drawerHeader()
            }

            ConversationList(
                current = current,
                conversations = conversations,
                conversationJobs = conversationJobs.keys,
                listState = conversationListState,
                skin = skin,
                header = if (scrollableHeader) drawerHeader else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                onClick = {
                    navigateToChatPage(navController, it.id)
                },
                onRegenerateTitle = {
                    vm.generateTitle(it, true)
                },
                onDelete = {
                    scope.launch {
                        vm.deleteConversation(it).join()
                        conversations.refresh()
                        if (it.id == current.id) {
                            navigateToChatPage(navController)
                        }
                    }
                },
                onPin = {
                    vm.updatePinnedStatus(it)
                },
                onMoveToAssistant = {
                    conversationToMove = it
                    showMoveToAssistantSheet = true
                },
                onMoveToFolder = {
                    conversationToMoveFolder = it
                    showMoveToFolderSheet = true
                }
            )

            // 助手选择器
            AssistantPicker(
                settings = settings,
                onSelectAssistant = { assistant ->
                    val updateJob = vm.updateSettings { it.copy(assistantId = assistant.id) }
                    scope.launch {
                        updateJob.join()
                        val id = if (context.readBooleanPreference("create_new_conversation_on_start", true)) {
                            Uuid.random()
                        } else {
                            repo.getConversationsOfAssistant(assistant.id)
                                .first()
                                .firstOrNull()
                                ?.id ?: Uuid.random()
                        }
                        navigateToChatPage(navigator = navController, chatId = id)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                onClickSetting = {
                    val currentAssistantId = settings.assistantId
                    navController.navigate(Screen.AssistantDetail(id = currentAssistantId.toString()))
                }
            )

            DrawerBottomActions(navController = navController, skin = skin)
        }
    }

    // 昵称编辑对话框
    nicknameEditState.EditStateContent { nickname, onUpdate ->
        AlertDialog(
            onDismissRequest = {
                nicknameEditState.dismiss()
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_nickname))
            },
            text = {
                OutlinedTextField(
                    value = nickname,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.chat_page_nickname_placeholder)) }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.dismiss()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    // 移动到文件夹 Bottom Sheet
    if (showMoveToFolderSheet) {
        val doMove: (Uuid?) -> Unit = { folderId ->
            conversationToMoveFolder?.let { conversation ->
                drawerVm.moveConversationToFolder(conversation.id, folderId)
                scope.launch {
                    folderSheetState.hide()
                    showMoveToFolderSheet = false
                    conversationToMoveFolder = null
                    conversations.refresh()
                }
            }
        }
        ModalBottomSheet(
            onDismissRequest = {
                showMoveToFolderSheet = false
                conversationToMoveFolder = null
            },
            sheetState = folderSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.chat_page_move_to_folder),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                // 移出文件夹（未归类）
                Surface(
                    onClick = { doMove(null) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = if (conversationToMoveFolder?.folderId == null) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(HugeIcons.Folder01, null)
                        Text(
                            text = stringResource(R.string.chat_page_remove_from_folder),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(folders) { folder ->
                        val isCurrent = folder.id == conversationToMoveFolder?.folderId
                        Surface(
                            onClick = { doMove(folder.id) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.surfaceVariant
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            tonalElevation = if (isCurrent) 2.dp else 0.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(HugeIcons.Folder01, null)
                                Text(
                                    text = folder.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 新建文件夹对话框
    if (showCreateFolderDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text(stringResource(R.string.chat_page_create_folder)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.chat_page_folder_name)) }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        drawerVm.createFolder(name)
                        showCreateFolderDialog = false
                    },
                    enabled = name.isNotBlank()
                ) { Text(stringResource(R.string.chat_page_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    // 重命名文件夹对话框
    folderToRename?.let { folder ->
        var name by remember(folder.id) { mutableStateOf(folder.name) }
        AlertDialog(
            onDismissRequest = { folderToRename = null },
            title = { Text(stringResource(R.string.chat_page_rename_folder)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        drawerVm.renameFolder(folder.id, name)
                        folderToRename = null
                    },
                    enabled = name.isNotBlank()
                ) { Text(stringResource(R.string.chat_page_save)) }
            },
            dismissButton = {
                TextButton(onClick = { folderToRename = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    // 删除文件夹确认
    folderToDelete?.let { folder ->
        AlertDialog(
            onDismissRequest = { folderToDelete = null },
            title = { Text(stringResource(R.string.chat_page_delete_folder)) },
            text = { Text(stringResource(R.string.chat_page_delete_folder_confirm, folder.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (drawerVm.deleteFolder(folder.id)) {
                            folderToDelete = null
                            conversations.refresh()
                        } else {
                            toaster.show(context.getString(R.string.chat_page_delete_folder_generating), type = ToastType.Warning)
                        }
                    }
                ) { Text(stringResource(R.string.chat_page_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { folderToDelete = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    // 移动到助手 Bottom Sheet
    if (showMoveToAssistantSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                showMoveToAssistantSheet = false
                conversationToMove = null
            },
            sheetState = bottomSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.chat_page_move_to_assistant),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(settings.activeAssistants) { assistant ->
                        AssistantItem(
                            assistant = assistant,
                            isCurrentAssistant = assistant.id == conversationToMove?.assistantId,
                            onClick = {
                                conversationToMove?.let { conversation ->
                                    vm.moveConversationToAssistant(conversation, assistant.id)
                                    scope.launch {
                                        bottomSheetState.hide()
                                        showMoveToAssistantSheet = false
                                        conversationToMove = null
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

/** 抽屉底部的五个入口；单独拆出，供“还没有对话”占位复用，跳转与 Spacer(weight) 布局保持原样。 */
@Composable
private fun DrawerBottomActions(
    navController: Navigator,
    skin: HomeSkin,
) {
    Row(
        horizontalArrangement = Arrangement.SpaceAround,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
    ) {
        DrawerAction(
            skin = skin,
            icon = {
                Icon(HugeIcons.Home01, "桌面")
            },
            label = {
                Text("桌面")
            },
            onClick = {
                navController.navigate(Screen.Home)
            },
        )

        DrawerAction(
            skin = skin,
            icon = {
                Icon(
                    imageVector = HugeIcons.LookTop,
                    contentDescription = stringResource(R.string.assistant_page_title)
                )
            },
            label = {
                Text(stringResource(R.string.assistant_page_title))
            },
            onClick = {
                navController.navigate(Screen.Assistant)
            },
        )

        DrawerAction(
            skin = skin,
            icon = {
                Icon(HugeIcons.InLove, stringResource(R.string.favorite_page_title))
            },
            label = {
                Text(stringResource(R.string.favorite_page_title))
            },
            onClick = {
                navController.navigate(Screen.Favorite)
            },
        )

        DrawerAction(
            skin = skin,
            icon = {
                Icon(HugeIcons.ChartColumn, "统计数据")
            },
            label = {
                Text("统计数据")
            },
            onClick = {
                navController.navigate(Screen.Stats)
            },
        )

        Spacer(Modifier.weight(1f))

        DrawerAction(
            skin = skin,
            icon = {
                Icon(HugeIcons.Settings03, null)
            },
            label = { Text(stringResource(R.string.settings)) },
            onClick = {
                navController.navigate(Screen.Setting)
            },
        )
    }
}

/**
 * 首页抽屉的“还没有对话 / 正在查询”占位：仍然使用同样的玻璃抽屉与底部入口，
 * 不拼装 [ChatDrawerContent]，因而不挂 ChatVM、不写库、不改当前助手。
 */
@Composable
private fun HomeChatDrawerPlaceholder(
    navController: Navigator,
    skin: HomeSkin,
    loading: Boolean,
) {
    val glassShape = RoundedCornerShape(topEnd = 32.dp, bottomEnd = 32.dp)
    ModalDrawerSheet(
        modifier = Modifier
            .width(300.dp)
            .glassDrawerSheet(glassShape, skin),
        drawerContainerColor = Color.Transparent,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 24.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Sparkles,
                        contentDescription = null,
                        tint = skin.gold,
                        modifier = Modifier.size(26.dp),
                    )
                    Text(
                        text = if (loading) "正在整理对话…" else "还没有对话",
                        style = MaterialTheme.typography.titleSmall,
                        color = skin.textPrimary,
                    )
                    if (!loading) {
                        Text(
                            text = "和先生聊两句，对话就会出现在这里",
                            style = MaterialTheme.typography.bodySmall,
                            color = skin.textSecondary,
                        )
                    }
                }
            }
            DrawerBottomActions(navController = navController, skin = skin)
        }
    }
}

/** 抽屉面板：首页液态玻璃皮肤的半透明渐变 + 顶部柔光 + 细描边，替掉原来的实心白底。 */
private fun Modifier.glassDrawerSheet(shape: Shape, skin: HomeSkin): Modifier {
    return this
        .clip(shape)
        .background(
            brush = Brush.verticalGradient(listOf(skin.panelFillTop, skin.panelFillBottom)),
            shape = shape,
        )
        .background(
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to skin.tileHighlight,
                    0.34f to Color.Transparent,
                    1f to Color.Transparent,
                ),
            ),
            shape = shape,
        )
        .border(1.dp, skin.panelBorder, shape)
}

/**
 * 会话列表里的无边框玻璃气泡（日期/置顶分组头、会话行）：只铺半透明渐变 + 顶部柔光，不画描边/流光。
 * 深色沿用中性黑灰玻璃；浅色抽屉面板本身接近白色，原来的白色填充去掉描边后几乎看不见，
 * 这里改用中性灰的半透明填充（[HomeSkin.edgeBase] 的色相，顶 16% → 底 9%），保留顶部高光。
 * 同包 ConversationList 复用；底部快捷入口仍用带流光细边的 [glassActionTileFace]。
 */
@Composable
internal fun Modifier.glassTileFace(shape: Shape, skin: HomeSkin): Modifier {
    val fill = if (skin.dark) {
        Brush.verticalGradient(listOf(skin.tileFillTop, skin.tileFillBottom))
    } else {
        Brush.verticalGradient(
            listOf(
                skin.edgeBase.copy(alpha = 0.16f),
                skin.edgeBase.copy(alpha = 0.09f),
            )
        )
    }
    return this
        .clip(shape)
        .background(brush = fill, shape = shape)
        .background(
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to skin.tileHighlight,
                    0.45f to Color.Transparent,
                    1f to Color.Transparent,
                ),
            ),
            shape = shape,
        )
}

/** 底部快捷入口的 40dp 小玻璃面：保留原来的半透明渐变 + 顶部高光 + 流动高光细边（会话气泡已改为无边框）。 */
@Composable
private fun Modifier.glassActionTileFace(shape: Shape, skin: HomeSkin): Modifier {
    return this
        .clip(shape)
        .background(
            brush = Brush.verticalGradient(listOf(skin.tileFillTop, skin.tileFillBottom)),
            shape = shape,
        )
        .background(
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to skin.tileHighlight,
                    0.45f to Color.Transparent,
                    1f to Color.Transparent,
                ),
            ),
            shape = shape,
        )
        .homeFlowingEdge(shape = shape, skin = skin, width = 1.dp)
}

@Composable
private fun DrawerActions(
    navController: Navigator,
    skin: HomeSkin,
    onNewChat: () -> Unit,
) {
    // 顶部四个入口直接落在抽屉面板的玻璃上：不再给每行套独立的玻璃气泡/描边，只在按下时叠一层很淡的圆角高光。
    // 关掉 Material3 的 48dp 最小交互尺寸，行高由 DrawerEntry 自己控制（视觉 48dp、整行热区 48dp），不再被撑成胖胶囊。
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 新建对话：抽屉顶部一直留着的明确入口，沿用原来的新会话路由（随机会话 id，进入后再由会话自己初始化）
            DrawerEntry(
                skin = skin,
                icon = HugeIcons.Add01,
                text = "新建对话",
                onClick = onNewChat,
            )
            // 参考 B 端菜单的分组层级：小号、低 alpha、字距略宽的分组标题，让四条扁平入口有归属。
            Text(
                text = "常用",
                style = MaterialTheme.typography.labelSmall,
                color = skin.tileLabel.copy(alpha = 0.60f),
                letterSpacing = 2.sp,
                modifier = Modifier.padding(start = 14.dp, top = 2.dp, bottom = 4.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // 历史记录入口，行尾是搜索入口
                DrawerEntry(
                    skin = skin,
                    icon = HugeIcons.TransactionHistory,
                    text = stringResource(R.string.chat_page_history),
                    onClick = { navController.navigate(Screen.History) },
                    trailingIcon = HugeIcons.Search01,
                    trailingDescription = stringResource(R.string.chat_page_search_chats),
                    onTrailingClick = { navController.navigate(Screen.MessageSearch) },
                )

                // 小机器人：桌面上的 StackChan
                DrawerEntry(
                    skin = skin,
                    icon = HugeIcons.Target01,
                    text = "小机器人",
                    onClick = { navController.navigate(Screen.StackChan) },
                )

                // 往昔：搬过来的旧对话都在那儿
                DrawerEntry(
                    skin = skin,
                    icon = HugeIcons.Book03,
                    text = "往昔",
                    onClick = { navController.navigate(Screen.Archive) },
                )

                // 媒体创作入口
                DrawerEntry(
                    skin = skin,
                    icon = HugeIcons.ImageToVideo,
                    text = stringResource(R.string.media_creation_title),
                    onClick = { navController.navigate(Screen.MediaCreationSessions) },
                )
            }
        }
    }
}

/**
 * 顶部常用入口的单行：图标和文字直接落在抽屉玻璃面板上，不铺常驻背景。
 * 按下时整行叠一层很淡的圆角高光（松手动画回透明），用 [MutableInteractionSource] 自己收集按压态并关掉 Material 水波纹。
 * 行高 48dp（最小热区），左侧 10dp 内边距；行尾可带一个 32dp 的圆形搜索入口，同样只有按压高光。
 */
@Composable
private fun DrawerEntry(
    skin: HomeSkin,
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    trailingIcon: ImageVector? = null,
    trailingDescription: String? = null,
    onTrailingClick: () -> Unit = {},
) {
    val shape = RoundedCornerShape(14.dp)
    // 只用按压态：松手后 targetValue 回到全透明，不保留常驻气泡底色、阴影或流动描边。
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressHighlight by animateColorAsState(
        targetValue = if (pressed) skin.tileHighlight.copy(alpha = 0.28f) else Color.Transparent,
        animationSpec = tween(durationMillis = 120),
        label = "drawerEntryPress",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(pressHighlight, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = skin.tileIcon,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = skin.tileLabel,
            )
        }
        if (trailingIcon != null) {
            // 保留原来 32dp 的搜索入口与行尾位置；不用 IconButton，避免 48dp 最小尺寸把这一行撑高。
            val trailingInteractionSource = remember { MutableInteractionSource() }
            val trailingPressed by trailingInteractionSource.collectIsPressedAsState()
            val trailingHighlight by animateColorAsState(
                targetValue = if (trailingPressed) skin.tileHighlight.copy(alpha = 0.28f) else Color.Transparent,
                animationSpec = tween(durationMillis = 120),
                label = "drawerEntryTrailingPress",
            )
            Box(
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(trailingHighlight, CircleShape)
                    .clickable(
                        interactionSource = trailingInteractionSource,
                        indication = null,
                        onClick = onTrailingClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = trailingDescription,
                    modifier = Modifier.size(18.dp),
                    tint = skin.tileIcon.copy(alpha = 0.82f),
                )
            }
        }
    }
}


@Composable
private fun DrawerAction(
    skin: HomeSkin,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
    label: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    // 外层 48dp 可点热区，内层 40dp 圆角矩形玻璃面 + 18dp 图标（不是纯圆）
    val shape = RoundedCornerShape(13.dp)
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Tooltip(
            tooltip = {
                label()
            }
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .glassActionTileFace(shape = shape, skin = skin),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CompositionLocalProvider(LocalContentColor provides skin.tileIcon) {
                        icon()
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderBar(
    folders: List<Folder>,
    selectedFolderId: Uuid?,
    onSelect: (Uuid?) -> Unit,
    onCreate: () -> Unit,
    onRename: (Folder) -> Unit,
    onDelete: (Folder) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item {
            FolderChip(
                label = stringResource(R.string.chat_page_folder_default),
                selected = selectedFolderId == null,
                onClick = { onSelect(null) },
                onLongClick = {},
            )
        }
        items(folders) { folder ->
            var menuExpanded by remember { mutableStateOf(false) }
            Box {
                FolderChip(
                    label = folder.name,
                    icon = HugeIcons.Folder01,
                    selected = selectedFolderId == folder.id,
                    onClick = { onSelect(folder.id) },
                    onLongClick = { menuExpanded = true },
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_page_rename)) },
                        leadingIcon = { Icon(HugeIcons.PencilEdit01, null) },
                        onClick = {
                            onRename(folder)
                            menuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_page_delete)) },
                        leadingIcon = { Icon(HugeIcons.Delete01, null) },
                        onClick = {
                            onDelete(folder)
                            menuExpanded = false
                        }
                    )
                }
            }
        }
        item {
            FolderChip(
                label = stringResource(R.string.chat_page_folder_add),
                icon = HugeIcons.FolderAdd,
                selected = false,
                onClick = onCreate,
                onLongClick = {},
            )
        }
    }
}

@Composable
private fun ConversationSortButton(
    sortOrder: ConversationSortOrder,
    onSortOrderChange: (ConversationSortOrder) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { menuExpanded = true },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Tooltip(
                tooltip = { Text(stringResource(R.string.chat_page_sort_conversations)) }
            ) {
                Icon(
                    imageVector = HugeIcons.Sorting01,
                    contentDescription = stringResource(R.string.chat_page_sort_conversations),
                    modifier = Modifier
                        .padding(8.dp)
                        .size(16.dp),
                )
            }
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            ConversationSortOrder.entries.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                when (option) {
                                    ConversationSortOrder.UPDATE_TIME -> R.string.chat_page_sort_by_update_time
                                    ConversationSortOrder.CREATE_TIME -> R.string.chat_page_sort_by_create_time
                                }
                            )
                        )
                    },
                    trailingIcon = {
                        if (option == sortOrder) {
                            Icon(HugeIcons.Tick01, null, modifier = Modifier.size(18.dp))
                        }
                    },
                    onClick = {
                        menuExpanded = false
                        if (option != sortOrder) onSortOrderChange(option)
                    }
                )
            }
        }
    }
}

@Composable
private fun FolderChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    icon: ImageVector? = null,
) {
    Surface(
        shape = CircleShape,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        modifier = Modifier
            .clip(CircleShape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(icon, null, modifier = Modifier.size(14.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AssistantItem(
    assistant: Assistant,
    isCurrentAssistant: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (isCurrentAssistant) {
            MaterialTheme.colorScheme.surfaceVariant
        } else {
            MaterialTheme.colorScheme.surface
        },
        tonalElevation = if (isCurrentAssistant) 2.dp else 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            UIAvatar(
                name = assistant.name,
                value = assistant.avatar,
                onUpdate = {},
                modifier = Modifier.size(40.dp),
            )
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isCurrentAssistant) {
                    Text(
                        text = stringResource(R.string.assistant_page_current_assistant),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
