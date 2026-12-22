package me.rerere.rikkahub.ui.pages.setting

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.applock.AppLockStore

private data class InstalledApp(val pkg: String, val label: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingAppLockPage() {
    val context = LocalContext.current
    var locked by remember { mutableStateOf(AppLockStore.lockedPackages(context)) }
    var showPinDialog by remember { mutableStateOf(false) }
    var showMessageDialog by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var defaultMessage by remember { mutableStateOf(AppLockStore.message(context, "__default__") ?: "") }

    // 从系统设置授权回来时，页面上一次算好的 ✓/✗ 不会自己变；
    // 回到前台就自增一次，让权限状态重新读取
    var refreshTick by remember { mutableStateOf(0) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val apps = remember {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                val label = ri.loadLabel(pm).toString()
                InstalledApp(pkg, label)
            }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("应用锁") }) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            if (AppLockStore.hasPin(context)) "密码已设置" else "还没有设置密码",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "被锁的应用打开时会先要求输入密码。需要无障碍权限来察觉应用切换，还需要悬浮窗权限才能真的盖住别的应用。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { showPinDialog = true }) { Text("设置密码") }
                            TextButton(onClick = { showMessageDialog = true }) { Text("锁屏提示语") }
                        }
                        Spacer(Modifier.height(12.dp))
                        val svcOn = remember(refreshTick) {
                            me.rerere.rikkahub.data.applock.AppLockGuard.isServiceReady()
                        }
                        val overlayOn = remember(refreshTick) {
                            android.provider.Settings.canDrawOverlays(context)
                        }
                        val notifOn = remember(refreshTick) {
                            androidx.core.app.NotificationManagerCompat
                                .from(context).areNotificationsEnabled()
                        }
                        val lockedCount = AppLockStore.lockedPackages(context).size

                        @Composable
                        fun permRow(
                            ok: Boolean,
                            name: String,
                            action: String,
                            hintOnly: Boolean = false,
                            jump: () -> Unit,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    (if (hintOnly) name else (if (ok) "✓ " else "✗ ") + name),
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (ok || hintOnly) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.error,
                                )
                                if (!ok || hintOnly) TextButton(onClick = jump) { Text(action) }
                            }
                        }

                        permRow(svcOn, "无障碍服务", "去开启") {
                            runCatching {
                                context.startActivity(
                                    Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                        permRow(overlayOn, "悬浮窗", "去开启") {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        android.net.Uri.parse("package:" + context.packageName),
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                        permRow(notifOn, "通知", "去开启") {
                            runCatching {
                                context.startActivity(
                                    Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                        permRow(
                            ok = true,
                            name = "后台弹出界面（在应用详情里找）",
                            action = "去应用详情",
                            jump = {
                                runCatching {
                                    context.startActivity(
                                        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                            .setData(android.net.Uri.parse("package:" + context.packageName))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            },
                            hintOnly = true,
                        )
                        Text(
                            "已锁 $lockedCount 个",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (lockedCount > 0) {
                            TextButton(onClick = {
                                val first = AppLockStore.lockedPackages(context).firstOrNull()
                                if (first != null) {
                                    me.rerere.rikkahub.data.applock.AppLockGuard.forceCheck(context, first)
                                }
                            }) { Text("试一下拦截") }
                        }
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }) { Text("去开启无障碍权限") }
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        android.net.Uri.parse("package:" + context.packageName),
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }) {
                            Text(
                                if (android.provider.Settings.canDrawOverlays(context))
                                    "悬浮窗权限已开" else "去开启悬浮窗权限"
                            )
                        }
                    }
                }
            }
            item {
                Text("选择要锁的应用", style = MaterialTheme.typography.titleSmall)
            }
            items(apps, key = { it.pkg }) { app ->
                val isLocked = app.pkg in locked
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(app.label, modifier = Modifier.weight(1f))
                    Switch(
                        checked = isLocked,
                        onCheckedChange = { on ->
                            if (on) AppLockStore.lock(context, app.pkg)
                            else AppLockStore.unlock(context, app.pkg)
                            locked = AppLockStore.lockedPackages(context)
                        },
                    )
                }
            }
        }
    }

    if (showPinDialog) {
        var pin1 by remember { mutableStateOf("") }
        var pin2 by remember { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text("设置解锁密码") },
            text = {
                Column {
                    OutlinedTextField(
                        value = pin1,
                        onValueChange = { pin1 = it.filter { c -> c.isDigit() }.take(6) },
                        label = { Text("密码，4 到 6 位") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    )
                    OutlinedTextField(
                        value = pin2,
                        onValueChange = { pin2 = it.filter { c -> c.isDigit() }.take(6) },
                        label = { Text("再输一次") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    )
                    pinError?.let { error ->
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (pin1.length in 4..6 && pin1 == pin2) {
                        AppLockStore.setPin(context, pin1)
                        showPinDialog = false
                        pinError = null
                    } else {
                        pinError = when {
                            pin1.length !in 4..6 -> "密码需要 4 到 6 位数字"
                            pin1 != pin2 -> "两次输入不一致"
                            else -> null
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showPinDialog = false }) { Text("取消") }
            },
        )
    }

    if (showMessageDialog) {
        var text by remember { mutableStateOf(defaultMessage) }
        AlertDialog(
            onDismissRequest = { showMessageDialog = false },
            title = { Text("锁屏提示语") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(120) },
                    label = { Text("留空就用默认那句") },
                    minLines = 2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    AppLockStore.setMessage(context, "__default__", text)
                    defaultMessage = text
                    showMessageDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showMessageDialog = false }) { Text("取消") }
            },
        )
    }
}
