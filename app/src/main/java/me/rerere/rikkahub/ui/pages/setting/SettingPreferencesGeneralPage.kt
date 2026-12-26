package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.AUTO_COMPRESS_THRESHOLD_RANGE
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.DisplayMaterialMode
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.hooks.rememberSharedPreferenceBoolean
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.MaterialBubbleBlurRange
import me.rerere.rikkahub.ui.theme.MaterialInterfaceBlurRange
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

@Composable
fun SettingPreferencesGeneralPage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    var displaySetting by remember(settings) { mutableStateOf(settings.displaySetting) }
    var ttsPlaybackSpeed by remember(settings.defaultTTSPlaybackSpeed) {
        mutableFloatStateOf(settings.defaultTTSPlaybackSpeed)
    }

    fun updateDisplaySetting(setting: DisplaySetting) {
        displaySetting = setting
        vm.updateSettings { it.copy(displaySetting = setting) }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(stringResource(R.string.setting_page_preferences_general))
                },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                var createNewConversationOnStart by rememberSharedPreferenceBoolean(
                    "create_new_conversation_on_start",
                    true
                )
                CardGroup {
                    switchItem(
                        checked = createNewConversationOnStart,
                        onCheckedChange = { createNewConversationOnStart = it },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_create_new_conversation_on_start_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_create_new_conversation_on_start_title)) },
                    )
                    switchItem(
                        checked = displaySetting.sendOnEnter,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(sendOnEnter = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_send_on_enter_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_send_on_enter_title)) },
                    )
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = settings.enableAutoCompress,
                        onCheckedChange = {
                            vm.updateSettings { latest -> latest.copy(enableAutoCompress = it) }
                        },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_auto_compress_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_auto_compress_title)) },
                    )
                    if (settings.enableAutoCompress) {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_display_page_auto_compress_threshold_title)) },
                            supportingContent = { Text(stringResource(R.string.setting_display_page_auto_compress_threshold_desc)) },
                            trailingContent = {
                                CardGroupValue("${(settings.autoCompressThreshold * 100).roundToInt()}%")
                            },
                        ) {
                            Slider(
                                value = settings.autoCompressThreshold,
                                onValueChange = {
                                    // 按 5% 取整，避免浮点误差存成 0.79999995 之类的值
                                    val value = (it * 20).roundToInt() / 20f
                                    vm.updateSettings { latest -> latest.copy(autoCompressThreshold = value) }
                                },
                                valueRange = AUTO_COMPRESS_THRESHOLD_RANGE,
                                steps = 8,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = displaySetting.showMessageJumper,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(showMessageJumper = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_show_message_jumper_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_show_message_jumper_title)) },
                    )
                    if (displaySetting.showMessageJumper) {
                        switchItem(
                            checked = displaySetting.messageJumperOnLeft,
                            onCheckedChange = { updateDisplaySetting(displaySetting.copy(messageJumperOnLeft = it)) },
                            supportingContent = { Text(stringResource(R.string.setting_display_page_message_jumper_position_desc)) },
                            headlineContent = { Text(stringResource(R.string.setting_display_page_message_jumper_position_title)) },
                        )
                    }
                    switchItem(
                        checked = displaySetting.enableAutoScroll,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(enableAutoScroll = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_enable_auto_scroll_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_enable_auto_scroll_title)) },
                    )
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = displaySetting.materialEnabled,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(materialEnabled = it)) },
                        supportingContent = { Text("统一控制首页、游戏页、输入区、顶栏与气泡的玻璃/模糊质感；关闭后全部停用实时模糊，回退为静态材质。") },
                        headlineContent = { Text("统一材质效果") },
                    )
                    if (displaySetting.materialEnabled) {
                        formItem(
                            headlineContent = { Text("材质档位") },
                            supportingContent = { Text("跟随主题沿用现有皮肤；纯色关闭实时模糊；半透明只做磨砂；玻璃额外启用液态高光与折射。") },
                        ) {
                            ConnectedChoiceButtons(
                                options = DisplayMaterialMode.entries,
                                selected = displaySetting.materialMode,
                                onSelect = { updateDisplaySetting(displaySetting.copy(materialMode = it)) },
                            ) { mode, selected ->
                                ConnectedChoiceLabel(
                                    text = materialModeLabel(mode),
                                    selected = selected,
                                )
                            }
                        }
                        if (displaySetting.materialMode != DisplayMaterialMode.SOLID) {
                            switchItem(
                                checked = displaySetting.pageRealtimeRendering,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(pageRealtimeRendering = it))
                                },
                                supportingContent = { Text("控制首页、游戏页、输入区与顶栏的实时模糊/折射；关闭后只保留静态半透明底色，不影响下方聊天气泡开关。") },
                                headlineContent = { Text("页面实时渲染") },
                            )
                            formItem(
                                headlineContent = { Text("界面模糊半径") },
                                supportingContent = { Text("作用于首页、游戏页、输入区与顶栏；实际半径会按设备能力和背景图自动封顶。") },
                                trailingContent = {
                                    CardGroupValue("${displaySetting.interfaceBlurRadius.roundToInt()} dp")
                                },
                            ) {
                                Slider(
                                    value = displaySetting.interfaceBlurRadius.coerceIn(
                                        MaterialInterfaceBlurRange.start,
                                        MaterialInterfaceBlurRange.endInclusive,
                                    ),
                                    onValueChange = {
                                        updateDisplaySetting(
                                            displaySetting.copy(interfaceBlurRadius = it.roundToInt().toFloat()),
                                        )
                                    },
                                    valueRange = MaterialInterfaceBlurRange,
                                    steps = (MaterialInterfaceBlurRange.endInclusive - MaterialInterfaceBlurRange.start).roundToInt() - 1,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            switchItem(
                                checked = displaySetting.chatBubbleRealtimeBlur,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(chatBubbleRealtimeBlur = it))
                                },
                                supportingContent = { Text("仅当气泡下方有聊天背景图或渐变时生效；默认关闭，保留现有半透明气泡与流光描边回退。") },
                                headlineContent = { Text("聊天气泡实时模糊") },
                            )
                            if (displaySetting.chatBubbleRealtimeBlur) {
                                formItem(
                                    headlineContent = { Text("气泡模糊半径") },
                                    supportingContent = { Text("气泡建立独立的背景采样层；流式输出中的气泡会等生成结束再启用，避免逐字重采样。") },
                                    trailingContent = {
                                        CardGroupValue("${displaySetting.chatBubbleBlurRadius.roundToInt()} dp")
                                    },
                                ) {
                                    Slider(
                                        value = displaySetting.chatBubbleBlurRadius.coerceIn(
                                            MaterialBubbleBlurRange.start,
                                            MaterialBubbleBlurRange.endInclusive,
                                        ),
                                        onValueChange = {
                                            updateDisplaySetting(
                                                displaySetting.copy(chatBubbleBlurRadius = it.roundToInt().toFloat()),
                                            )
                                        },
                                        valueRange = MaterialBubbleBlurRange,
                                        steps = (MaterialBubbleBlurRange.endInclusive - MaterialBubbleBlurRange.start).roundToInt() - 1,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                        switchItem(
                            checked = displaySetting.materialAutoDowngrade,
                            onCheckedChange = {
                                updateDisplaySetting(displaySetting.copy(materialAutoDowngrade = it))
                            },
                            supportingContent = { Text("检测到低内存设备、省电模式或系统关闭动画时，自动停用实时模糊并回退到静态材质；关掉则始终按上方档位执行。") },
                            headlineContent = { Text("低端机 / 省电 / 减弱动效自动降级") },
                        )
                    }
                    switchItem(
                        checked = displaySetting.enableMessageGenerationHapticEffect,
                        onCheckedChange = {
                            updateDisplaySetting(displaySetting.copy(enableMessageGenerationHapticEffect = it))
                        },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_enable_message_generation_haptic_effect_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_enable_message_generation_haptic_effect_title)) },
                    )
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = displaySetting.skipCropImage,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(skipCropImage = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_skip_crop_image_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_skip_crop_image_title)) },
                    )
                    switchItem(
                        checked = displaySetting.pasteLongTextAsFile,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(pasteLongTextAsFile = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_paste_long_text_as_file_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_paste_long_text_as_file_title)) },
                    )
                    if (displaySetting.pasteLongTextAsFile) {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_display_page_paste_long_text_threshold_title)) },
                            trailingContent = { CardGroupValue("${displaySetting.pasteLongTextThreshold}") },
                        ) {
                            Slider(
                                value = displaySetting.pasteLongTextThreshold.toFloat(),
                                onValueChange = {
                                    updateDisplaySetting(displaySetting.copy(pasteLongTextThreshold = it.toInt()))
                                },
                                valueRange = 100f..10000f,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = displaySetting.enableVolumeKeyScroll,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(enableVolumeKeyScroll = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_volume_key_scroll_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_volume_key_scroll_title)) },
                    )
                    if (displaySetting.enableVolumeKeyScroll) {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_display_page_volume_key_scroll_ratio)) },
                            trailingContent = { CardGroupValue("${(displaySetting.volumeKeyScrollRatio * 100).toInt()}%") },
                        ) {
                            Slider(
                                value = displaySetting.volumeKeyScrollRatio,
                                onValueChange = {
                                    updateDisplaySetting(displaySetting.copy(volumeKeyScrollRatio = it))
                                },
                                valueRange = 0.25f..1.0f,
                                steps = 2,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item {
                CardGroup(
                    title = { Text(stringResource(R.string.setting_page_tts_settings)) },
                ) {
                    formItem(
                        headlineContent = { Text(stringResource(R.string.setting_tts_page_default_playback_speed)) },
                        supportingContent = { Text(stringResource(R.string.setting_tts_page_default_playback_speed_description)) },
                        trailingContent = { CardGroupValue("x${"%.1f".format(ttsPlaybackSpeed)}") },
                    ) {
                        Slider(
                            value = ttsPlaybackSpeed,
                            onValueChange = {
                                ttsPlaybackSpeed = (it * 10).roundToInt() / 10f
                            },
                            onValueChangeFinished = {
                                vm.updateSettings {
                                    it.copy(defaultTTSPlaybackSpeed = ttsPlaybackSpeed)
                                }
                            },
                            valueRange = 0.5f..2.0f,
                            steps = 14,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    switchItem(
                        checked = displaySetting.ttsOnlyReadQuoted,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(ttsOnlyReadQuoted = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_tts_only_read_quoted_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_tts_only_read_quoted_title)) },
                    )
                    switchItem(
                        checked = displaySetting.ttsOnlyReadOutsideBrackets,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(ttsOnlyReadOutsideBrackets = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_tts_read_outside_brackets_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_tts_read_outside_brackets_title)) },
                    )
                    switchItem(
                        checked = displaySetting.autoPlayTTSAfterGeneration,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(autoPlayTTSAfterGeneration = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_auto_play_tts_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_auto_play_tts_title)) },
                    )
                    switchItem(
                        checked = displaySetting.voiceModeListenWhileReplying,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(voiceModeListenWhileReplying = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_voice_listen_while_replying_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_voice_listen_while_replying_title)) },
                    )
                }
            }
        }
    }
}

private fun materialModeLabel(mode: DisplayMaterialMode): String = when (mode) {
    DisplayMaterialMode.FOLLOW_THEME -> "跟随主题"
    DisplayMaterialMode.SOLID -> "纯色"
    DisplayMaterialMode.TRANSLUCENT -> "半透明"
    DisplayMaterialMode.GLASS -> "玻璃"
}
