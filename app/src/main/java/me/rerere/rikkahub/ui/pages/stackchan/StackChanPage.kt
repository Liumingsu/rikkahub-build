package me.rerere.rikkahub.ui.pages.stackchan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Camera01
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.data.stackchan.StackChanClient
import me.rerere.rikkahub.data.stackchan.StackChanDevice
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors

/**
 * 小机器人：看看它在不在，顺手指挥它动一下。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StackChanPage() {
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var devices by remember { mutableStateOf<List<StackChanDevice>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf("") }
    var brightness by remember { mutableStateOf(80f) }
    var volume by remember { mutableStateOf(60f) }

    fun refresh() {
        scope.launch {
            loading = true
            StackChanClient.devices().let { result ->
                result
                    .onSuccess { devices = it }
                    .onFailure { note = "连不上服务器：${it.message}" }
            }
            loading = false
        }
    }

    fun doIt(text: String, block: suspend () -> Result<String>) {
        scope.launch {
            block()
                .onSuccess { note = text }
                .onFailure { note = it.message ?: "没成功" }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val online = devices.isNotEmpty()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("小机器人") },
                navigationIcon = { BackButton() },
                actions = {
                    TextButton(onClick = { refresh() }) { Text("刷新") }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ---- 状态 ----
            item {
                CardGroup {
                    item(
                        headlineContent = {
                            Text(if (online) "在线" else if (loading) "正在找它" else "不在线")
                        },
                        supportingContent = {
                            Text(
                                if (online) {
                                    devices.first().deviceId
                                } else {
                                    "按一下它的头，或者对它说「Hi, StackChan」，它醒过来就连上了"
                                }
                            )
                        },
                    )
                }
            }

            // ---- 转头 ----
            item {
                CardGroup {
                    item(
                        headlineContent = { Text("转头") },
                        supportingContent = {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    onClick = { doIt("转过去了") { StackChanClient.head(-35) } },
                                    enabled = online,
                                ) {
                                    Icon(HugeIcons.ArrowLeft01, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text(" 左边")
                                }
                                TextButton(
                                    onClick = { doIt("回正了") { StackChanClient.head(0) } },
                                    enabled = online,
                                ) { Text("回正") }
                                TextButton(
                                    onClick = { doIt("转过去了") { StackChanClient.head(35) } },
                                    enabled = online,
                                ) {
                                    Text("右边 ")
                                    Icon(HugeIcons.ArrowRight01, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            }
                        },
                    )
                }
            }

            // ---- 灯 ----
            item {
                CardGroup {
                    item(
                        headlineContent = { Text("灯色") },
                        supportingContent = {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TextButton(onClick = { doIt("暖一点") { StackChanClient.led(100, 80, 50) } }, enabled = online) { Text("暖白") }
                                TextButton(onClick = { doIt("紫了") { StackChanClient.led(80, 40, 160) } }, enabled = online) { Text("紫") }
                                TextButton(onClick = { doIt("绿了") { StackChanClient.led(0, 140, 60) } }, enabled = online) { Text("绿") }
                                TextButton(onClick = { doIt("关了") { StackChanClient.led(0, 0, 0) } }, enabled = online) { Text("关") }
                            }
                        },
                    )
                }
            }

            // ---- 亮度 ----
            item {
                CardGroup {
                    item(
                        headlineContent = { Text("屏幕亮度 ${brightness.toInt()}") },
                        supportingContent = {
                            Slider(
                                value = brightness,
                                onValueChange = { brightness = it },
                                onValueChangeFinished = {
                                    doIt("亮度调到 ${brightness.toInt()}") {
                                        StackChanClient.brightness(brightness.toInt())
                                    }
                                },
                                valueRange = 0f..100f,
                                enabled = online,
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("音量 ${volume.toInt()}") },
                        supportingContent = {
                            Slider(
                                value = volume,
                                onValueChange = { volume = it },
                                onValueChangeFinished = {
                                    doIt("音量调到 ${volume.toInt()}") {
                                        StackChanClient.volume(volume.toInt())
                                    }
                                },
                                valueRange = 0f..100f,
                                enabled = online,
                            )
                        },
                    )
                }
            }

            // ---- 拍照 ----
            item {
                CardGroup {
                    item(
                        onClick = { doIt("看了一眼") { StackChanClient.takePhoto() } },
                        headlineContent = { Text("看一眼") },
                        supportingContent = { Text("让它用摄像头看看前面是什么") },
                        leadingContent = {
                            Icon(
                                HugeIcons.Camera01,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        },
                    )
                }
            }

            if (note.isNotBlank()) {
                item {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}
