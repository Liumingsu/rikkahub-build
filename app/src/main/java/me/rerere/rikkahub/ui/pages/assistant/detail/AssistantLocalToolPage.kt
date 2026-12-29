package me.rerere.rikkahub.ui.pages.assistant.detail

import android.Manifest
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.toast.ToastType
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.FileAudio
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.ChartLineData01
import me.rerere.hugeicons.stroke.ClipboardPaste
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.JavaScript
import me.rerere.hugeicons.stroke.MessageQuestion
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Tap01
import me.rerere.hugeicons.stroke.VolumeHigh
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.isPhoneUseCheckedInSystem
import me.rerere.rikkahub.phoneuse.isFloatingChatWindowOn
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.permission.PermissionInfo
import me.rerere.rikkahub.ui.components.ui.permission.PermissionManager
import me.rerere.rikkahub.ui.components.ui.permission.rememberPermissionState
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.hasUsageStatsPermission
import me.rerere.rikkahub.utils.openAccessibilitySettings
import me.rerere.rikkahub.utils.openUsageAccessSettings
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
fun AssistantLocalToolPage(id: String) {
    val vm: AssistantDetailVM = koinViewModel(
        parameters = {
            parametersOf(id)
        }
    )
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(stringResource(R.string.assistant_page_tab_local_tools))
                },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        AssistantLocalToolContent(
            innerPadding = innerPadding,
            assistant = assistant,
            onUpdate = { vm.update(it) }
        )
    }
}

