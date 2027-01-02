package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import me.rerere.rikkahub.data.applock.AppLockGuard
import me.rerere.rikkahub.data.applock.AppLockLog
import me.rerere.rikkahub.data.applock.AppLockPolicy
import me.rerere.rikkahub.data.applock.AppLockStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.theme.CustomColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSwitch
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

private data class AppLockInstalledApp(val pkg: String, val label: String)

private fun formatEpoch(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

private fun appLabelOf(context: android.content.Context, pkg: String): String = runCatching {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
}.getOrDefault(pkg)

private fun openSystemSettings(context: android.content.Context, intent: Intent) {
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/**
 * 应用锁设置页（本地管理，不云同步）。
 *
 * - 权限：无障碍服务（前台检测）、悬浮窗（锁屏层）、通知（兜底提醒）、后台弹出界面（提示去应用详情开）。
 * - 密码与留言：本地设置/修改 PIN（4–6 位 ASCII 数字，仅哈希存储）、默认留言、每应用专属留言。
 * - 已锁应用：普通密码模式可在此解除；「仅先生可解除」模式的锁不能在这里或解锁页被用户解除，
 *   只展示状态与留言，解除要走对话里模型 unlock（或用户自己关闭无障碍，这是本方案的真实边界）。
 * - 待选列表里永久禁锁应用不出现，并由 AppLockPolicy 拒绝。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingAppLockPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // 任意本地变更或从系统设置返回后自增，重新读取权限 / 锁定 / PIN 状态。
    var refreshTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshTick++ }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    var showPinDialog by remember { mutableStateOf(false) }
    var showDefaultMessageDialog by remember { mutableStateOf(false) }
    var messageTarget by remember { mutableStateOf<AppLockInstalledApp?>(null) }
    var showLog by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }
    var appQuery by remember { mutableStateOf("") }

    val lockedPkgs = remember(refreshTick) { AppLockStore.lockedPackages(context) }
    val hasPin = remember(refreshTick) { AppLockStore.hasPin(context) }
    val pinLen = remember(refreshTick) { AppLockStore.pinLength(context) }
    val defaultOverride = remember(refreshTick) { AppLockStore.message(context, AppLockStore.DEFAULT_MESSAGE_KEY) }
    val defaultShown = remember(refreshTick) { AppLockStore.effectiveMessage(context, AppLockStore.DEFAULT_MESSAGE_KEY) }
    val svcOn = remember(refreshTick) { AppLockGuard.isServiceReady() }
    val overlayOn = remember(refreshTick) { AndroidSettings.canDrawOverlays(context) }
    val notifOn = remember(refreshTick) { NotificationManagerCompat.from(context).areNotificationsEnabled() }

    // 可选应用：启动器里能看到的、非本应用、非永久禁锁名单。只算一次，回来不改列表。
    val allApps = remember {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                val label = ri.loadLabel(pm).toString()
                AppLockInstalledApp(pkg, label)
            }
            .filter { it.pkg != context.packageName }
            .filter { !AppLockPolicy.isProtected(context, it.pkg, it.label) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
    }
    val lockedApps = remember(refreshTick) {
        AppLockStore.lockedPackages(context)
            .map { pkg -> AppLockInstalledApp(pkg, appLabelOf(context, pkg)) }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
    }
    val filteredApps = remember(appQuery, refreshTick) {
        val q = appQuery.trim()
        if (q.isEmpty()) allApps
        else allApps.filter { it.label.contains(q, ignoreCase = true) || it.pkg.contains(q, ignoreCase = true) }
    }

    fun unlockNormal(app: AppLockInstalledApp) {
        // 仅先生可解除的锁不允许在设置页被用户解除；这里再拦一次，防 UI 状态过期。
        if (!AppLockStore.requirePin(context, app.pkg)) {
            AppLockLog.d(context, "[设置] 拒绝在设置页解除仅先生可解除的锁 ${app.label}（${app.pkg}）")
            refreshTick++
            return
        }
        AppLockStore.unlock(context, app.pkg)
        AppLockLog.d(context, "[设置] 用户在设置页解除锁定 ${app.label}（${app.pkg}）（普通密码模式）")
        refreshTick++
    }

    fun lockByUser(app: AppLockInstalledApp) {
        val ok = !AppLockPolicy.isProtected(context, app.pkg, app.label)
        if (!ok) {
            AppLockLog.d(context, "[设置] 拒绝锁定受保护应用 ${app.label}（${app.pkg}）")
            refreshTick++
            return
        }
        AppLockStore.lock(context, app.pkg, requirePin = true)
        AppLockLog.d(context, "[设置] 用户锁定 ${app.label}（${app.pkg}）：普通密码模式")
        refreshTick++
    }

    fun jumpAccessibility() = openSystemSettings(
        context,
        Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS),
    )

    fun jumpOverlay() = openSystemSettings(
        context,
        Intent(
            AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + context.packageName),
        ),
    )

    fun jumpNotification() = openSystemSettings(
        context,
        Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName),
    )

    fun jumpAppDetails() = openSystemSettings(
        context,
        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:" + context.packageName)),
    )

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("应用锁") },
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
            // ------------------------------------------------------------ 边界与权限
            item {
                CardGroup(title = { Text("它怎么锁、锁不住什么") }) {
                    item(
                        headlineContent = { Text("靠无障碍前台拦截，不是系统级强制") },
                        supportingContent = {
                            Text(
                                "被锁的应用切到前台时，会先被顶回桌面，再盖一层带图标与留言的锁屏。\n" +
                                    "用户可以关闭无障碍服务、撤销悬浮窗权限、强行停止或卸载本应用来绕过，系统回收无障碍服务时也会失效；它不能阻止卸载，也不是安全保管箱。",
                            )
                        },
                    )
                }
            }

            item {
                CardGroup(title = { Text("权限") }) {
                    item(
                        onClick = { jumpAccessibility() },
                        headlineContent = {
                            Text(
                                "无障碍服务 · ${if (svcOn) "已开启" else "未开启"}",
                                color = if (svcOn) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Medium,
                            )
                        },
                        supportingContent = {
                            Text(
                                if (svcOn) "用来察觉应用切到前台。关掉它，应用锁就停止拦截。"
                                else "没开就不能拦截应用切换；点这里去系统设置里开启「Elowen 屏幕操作」（应用锁共用这个无障碍服务，也用于屏幕操作）。",
                            )
                        },
                    )
                    item(
                        onClick = { jumpOverlay() },
                        headlineContent = {
                            Text(
                                "悬浮窗 · ${if (overlayOn) "已允许" else "未允许"}",
                                color = if (overlayOn) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Medium,
                            )
                        },
                        supportingContent = {
                            Text(
                                if (overlayOn) "允许后才能在桌面之上盖出锁屏层；没开时只能发一条通知提醒。"
                                else "没开时被锁应用被打开只会收到通知，没有锁屏层；点这里去开启「显示在其他应用上层」。",
                            )
                        },
                    )
                    item(
                        onClick = { jumpNotification() },
                        headlineContent = {
                            Text(
                                "通知 · ${if (notifOn) "已开启" else "未开启"}",
                                color = if (notifOn) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Medium,
                            )
                        },
                        supportingContent = {
                            Text(
                                if (notifOn) "悬浮层盖不出来时，用它兜底提醒。"
                                else "没开时兜底提醒也收不到；点这里去系统里开启通知。",
                            )
                        },
                    )
                    item(
                        onClick = { jumpAppDetails() },
                        headlineContent = { Text("后台弹出界面 · 在应用详情里找") },
                        supportingContent = {
                            Text("部分手机（如小米）还要在应用详情里允许「后台弹出界面」，否则锁屏层可能弹不出来。点这里去应用详情。")
                        },
                    )
                    if (lockedApps.isNotEmpty()) {
                        item(
                            onClick = {
                                lockedApps.firstOrNull()?.let { AppLockGuard.forceCheck(context, it.pkg) }
                            },
                            headlineContent = { Text("试一下拦截") },
                            supportingContent = {
                                Text("会立刻模拟一次「${lockedApps.first().label}」被打开：把它顶回桌面，并尝试盖出锁屏/提醒（仅先生可解除模式只显示图标和留言）；看到锁屏层就说明拦截链路正常。")
                            },
                        )
                    }
                }
            }

            // ------------------------------------------------------------ 密码与留言
            item {
                CardGroup(title = { Text("密码与留言") }) {
                    item(
                        onClick = {
                            showPinDialog = true
                        },
                        headlineContent = {
                            Text(if (hasPin) "解锁密码 · 已设置（$pinLen 位数字）" else "解锁密码 · 还没设置")
                        },
                        supportingContent = {
                            Text(
                                if (hasPin) "只在本机保存 SHA-256 哈希（不加盐），不存明文、不写日志、不上传。改密码后旧密码立即失效。注意：4–6 位数字空间小，拿到本机数据后可离线穷举，它挡的是随手翻看，不是取证级安全。"
                                else "普通密码模式需要它才能在锁屏上自助解锁；没设时被锁应用只能回桌面或请先生解除。只接受 4–6 位纯数字。",
                            )
                        },
                        trailingContent = {
                            MoonlightTextButtonCompat(onClick = { showPinDialog = true }) { Text(if (hasPin) "修改" else "设置") }
                        },
                    )
                    item(
                        onClick = { showDefaultMessageDialog = true },
                        headlineContent = { Text("默认留言") },
                        supportingContent = {
                            Text("没有专属留言的被锁应用显示这句：\n「$defaultShown」")
                        },
                        trailingContent = {
                            MoonlightTextButtonCompat(onClick = { showDefaultMessageDialog = true }) { Text("修改") }
                        },
                    )
                    item(
                        headlineContent = { Text("专属留言与仅先生可解除") },
                        supportingContent = {
                            Text(
                                "每个已锁应用都可以有一句专属留言（最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字）。\n" +
                                    "「普通密码模式」可以在锁屏层输密码自助解锁（也可点回桌面）；「仅先生可解除」是先生在对话里给应用上的锁，锁屏只有图标、留言和回桌面，没有密码框、指纹或任何用户自助解锁入口，只能由先生在对话里解除。",
                            )
                        },
                    )
                }
            }

            // ------------------------------------------------------------ 已锁应用
            item {
                CardGroup(title = { Text("已锁应用（${lockedApps.size}）") }) {
                    if (lockedApps.isEmpty()) {
                        item(
                            headlineContent = { Text("现在没有应用被锁") },
                            supportingContent = {
                                Text("在下面「选择要锁的应用」里打开开关，或者直接跟先生说“把某某锁上”。")
                            },
                        )
                    } else {
                        lockedApps.forEach { app ->
                            // CardGroup 的 content 是普通 DSL lambda（不是 @Composable），不能在这里调用 remember；
                            // 这些本地偏好读取很轻，外层 refreshTick 变化会触发整个 item 重新组合。
                            val pinMode = AppLockStore.requirePin(context, app.pkg)
                            val until = AppLockStore.lockUntil(context, app.pkg)
                            val msg = AppLockStore.effectiveMessage(context, app.pkg)
                            item(
                                onClick = { messageTarget = app },
                                headlineContent = { Text(app.label) },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("留言：$msg")
                                        if (!pinMode) {
                                            Text(
                                                "仅先生可解除 · 这里不能解除，也不能改成密码模式",
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        } else if (until > 0L) {
                                            Text("普通密码模式 · 自动到期 ${formatEpoch(until)}")
                                        } else {
                                            Text("普通密码模式 · 持续到手动解除")
                                        }
                                        Text("点这一行可改它的专属留言", style = MaterialTheme.typography.bodySmall)
                                    }
                                },
                                trailingContent = {
                                    if (pinMode) {
                                        MoonlightSwitch(
                                            checked = true,
                                            onCheckedChange = { on -> if (!on) unlockNormal(app) },
                                        )
                                    } else {
                                        Text(
                                            "仅先生可解除",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }

            // ------------------------------------------------------------ 待选应用
            item {
                MoonlightOutlinedTextField(
                    value = appQuery,
                    onValueChange = { appQuery = it },
                    label = { Text("搜应用名或包名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                CardGroup(title = { Text("选择要锁的应用（这里加锁为普通密码模式）") }) {
                    if (filteredApps.isEmpty()) {
                        item(
                            headlineContent = { Text(if (appQuery.isBlank()) "没有可锁的应用" else "没找到匹配「${appQuery.trim()}」的应用") },
                            supportingContent = {
                                Text(
                                    if (appQuery.isBlank()) "桌面启动器里能打开的应用都已在永久禁锁名单里，或是本应用自身。"
                                    else "换个关键词试试；也可以直接跟先生说应用名。",
                                )
                            },
                        )
                    } else {
                        filteredApps.forEach { app ->
                            val locked = app.pkg in lockedPkgs
                            val aiOnlyLocked = locked && !AppLockStore.requirePin(context, app.pkg)
                            switchItem(
                                checked = locked,
                                enabled = !aiOnlyLocked,
                                onCheckedChange = { on ->
                                    if (on) lockByUser(app) else unlockNormal(app)
                                },
                                // 待选列表已过滤掉永久禁锁应用，这里只会出现可锁应用；分支显式返回可空 composable lambda，避免把 Unit 当成 supportingContent。
                                supportingContent = if (aiOnlyLocked) {
                                    { Text("已锁 · 仅先生可解除（不能在这里解除）") }
                                } else if (locked) {
                                    {
                                        val until = AppLockStore.lockUntil(context, app.pkg)
                                        Text(
                                            if (until > 0L) "已锁 · 普通密码模式 · 自动到期 ${formatEpoch(until)}"
                                            else "已锁 · 普通密码模式",
                                        )
                                    }
                                } else {
                                    null
                                },
                                headlineContent = { Text(app.label) },
                            )
                        }
                    }
                }
            }

            // ------------------------------------------------------------ 本地日志与边界
            item {
                CardGroup(title = { Text("本地日志与说明") }) {
                    item(
                        onClick = { showLog = true },
                        headlineContent = { Text("查看应用锁日志") },
                        supportingContent = {
                            Text("记录先生与你在本机的锁定、解锁、留言、改密、拦截与拒绝原因；只保存在本机，不上传、不云同步，也不记录 PIN 明文或哈希。")
                        },
                        trailingContent = { Text("查看") },
                    )
                    item(
                        headlineContent = { Text("永久禁锁名单（不可锁定）") },
                        supportingContent = {
                            Text(
                                "本应用自身、系统设置/界面/桌面、权限控制器、安装器、拨号与紧急呼叫、支付金融/钱包/银行、地图导航、健康医疗、密码/验证器/VPN 等应用不会出现在上面的待选列表里；就算用工具或旧数据尝试，也会被拒绝并记入日志。",
                            )
                        },
                    )
                    item(
                        headlineContent = { Text("它不能保证什么") },
                        supportingContent = {
                            Text(
                                "这是无障碍前台拦截 + 悬浮层提醒，不是系统级强制，也不会隐藏被锁应用本身。用户关闭无障碍服务、撤销悬浮窗权限、强行停止或卸载本应用后就会绕过拦截；不要在手机交给别人时把它当作唯一的保护。",
                            )
                        },
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- 设置/修改 PIN
    if (showPinDialog) {
        var pin1 by remember { mutableStateOf("") }
        var pin2 by remember { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }
        MoonlightAlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text(if (hasPin) "修改解锁密码" else "设置解锁密码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "4 到 6 位纯数字（0–9），只保存在本机哈希里。改完旧密码立即失效。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MoonlightOutlinedTextField(
                        value = pin1,
                        onValueChange = { raw ->
                            pin1 = raw.filter { it in '0'..'9' }.take(6)
                            pinError = null
                        },
                        label = { Text("新密码（4–6 位数字）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        isError = pinError != null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MoonlightOutlinedTextField(
                        value = pin2,
                        onValueChange = { raw ->
                            pin2 = raw.filter { it in '0'..'9' }.take(6)
                            pinError = null
                        },
                        label = { Text("再输一次") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        isError = pinError != null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    pinError?.let { error ->
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    when {
                        !AppLockStore.isValidPin(pin1) -> pinError = "密码需要是 4 到 6 位纯数字"
                        pin1 != pin2 -> pinError = "两次输入不一致，请重新确认"
                        else -> {
                            val hadPin = AppLockStore.hasPin(context)
                            val saved = AppLockStore.setPin(context, pin1)
                            if (saved) {
                                AppLockLog.d(
                                    context,
                                    "[设置] 用户在设置页${if (hadPin) "修改" else "设置"}解锁密码：${pin1.length} 位数字，仅存本地哈希（不记录明文）",
                                )
                                showPinDialog = false
                                pinError = null
                                refreshTick++
                            } else {
                                pinError = "保存失败，原密码未改动；请稍后再试"
                            }
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { showPinDialog = false }) { Text("取消") }
            },
        )
    }

    // ---------------------------------------------------------------- 默认留言
    if (showDefaultMessageDialog) {
        var text by remember { mutableStateOf(defaultOverride.orEmpty()) }
        var error by remember { mutableStateOf<String?>(null) }
        MoonlightAlertDialog(
            onDismissRequest = { showDefaultMessageDialog = false },
            title = { Text("默认留言") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "没有专属留言的被锁应用都显示这句。留空用内置的「${AppLockStore.BUILTIN_DEFAULT_MESSAGE}」。\n" +
                            "仅先生可解除的应用若没有专属留言，会改用不带“输密码”字样的兜底语。最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MoonlightOutlinedTextField(
                        value = text,
                        onValueChange = { raw ->
                            text = raw.take(AppLockStore.MAX_MESSAGE_LENGTH)
                            error = null
                        },
                        label = { Text("留空就用内置那句") },
                        minLines = 2,
                        maxLines = 4,
                        isError = error != null,
                        supportingText = { Text("${text.length}/${AppLockStore.MAX_MESSAGE_LENGTH}") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let { e ->
                        Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    val trimmed = text.trim()
                    when {
                        trimmed.length > AppLockStore.MAX_MESSAGE_LENGTH ->
                            error = "最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字，请缩短后再保存"
                        trimmed.isEmpty() -> {
                            AppLockStore.clearDefaultMessage(context)
                            AppLockLog.d(context, "[设置] 用户恢复内置默认留言")
                            showDefaultMessageDialog = false
                            refreshTick++
                        }
                        else -> {
                            if (AppLockStore.setMessage(context, AppLockStore.DEFAULT_MESSAGE_KEY, trimmed)) {
                                AppLockLog.d(context, "[设置] 用户更新默认留言（${trimmed.length} 字）")
                                showDefaultMessageDialog = false
                                refreshTick++
                            } else {
                                error = "保存失败，原留言未改动；请稍后再试"
                            }
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { showDefaultMessageDialog = false }) { Text("取消") }
            },
        )
    }

    // ---------------------------------------------------------------- 某应用的专属留言
    messageTarget?.let { target ->
        var text by remember(target.pkg) {
            mutableStateOf(AppLockStore.message(context, target.pkg).orEmpty())
        }
        var error by remember(target.pkg) { mutableStateOf<String?>(null) }
        val aiOnly = remember(target.pkg, refreshTick) {
            !AppLockStore.requirePin(context, target.pkg)
        }
        val hadCustom = remember(target.pkg) {
            AppLockStore.message(context, target.pkg) != null
        }
        MoonlightAlertDialog(
            onDismissRequest = { messageTarget = null },
            title = { Text("「${target.label}」的专属留言") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!AppLockStore.isLocked(context, target.pkg)) {
                        Text(
                            "这个应用现在已经不在锁定状态，留言仍会保存，下次锁上时沿用。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (aiOnly) {
                        Text(
                            "这是「仅先生可解除」的锁：改留言不会解除锁定，你仍不能在这里或锁屏上自助解锁。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Text(
                            "悬浮层会先显示这句；留空则回落到默认留言。最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MoonlightOutlinedTextField(
                        value = text,
                        onValueChange = { raw ->
                            text = raw.take(AppLockStore.MAX_MESSAGE_LENGTH)
                            error = null
                        },
                        label = { Text("留空就回落到默认留言") },
                        minLines = 2,
                        maxLines = 4,
                        isError = error != null,
                        supportingText = { Text("${text.length}/${AppLockStore.MAX_MESSAGE_LENGTH}") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let { e ->
                        Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    val trimmed = text.trim()
                    when {
                        trimmed.length > AppLockStore.MAX_MESSAGE_LENGTH ->
                            error = "最多 ${AppLockStore.MAX_MESSAGE_LENGTH} 字，请缩短后再保存"
                        trimmed.isEmpty() -> {
                            AppLockStore.clearMessage(context, target.pkg)
                            if (hadCustom) {
                                AppLockLog.d(context, "[设置] 用户清除 ${target.label}（${target.pkg}）的专属留言，回落到默认留言")
                            }
                            messageTarget = null
                            refreshTick++
                        }
                        else -> {
                            if (AppLockStore.setMessage(context, target.pkg, trimmed)) {
                                AppLockLog.d(context, "[设置] 用户设置 ${target.label}（${target.pkg}）的专属留言（${trimmed.length} 字）")
                                messageTarget = null
                                refreshTick++
                            } else {
                                error = "保存失败，原留言未改动；请稍后再试"
                            }
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { messageTarget = null }) { Text("取消") }
            },
        )
    }

    // ---------------------------------------------------------------- 本地日志
    if (showLog) {
        LaunchedEffect(showLog) {
            logText = AppLockLog.read(context, 80)
        }
        MoonlightAlertDialog(
            onDismissRequest = { showLog = false },
            title = { Text("应用锁日志") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "只保存在本机，不上传、不同步；最新一条在最上面。不记录 PIN 明文或哈希。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = logText,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = { showLog = false }) { Text("关闭") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { logText = AppLockLog.read(context, 80) }) { Text("刷新") }
            },
        )
    }
}
