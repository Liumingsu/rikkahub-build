package me.rerere.rikkahub.ui.pages.setting.components

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.asr.ASRProviderSetting
import me.rerere.rikkahub.data.asr.ASRVoiceTuning
import me.rerere.rikkahub.data.asr.ASRVoiceTuningStore
import me.rerere.rikkahub.data.asr.NoiseFloorSampler
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.ui.components.OutlinedNumberInput
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * ASR 设置页底部的「语音增强」卡片：全局热词 + 环境声校准。
 *
 * 哪些供应商真能收到热词，在卡片里按当前供应商如实写出来：
 * Step 有 hotwords 参数、OpenAI Realtime 只有 transcription.prompt，其余供应商没有可用参数。
 */
@Composable
fun ASRVoiceTuningCard(
    provider: ASRProviderSetting,
    onValueChange: (ASRProviderSetting) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var tuning by remember { mutableStateOf(ASRVoiceTuningStore.load(context)) }
    var saveError by remember { mutableStateOf<String?>(null) }

    fun save(next: ASRVoiceTuning): Boolean {
        val clean = ASRVoiceTuningStore.sanitize(next)
        tuning = clean
        val ok = ASRVoiceTuningStore.save(context, clean)
        saveError = if (ok) null else "保存失败：写本机存储出错，这次修改可能没保存。"
        return ok
    }

    val hotwordStatus = when (provider) {
        is ASRProviderSetting.Step ->
            "已生效：会和你在这个供应商里填的热词合并，传给 Step 的 hotwords 参数。"
        is ASRProviderSetting.OpenAIRealtime ->
            "已生效：这个接口没有独立热词参数，会拼进 transcription.prompt 一起发给 OpenAI。"
        else ->
            "未生效：当前供应商没有可用的热词参数，热词只保存在本机，不会影响识别。"
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CardGroup(title = { Text("语音增强（热词 / 环境声校准）") }) {
            HotwordsItem(
                tuning = tuning,
                onTuningChange = { next -> save(next) },
                statusText = hotwordStatus,
            )
            NoiseCalibrationItem(
                tuning = tuning,
                onTuningChange = { next -> save(next) },
                note = when (provider) {
                    is ASRProviderSetting.OpenAIRealtime, is ASRProviderSetting.DashScope ->
                        "当前供应商有 VAD 阈值：点右上角「写入阈值」可把建议值填进去，写完还要保存这个供应商才会生效。"
                    else ->
                        "当前供应商没有单独的 VAD 阈值参数：检测结果只作为底噪参考保存，不会改变识别行为。"
                },
                trailing = {
                    val floor = tuning.noiseFloorDb
                    if (floor != null && provider.supportsVadThreshold()) {
                        TextButton(
                            onClick = {
                                val suggested = ASRVoiceTuningStore.suggestedVadThreshold(floor)
                                onValueChange(provider.withVadThreshold(suggested))
                            }
                        ) {
                            Text("写入阈值")
                        }
                    }
                },
            )
        }
        saveError?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/**
 * 语音唤醒页的「灵敏度与底噪」卡片。
 *
 * 语音唤醒目前用手机系统的 SpeechRecognizer，它不暴露 VAD/静音参数，
 * 所以灵敏度、静音时长和底噪基线在这里只保存和展示，不会改变唤醒行为（界面已写明）。
 */
@Composable
fun VoiceWakeTuningCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var tuning by remember { mutableStateOf(ASRVoiceTuningStore.load(context)) }
    var saveError by remember { mutableStateOf<String?>(null) }

    fun save(next: ASRVoiceTuning): Boolean {
        val clean = ASRVoiceTuningStore.sanitize(next)
        tuning = clean
        val ok = ASRVoiceTuningStore.save(context, clean)
        saveError = if (ok) null else "保存失败：写本机存储出错，这次修改可能没保存。"
        return ok
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CardGroup(title = { Text("灵敏度与底噪（暂未生效）") }) {
            formItem(
                headlineContent = { Text("VAD 灵敏度") },
                supportingContent = {
                    Text("数值越大越容易判定有人说话。语音唤醒现在用手机自带语音识别，系统不提供这个参数，这里只保存，暂未生效。")
                },
                trailingContent = {
                    CardGroupValue("${(tuning.wakeVadSensitivity * 100).roundToInt()}%")
                },
            ) {
                Slider(
                    value = tuning.wakeVadSensitivity,
                    onValueChange = { value ->
                        val rounded = (value * 20).roundToInt() / 20f
                        if (rounded != tuning.wakeVadSensitivity) {
                            save(tuning.copy(wakeVadSensitivity = rounded))
                        }
                    },
                    valueRange = 0f..1f,
                    steps = 18,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            formItem(
                headlineContent = { Text("静音时长（毫秒）") },
                supportingContent = { Text("连续安静多久算一句话结束，参考值 1500。语音唤醒暂未接入这个参数。") },
            ) {
                OutlinedNumberInput(
                    value = tuning.wakeSilenceDurationMs,
                    onValueChange = { value ->
                        val clamped = value.coerceIn(
                            ASRVoiceTuningStore.MIN_WAKE_SILENCE_MS,
                            ASRVoiceTuningStore.MAX_WAKE_SILENCE_MS,
                        )
                        if (clamped != tuning.wakeSilenceDurationMs) {
                            save(tuning.copy(wakeSilenceDurationMs = clamped))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = "静音时长（毫秒）",
                )
            }
            NoiseCalibrationItem(
                tuning = tuning,
                onTuningChange = { next -> save(next) },
                note = "底噪基线供以后换成本地 VAD 时参考，现在不会改变唤醒的行为。",
            )
        }
        saveError?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private fun CardGroupScope.HotwordsItem(
    tuning: ASRVoiceTuning,
    onTuningChange: (ASRVoiceTuning) -> Boolean,
    statusText: String,
) {
    formItem(
        headlineContent = { Text("ASR 热词 / 术语提示") },
        supportingContent = {
            Text(
                if (tuning.hotwords.isEmpty()) {
                    "还没填热词。可以填人名、产品名、专有名词，用逗号隔开，最多 ${ASRVoiceTuningStore.MAX_HOTWORDS} 个。"
                } else {
                    "已保存 ${tuning.hotwords.size} 个热词（每个最多 ${ASRVoiceTuningStore.MAX_HOTWORD_LENGTH} 个字）。"
                }
            )
        },
        trailingContent = {
            if (tuning.hotwords.isNotEmpty()) {
                CardGroupValue("${tuning.hotwords.size} 个")
            }
        },
    ) {
        var text by remember { mutableStateOf(tuning.hotwords.joinToString(",")) }
        OutlinedTextField(
            value = text,
            onValueChange = { input ->
                text = input
                val words = ASRVoiceTuningStore.sanitizeHotwords(input.split(",", "，"))
                onTuningChange(tuning.copy(hotwords = words))
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("热词1, 热词2, 热词3") },
        )
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun CardGroupScope.NoiseCalibrationItem(
    tuning: ASRVoiceTuning,
    onTuningChange: (ASRVoiceTuning) -> Boolean,
    note: String,
    trailing: (@Composable () -> Unit)? = null,
) {
    formItem(
        headlineContent = { Text("环境声校准") },
        supportingContent = {
            val floor = tuning.noiseFloorDb
            Text(
                if (floor == null) {
                    "还没检测过。找个安静环境，点下面按钮采样约 3 秒，得到一个底噪基线。"
                } else {
                    val whenText = tuning.noiseCalibratedAt
                        ?.let { "（${formatCalibratedAt(it)} 检测）" }
                        .orEmpty()
                    "底噪基线：约 ${formatDb(floor)} dBFS$whenText，采样 ${tuning.noiseSampleSeconds} 秒；" +
                        "建议 VAD 阈值约 ${formatThreshold(ASRVoiceTuningStore.suggestedVadThreshold(floor))}。"
                }
            )
        },
        trailingContent = trailing,
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val latestTuning by rememberUpdatedState(tuning)
        val latestOnTuningChange by rememberUpdatedState(onTuningChange)
        var sampling by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }

        fun startSampling() {
            if (sampling) return
            sampling = true
            message = "正在检测环境底噪，请保持安静…"
            scope.launch {
                runCatching { NoiseFloorSampler.sample() }
                    .onSuccess { result ->
                        val ok = latestOnTuningChange(
                            latestTuning.copy(
                                noiseFloorDb = result.noiseFloorDb,
                                noiseCalibratedAt = System.currentTimeMillis(),
                                noiseSampleSeconds = result.sampleSeconds.roundToInt(),
                            )
                        )
                        message = if (ok) {
                            "检测完成：底噪约 ${formatDb(result.noiseFloorDb)} dBFS" +
                                "（${result.frames} 帧 / ${formatSeconds(result.sampleSeconds)} 秒）"
                        } else {
                            "检测到了，但保存失败：写本机存储出错。"
                        }
                    }
                    .onFailure { error ->
                        message = error.message?.takeIf { it.isNotBlank() }
                            ?: "检测失败：没拿到麦克风数据"
                    }
                sampling = false
            }
        }

        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            if (granted) {
                startSampling()
            } else {
                message = "没有麦克风权限，无法检测底噪。可以去系统设置里允许本应用使用麦克风。"
            }
        }

        fun onDetectClick() {
            val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) {
                startSampling()
            } else {
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        Button(onClick = { onDetectClick() }, enabled = !sampling) {
            Text(if (sampling) "正在检测…" else "检测 3 秒底噪")
        }
        message?.let { text ->
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
private fun ASRProviderSetting.supportsVadThreshold(): Boolean =
    this is ASRProviderSetting.OpenAIRealtime || this is ASRProviderSetting.DashScope

private fun ASRProviderSetting.withVadThreshold(value: Float): ASRProviderSetting = when (this) {
    is ASRProviderSetting.OpenAIRealtime -> copy(vadThreshold = value.coerceIn(0f, 1f))
    is ASRProviderSetting.DashScope -> copy(vadThreshold = value.coerceIn(-1f, 1f))
    else -> this
}

private fun formatDb(value: Float): String = String.format(Locale.US, "%.1f", value)

private fun formatThreshold(value: Float): String = String.format(Locale.US, "%.2f", value)

private fun formatSeconds(value: Float): String = String.format(Locale.US, "%.1f", value)

private fun formatCalibratedAt(timestamp: Long): String =
    SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(timestamp))
