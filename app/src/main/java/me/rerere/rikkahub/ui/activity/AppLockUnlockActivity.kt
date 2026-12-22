package me.rerere.rikkahub.ui.activity

import android.content.Intent
import android.os.Bundle
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.core.content.ContextCompat
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.applock.AppLockGuard
import me.rerere.rikkahub.data.applock.AppLockStore
import me.rerere.rikkahub.ui.theme.RikkahubTheme

/**
 * 被锁的应用被打开时弹出来的解锁页。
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
                    onUnlocked = {
                        if (target.isNotBlank()) {
                            AppLockGuard.grantGrace(target)
                            launchTarget(target)
                        }
                        finish()
                    },
                    onGiveUp = {
                        AppLockGuard.goHome()
                        finish()
                    },
                    biometricReady = canUseBiometric(),
                    onAskBiometric = {
                        askBiometric {
                            if (target.isNotBlank()) {
                                AppLockGuard.grantGrace(target)
                                launchTarget(target)
                            }
                            finish()
                        }
                    },
                )
            }
        }
    }

    /** 这部手机有没有能用的指纹或面容。 */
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
            .setTitle("解锁")
            .setSubtitle("用指纹进去，或者输密码")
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

@Composable
private fun UnlockScreen(
    target: String,
    onUnlocked: () -> Unit,
    onGiveUp: () -> Unit,
    biometricReady: Boolean = false,
    onAskBiometric: () -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val appLabel = remember(target) {
        runCatching {
            val info = context.packageManager.getApplicationInfo(target, 0)
            context.packageManager.getApplicationLabel(info).toString()
        }.getOrDefault("这个应用")
    }
    val hint = remember(target) { AppLockStore.message(context, target) }
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var asked by remember { mutableStateOf(false) }

    // 进页面先弹一次指纹，不想用就按「用密码」
    LaunchedEffect(biometricReady) {
        if (biometricReady && !asked) {
            asked = true
            onAskBiometric()
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "$appLabel 是锁着的",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = hint ?: "请输入密码解锁。",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            if (biometricReady) {
                TextButton(onClick = { onAskBiometric() }) {
                    Text("用指纹")
                }
                Spacer(Modifier.height(8.dp))
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = {
                            pin = it.filter { c -> c.isDigit() }.take(6)
                            error = null
                        },
                        label = { Text("密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (error != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = error.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            if (AppLockStore.verifyPin(context, pin)) {
                                onUnlocked()
                            } else {
                                error = "密码不对"
                                pin = ""
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("解锁") }
                }
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onGiveUp) { Text("算了，回桌面") }
        }
    }
}
