package me.rerere.rikkahub.ui.activity

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.fragment.app.FragmentActivity
import me.rerere.rikkahub.data.applock.AppLockGuard
import me.rerere.rikkahub.data.applock.AppLockLog
import me.rerere.rikkahub.data.applock.AppLockStore
import me.rerere.rikkahub.ui.theme.RikkahubTheme

/**
 * 被锁的应用被打开时弹出来的解锁页。
 *
 * 三种情形严格分开：
 * 1. 「仅 AI 可解除」模式（require_pin=false）：只展示应用图标、名称和留言，**不渲染** PIN 输入框、
 *    解锁按钮、指纹/面容入口或任何用户自助解锁入口；唯一按钮是「回桌面」。解除只能由模型 unlock。
 * 2. 普通密码模式且本机已设 PIN：允许输入 4–6 位数字密码（或已录入的指纹/面容）自助解锁；也可回桌面。
 * 3. 普通密码模式但还没设 PIN：不渲染密码框/解锁按钮/指纹，只提示无法在此解锁并把路指回对话或设置页。
 *
 * 边界：这是无障碍前台拦截 + 悬浮层，不是系统级强制；可被用户关闭无障碍/撤销悬浮窗/强停/卸载绕过。
 */
class AppLockUnlockActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val target = intent.getStringExtra(EXTRA_TARGET).orEmpty()

        setContent {
            RikkahubTheme {
                UnlockScreen(
                    target = target,
                    onUnlocked = { by ->
                        if (target.isNotBlank()) {
                            // 仅 AI 可解除模式只有模型 unlock 能解除：即使用户在页面打开后恰好被切成该模式，也拒绝这里放行。
                            val aiOnlyNow = AppLockStore.isLocked(this, target) &&
                                !AppLockStore.requirePin(this, target)
                            if (aiOnlyNow) {
                                AppLockLog.d(this, "[用户] 拒绝在解锁页用${by}解锁 $target：该锁已是仅先生可解除模式，只能由模型解除")
                            } else {
                                AppLockGuard.grantGrace(target)
                                val label = runCatching {
                                    val info = packageManager.getApplicationInfo(target, 0)
                                    packageManager.getApplicationLabel(info).toString()
                                }.getOrDefault(target)
                                // 与 AppLockGuard 的普通模式放行窗口一致：60 秒（锁保留，到期后重新拦截）。
                                AppLockLog.d(this, "[用户] 在解锁页用${by}解锁 $label（$target），放行 60 秒（锁保留）")
                                launchTarget(target)
                            }
                        }
                        finish()
                    },
                    onGiveUp = {
                        AppLockGuard.goHome()
                        finish()
                    },
                    biometricReady = canUseBiometric(),
                    onAskBiometric = { onOk ->
                        askBiometric {
                            onOk()
                        }
                    },
                )
            }
        }
    }

    /** 这部手机有没有能用的指纹或面容。只在普通密码模式下才会用到。 */
    private fun canUseBiometric(): Boolean = runCatching {
        BiometricManager.from(this)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)

    private fun askBiometric(onOk: () -> Unit) {
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onOk()
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("解锁应用")
            .setSubtitle("用指纹或面容进入；也可以取消后输入数字密码")
            .setNegativeButtonText("用密码")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            .build()
        runCatching { prompt.authenticate(info) }
    }

    private fun launchTarget(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return
        runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        }
    }

    companion object {
        const val EXTRA_TARGET = "target_package"
    }
}

/** 屏幕状态快照，进入页面时确定；避免解锁过程中状态抖动。 */
private data class UnlockSnapshot(
    val appLabel: String,
    val icon: ImageBitmap?,
    /** 进入页面时这个包是否确实处于锁定状态。 */
    val locked: Boolean,
    /** 仅 AI 可解除（require_pin=false）。 */
    val aiOnly: Boolean,
    /** 本机是否已设置 PIN（旧哈希也算）。 */
    val hasPin: Boolean,
    /** 该应用当前将显示的留言（自定义 → 通用留言 → 内置兜底）。 */
    val message: String,
)

