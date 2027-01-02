package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.rikkahub.data.wake.WakeWordStore
import me.rerere.rikkahub.service.VoiceWakeService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.pages.setting.components.WakeResponseCard
import me.rerere.rikkahub.ui.pages.setting.components.VoiceWakeTuningCard
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.components.moonlight.MoonlightComposeTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSwitch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingVoiceWakePage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var enabled by remember { mutableStateOf(WakeWordStore.isEnabled(context)) }
    var phrase by remember { mutableStateOf(WakeWordStore.phrase(context)) }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("语音唤醒") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                CardGroup(title = { Text("开关") }) {
                    item(
                        onClick = {
                            enabled = !enabled
                            WakeWordStore.setEnabled(context, enabled)
                            if (enabled) VoiceWakeService.start(context) else VoiceWakeService.stop(context)
                        },
                        leadingContent = { Icon(HugeIcons.Mic01, contentDescription = null) },
                        supportingContent = {
                            Text(if (enabled) "在后台听着，通知栏会有一条常驻" else "不听了")
                        },
                        headlineContent = { Text("叫名字就叫醒它") },
                        trailingContent = { MoonlightSwitch(checked = enabled, onCheckedChange = null) },
                    )
                    item(
                        headlineContent = {
                            MoonlightComposeTextField(
                                value = phrase,
                                onValueChange = {
                                    phrase = it
                                    WakeWordStore.setPhrase(context, it)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("唤醒词") },
                            )
                        },
                        supportingContent = { Text("默认「小机」。改完要重新开关一次才生效") },
                    )
                }
            }

            item {
                WakeResponseCard(wakeEnabled = enabled)
            }

            item {
                CardGroup(title = { Text("弹窗权限") }) {
                    val canDraw = me.rerere.rikkahub.service.WakeWordOverlay.canDraw(context)
                    item(
                        onClick = {
                            if (!canDraw) {
                                val intent = android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    android.net.Uri.parse("package:${context.packageName}"),
                                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { context.startActivity(intent) }
                            }
                        },
                        headlineContent = { Text(if (canDraw) "已允许浮在其他应用上面" else "去开「显示在其他应用上层」") },
                        supportingContent = {
                            Text(
                                if (canDraw) "喊唤醒词时会弹出小卡片，问你进不进来"
                                else "不开的话，只能收到一条通知，没有按钮可点",
                            )
                        },
                    )
                }
            }

            item {
                VoiceWakeTuningCard()
            }

            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "它用的是手机自带的语音识别，不是离线模型。断网或者手机语音服务不可用时可能听不见。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "听到唤醒词后弹一条提醒，点开就进聊天；开了上面的「唤醒时先说一句」时，会先随机播一句提前生成好的回应并显示字幕，再弹出提醒。现在还不能直接开始通话。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
