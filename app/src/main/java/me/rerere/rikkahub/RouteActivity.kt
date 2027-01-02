package me.rerere.rikkahub

import me.rerere.rikkahub.ui.theme.MoonlightTheme

import me.rerere.rikkahub.ui.pages.presence.PresencePage
import me.rerere.rikkahub.data.presence.PresenceScheduler
import me.rerere.rikkahub.ui.pages.schedule.FutureInstructionPage
import me.rerere.rikkahub.ui.pages.privacy.SettingChangesPage
import me.rerere.rikkahub.ui.pages.privacy.PrivacyPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantPersonaPage
import me.rerere.rikkahub.ui.pages.setting.SettingOldChatImportPage
import me.rerere.rikkahub.ui.pages.homestead.HomesteadPage

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.network.cachecontrol.CacheControlCacheStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import me.rerere.ui.toast.Toaster
import me.rerere.ui.toast.rememberToasterState
import me.rerere.ui.toast.ToastType
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.db.DatabaseMigrationTracker
import me.rerere.rikkahub.data.db.MigrationState
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.notify.NotifyUserHints
import me.rerere.rikkahub.data.repository.MediaCreationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.MediaCreationForegroundService
import me.rerere.rikkahub.ui.activity.SafeModeActivity
import me.rerere.rikkahub.ui.components.ui.TTSController
import me.rerere.rikkahub.ui.context.LocalASRState
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalSharedTransitionScope
import me.rerere.rikkahub.ui.context.LocalTTSState
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.readBooleanPreference
import me.rerere.rikkahub.ui.hooks.readStringPreference
import me.rerere.rikkahub.ui.hooks.rememberCustomAsrState
import me.rerere.rikkahub.ui.hooks.rememberCustomTtsState
import me.rerere.rikkahub.ui.pages.assistant.AssistantPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantBasicPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantDetailPage
import me.rerere.rikkahub.ui.pages.assistant.ArchivedAssistantPage
import me.rerere.rikkahub.ui.pages.assistant.ArchivedConversationPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantExtensionsPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantLocalToolPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMcpPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantPromptPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantRequestPage
import me.rerere.rikkahub.ui.pages.backup.BackupPage
import me.rerere.rikkahub.ui.pages.chat.ChatPage
import me.rerere.rikkahub.ui.pages.debug.DebugPage
import me.rerere.rikkahub.ui.pages.extensions.ExtensionsPage
import me.rerere.rikkahub.ui.pages.extensions.PromptPage
import me.rerere.rikkahub.ui.pages.extensions.QuickMessagesPage
import me.rerere.rikkahub.ui.pages.extensions.skills.SkillDetailPage
import me.rerere.rikkahub.ui.pages.memory.MemoryCloudPage
import me.rerere.rikkahub.ui.pages.localmemory.LocalMemoryPage
import me.rerere.rikkahub.ui.pages.extensions.skills.SkillsPage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspacePage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceDetailPage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceFileEditorPage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceSshEditorPage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceTerminalPage
import me.rerere.workspace.WorkspaceStorageArea
import me.rerere.rikkahub.ui.pages.favorite.FavoritePage
import me.rerere.rikkahub.ui.pages.history.HistoryPage
import me.rerere.rikkahub.ui.pages.history.HistoryConversationsPage
import me.rerere.rikkahub.ui.pages.history.MergeConversationsPage
import me.rerere.rikkahub.ui.pages.imggen.ImageGenPage
import me.rerere.rikkahub.ui.pages.log.LogPage
import me.rerere.rikkahub.ui.pages.mediacreation.MediaCreationPage
import me.rerere.rikkahub.ui.pages.mediacreation.MediaCreationSessionsPage
import me.rerere.rikkahub.ui.pages.search.SearchPage
import me.rerere.rikkahub.ui.pages.setting.SettingAboutPage
import me.rerere.rikkahub.ui.pages.setting.SettingDiagnosticsPage
import me.rerere.rikkahub.ui.pages.setting.SettingAppLockPage
import me.rerere.rikkahub.ui.pages.plugins.PluginManageSimplePage
import me.rerere.rikkahub.ui.pages.health.HealthPage
import me.rerere.rikkahub.ui.pages.tools.ToolDoctorPage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesPage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesThemePage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesNotificationPage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesGeneralPage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesNetworkPage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesUIPage
import me.rerere.rikkahub.ui.pages.setting.SettingThemePage
import me.rerere.rikkahub.ui.pages.setting.SettingDonatePage
import me.rerere.rikkahub.ui.pages.setting.SettingFilesPage
import me.rerere.rikkahub.ui.pages.setting.SettingMcpDetailPage
import me.rerere.rikkahub.ui.pages.setting.SettingMcpPage
import me.rerere.rikkahub.ui.pages.setting.SettingModelPage
import me.rerere.rikkahub.ui.pages.voice.VoiceFavoritesPage
import me.rerere.rikkahub.ui.pages.voice.VoiceStudioPage
import me.rerere.rikkahub.ui.pages.corner.CornerPage
import me.rerere.rikkahub.ui.pages.radio.RadioPage
import me.rerere.rikkahub.ui.pages.garden.GardenPage
import me.rerere.rikkahub.ui.pages.library.BookShelfPage
import me.rerere.rikkahub.ui.pages.soup.SoupPage
import me.rerere.rikkahub.ui.pages.story.StoryPage
import me.rerere.rikkahub.ui.pages.dream.DreamPage
import me.rerere.rikkahub.ui.pages.anydoor.AnyDoorPage
import me.rerere.rikkahub.ui.pages.rolephone.RolePhonePage
import me.rerere.rikkahub.ui.pages.moments.MomentsPage
import me.rerere.rikkahub.ui.pages.astro.AstroPage
import me.rerere.rikkahub.ui.pages.ears.EarsPage
import me.rerere.rikkahub.ui.pages.letter.TimeLetterPage
import me.rerere.rikkahub.ui.pages.asmr.AsmrPage
import me.rerere.rikkahub.ui.pages.music.MusicPage
import me.rerere.rikkahub.ui.pages.pet.PetPage
import me.rerere.rikkahub.ui.pages.home.HomePage
import me.rerere.rikkahub.ui.pages.games.GamesHubPage
import me.rerere.rikkahub.ui.pages.phonehome.PhoneHomePage
import me.rerere.rikkahub.ui.pages.globe.GlobePage
import me.rerere.rikkahub.ui.pages.bilibili.BilibiliPage
import me.rerere.rikkahub.ui.pages.day.DayPage
import me.rerere.rikkahub.ui.pages.todo.TodoPage
import me.rerere.rikkahub.ui.pages.gallery.GalleryPage
import me.rerere.rikkahub.ui.pages.sticker.StickerPage
import me.rerere.rikkahub.ui.pages.ershidian.ErshidianPage
import me.rerere.rikkahub.ui.pages.tarot.TarotPage
import me.rerere.rikkahub.ui.pages.gomoku.GomokuPage
import me.rerere.rikkahub.ui.pages.jingziqi.JingziqiPage
import me.rerere.rikkahub.ui.pages.chengyu.ChengyuPage
import me.rerere.rikkahub.ui.pages.tsumego.TsumegoPage
import me.rerere.rikkahub.ui.pages.gogame.GoGamePage
import me.rerere.rikkahub.ui.pages.setting.SettingVoiceWakePage
import me.rerere.rikkahub.ui.pages.setting.SettingHeartbeatPage
import me.rerere.rikkahub.ui.pages.setting.SettingOcgUsagePage
import me.rerere.rikkahub.ui.pages.setting.SettingPage
import me.rerere.rikkahub.ui.pages.setting.SettingProviderDetailPage
import me.rerere.rikkahub.ui.pages.setting.SettingProviderPage
import me.rerere.rikkahub.ui.pages.setting.SettingSearchDetailPage
import me.rerere.rikkahub.ui.pages.setting.SettingSearchPage
import me.rerere.rikkahub.ui.pages.setting.SettingMediaPage
import me.rerere.rikkahub.ui.pages.setting.SettingMediaProviderDetailPage
import me.rerere.rikkahub.ui.pages.setting.SettingSpeechPage
import me.rerere.rikkahub.ui.pages.setting.SettingWebPage
import me.rerere.rikkahub.ui.pages.setting.SettingRemotePhonePage
import me.rerere.rikkahub.ui.pages.quickstart.QuickStartPage
import me.rerere.rikkahub.ui.pages.reunion.ReunionPage
import me.rerere.rikkahub.ui.pages.share.handler.ShareHandlerPage
import me.rerere.rikkahub.ui.pages.stats.StatsPage
import me.rerere.rikkahub.ui.pages.translator.TranslatorPage
import me.rerere.rikkahub.ui.pages.webview.WebViewPage
import me.rerere.rikkahub.ui.pages.bluetears.BlueTearsPage
import me.rerere.rikkahub.ui.pages.jinianri.JinianriPage
import me.rerere.rikkahub.ui.pages.monthly.MonthlyRecapPage
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import me.rerere.rikkahub.utils.CrashHandler
import me.rerere.rikkahub.utils.openUsageAccessSettings
import okhttp3.OkHttpClient
import org.koin.android.ext.android.inject
import org.koin.compose.koinInject
import kotlin.uuid.Uuid
import me.rerere.rikkahub.ui.pages.privateroom.PrivateRoomPage