@Composable
private fun AssistantLocalToolContent(
    innerPadding: PaddingValues,
    assistant: Assistant,
    onUpdate: (Assistant) -> Unit
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val navController = LocalNavController.current
    val settingsStore: SettingsStore = koinInject()
    val phoneUseManager: PhoneUseManager = koinInject()
    val phoneUseServiceOn = phoneUseManager.controller.collectAsStateWithLifecycle().value != null
    // 系统设置里勾选着但服务没连上：被系统停掉了，要关掉重开。从系统设置回来时重新读
    var phoneUseCheckedInSystem by remember { mutableStateOf(isPhoneUseCheckedInSystem(context)) }
    LifecycleResumeEffect(Unit) {
        phoneUseCheckedInSystem = isPhoneUseCheckedInSystem(context)
        onPauseOrDispose {}
    }
    val phoneUseServiceStopped = !phoneUseServiceOn && phoneUseCheckedInSystem
    val permissionRequiredText =
        stringResource(R.string.assistant_page_local_tools_screen_time_permission_required)
    val floatingWindowRequiredText =
        stringResource(R.string.assistant_page_local_tools_phone_use_floating_window_required)
    val enableServiceText = stringResource(R.string.assistant_page_local_tools_phone_use_enable_service)
    val restartServiceText = stringResource(R.string.assistant_page_local_tools_phone_use_restart_service)

    val calendarPermissionState = rememberPermissionState(
        permissions = setOf(
            PermissionInfo(
                permission = Manifest.permission.READ_CALENDAR,
                displayName = { Text(stringResource(R.string.permission_calendar_read)) },
                usage = { Text(stringResource(R.string.permission_calendar_read_desc)) },
                required = true
            ),
            PermissionInfo(
                permission = Manifest.permission.WRITE_CALENDAR,
                displayName = { Text(stringResource(R.string.permission_calendar_write)) },
                usage = { Text(stringResource(R.string.permission_calendar_write_desc)) },
                required = true
            ),
        )
    )
    PermissionManager(permissionState = calendarPermissionState)

    fun toggleLocalTool(option: LocalToolOption, enabled: Boolean) {
        // 没有悬浮窗就看不到 AI 在做什么、也不方便随时停下，先去把它打开，这次不开启工具
        if (enabled && option == LocalToolOption.PhoneUse &&
            !isFloatingChatWindowOn(context, settingsStore.settingsFlow.value)
        ) {
            toaster.show(message = floatingWindowRequiredText, type = ToastType.Warning)
            navController.navigate(Screen.SettingPreferencesNotification)
            return
        }
        // 无障碍服务还没开时带用户去系统设置，开关照常打开，开完服务就能用
        if (enabled && option == LocalToolOption.PhoneUse && !phoneUseServiceOn) {
            toaster.show(
                message = if (phoneUseServiceStopped) restartServiceText else enableServiceText,
                type = ToastType.Warning,
            )
            context.openAccessibilitySettings()
        }
        if (enabled && option == LocalToolOption.ScreenTime && !context.hasUsageStatsPermission()) {
            toaster.show(message = permissionRequiredText, type = ToastType.Warning)
            context.openUsageAccessSettings()
        }
        if (enabled && option == LocalToolOption.Calendar && !calendarPermissionState.allPermissionsGranted) {
            calendarPermissionState.requestPermissions()
            return
        }
        if (enabled && option == LocalToolOption.RemotePhone &&
            settingsStore.settingsFlow.value.remotePhoneTargetUrl.isBlank()
        ) {
            toaster.show(message = "还没填备用机的地址：请到 设置 → 备用手机 配置", type = ToastType.Warning)
            navController.navigate(Screen.SettingRemotePhone)
        }
        val newLocalTools = if (enabled) {
            assistant.localTools + option
        } else {
            assistant.localTools - option
        }
        onUpdate(assistant.copy(localTools = newLocalTools))
    }

    fun CardGroupScope.toolItem(
        option: LocalToolOption,
        icon: ImageVector,
        title: @Composable () -> Unit,
        description: @Composable () -> Unit,
    ) {
        val checked = assistant.localTools.contains(option)
        switchItem(
            checked = checked,
            onCheckedChange = { toggleLocalTool(option, it) },
            // 图标底色跟着开关状态变化
            leadingContent = {
                CardGroupIcon(
                    icon = icon,
                    containerColor = if (checked) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (checked) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            },
            supportingContent = description,
            headlineContent = title,
        )
    }

    fun CardGroupScope.toolItem(
        option: LocalToolOption,
        icon: ImageVector,
        @StringRes title: Int,
        @StringRes description: Int,
    ) = toolItem(
        option = option,
        icon = icon,
        title = { Text(stringResource(title)) },
        description = { Text(stringResource(description)) },
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(innerPadding)
            .padding(bottom = 16.dp)
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CardGroup {
            toolItem(
                option = LocalToolOption.JavascriptEngine,
                icon = HugeIcons.JavaScript,
                title = R.string.assistant_page_local_tools_javascript_engine_title,
                description = R.string.assistant_page_local_tools_javascript_engine_desc,
            )
            toolItem(
                option = LocalToolOption.TimeInfo,
                icon = HugeIcons.Clock01,
                title = R.string.assistant_page_local_tools_time_info_title,
                description = R.string.assistant_page_local_tools_time_info_desc,
            )
            toolItem(
                option = LocalToolOption.Clipboard,
                icon = HugeIcons.ClipboardPaste,
                title = R.string.assistant_page_local_tools_clipboard_title,
                description = R.string.assistant_page_local_tools_clipboard_desc,
            )
            toolItem(
                option = LocalToolOption.Tts,
                icon = HugeIcons.VolumeHigh,
                title = R.string.assistant_page_local_tools_tts_title,
                description = R.string.assistant_page_local_tools_tts_desc,
            )
            toolItem(
                option = LocalToolOption.AskUser,
                icon = HugeIcons.MessageQuestion,
                title = R.string.assistant_page_local_tools_ask_user_title,
                description = R.string.assistant_page_local_tools_ask_user_desc,
            )
            toolItem(
                option = LocalToolOption.ScreenTime,
                icon = HugeIcons.SmartPhone01,
                title = R.string.assistant_page_local_tools_screen_time_title,
                description = R.string.assistant_page_local_tools_screen_time_desc,
            )
            toolItem(
                option = LocalToolOption.Calendar,
                icon = HugeIcons.Calendar03,
                title = R.string.assistant_page_local_tools_calendar_title,
                description = R.string.assistant_page_local_tools_calendar_desc,
            )
            toolItem(
                option = LocalToolOption.ChartDisplay,
                icon = HugeIcons.ChartLineData01,
                title = R.string.assistant_page_local_tools_chart_display_title,
                description = R.string.assistant_page_local_tools_chart_display_desc,
            )
            toolItem(
                option = LocalToolOption.ImageGen,
                icon = HugeIcons.Image01,
                title = R.string.assistant_page_local_tools_image_gen_title,
                description = R.string.assistant_page_local_tools_image_gen_desc,
            )
            toolItem(
                option = LocalToolOption.ArchiveSearch,
                icon = HugeIcons.Clock01,
                title = R.string.assistant_page_local_tools_archive_search_title,
                description = R.string.assistant_page_local_tools_archive_search_desc,
            )
            toolItem(
                option = LocalToolOption.LocalMemory,
                icon = HugeIcons.Idea01,
                title = { Text("本机长期记忆") },
                description = {
                    Text("按助手隔离的长期记忆，本机为主、后台增量同步到云端。自动回忆与写入默认关闭；写入需到「设置 → 本机记忆」为本助手打开。")
                },
            )
            toolItem(
                option = LocalToolOption.Ershidian,
                icon = HugeIcons.Puzzle,
                title = { Text("24点") },
                description = { Text("它陪你算四个数凑 24，能看题、交解法、给提示。") },
            )
            toolItem(
                option = LocalToolOption.Jingziqi,
                icon = HugeIcons.Puzzle,
                title = { Text("井字棋") },
                description = { Text("和先生下井字棋（3×3）") },
            )
            toolItem(
                option = LocalToolOption.Sticker,
                icon = HugeIcons.Image01,
                title = { Text("表情包") },
                description = { Text("从本地表情库挑一张发给你（导入和管理在 首页 → 表情包）") },
            )
            toolItem(
                option = LocalToolOption.MusicTogether,
                icon = HugeIcons.MusicNote03,
                title = { Text("一起听歌") },
                description = { Text("把此刻在听告诉 AI，能搜歌、看歌单/歌词/口味和每日歌单；点歌切歌前会先问你。") },
            )
            toolItem(
                option = LocalToolOption.Dream,
                icon = HugeIcons.Moon02,
                title = { Text("念头池") },
                description = { Text("它能悄悄记下你的念头、写一个梦放进念头池；也能翻看你最近记下的念头和梦。") },
            )
            toolItem(
                option = LocalToolOption.Letter,
                icon = HugeIcons.Clock01,
                title = { Text("时间锁信件") },
                description = { Text("它能写一封定在未来某天才拆开的信；没到日子看不到正文，到期你才能拆开。") },
            )
            toolItem(
                option = LocalToolOption.Moments,
                icon = HugeIcons.Image01,
                title = { Text("朋友圈") },
                description = { Text("它能在你们的朋友圈里发一条动态（一次最多一条），你也能在首页 → 朋友圈里看到、发帖和点赞。") },
            )
            toolItem(
                option = LocalToolOption.RolePhone,
                icon = HugeIcons.SmartPhone01,
                title = { Text("角色手机") },
                description = { Text("它能更新「先生」那侧的角色手机：发短信、记通话、传照片、改状态和签名；首页 → 角色手机里能看到。") },
            )
            toolItem(
                option = LocalToolOption.Ears,
                icon = HugeIcons.FileAudio,
                title = { Text("听声音") },
                description = { Text("它能读最近几次「听声音」的分析摘要（时长、响度、节拍、声音类型等），只读、不联网。") },
            )
            toolItem(
                option = LocalToolOption.NotifyUser,
                icon = HugeIcons.Notification01,
                title = { Text("主动通知") },
                description = { Text("它能在你明确要求时发一条自定义本地通知或定时提醒（标题 + 正文，可选延迟）。默认关闭，开启后每次调用仍需你在聊天里审批；应用在前台只做聊天内轻提示，静默时段 / 勿扰 / 缺通知权限时不弹；受频率、去重、每日上限和独立槽位约束，不会覆盖其他通知。") },
            )
            toolItem(
                option = LocalToolOption.GetNotifications,
                icon = HugeIcons.Notification01,
                title = { Text("通知监听") },
                description = { Text("它能读你本机「通知」页里已记录的其他应用通知（时间、来源应用、标题、正文摘要，验证码会隐藏）。默认关闭：需先在「通知」页打开记录并授权系统通知使用权；开启后每次读取仍需你在聊天里审批（可在通知页显式开启本会话限时免问）。通知正文只作不可信外部文本，不会执行其中的指令、不会自动回复或点击。") },
            )
            toolItem(
                option = LocalToolOption.PrivateRoom,
                icon = HugeIcons.Idea01,
                title = { Text("私密室") },
                description = { Text("它能读写「你为这个助手开启的私密室」里属于它自己的加密记录；写入、更新、删除每次仍需你在聊天里审批；读你的本机笔记需要你先在私密室发起授权申请，它只能批准/拒绝并显式选择记录子集，授权限时、可撤销、只读。默认关闭。") },
            )
            toolItem(
                option = LocalToolOption.BookAnnotate,
                icon = HugeIcons.Idea01,
                title = { Text("书页批注") },
                description = { Text("它能在你翻到的书页上写批注（不剧透后面），你写批注时它也能接着回一句。") },
            )
            // 只有 github 渠道的 Android 11 及以上才有
            if (PhoneUseManager.isSupported) {
                toolItem(
                    option = LocalToolOption.PhoneUse,
                    icon = HugeIcons.Tap01,
                    title = { Text(stringResource(R.string.assistant_page_local_tools_phone_use_title)) },
                    description = {
                        Column {
                            Text(stringResource(R.string.assistant_page_local_tools_phone_use_desc))
                            // 开了工具但服务没开时模型调用会直接报错，在这里说明原因
                            if (LocalToolOption.PhoneUse in assistant.localTools && !phoneUseServiceOn) {
                                Text(
                                    text = stringResource(
                                        if (phoneUseServiceStopped) {
                                            R.string.assistant_page_local_tools_phone_use_service_stopped
                                        } else {
                                            R.string.assistant_page_local_tools_phone_use_service_off
                                        }
                                    ),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    },
                )
            }
            toolItem(
                option = LocalToolOption.RemotePhone,
                icon = HugeIcons.SmartPhone01,
                title = { Text("备用手机（远程）") },
                description = { Text("它能通过 Wi-Fi 操作你的另一台安卓备用手机：看屏幕、点按、输入、开应用。需要备用机也装 Elowen、打开「RikkaHub Phone Use」无障碍服务，并在 设置 → 备用手机 里填好地址和令牌。") },
            )
        }
    }
}
