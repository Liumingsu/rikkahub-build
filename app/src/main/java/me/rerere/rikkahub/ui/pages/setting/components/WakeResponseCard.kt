package me.rerere.rikkahub.ui.pages.setting.components

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.wake.WakeResponseGenerator
import me.rerere.rikkahub.data.wake.WakeResponseStore
import me.rerere.rikkahub.data.wake.WakeVoicePlayer
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.tts.provider.TTSManager
import org.koin.compose.koinInject

private data class WakeNotice(val text: String, val isError: Boolean)

/**
 * 「唤醒时先说一句」设置卡：
 * - 开关只读写本地偏好，打开本身不联网、不产生费用；
 * - 「生成回应」是唯一的生成入口：用当前助手人设 + 当前对话模型写 3~5 句短句，
 *   再用当前 TTS 逐句预合成到应用私有目录；旧回应整批替换；
 * - 试听只读本地缓存文件；删除会同时删元数据和音频文件；
 * - 助手/音色/语调/供应商变化、关闭开关、缓存过期都会让旧回应失效并被清理
 *   （页面进入与设置变化时清理，后台由 VoiceWakeService 低频兜底）。
 */
@Composable
fun WakeResponseCard(
    modifier: Modifier = Modifier,
    /** 「叫名字就叫醒它」总开关当前是否打开，只用于提示文案。 */
    wakeEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val settingsStore: SettingsStore = koinInject()
    val providerManager: ProviderManager = koinInject()
    val usageRecorder: UsageRecorder = koinInject()
    val ttsManager: TTSManager = koinInject()
    val generator = remember(context.applicationContext, settingsStore, providerManager, usageRecorder, ttsManager) {
        WakeResponseGenerator(
            context = context.applicationContext,
            settingsStore = settingsStore,
            providerManager = providerManager,
            usageRecorder = usageRecorder,
            ttsManager = ttsManager,
        )
    }
    val scope = rememberCoroutineScope()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()

    var enabled by remember { mutableStateOf(WakeResponseStore.isEnabled(context)) }
    var entries by remember { mutableStateOf(emptyList<WakeResponseStore.WakeResponse>()) }
    var generating by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<WakeNotice?>(null) }
    var generateJob by remember { mutableStateOf<Job?>(null) }
    var previewEntryId by remember { mutableStateOf<String?>(null) }
    val previewHolder = remember { mutableStateOf<MediaPlayer?>(null) }

    fun stopPreview() {
        val player = previewHolder.value
        previewHolder.value = null
        previewEntryId = null
        if (player != null) {
            runCatching { player.setOnCompletionListener(null) }
            runCatching { player.setOnErrorListener(null) }
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.release() }
        }
    }

    fun playPreview(entry: WakeResponseStore.WakeResponse) {
        stopPreview()
        val file = WakeResponseStore.fileFor(context, entry)
        if (!file.isFile || file.length() <= 0L) {
            notice = WakeNotice("这条语音文件已经不在了，请重新生成。", isError = true)
            scope.launch {
                entries = withContext(Dispatchers.IO) {
                    runCatching { WakeResponseStore.loadEntries(context) }.getOrDefault(emptyList())
                }
            }
            return
        }
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            // 试听的是刚合成好的本地小文件，时长 1~3 秒；直接在页面线程准备即可。
            player.setDataSource(file.absolutePath)
            player.prepare()
            player.setVolume(1f, 1f)
            player.setOnCompletionListener {
                if (previewHolder.value === player) stopPreview()
            }
            player.setOnErrorListener { _, _, _ ->
                if (previewHolder.value === player) {
                    stopPreview()
                    notice = WakeNotice("试听失败，这条语音可能已损坏。可以删掉后重新生成。", isError = true)
                }
                true
            }
            previewHolder.value = player
            previewEntryId = entry.id
            player.start()
        } catch (t: Throwable) {
            if (previewHolder.value === player) {
                previewHolder.value = null
                previewEntryId = null
            }
            runCatching { player.release() }
            notice = WakeNotice("试听失败，这条语音可能已损坏。可以删掉后重新生成。", isError = true)
        }
    }

    fun toggleLibrary(next: Boolean) {
        enabled = next
        notice = null
        WakeResponseStore.setEnabled(context, next)
        if (!next) {
            // 关掉就取消正在进行的生成并实际删除音频与元数据，不把旧回应留在手机上。
            generateJob?.cancel()
            generateJob = null
            generating = false
            progress = ""
            stopPreview()
            // 如果此刻正好在播唤醒回应，也立刻停掉并释放播放器，不让已删掉的缓存继续出声。
            runCatching { WakeVoicePlayer.stop(notifyFailure = false) }
            entries = emptyList()
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { WakeResponseStore.clear(context) }
                }
                if (!WakeResponseStore.isEnabled(context)) {
                    entries = emptyList()
                    notice = WakeNotice("已关闭，并把已生成的回应和语音文件从手机里清掉了。", isError = false)
                }
            }
        } else {
            notice = WakeNotice("已打开。打开本身不联网、不扣费；点「生成回应」后才会调用模型和语音服务。", isError = false)
        }
    }

    fun startGenerate() {
        if (generating) return
        stopPreview()
        generating = true
        progress = "正在准备…"
        notice = null
        generateJob = scope.launch {
            try {
                val result = generator.generate { text ->
                    scope.launch { progress = text }
                }
                when (result) {
                    is WakeResponseGenerator.Result.Success -> {
                        entries = result.entries
                        val message = buildString {
                            append("已生成 ${result.entries.size} 句可用回应")
                            if (result.failedLines > 0) append("（有 ${result.failedLines} 句语音合成失败，已跳过）")
                            if (result.replaced > 0) append("，替换了之前的 ${result.replaced} 句")
                            append("。")
                        }
                        notice = WakeNotice(message, isError = false)
                    }
                    is WakeResponseGenerator.Result.Failure -> {
                        notice = WakeNotice(result.message, isError = true)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val reason = t.message?.replace('\n', ' ')?.trim().orEmpty().take(120)
                notice = WakeNotice("生成失败：${reason.ifBlank { "未知错误" }}。旧回应仍可用。", isError = true)
            } finally {
                generating = false
                progress = ""
            }
        }
    }

    fun deleteEntry(entry: WakeResponseStore.WakeResponse) {
        if (previewEntryId == entry.id) stopPreview()
        scope.launch {
            val before = entries.size
            val remaining = withContext(Dispatchers.IO) {
                runCatching { WakeResponseStore.deleteEntry(context, entry.id) }
                runCatching { WakeResponseStore.loadEntries(context) }.getOrDefault(emptyList())
            }
            entries = remaining
            notice = if (remaining.size < before) {
                WakeNotice("已删除一句，还剩 ${remaining.size} 句。", isError = false)
            } else {
                WakeNotice("这句已经不在了，回应库已刷新。", isError = false)
            }
        }
    }

    // 进入页面、设置变化或开关变化时：按当前助手/音色/语调/供应商清掉失效条目与孤儿文件。
    LaunchedEffect(settings, enabled) {
        if (!enabled) {
            entries = emptyList()
            return@LaunchedEffect
        }
        if (settings.init) return@LaunchedEffect
        entries = withContext(Dispatchers.IO) {
            runCatching {
                WakeResponseStore.sync(context, settings)
                WakeResponseStore.loadEntries(context)
            }.getOrDefault(emptyList())
        }
        if (previewEntryId != null && entries.none { it.id == previewEntryId }) stopPreview()
    }

    // 离开页面时若还在试听，停掉并释放播放器；正在进行的生成由 rememberCoroutineScope 取消并清理临时文件。
    DisposableEffect(Unit) {
        onDispose { stopPreview() }
    }

    val profile = remember(settings, enabled) {
        // settings.init == true 表示启动占位配置尚未读盘完成，不能用来比对助手/音色
        if (settings.init || !enabled) {
            null
        } else {
            runCatching { WakeResponseStore.buildProfile(context, settings) }.getOrNull()
        }
    }
    val timeFormat = remember { SimpleDateFormat("MM月dd日 HH:mm", Locale.CHINA) }
    val ttlDays = (WakeResponseStore.TTL_MS / (24L * 60 * 60 * 1000L)).coerceAtLeast(1L)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CardGroup(title = { Text("唤醒时先说一句") }) {
            item(
                onClick = { toggleLibrary(!enabled) },
                headlineContent = { Text("先说一句再提醒") },
                supportingContent = {
                    Text(
                        "打开后，喊醒它时先从下面随机播一句预录回应（同时显示字幕），再弹出原来的提醒；" +
                            "下面没有可用回应时直接走原来的提醒。只读本机缓存，不把声音交给其它应用。"
                    )
                },
                trailingContent = { Switch(checked = enabled, onCheckedChange = null) },
            )

            if (enabled) {
                item(
                    headlineContent = { Text("当前绑定") },
                    supportingContent = {
                        val current = profile
                        Text(
                            when {
                                settings.init -> "正在读取当前设置…"
                                current == null -> "还读不到当前助手或可用的语音服务，请先到「语音」里选好 TTS，再回来生成。"
                                else -> "助手：${current.assistantName} · 音色：${current.voiceLabel}" +
                                    if (wakeEnabled) "" else "。注意：「叫名字就叫醒它」现在是关的，要打开它才会播放。"
                            }
                        )
                    },
                )

                item(
                    headlineContent = { Text("生成前请知道") },
                    supportingContent = {
                        Text(
                            "点「生成」会调用你当前选择的对话模型写 5 句短回应，再逐句调用当前 TTS 合成，都会产生相应费用；" +
                                "耗时取决于网络、模型和语音服务速度。最多保存 ${WakeResponseStore.MAX_RESPONSES} 句、至少 ${WakeResponseStore.MIN_RESPONSES} 句，" +
                                "生成成功会整批替换旧回应；中途失败或取消不会破坏旧回应。缓存 ${ttlDays} 天后过期。"
                        )
                    },
                )

                item(
                    headlineContent = { Text("什么时候不播") },
                    supportingContent = {
                        Text(
                            "系统静音或媒体音量为 0、通话/通信模式中、语音文件缺失或损坏、缓存过期、" +
                                "当前助手或音色已变化时，都会自动退回原来的提醒，不会卡住唤醒。"
                        )
                    },
                )

                formItem(
                    headlineContent = {
                        Text(
                            when {
                                generating -> "正在生成回应…"
                                entries.isEmpty() -> "还没有可用的回应语音"
                                else -> "已有 ${entries.size} 句回应语音（上限 ${WakeResponseStore.MAX_RESPONSES} 句）"
                            }
                        )
                    },
                    supportingContent = {
                        Text(
                            when {
                                generating -> progress.ifBlank { "正在准备…" }
                                entries.isEmpty() -> "点下面的按钮，让当前助手用当前音色说几句醒来时的第一句话。"
                                else -> "生成时会整批换成新的一批；只想要新的，可先直接点「重新生成」。"
                            }
                        )
                    },
                ) {
                    if (generating) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { startGenerate() },
                            enabled = !generating && !settings.init && profile != null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                when {
                                    generating -> "生成中…"
                                    entries.isEmpty() -> "生成回应"
                                    else -> "重新生成"
                                }
                            )
                        }
                        if (entries.isNotEmpty() && !generating) {
                            FilledTonalButton(
                                onClick = { toggleLibrary(false) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("清空并关闭")
                            }
                        }
                    }
                }

                entries.forEach { entry ->
                    val previewing = previewEntryId == entry.id
                    formItem(
                        headlineContent = { Text("「${entry.text}」") },
                        supportingContent = {
                            Text(
                                "助手 ${entry.assistantName} · 音色 ${entry.voiceLabel} · 约 " +
                                    String.format(Locale.CHINA, "%.1f", entry.durationMs / 1000.0) +
                                    " 秒 · 有效至 ${timeFormat.format(Date(entry.expiresAt))}"
                            )
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(onClick = { if (previewing) stopPreview() else playPreview(entry) }) {
                                Text(if (previewing) "停止试听" else "试听")
                            }
                            TextButton(
                                onClick = { deleteEntry(entry) },
                            ) {
                                Text("删除", color = MaterialTheme.colorScheme.error)
                            }
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }

                if (entries.isEmpty() && !generating) {
                    item(
                        headlineContent = { Text("现在还没有回应") },
                        supportingContent = { Text("空着的时候不会播任何声音，唤醒后照旧弹出提醒。") },
                    )
                }
            }
        }

        notice?.let { current ->
            Text(
                text = current.text,
                style = MaterialTheme.typography.bodySmall,
                color = if (current.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Text(
            text = "回应语音只生成在应用私有目录里，模型只能返回文字，碰不到手机文件；语音库也不会被提供给模型当工具。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}