@Composable
private fun UnlockScreen(
    target: String,
    onUnlocked: (by: String) -> Unit,
    onGiveUp: () -> Unit,
    biometricReady: Boolean = false,
    onAskBiometric: (() -> Unit) -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val snap = remember(target) {
        val locked = target.isNotBlank() && AppLockStore.isLocked(context, target)
        val aiOnly = locked && !AppLockStore.requirePin(context, target)
        val label = runCatching {
            val info = context.packageManager.getApplicationInfo(target, 0)
            context.packageManager.getApplicationLabel(info).toString()
        }.getOrDefault("这个应用")
        val icon = runCatching {
            context.packageManager.getApplicationIcon(target).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()
        UnlockSnapshot(
            appLabel = label,
            icon = icon,
            locked = locked,
            aiOnly = aiOnly,
            hasPin = AppLockStore.hasPin(context),
            message = if (locked) AppLockStore.effectiveMessage(context, target) else "",
        )
    }

    val selfService = snap.locked && !snap.aiOnly && snap.hasPin
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var biometricAsked by remember { mutableStateOf(false) }

    // 指纹/面容只在普通密码模式且已设 PIN 时自动问一次；仅 AI 可解除模式绝不触发。
    LaunchedEffect(biometricReady, selfService, snap.locked, snap.aiOnly) {
        if (biometricReady && selfService && !snap.aiOnly && !biometricAsked) {
            biometricAsked = true
            onAskBiometric { onUnlocked("指纹或面容") }
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (snap.icon != null) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(96.dp),
                ) {
                    Image(
                        bitmap = snap.icon,
                        contentDescription = "${snap.appLabel} 的图标",
                        modifier = Modifier.padding(20.dp),
                    )
                }
                Spacer(Modifier.height(18.dp))
            }

            when {
                !snap.locked -> {
                    Text(
                        text = "现在不用解锁",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "「${snap.appLabel}」此刻没有被锁，可能已经到期，或是先生已经解除了。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))
                    PrimaryPillButton(text = "打开 ${snap.appLabel}", onClick = { onUnlocked("免密（已不在锁定中）") })
                    Spacer(Modifier.height(10.dp))
                    QuietButton(text = "算了，回桌面", onClick = onGiveUp)
                }

                snap.aiOnly -> {
                    // 仅 AI 可解除：不给密码框、指纹、解锁按钮或任何自助解锁入口，只展示图标 + 留言 + 回桌面。
                    Text(
                        text = "${snap.appLabel} 被先生锁着",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    MessagePanel(message = snap.message)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "这个锁设成了「仅先生可解除」：这里没有密码输入，也不能自助解锁。回对话里跟先生说一声，由先生解除。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))
                    PrimaryPillButton(text = "回桌面", onClick = onGiveUp)
                }

                !snap.hasPin -> {
                    // 普通密码模式但还没设 PIN：无法输入/校验任何东西，不显示密码框和解锁按钮。
                    Text(
                        text = "${snap.appLabel} 是锁着的",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    MessagePanel(message = snap.message)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "这是普通密码模式，但本机还没有设置解锁密码，所以现在没法在这里自助解锁。回对话里让先生解除，或请先生设好密码后再试。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))
                    PrimaryPillButton(text = "回桌面", onClick = onGiveUp)
                }

                else -> {
                    Text(
                        text = "${snap.appLabel} 是锁着的",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    MessagePanel(message = snap.message)
                    Spacer(Modifier.height(22.dp))
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            OutlinedTextField(
                                value = pin,
                                onValueChange = { raw ->
                                    // 只收 ASCII 数字，最多 6 位；全角数字、空格和符号一律不收。
                                    pin = raw.filter { c -> c in '0'..'9' }.take(6)
                                    error = null
                                },
                                label = { Text("数字密码（4–6 位）") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                isError = error != null,
                                supportingText = if (error != null) {
                                    { Text(error.orEmpty()) }
                                } else {
                                    null
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = {
                                    if (pin.length !in 4..6) {
                                        error = "密码是 4–6 位数字，请输完整"
                                    } else if (AppLockStore.verifyPin(context, pin)) {
                                        onUnlocked("数字密码")
                                    } else {
                                        error = "密码不对，再试一次"
                                        pin = ""
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("解锁") }

                            if (biometricReady) {
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = { onAskBiometric { onUnlocked("指纹或面容") } },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("用指纹或面容") }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    QuietButton(text = "算了，回桌面", onClick = onGiveUp)
                }
            }

            Spacer(Modifier.height(28.dp))
            Text(
                text = "说明：应用锁靠无障碍前台拦截和悬浮层提醒生效，不是系统级强制。关闭无障碍服务、撤销悬浮窗权限、强行停止或卸载本应用后就会失效。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun MessagePanel(message: String) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Text(
                text = "先生留的话",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PrimaryPillButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(text, modifier = Modifier.padding(vertical = 4.dp)) }
}

@Composable
private fun QuietButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(text) }
}