private const val TAG = "RouteActivity"
private const val ACTION_TRANSLATE = "me.rerere.rikkahub.action.TRANSLATE"
private const val ACTION_MEDIA_CREATION = "me.rerere.rikkahub.action.MEDIA_CREATION"
private const val EXTRA_CONVERSATION_ID = "conversationId"

/** 桌面收音机小组件点表盘时带着这个 action 进来 */
const val ACTION_OPEN_RADIO = "me.rerere.rikkahub.ACTION_OPEN_RADIO"

/** 悬浮团子被点一下时带着这个 action 回来，直接打开宠物页 */
const val ACTION_OPEN_PET = "me.rerere.rikkahub.ACTION_OPEN_PET"

/** 打开指定会话的聊天页 */
fun conversationIntent(context: Context, conversationId: String): Intent =
    Intent(context, RouteActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        putExtra(EXTRA_CONVERSATION_ID, conversationId)
    }

class RouteActivity : ComponentActivity() {
    private val okHttpClient by inject<OkHttpClient>()
    private val settingsStore by inject<SettingsStore>()
    private val chatService by inject<ChatService>()
    private val mediaCreationRepository by inject<MediaCreationRepository>()
    private var navStack: MutableList<NavKey>? = null
    private val pendingIntents = ArrayDeque<Intent>()

