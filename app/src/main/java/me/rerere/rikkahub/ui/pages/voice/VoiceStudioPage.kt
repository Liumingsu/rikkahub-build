package me.rerere.rikkahub.ui.pages.voice

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.PresetReverb
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.voice.VoiceBubbleMaker
import me.rerere.rikkahub.data.voice.VoiceMix
import me.rerere.rikkahub.data.voice.VoiceMixStore
import me.rerere.rikkahub.data.voice.VoiceTonePreset
import me.rerere.rikkahub.data.voice.VoiceTonePresets
import me.rerere.rikkahub.data.voice.VoiceToneStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.tts.model.AudioFormat
import me.rerere.tts.model.TTSRequest
import me.rerere.tts.provider.TTSManager
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightComposeTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilterChip
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSlider

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceStudioPage() {
    val context = LocalContext.current
    val ttsManager = koinInject<TTSManager>()
    val settingsStore = koinInject<SettingsStore>()
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var mix by remember { mutableStateOf(VoiceMixStore.load(context)) }
    var toneId by remember { mutableStateOf(VoiceToneStore.current(context)) }
    var sample by remember { mutableStateOf("今天降温了，出门记得多穿一件。") }
    var status by remember { mutableStateOf("") }
    var previewPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var previewReverb by remember { mutableStateOf<PresetReverb?>(null) }

    fun stopPreview() {
        runCatching { previewPlayer?.stop() }
        runCatching { previewPlayer?.release() }
        runCatching { previewReverb?.enabled = false }
        runCatching { previewReverb?.release() }
        previewPlayer = null
        previewReverb = null
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { previewPlayer?.stop() }
            runCatching { previewPlayer?.release() }
            runCatching { previewReverb?.enabled = false }
            runCatching { previewReverb?.release() }
        }
    }

    fun playSample() {
        stopPreview()
        status = "正在生成…"
        val tone: VoiceTonePreset = VoiceTonePresets.find(toneId)
        val snapshotMix = mix
        scope.launch {
            val provider = settingsStore.settingsFlow.value.getSelectedTTSProvider()
            if (provider == null) {
                status = "还没有选择语音合成服务"
                return@launch
            }
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val effective = VoiceMixStore.applyToProvider(provider, snapshotMix, tone)
                    val spoken = VoiceMixStore.applyToneToText(effective, sample, tone)
                    val buffer = java.io.ByteArrayOutputStream()
                    var format: AudioFormat? = null
                    var sampleRate: Int? = null
                    ttsManager.generateSpeech(effective, TTSRequest(text = spoken)).collect { chunk ->
                        if (format == null) format = chunk.format
                        if (sampleRate == null) sampleRate = chunk.sampleRate
                        buffer.write(chunk.data)
                    }
                    if (buffer.size() == 0) return@runCatching null
                    val audioFormat = format ?: AudioFormat.MP3
                    val bytes = if (audioFormat == AudioFormat.PCM) {
                        VoiceBubbleMaker.wrapPcmToWav(buffer.toByteArray(), sampleRate ?: 24000)
                    } else {
                        buffer.toByteArray()
                    }
                    val ext = if (audioFormat == AudioFormat.PCM) "wav" else audioFormat.name.lowercase()
                    val out = java.io.File(context.cacheDir, "voice_preview.$ext")
                    out.writeBytes(bytes)
                    if (out.length() == 0L) null else out
                }.getOrNull()
            }
            if (file == null) {
                status = "生成失败"
                return@launch
            }
            withContext(Dispatchers.Main) {
                stopPreview()
                val tuning = VoiceMixStore.tuning(snapshotMix, tone)
                val result = runCatching {
                    val player = MediaPlayer()
                    previewPlayer = player
                    player.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    player.setDataSource(file.absolutePath)
                    player.prepare()
                    // 语速、音调、距离感叠在一起；空间感按强度选混响档位
                    player.playbackParams = PlaybackParams()
                        .setSpeed(tuning.speed)
                        .setPitch(tuning.pitch)
                    player.setVolume(tuning.volume, tuning.volume)
                    val reverb = if (tuning.reverb > 0.01f) {
                        PresetReverb(0, player.audioSessionId).also {
                            it.preset = when {
                                tuning.reverb >= 0.66f -> PresetReverb.PRESET_LARGEHALL
                                tuning.reverb >= 0.33f -> PresetReverb.PRESET_MEDIUMHALL
                                else -> PresetReverb.PRESET_SMALLROOM
                            }
                            it.enabled = true
                        }
                    } else {
                        null
                    }
                    previewReverb = reverb
                    player.setOnCompletionListener { stopPreview() }
                    player.start()
                }
                if (result.isFailure) {
                    stopPreview()
                    status = "播放失败：${result.exceptionOrNull()?.message}"
                } else {
                    status = "在放了"
                }
            }
        }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("语音台") },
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
                val tone = VoiceTonePresets.find(toneId)
                CardGroup(title = { Text("语气 · ${VoiceTonePresets.all.size} 种") }) {
                    item(
                        headlineContent = {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(VoiceTonePresets.all.size) { index ->
                                    val option = VoiceTonePresets.all[index]
                                    MoonlightFilterChip(
                                        selected = option.id == toneId,
                                        onClick = {
                                            toneId = option.id
                                            VoiceToneStore.saveCurrent(context, option.id)
                                        },
                                        label = { Text(option.name) },
                                    )
                                }
                            }
                        },
                        supportingContent = {
                            Text("${tone.name}：${tone.description}。选中的语气会成为新语音条的默认语气，也会叠到下面的语速/音调上")
                        },
                    )
                }
            }

            item {
                CardGroup(title = { Text("试一句") }) {
                    item(
                        headlineContent = {
                            MoonlightComposeTextField(
                                value = sample,
                                onValueChange = { sample = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("要念的话") },
                            )
                        },
                    )
                    item(
                        headlineContent = {
                            MoonlightButton(onClick = { playSample() }, modifier = Modifier.fillMaxWidth()) {
                                Text(if (status.isBlank()) "试听" else status)
                            }
                        },
                    )
                }
            }

            item {
                CardGroup(title = { Text("预设") }) {
                    item(
                        headlineContent = {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(VoiceMixStore.presets.size) { index ->
                                    val (preset, desc) = VoiceMixStore.presets[index]
                                    MoonlightFilterChip(
                                        selected = mix.presetName == preset.presetName,
                                        onClick = {
                                            // 预设管语速/音调/空间感/距离感，用户填的音色不丢
                                            mix = preset.copy(voice = mix.voice)
                                            VoiceMixStore.save(context, mix)
                                        },
                                        label = { Text(preset.presetName) },
                                    )
                                }
                            }
                        },
                        supportingContent = { Text("选一个，下面的参数会跟着变") },
                    )
                }
            }

            item {
                CardGroup(title = { Text("细调") }) {
                    item(
                        headlineContent = {
                            MoonlightComposeTextField(
                                value = mix.voice,
                                onValueChange = {
                                    mix = mix.copy(voice = it)
                                    VoiceMixStore.save(context, mix)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("音色") },
                                placeholder = { Text("留空跟随语音服务里选的声线") },
                                singleLine = true,
                            )
                        },
                        supportingContent = {
                            Text("各服务音色名不同，例如 alloy、Kore、female-shaonv；系统语音不支持覆盖")
                        },
                    )
                    item(
                        headlineContent = { Text("语速 ${"%.2f".format(mix.speed)}") },
                        supportingContent = {
                            MoonlightSlider(
                                value = mix.speed,
                                onValueChange = { mix = mix.copy(speed = it, presetName = "自定义") },
                                onValueChangeFinished = { VoiceMixStore.save(context, mix) },
                                valueRange = 0.75f..1.3f,
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("音调 ${"%.2f".format(mix.pitch)}") },
                        supportingContent = {
                            MoonlightSlider(
                                value = mix.pitch,
                                onValueChange = { mix = mix.copy(pitch = it, presetName = "自定义") },
                                onValueChangeFinished = { VoiceMixStore.save(context, mix) },
                                valueRange = 0.8f..1.2f,
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("空间感 ${(mix.reverb * 100).toInt()}%") },
                        supportingContent = {
                            MoonlightSlider(
                                value = mix.reverb,
                                onValueChange = { mix = mix.copy(reverb = it, presetName = "自定义") },
                                onValueChangeFinished = { VoiceMixStore.save(context, mix) },
                                valueRange = 0f..1f,
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("距离感 ${(mix.distance * 100).toInt()}%") },
                        supportingContent = {
                            MoonlightSlider(
                                value = mix.distance,
                                onValueChange = { mix = mix.copy(distance = it, presetName = "自定义") },
                                onValueChangeFinished = { VoiceMixStore.save(context, mix) },
                                valueRange = 0f..1f,
                            )
                        },
                    )
                }
            }

            item {
                Text(
                    "试听和语音条都会用这套参数：越远声音越轻、略低，尾音越空；音色覆盖只影响接下来新合成的语音。空间感拉太满会糊，别开到最大。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
