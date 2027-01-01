package me.rerere.rikkahub.data.ai.tools.local

import me.rerere.rikkahub.data.schedule.buildFutureInstructionTools
import me.rerere.rikkahub.data.moments.buildMomentsTools
import me.rerere.rikkahub.data.followup.FollowUpStore
import me.rerere.rikkahub.data.followup.buildFollowUpTools
import android.content.Context
import me.rerere.ai.core.Tool
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.isFloatingChatWindowOn
import me.rerere.rikkahub.phoneuse.isPhoneUseCheckedInSystem
import me.rerere.tts.provider.TTSManager
import kotlin.uuid.Uuid

class LocalTools(
    private val context: Context,
    private val eventBus: AppEventBus,
    private val ttsManager: TTSManager,
    private val settingsStore: SettingsStore,
    private val phoneUseManager: PhoneUseManager,
    private val filesManager: FilesManager,
) {
    val javascriptTool by lazy { buildJavascriptTool() }

    val timeTool by lazy { buildTimeInfoTool() }

    val clipboardTool by lazy { buildClipboardTool(context) }

    val ttsTool by lazy { buildTextToSpeechTool(eventBus, ttsManager, settingsStore) }

    val healthTool by lazy {
        buildHealthTool(context)
    }

    val voiceMessageTool by lazy {
        buildVoiceMessageTool(context, ttsManager, settingsStore)
    }

    val askUserTool by lazy { buildAskUserTool() }

    val screenTimeTool by lazy { buildScreenTimeTool(context, eventBus) }

    val calendarQueryTool by lazy { buildCalendarQueryTool(context) }

    val calendarCreateTool by lazy { buildCalendarCreateTool(context) }

    val chartDisplayTool by lazy { buildChartDisplayTool() }

    // 往昔搜索：查旧对话

    // 生图：用「模型设置 → 生图模型」里选的那个
    val generateImageTool by lazy { buildGenerateImageTool(context, settingsStore) }

    // 表情包：从本地表情库挑一张发出去
    val sendStickerTool by lazy { buildSendStickerTool(context) }

    val appLockTool by lazy { buildAppLockTool(context) }

    val pluginTools by lazy {
        me.rerere.rikkahub.plugin.buildPluginTools(context)
    }

    // 产品知识：写给先生看的手册，常驻，不确定功能/入口/工具用法时按章查

    val phoneUseTool by lazy {
        buildPhoneUseTool(
            ownPackageName = context.packageName,
            manager = phoneUseManager,
            isFloatingWindowOn = { isFloatingChatWindowOn(context, settingsStore.settingsFlow.value) },
            isCheckedInSystem = { isPhoneUseCheckedInSystem(context) },
            saveScreenshot = { bytes ->
                filesManager.createChatFilesByByteArrays(
                    byteArrays = listOf(bytes),
                    displayName = "screenshot.jpg",
                    mimeType = "image/jpeg",
                ).first().toString()
            },
        )
    }

    val remotePhoneTool by lazy {
        buildRemotePhoneTool(
            settingsStore = settingsStore,
            saveScreenshot = { bytes ->
                filesManager.createChatFilesByByteArrays(
                    byteArrays = listOf(bytes),
                    displayName = "remote_screenshot.jpg",
                    mimeType = "image/jpeg",
                ).first().toString()
            },
        )
    }

    /**
     * [assistant]/[conversationId] 是 #128 来电工具的绑定信息：ChatToolFactory 每次生成时传入
     * 当前助手与会话；工具自检页等只列举工具的场景可省略（此时 call_me 会以 call_binding_missing 失败）。
     */
    fun getTools(
        options: List<LocalToolOption>,
        assistant: Assistant? = null,
        conversationId: Uuid? = null,
    ): List<Tool> {
        val tools = mutableListOf<Tool>()
        if (options.contains(LocalToolOption.JavascriptEngine)) {
            tools.add(javascriptTool)
        }
        if (options.contains(LocalToolOption.TimeInfo)) {
            tools.add(timeTool)
        }
        if (options.contains(LocalToolOption.Clipboard)) {
            tools.add(clipboardTool)
        }
        if (options.contains(LocalToolOption.Tts)) {
            tools.add(ttsTool)
        }
        if (options.contains(LocalToolOption.AskUser)) {
            tools.add(askUserTool)
        }
        if (options.contains(LocalToolOption.ScreenTime)) {
            tools.add(screenTimeTool)
        }
        if (options.contains(LocalToolOption.Calendar)) {
            tools.add(calendarQueryTool)
            tools.add(calendarCreateTool)
        }
        if (options.contains(LocalToolOption.ChartDisplay)) {
            tools.add(chartDisplayTool)
        }
        if (options.contains(LocalToolOption.ImageGen)) {
            tools.addAll(
                buildMediaWorkshopTools(
                    context = context,
                    conversationId = conversationId?.toString(),
                    assistantName = assistant?.name,
                )
            )
        }
        // 表情包：在助手的本地工具里打开「表情包」后才提供
        if (options.contains(LocalToolOption.Sticker)) {
            tools.add(sendStickerTool)
        }
        if (options.contains(LocalToolOption.ArchiveSearch)) {
            tools.add(buildArchiveSearchTool(context, assistant?.id ?: Uuid.NIL))
        }
        // 应用锁工具始终可用：小机被明确要求时才锁
        tools.add(appLockTool)
        // 产品知识手册：常驻，遇到不确定的功能、入口或工具用法时查
        tools.addAll(buildProductKnowledgeTools(context, assistant?.id ?: Uuid.NIL))
        // 插件工具：只加已启用的插件
        tools.addAll(pluginTools)
        // 语音条：它自己决定发不发
        tools.add(voiceMessageTool)
        // 来电：它主动打电话过来；call_me 绑定发起时的当前助手与会话，end_voice_call 只结束自己的来电
        tools.addAll(
            buildVoiceCallTools(
                context = context,
                assistantId = assistant?.id?.toString().orEmpty(),
                assistantName = assistant?.name.orEmpty(),
                conversationId = conversationId?.toString().orEmpty(),
            )
        )
        // 健康：读健康数据（自动优先 Health Connect，回退旧手环库）
        tools.add(healthTool)
        // 时间感 + 哨兵：知道现在几点，也能自己约什么时候醒
        // ELO-002：哨兵/查岗工具严格按会话助手的 UUID 读写，不按全局当前助手或名字。
        tools.addAll(buildSentinelTools(context, assistant?.id))
        // 待办和提醒
        tools.addAll(buildTodoTools(context, assistant?.id ?: Uuid.NIL))
        tools.addAll(buildFutureInstructionTools(context, assistant?.id ?: Uuid.NIL))
        // 主动跟进：她打开开关后才把待续清单工具交给先生
        val boundAssistantId = assistant?.id
        if (boundAssistantId != null && FollowUpStore.isEnabled(context, boundAssistantId) && conversationId != null) {
            tools.addAll(buildFollowUpTools(context, conversationId.toString(), boundAssistantId))
        }
        // 主动通知（notify_user）：默认关闭，助手本地工具里开启后才注册；每次调用仍走原生 needsApproval 审批。
        if (options.contains(LocalToolOption.NotifyUser)) {
            tools.addAll(
                buildNotifyUserTools(
                    context = context,
                    assistantId = assistant?.id?.toString().orEmpty(),
                    conversationId = conversationId?.toString().orEmpty(),
                )
            )
        }
        // 读通知（get_notifications）：默认关闭；仅当通知页开启记录且未暂停、并已授予通知使用权时注册；每次读取仍需审批。
        if (options.contains(LocalToolOption.GetNotifications) && noticeQueryToolAvailable(context)) {
            tools.addAll(
                buildGetNotificationsTools(
                    context = context,
                    assistantId = assistant?.id?.toString().orEmpty(),
                    conversationId = conversationId?.toString().orEmpty(),
                )
            )
        }
        // 私密室（#217）：默认关闭；存在本地助手 id 时注册，可读写性由 PrivateRoomStore 的 allowedAssistantIds + 解锁状态把关。
        if (options.contains(LocalToolOption.PrivateRoom)) {
            val assistantId = assistant?.id?.toString().orEmpty()
            if (assistantId.isNotBlank()) {
                tools.addAll(buildPrivateRoomTools(context = context, assistantId = assistantId))
            }
        }
        // 围棋对弈：它真的跟你下
        tools.addAll(buildGoGameTools(context))
        // 五子棋：它真的能下
        tools.addAll(buildGomokuTools(context))
        // 24点：它陪她一起算（在助手设置里打开「24点」才启用）
        if (options.contains(LocalToolOption.Ershidian)) {
            tools.addAll(buildErshidianTools(context))
        }

        // 井字棋：在助手的本地工具里打开后才提供（与围棋/五子棋的无条件注册不同）
        if (options.contains(LocalToolOption.Jingziqi)) {
            tools.addAll(buildJingziqiTools(context))
        }
        // 成语接龙：跟先生一起接，始终可用（同五子棋）
        tools.addAll(buildChengyuTools(context))
        // 宠物：看状态、照顾
        tools.addAll(buildPetTools(context, assistant?.id ?: Uuid.NIL))
        // 音乐：选歌、切歌、停
        tools.addAll(buildMusicTools(context))
        // 一起听歌：在助手的本地工具里打开后，才有搜歌/歌单/歌词/口味/每日歌单这些只读工具
        if (options.contains(LocalToolOption.MusicTogether)) {
            tools.addAll(buildMusicTogetherTools(context))
        }
        // 念头池和梦：在助手的本地工具里打开后，才有 dream_note / dream_write / dream_read
        if (options.contains(LocalToolOption.Dream)) {
            tools.addAll(buildDreamTools(context, assistant?.id ?: Uuid.NIL))
        }
        // 海龟汤：它当主持
        tools.addAll(buildSoupTools(context, assistant?.id ?: Uuid.NIL))
        // 藏书阁：书目和某一章
        tools.addAll(buildBookTools(context))
        // 先生写批注：在助手的本地工具里打开「书页批注」后才提供 book_annotate
        if (options.contains(LocalToolOption.BookAnnotate)) {
            tools.addAll(buildBookAnnotationTools(context))
        }
        // 后花园：它能读也能写
        tools.addAll(
            buildGardenTools(context, assistant?.id ?: Uuid.NIL) {
                settingsStore.settingsFlow.value.assistants.firstOrNull { it.id == assistant?.id }?.name.orEmpty()
            }
        )
        // 钓鱼：先生自己下竿、查图鉴、放/捞漂流瓶
        tools.addAll(
            buildFishingTools(context, assistant?.id ?: Uuid.NIL) {
                settingsStore.settingsFlow.value.assistants.firstOrNull { it.id == assistant?.id }?.name.orEmpty()
            }
        )
        // 家园小院：先生也能看院子、种花、添柴、浇水、摘花、收籽
        tools.addAll(buildHomesteadTools(context, assistant?.id ?: Uuid.NIL))
        // 相册：分组只读
        tools.addAll(buildGalleryTools(context, filesManager))
        // 塔罗 / 星盘 / 任意门 / 听声音：已落盘结果的只读视图
        tools.addAll(buildExtraReadTools(context))
        // 不支持的渠道和系统版本上，之前在别处开过（比如导入的备份）也不提供
        if (options.contains(LocalToolOption.PhoneUse) && PhoneUseManager.isSupported) {
            tools.add(phoneUseTool)
        }
        if (options.contains(LocalToolOption.RemotePhone)) {
            tools.add(remotePhoneTool)
        }
        // 时间锁信件：在助手的本地工具里打开后，才有 letter
        if (options.contains(LocalToolOption.Letter)) {
            tools.addAll(buildLetterTools(context, assistant?.id ?: Uuid.NIL))
        }
        // 朋友圈：在助手的本地工具里打开后，才有 moment_post
        if (options.contains(LocalToolOption.Moments)) {
            tools.addAll(buildMomentsTools(context, assistant?.id ?: Uuid.NIL))
        }
        // 角色手机：在助手的本地工具里打开后，才有 role_phone
        if (options.contains(LocalToolOption.RolePhone)) {
            tools.addAll(buildRolePhoneTools(context, assistant?.id ?: Uuid.NIL))
        }
        // 听声音：在助手的本地工具里打开后，才有 ears
        if (options.contains(LocalToolOption.Ears)) {
            tools.add(buildEarsTool(context))
        }
        return tools
    }
}