    // Volume key listener registry — last registered handler wins
    internal val volumeKeyListeners = mutableListOf<(isVolumeUp: Boolean) -> Boolean>()

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val isVolumeUp = when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> true
                KeyEvent.KEYCODE_VOLUME_DOWN -> false
                else -> return super.dispatchKeyEvent(event)
            }
            if (volumeKeyListeners.lastOrNull()?.invoke(isVolumeUp) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        disableNavigationBarContrast()
        super.onCreate(savedInstanceState)
        if (CrashHandler.hasCrashed(this)) {
            startActivity(Intent(this, SafeModeActivity::class.java))
            finish()
            return
        }
        if (savedInstanceState == null) {
            handleIntent(intent)
        }
        setContent {
            RikkahubTheme {
                setSingletonImageLoaderFactory { context ->
                    ImageLoader.Builder(context)
                        .crossfade(true)
                        .components {
                            add(
                                OkHttpNetworkFetcherFactory(
                                    callFactory = { okHttpClient },
                                    cacheStrategy = { CacheControlCacheStrategy() },
                                )
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                add(AnimatedImageDecoder.Factory())
                            } else {
                                add(GifDecoder.Factory())
                            }
                            add(SvgDecoder.Factory(scaleToDensity = true))
                        }
                        .build()
                }
                AppRoutes()
            }
        }
    }

    private fun disableNavigationBarContrast() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val backStack = navStack ?: run {
            // Compose 尚未创建导航栈，待就绪后处理。
            pendingIntents.addLast(intent)
            return
        }
        val destination = when (intent.action) {
            ACTION_TRANSLATE -> Screen.Translator
            ACTION_OPEN_RADIO -> Screen.Radio
            ACTION_OPEN_PET -> Screen.Pet
            ACTION_MEDIA_CREATION -> {
                openNewMediaCreation(backStack)
                null
            }
            Intent.ACTION_SEND -> Screen.ShareHandler(
                text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty(),
                streamUri = intent.getStringExtra(Intent.EXTRA_STREAM),
            )
            Intent.ACTION_PROCESS_TEXT -> Screen.ShareHandler(
                text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty(),
            )
            PresenceScheduler.ACTION_MEETING -> {
                // ELO-002：见面通知必须打开所属助手的会话，绝不借全局当前助手新建。
                val rawId = intent.getStringExtra(PresenceScheduler.EXTRA_ASSISTANT_ID).orEmpty()
                val meetingPrompt = intent.getStringExtra(PresenceScheduler.EXTRA_MEETING_PROMPT)
                runCatching { Uuid.parse(rawId) }.getOrNull()?.let { assistantId ->
                    lifecycleScope.launch {
                        val chatId = chatService.ensureConversationForAssistant(assistantId)
                        val dest = Screen.Chat(id = chatId.toString(), text = meetingPrompt)
                        navStack?.takeIf { it.lastOrNull() != dest }?.add(dest)
                    }
                }
                null
            }
            else -> mediaCreationDestination(intent)
                ?: intent.getStringExtra(EXTRA_CONVERSATION_ID)?.let { Screen.Chat(it) }
        }
        if (destination != null && backStack.lastOrNull() != destination) {
            backStack.add(destination)
        }
    }

    // 快捷方式没有指定会话，打开一个空会话
    private fun openNewMediaCreation(backStack: MutableList<NavKey>) {
        lifecycleScope.launch {
            val destination = Screen.MediaCreation(mediaCreationRepository.newSession().id.toString())
            if (backStack.lastOrNull() != destination) backStack.add(destination)
        }
    }

    // 媒体创作的通知带着会话 ID，点击后直接打开那个会话
    private fun mediaCreationDestination(intent: Intent): Screen? {
        val sessionId = intent.getStringExtra(MediaCreationForegroundService.EXTRA_MEDIA_SESSION_ID) ?: return null
        return runCatching { Uuid.parse(sessionId) }.getOrNull()?.let { Screen.MediaCreation(it.toString()) }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    fun AppRoutes() {
        val toastState = rememberToasterState()
        LaunchedEffect(Unit) {
            NotifyUserHints.hints.collect { hint ->
                toastState.show(
                    message = "轻提示：${hint.title} — ${hint.body}（${hint.reason}）",
                    type = ToastType.Info,
                )
            }
        }
        val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
        val tts = rememberCustomTtsState()
        val asr = rememberCustomAsrState()
        val eventBus = koinInject<AppEventBus>()
        LaunchedEffect(tts) {
            eventBus.events.collect { event ->
                when (event) {
                    is AppEvent.Speak -> tts.speak(event.text)
                    is AppEvent.OpenUsageAccessSettings -> this@RouteActivity.openUsageAccessSettings()
                    is AppEvent.ChatGenerationUpdate -> Unit // 由 ChatNotificationManager 消费
                    is AppEvent.ChatGenerationEnded -> Unit // 由 ChatNotificationManager 消费
                    is AppEvent.IncomingCall -> Unit // 由聊天页处理
                }
            }
        }
        val migrationState by DatabaseMigrationTracker.state.collectAsStateWithLifecycle()

        val startScreen = Screen.Chat(
            id = if (readBooleanPreference("create_new_conversation_on_start", true)) {
                Uuid.random().toString()
            } else {
                readStringPreference(
                    "lastConversationId",
                    Uuid.random().toString()
                ) ?: Uuid.random().toString()
            }
        )

        val backStack = rememberNavBackStack(startScreen)
        SideEffect {
            navStack = backStack
            while (pendingIntents.isNotEmpty()) {
                handleIntent(pendingIntents.removeFirst())
            }
        }

        SharedTransitionLayout {
            CompositionLocalProvider(
                LocalNavController provides Navigator(backStack),
                LocalSharedTransitionScope provides this,
                LocalSettings provides settings,
                LocalAssistantScopeId provides settings.getCurrentAssistant().id,
                LocalToaster provides toastState,
                LocalTTSState provides tts,
                LocalASRState provides asr,
            ) {
                TTSController()
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { testTagsAsResourceId = true }
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    NavDisplay(
                        backStack = backStack,
                        entryDecorators = listOf(
                            rememberSaveableStateHolderNavEntryDecorator(),
                            rememberViewModelStoreNavEntryDecorator(),
                        ),
                        modifier = Modifier.fillMaxSize(),
                        // 同一帧内连续两次返回时 NavDisplay 的返回状态还没更新，会多回调一次，不加判断会把栈弹空
                        onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
                        // 前进（入栈）：新页从右向左滑入，旧页向左退半步、缩小并淡出。
                        // 不再按 backStack.size 退回 fade：导航发生时栈已经改完，普通 push 后 size 恒 >= 2，
                        // 原来的 `size == 1 -> fade` 分支永远走不到；主页与对话的专项方向由各自 entry 的
                        // metadata 覆盖，这里只做通用前进转场。
                        transitionSpec = {
                            slideInHorizontally { it } togetherWith
                                slideOutHorizontally { -it / 2 } + scaleOut(targetScale = 0.7f) + fadeOut()
                        },
                        popTransitionSpec = {
                            slideInHorizontally { -it / 2 } + scaleIn(initialScale = 0.7f) + fadeIn() togetherWith
                                slideOutHorizontally { it }
                        },
                        predictivePopTransitionSpec = {
                            slideInHorizontally { -it / 2 } + scaleIn(initialScale = 0.7f) + fadeIn() togetherWith
                                slideOutHorizontally { it }
                        },
                        entryProvider = entryProvider {
                            // 对话页的转场：
                            // - 进入（push）：新页从右侧整屏拉入、向左滑到位，旧页向左退半步并淡出，
                            //   与从主页左滑进对话的手势同向；
                            // - 退出（pop）：反向——上一页从左侧滑回，对话页向右滑出。
                            // 主页→对话若被 NavDisplay 判成 pop（clearAndNavigate 后新栈是旧栈的子集，
                            // 且新旧栈底 Chat 相等），实际取的是 Home 的 popTransitionSpec，不在这里。
                            entry<Screen.Chat>(
                                metadata = NavDisplay.transitionSpec {
                                    slideInHorizontally { it } togetherWith
                                        (slideOutHorizontally { -it / 2 } + scaleOut(targetScale = 0.7f) + fadeOut())
                                } + NavDisplay.popTransitionSpec {
                                    slideInHorizontally { -it } togetherWith
                                        (slideOutHorizontally { it / 2 } + fadeOut())
                                }
                            ) { key ->
                                ChatPage(
                                    id = Uuid.parse(key.id),
                                    text = key.text,
                                    files = key.files.map { it.toUri() },
                                    nodeId = key.nodeId?.let { Uuid.parse(it) }
                                )
                            }

                            entry<Screen.ShareHandler> { key ->
                                ShareHandlerPage(
                                    text = key.text,
                                    image = key.streamUri
                                )
                            }

                            entry<Screen.History> {
                                HistoryPage()
                            }

                            entry<Screen.HistoryConversations> {
                                HistoryConversationsPage()
                            }

                            entry<Screen.HistoryMergeConversations> {
                                MergeConversationsPage()
                            }

                            entry<Screen.Favorite> {
                                FavoritePage()
                            }

                            entry<Screen.Assistant> {
                                AssistantPage()
                            }

                            entry<Screen.AssistantDetail> { key ->
                                AssistantDetailPage(key.id)
                            }

                            entry<Screen.ArchivedAssistant> { key ->
                                ArchivedAssistantPage(key.id)
                            }

                            entry<Screen.ArchivedConversation> { key ->
                                ArchivedConversationPage(key.id)
                            }

                            entry<Screen.AssistantBasic> { key ->
                                AssistantBasicPage(key.id)
                            }

                            entry<Screen.AssistantPrompt> { key ->
                                AssistantPromptPage(key.id)
                            }

                            entry<Screen.MemoryCloud> {
                                MemoryCloudPage()
                            }
                            entry<Screen.LocalMemory> {
                                LocalMemoryPage()
                            }

                            entry<Screen.AssistantRequest> { key ->
                                AssistantRequestPage(key.id)
                            }

                            entry<Screen.AssistantMcp> { key ->
                                AssistantMcpPage(key.id)
                            }

                            entry<Screen.AssistantLocalTool> { key ->
                                AssistantLocalToolPage(key.id)
                            }

                            entry<Screen.AssistantInjections> { key ->
                                AssistantExtensionsPage(key.id)
                            }

                            entry<Screen.Reunion> { key ->
                                ReunionPage(assistantId = key.id)
                            }

                            entry<Screen.Translator> {
                                TranslatorPage()
                            }

                            entry<Screen.Setting> {
                                SettingPage()
                            }

                            entry<Screen.Backup> {
                                BackupPage()
                            }

                            entry<Screen.ImageGen> {
                                ImageGenPage()
                            }

                            entry<Screen.MediaCreationSessions> {
                                MoonlightTheme {
                                MediaCreationSessionsPage()
                                }
                            }

                            // 从会话列表展开（容器变换），页面本身只做淡入淡出，避免和平移打架
                            entry<Screen.MediaCreation>(
                                metadata = NavDisplay.transitionSpec { fadeIn() togetherWith fadeOut() }
                                    + NavDisplay.popTransitionSpec { fadeIn() togetherWith fadeOut() }
                                    + NavDisplay.predictivePopTransitionSpec { fadeIn() togetherWith fadeOut() }
                            ) { key ->
                                MoonlightTheme {
                                    MediaCreationPage(key.id)
                                }
                            }

                            entry<Screen.WebView> { key ->
                                WebViewPage(key.url, key.contentId)
                            }

                            entry<Screen.AppLock> {
                                MoonlightTheme {
                                SettingAppLockPage()
                                }
                            }

                            entry<Screen.GoGame> {
            MoonlightTheme {
            GoGamePage()
            }
        }
        entry<Screen.Tsumego> {
            MoonlightTheme {
            TsumegoPage()
            }
        }
        entry<Screen.SettingApps> {
            me.rerere.rikkahub.ui.pages.setting.SettingAppsPage()
        }
        entry<Screen.StackChan> {
            me.rerere.rikkahub.ui.pages.stackchan.StackChanPage()
        }
        entry<Screen.Archive> {
            me.rerere.rikkahub.ui.pages.archive.ArchivePage()
        }
        entry<Screen.HeartbeatLog> {
            MoonlightTheme {
            me.rerere.rikkahub.ui.pages.heartbeat.HeartbeatArchivePage()
            }
        }
        entry<Screen.HeartbeatLoop> {
            MoonlightTheme {
            me.rerere.rikkahub.ui.pages.heartbeat.HeartbeatLoopPage()
            }
        }
        entry<Screen.HeartbeatTimeline> {
            MoonlightTheme {
            me.rerere.rikkahub.ui.pages.heartbeat.HeartbeatTimelinePage()
            }
        }
        entry<Screen.Netease> {
            me.rerere.rikkahub.ui.pages.netease.NeteasePage()
        }
        entry<Screen.Notice> {
            me.rerere.rikkahub.ui.pages.notice.NoticePage()
        }
        entry<Screen.NotifyUser> {
            me.rerere.rikkahub.ui.pages.notify.NotifyUserPage()
        }
        entry<Screen.Gomoku> {
            MoonlightTheme {
            GomokuPage()
            }
        }
        entry<Screen.Ershidian> {
            MoonlightTheme {
            ErshidianPage()
            }
        }
        entry<Screen.Tarot> {
            MoonlightTheme {
            TarotPage()
            }
        }
        entry<Screen.Jingziqi> {
            MoonlightTheme {
            JingziqiPage()
            }
        }
        entry<Screen.Chengyu> {
            MoonlightTheme {
            ChengyuPage()
            }
        }
        entry<Screen.Todo> {
            MoonlightTheme {
            TodoPage()
            }
        }
        entry<Screen.Day> {
            MoonlightTheme {
            DayPage()
            }
        }
        entry<Screen.Gallery> {
            MoonlightTheme {
            GalleryPage()
            }
        }
        entry<Screen.Sticker> {
            MoonlightTheme {
            StickerPage()
            }
        }
        entry<Screen.Bilibili> {
            MoonlightTheme {
            BilibiliPage()
            }
        }
        entry<Screen.Globe> {
            MoonlightTheme {
            GlobePage()
            }
        }
        entry<Screen.Home>(
            // 主页是对话页/其它页的“上一层”：进入主页时从左侧滑入，像返回一样
            metadata = NavDisplay.transitionSpec {
                slideInHorizontally { -it } togetherWith
                    (slideOutHorizontally { it / 2 } + fadeOut())
            }
                // 从主页进对话时 clearAndNavigate 把栈变成旧栈的子集（如 [Chat, Home] -> [Chat]），
                // NavDisplay 判成 pop 并取「当前页」Home 的这条 pop 转场；但操作语义是进入对话：
                // 对话页从右侧整屏拉入、主页向左退半步并淡出，与上面的“进入主页”互为反向。
                + NavDisplay.popTransitionSpec {
                    slideInHorizontally { it } togetherWith
                        (slideOutHorizontally { -it / 2 } + scaleOut(targetScale = 0.7f) + fadeOut())
                }
        ) {
            HomePage()
        }
        entry<Screen.Games> {
            MoonlightTheme {
            GamesHubPage()
            }
        }
        entry<Screen.PhoneHome> {
            PhoneHomePage()
        }
        entry<Screen.Pet> {
            MoonlightTheme {
            PetPage()
            }
        }
        entry<Screen.Music> {
            MoonlightTheme {
            MusicPage()
            }
        }
        entry<Screen.Soup> {
            MoonlightTheme {
            SoupPage()
            }
        }
        entry<Screen.Story> {
            MoonlightTheme {
            StoryPage()
            }
        }
        entry<Screen.Dream> {
            MoonlightTheme {
            DreamPage()
            }
        }
        entry<Screen.Asmr> {
            AsmrPage()
        }
        entry<Screen.Library> {
            MoonlightTheme {
            BookShelfPage()
            }
        }
        entry<Screen.Corner> {
            CornerPage()
        }
        entry<Screen.Radio> {
            RadioPage()
        }
        entry<Screen.Garden> {
            MoonlightTheme {
            GardenPage()
            }
        }
        entry<Screen.Homestead> {
            MoonlightTheme {
            HomesteadPage()
            }
        }
        entry<Screen.VoiceWake> {
            MoonlightTheme {
            SettingVoiceWakePage()
            }
        }
        entry<Screen.VoiceStudio> {
            MoonlightTheme {
            VoiceStudioPage()
            }
        }
        entry<Screen.VoiceFavorites> {
            MoonlightTheme {
            VoiceFavoritesPage()
            }
        }
        entry<Screen.Heartbeat> {
            MoonlightTheme {
            SettingHeartbeatPage()
            }
        }
        entry<Screen.Health> {
            MoonlightTheme {
            HealthPage()
            }
        }
        entry<Screen.ToolDoctor> {
                                ToolDoctorPage()
                            }
        entry<Screen.TimeLetter> {
            MoonlightTheme {
            TimeLetterPage()
            }
        }
        entry<Screen.AnyDoor> {
            MoonlightTheme {
            AnyDoorPage()
            }
        }
        entry<Screen.RolePhone> {
            MoonlightTheme {
            RolePhonePage()
            }
        }
        entry<Screen.Moments> {
            MoonlightTheme {
            MomentsPage()
            }
        }
        entry<Screen.Astro> {
            MoonlightTheme {
            AstroPage()
            }
        }
        entry<Screen.Ears> { key ->
            MoonlightTheme {
            EarsPage(initialSource = key.source)
            }
        }

                            entry<Screen.Plugins> {
                                PluginManageSimplePage()
                            }

                            entry<Screen.SettingTheme> {
                                SettingThemePage()
                            }

                            entry<Screen.SettingPreferences> {
                                SettingPreferencesPage()
                            }

                            entry<Screen.SettingPreferencesTheme> {
                                SettingPreferencesThemePage()
                            }

                            entry<Screen.SettingPreferencesNotification> {
                                SettingPreferencesNotificationPage()
                            }

                            entry<Screen.SettingPreferencesGeneral> {
                                SettingPreferencesGeneralPage()
                            }

                            entry<Screen.SettingPreferencesUI> {
                                SettingPreferencesUIPage()
                            }

                            entry<Screen.SettingPreferencesNetwork> {
                                SettingPreferencesNetworkPage()
                            }

                            entry<Screen.SettingProvider> {
                                SettingProviderPage()
                            }

                            entry<Screen.SettingOcgUsage> {
                                SettingOcgUsagePage()
                            }

                            entry<Screen.SettingProviderDetail> { key ->
                                val id = Uuid.parse(key.providerId)
                                SettingProviderDetailPage(id = id)
                            }

                            entry<Screen.SettingModels> {
                                SettingModelPage()
                            }

                            entry<Screen.SettingAbout> {
                                SettingAboutPage()
                            }

                            entry<Screen.SettingDiagnostics> {
                                SettingDiagnosticsPage()
                            }

                            entry<Screen.SettingSearch> {
                                SettingSearchPage()
                            }

                            entry<Screen.SettingSearchDetail> { key ->
                                val id = Uuid.parse(key.serviceId)
                                SettingSearchDetailPage(id)
                            }

                            entry<Screen.SettingSpeech> {
                                SettingSpeechPage()
                            }

                            entry<Screen.SettingMedia> {
                                SettingMediaPage()
                            }

                            entry<Screen.SettingMediaProviderDetail> { key ->
                                SettingMediaProviderDetailPage(id = Uuid.parse(key.providerId))
                            }

                            entry<Screen.SettingMcp> {
                                SettingMcpPage()
                            }

                            entry<Screen.SettingMcpDetail> { key ->
                                SettingMcpDetailPage(id = Uuid.parse(key.serverId))
                            }

                            entry<Screen.SettingDonate> {
                                SettingDonatePage()
                            }

                            entry<Screen.QuickStart> {
                                QuickStartPage()
                            }

                            entry<Screen.SettingFiles> {
                                SettingFilesPage()
                            }

                            entry<Screen.SettingOldChatImport> {
                                SettingOldChatImportPage()
                            }

                            entry<Screen.SettingWeb> {
                                SettingWebPage()
                            }

                            entry<Screen.SettingRemotePhone> {
                                SettingRemotePhonePage()
                            }

                            entry<Screen.Debug> {
                                DebugPage()
                            }

                            entry<Screen.Log> {
                                LogPage()
                            }

                            entry<Screen.Extensions> {
                                ExtensionsPage()
                            }

                            entry<Screen.QuickMessages> {
                                QuickMessagesPage()
                            }

                            entry<Screen.Prompts> {
                                PromptPage()
                            }

                            entry<Screen.Lorebooks> {
                                MoonlightTheme {
                                PromptPage(initialTab = 1, moonlight = true)
                                }
                            }

                            entry<Screen.Skills> {
                                SkillsPage()
                            }

                            entry<Screen.Workspaces> {
                                WorkspacePage()
                            }

                            entry<Screen.WorkspaceDetail> { key ->
                                WorkspaceDetailPage(key.id)
                            }

                            entry<Screen.WorkspaceTerminal> { key ->
                                WorkspaceTerminalPage(key.id)
                            }

                            entry<Screen.WorkspaceSshEditor> { key ->
                                WorkspaceSshEditorPage(key.id)
                            }

                            entry<Screen.WorkspaceFileEditor> { key ->
                                WorkspaceFileEditorPage(
                                    id = key.id,
                                    area = WorkspaceStorageArea.valueOf(key.area),
                                    path = key.path,
                                )
                            }

                            entry<Screen.SkillDetail> { key ->
                                SkillDetailPage(skillName = key.skillName)
                            }

                            entry<Screen.MessageSearch> {
                                SearchPage()
                            }

                            entry<Screen.Stats> {
                                StatsPage()
                            }
                            entry<Screen.PrivateRoom> {
                                PrivateRoomPage()
                            }
                            entry<Screen.BlueTears> {
                                MoonlightTheme {
                                BlueTearsPage()
                                }
                            }
                            entry<Screen.Jinianri> {
                                MoonlightTheme {
                                JinianriPage()
                                }
                            }
                            entry<Screen.MonthlyRecap> {
                                MoonlightTheme {
                                MonthlyRecapPage()
                                }
                            }

                            entry<Screen.FutureInstruction> {
                                MoonlightTheme {
                                FutureInstructionPage()
                                }
                            }

                            entry<Screen.Privacy> {
                                MoonlightTheme {
                                PrivacyPage()
                                }
                            }

                            entry<Screen.SettingChanges> {
                                MoonlightTheme {
                                SettingChangesPage()
                                }
                            }

                            entry<Screen.Presence> {
                                MoonlightTheme {
                                PresencePage()
                                }
                            }

                            entry<Screen.AssistantPersona> { key ->
                                AssistantPersonaPage(key.id)
                            }
                        }
                    )
                    if (BuildConfig.DEBUG) {
                        Text(
                            text = "[开发模式]",
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                        )
                    }
                    AnimatedVisibility(
                        visible = migrationState is MigrationState.Migrating,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        val state = migrationState as? MigrationState.Migrating
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = stringResource(R.string.db_migrating),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                if (state != null) {
                                    Text(
                                        text = "v${state.from} → v${state.to}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    Toaster(
                        state = toastState,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }
    }
}

sealed interface Screen : NavKey {
    @Serializable
    data class Chat(
        val id: String,
        val text: String? = null,
        val files: List<String> = emptyList(),
        val nodeId: String? = null
    ) : Screen

    @Serializable
    data class ShareHandler(val text: String, val streamUri: String? = null) : Screen

    @Serializable
    @SerialName("games")
    data object Games : Screen

    @Serializable
    data object GoGame : Screen

    @Serializable
    data object Tsumego : Screen

    @Serializable
    data object SettingApps : Screen

    @Serializable
    data object StackChan : Screen

    @Serializable
    data object Archive : Screen

    @Serializable
    data class Reunion(val id: String) : Screen

    @Serializable
    data object HeartbeatLog : Screen

    @Serializable
    data object HeartbeatLoop : Screen

    @Serializable
    data object HeartbeatTimeline : Screen

    @Serializable
    data object Netease : Screen

    @Serializable
    data object Notice : Screen

    @Serializable
    data object NotifyUser : Screen

    @Serializable
    data object Gomoku : Screen

    @Serializable
    data object Ershidian : Screen

    @Serializable
    data object Tarot : Screen

    @Serializable
    data object Jingziqi : Screen

    @Serializable
    data object Chengyu : Screen

    @Serializable
    data object Todo : Screen

    @Serializable
    data object Day : Screen

    @Serializable
    data object Gallery : Screen

    @Serializable
    data object Sticker : Screen

    @Serializable
    data object Bilibili : Screen

    @Serializable
    data object Globe : Screen

    @Serializable
    data object Home : Screen

    @Serializable
    data object PhoneHome : Screen

    @Serializable
    data object History : Screen

    @Serializable
    data object HistoryConversations : Screen

    @Serializable
    data object HistoryMergeConversations : Screen

    @Serializable
    data object Favorite : Screen

    @Serializable
    data object Assistant : Screen

    @Serializable
    data class AssistantDetail(val id: String) : Screen

    @Serializable
    data class ArchivedAssistant(val id: String) : Screen

    @Serializable
    data class ArchivedConversation(val id: String) : Screen

    @Serializable
    data class AssistantBasic(val id: String) : Screen

    @Serializable
    data object Pet : Screen

    @Serializable
    data object Music : Screen

    @Serializable
    data object Soup : Screen
    @Serializable
    data object Story : Screen

    @Serializable
    data object Dream : Screen
    @Serializable
    data object Asmr : Screen

    @Serializable
    data object Library : Screen

    @Serializable
    data object Corner : Screen

    @Serializable
    data object Radio : Screen
    @Serializable
    data object Garden : Screen
    @Serializable
    data object Homestead : Screen

    @Serializable
    data object VoiceWake : Screen

    @Serializable
    data object VoiceStudio : Screen

    @Serializable
    data object VoiceFavorites : Screen

    @Serializable
    data object Heartbeat : Screen

    @Serializable
    data object Health : Screen

    @Serializable
    data object TimeLetter : Screen
    @Serializable
    data object AnyDoor : Screen

    @Serializable
    data object RolePhone : Screen

    @Serializable
    data object Moments : Screen

    @Serializable
    data object Astro : Screen

    @Serializable
    data class Ears(val source: String? = null) : Screen

    @Serializable
    data class AssistantPrompt(val id: String) : Screen

    /** 云端记忆库（只读，小手机记忆库样式） */
    @Serializable
    data object MemoryCloud : Screen

    @Serializable
    data object LocalMemory : Screen

    @Serializable
    data class AssistantRequest(val id: String) : Screen

    @Serializable
    data class AssistantMcp(val id: String) : Screen

    @Serializable
    data class AssistantLocalTool(val id: String) : Screen

    @Serializable
    data class AssistantInjections(val id: String) : Screen

    @Serializable
    data object Translator : Screen

    @Serializable
    data object Setting : Screen

    @Serializable
    data object Backup : Screen

    @Serializable
    data object ImageGen : Screen

    @Serializable
    data object MediaCreationSessions : Screen

    @Serializable
    data class MediaCreation(val id: String) : Screen

    @Serializable
    data class WebView(val url: String = "", val contentId: String = "") : Screen

    @Serializable
    data object Plugins : Screen

    @Serializable
    data object ToolDoctor : Screen

    @Serializable
    data object AppLock : Screen

    @Serializable
    data object SettingTheme : Screen

    @Serializable
    data object SettingPreferences : Screen

    @Serializable
    data object SettingPreferencesTheme : Screen

    @Serializable
    data object SettingPreferencesNotification : Screen

    @Serializable
    data object SettingPreferencesGeneral : Screen

    @Serializable
    data object SettingPreferencesUI : Screen

    @Serializable
    data object SettingPreferencesNetwork : Screen

    @Serializable
    data object SettingProvider : Screen

    @Serializable
    data object SettingOcgUsage : Screen

    @Serializable
    data class SettingProviderDetail(val providerId: String) : Screen

    @Serializable
    data object SettingModels : Screen

    @Serializable
    data object SettingAbout : Screen

    @Serializable
    data object SettingDiagnostics : Screen

    @Serializable
    data object SettingSearch : Screen

    @Serializable
    data class SettingSearchDetail(val serviceId: String) : Screen

    @Serializable
    data object SettingSpeech : Screen

    @Serializable
    data object SettingMedia : Screen

    @Serializable
    data class SettingMediaProviderDetail(val providerId: String) : Screen

    @Serializable
    data object SettingMcp : Screen

    @Serializable
    data class SettingMcpDetail(val serverId: String) : Screen

    @Serializable
    data object SettingDonate : Screen

    @Serializable
    data object QuickStart : Screen

    @Serializable
    data object SettingFiles : Screen

    @Serializable
    data object SettingOldChatImport : Screen

    @Serializable
    data object SettingWeb : Screen

    @Serializable
    data object SettingRemotePhone : Screen

    @Serializable
    data object Debug : Screen

    @Serializable
    data object Log : Screen

    @Serializable
    data object Extensions : Screen

    @Serializable
    data object QuickMessages : Screen

    @Serializable
    data object Prompts : Screen

    @Serializable
    data object Lorebooks : Screen

    @Serializable
    data object Skills : Screen

    @Serializable
    data object Workspaces : Screen

    @Serializable
    data class WorkspaceDetail(val id: String) : Screen

    @Serializable
    data class WorkspaceTerminal(val id: String) : Screen

    /** [id] 为 null 时新建 */
    @Serializable
    data class WorkspaceSshEditor(val id: String? = null) : Screen

    @Serializable
    data class WorkspaceFileEditor(val id: String, val area: String, val path: String) : Screen

    @Serializable
    data class SkillDetail(val skillName: String) : Screen

    @Serializable
    data object MessageSearch : Screen

    @Serializable
    data object Stats : Screen

    @Serializable
    data object PrivateRoom : Screen

    @Serializable
    @SerialName("bluetears")
    data object BlueTears : Screen

    @Serializable
    @SerialName("jinianri")
    data object Jinianri : Screen

    @Serializable
    @SerialName("monthly_recap")
    data object MonthlyRecap : Screen

    @Serializable
    @SerialName("future_instruction")
    data object FutureInstruction : Screen

    @Serializable
    @SerialName("privacy")
    data object Privacy : Screen

    @Serializable
    @SerialName("setting_changes")
    data object SettingChanges : Screen

    @Serializable
    data object Presence : Screen

    @Serializable
    data class AssistantPersona(val id: String) : Screen
}
