package me.rerere.rikkahub.ui.pages.setting

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.remote.RemotePhoneManager
import me.rerere.rikkahub.remote.generateRemotePhoneToken
import me.rerere.rikkahub.service.RemotePhoneService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.permission.PermissionLocalNetwork
import me.rerere.rikkahub.ui.components.ui.permission.PermissionManager
import me.rerere.rikkahub.ui.components.ui.permission.PermissionNotification
import me.rerere.rikkahub.ui.components.ui.permission.rememberPermissionState
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.compose.koinInject
import java.net.HttpURLConnection
import java.net.URL

@Composable
fun SettingRemotePhonePage() {
    val manager: RemotePhoneManager = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val settings = LocalSettings.current
    val state by manager.state.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val toaster = LocalToaster.current
    val context = LocalContext.current
    val copiedText = stringResource(R.string.copied)
    var portText by remember(settings.remotePhonePort) {
        mutableStateOf(settings.remotePhonePort.toString())
    }
    var targetText by remember(settings.remotePhoneTargetUrl) {
        mutableStateOf(settings.remotePhoneTargetUrl)
    }
    var clientToken by remember(settings.remotePhoneClientToken) {
        mutableStateOf(settings.remotePhoneClientToken)
    }

    val permissionState = rememberPermissionState(
        permissions = buildSet {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(PermissionNotification)
            }
            if (Build.VERSION.SDK_INT >= 37) add(PermissionLocalNetwork)
        },
    )
    PermissionManager(permissionState = permissionState)

    var pendingStart by remember { mutableStateOf(false) }

    fun startControlled() {
        context.startForegroundService(
            Intent(context, RemotePhoneService::class.java).apply {
                action = RemotePhoneService.ACTION_START
            }
        )
        scope.launch {
            settingsStore.update { it.copy(remotePhoneEnabled = true) }
        }
        manager.ensureRunning()
    }

    fun setControlled(on: Boolean) {
        if (on) {
            if (!permissionState.allPermissionsGranted) {
                pendingStart = true
                permissionState.requestPermissions()
                return
            }
            startControlled()
        } else {
            context.startService(
                Intent(context, RemotePhoneService::class.java).apply {
                    action = RemotePhoneService.ACTION_STOP
                }
            )
            manager.stop()
            scope.launch {
                settingsStore.update { it.copy(remotePhoneEnabled = false) }
            }
        }
    }

    LaunchedEffect(permissionState.allPermissionsGranted) {
        if (pendingStart && permissionState.allPermissionsGranted) {
            pendingStart = false
            startControlled()
        }
    }

    fun copyText(text: String) {
        clipboardManager.setText(AnnotatedString(text))
        toaster.show(copiedText)
    }

    fun testConnection() {
        val raw = targetText.trim().trimEnd('/')
        val token = clientToken.trim()
        if (raw.isBlank() || token.isBlank()) {
            toaster.show("先填好备用机地址和令牌")
            return
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val base = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "http://$raw"
                    val conn = (URL("$base/phone/ping").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 4000
                        readTimeout = 8000
                        setRequestProperty("Authorization", "Bearer $token")
                    }
                    val code = conn.responseCode
                    val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    conn.disconnect()
                    if (code == 200) "连接成功：$body" else "连不上（HTTP $code）：$body"
                }.getOrElse { "连不上：${it.message}" }
            }
            toaster.show(result)
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("备用手机") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                CardGroup(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                ) {
                    item(
                        headlineContent = { Text("这台手机当备用机（被控端）") },
                        supportingContent = { Text("打开后，另一台手机上的 Elowen 能通过 Wi-Fi 连接这台手机、操作它。") },
                        trailingContent = {
                            Switch(
                                checked = settings.remotePhoneEnabled,
                                onCheckedChange = { setControlled(it) },
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("端口") },
                        supportingContent = {
                            Text(if (state.isRunning) "运行中 · 端口 ${state.port}" else "默认 8765；改了端口要点「重启被控端」")
                        },
                        trailingContent = {
                            TextField(
                                value = portText,
                                onValueChange = { value ->
                                    portText = value.filter { it.isDigit() }
                                    val port = portText.toIntOrNull()
                                    if (port != null && port in 1024..65535) {
                                        scope.launch { settingsStore.update { it.copy(remotePhonePort = port) } }
                                    }
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                isError = portText.toIntOrNull()?.let { it !in 1024..65535 } ?: true,
                                modifier = Modifier.width(100.dp),
                                shape = CircleShape,
                                colors = TextFieldDefaults.colors(
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                    errorIndicatorColor = Color.Transparent,
                                    disabledIndicatorColor = Color.Transparent,
                                ),
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("令牌") },
                        supportingContent = { Text(settings.remotePhoneToken.ifBlank { "开启被控端后会自动生成" }) },
                        trailingContent = {
                            Row {
                                TextButton(
                                    onClick = { copyText(settings.remotePhoneToken) },
                                    enabled = settings.remotePhoneToken.isNotBlank(),
                                ) { Text("复制") }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            settingsStore.update { it.copy(remotePhoneToken = generateRemotePhoneToken()) }
                                        }
                                    },
                                ) { Text("重置") }
                            }
                        },
                    )
                    if (state.error != null) {
                        item(
                            headlineContent = { Text("没启动起来", color = MaterialTheme.colorScheme.error) },
                            supportingContent = { Text(state.error.orEmpty()) },
                        )
                    }
                    state.addresses.forEach { addr ->
                        item(
                            onClick = { copyText(addr) },
                            headlineContent = { Text(addr) },
                            supportingContent = { Text("备用机地址 · 点一下复制，填到主手机下面") },
                        )
                    }
                    if (state.isRunning) {
                        item(
                            onClick = { manager.restart() },
                            headlineContent = { Text("重启被控端") },
                            supportingContent = { Text("换了端口、或者系统把无障碍服务停掉后点这里") },
                        )
                    }
                    item(
                        headlineContent = { Text("要在备用机上做的") },
                        supportingContent = {
                            Text(
                                "1. 在备用机（米 10）上装同一个 Elowen APK 并登录\n" +
                                    "2. 系统设置 → 无障碍 → 打开「RikkaHub Phone Use」\n" +
                                    "3. 允许悬浮窗权限（设置 → 通知 → 悬浮窗）\n" +
                                    "4. 回到这一页，打开上面的「这台手机当备用机」开关\n" +
                                    "5. 两台手机连同一个 Wi-Fi（或主手机开热点给备用机）\n" +
                                    "6. 在备用机这一页复制地址和令牌，填到主手机下面的「远控端」"
                            )
                        },
                    )
                }
            }
            item {
                CardGroup(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                ) {
                    item(
                        headlineContent = { Text("主手机连备用机（远控端）") },
                        supportingContent = { Text("填备用机那一页显示的地址和令牌；然后到 助手 → 先生 → 本地工具 里打开「备用手机（远程）」。") },
                    )
                    item(
                        headlineContent = { Text("备用机地址") },
                        supportingContent = { Text("例如 http://192.168.1.50:8765") },
                        trailingContent = {
                            TextField(
                                value = targetText,
                                onValueChange = { value ->
                                    targetText = value
                                    scope.launch { settingsStore.update { it.copy(remotePhoneTargetUrl = value.trim()) } }
                                },
                                singleLine = true,
                                modifier = Modifier.width(160.dp),
                                shape = CircleShape,
                                colors = TextFieldDefaults.colors(
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                    disabledIndicatorColor = Color.Transparent,
                                ),
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("令牌") },
                        supportingContent = { Text("和备用机上显示的那串一样") },
                        trailingContent = {
                            TextField(
                                value = clientToken,
                                onValueChange = { value ->
                                    clientToken = value
                                    scope.launch { settingsStore.update { it.copy(remotePhoneClientToken = value.trim()) } }
                                },
                                singleLine = true,
                                modifier = Modifier.width(160.dp),
                                shape = CircleShape,
                                colors = TextFieldDefaults.colors(
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                    disabledIndicatorColor = Color.Transparent,
                                ),
                            )
                        },
                    )
                    item(
                        onClick = { testConnection() },
                        headlineContent = { Text("测试连接") },
                        supportingContent = { Text("点一下，看看能不能连上备用机") },
                    )
                }
            }
        }
    }
}
