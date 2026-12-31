package me.rerere.rikkahub.data.applock

import android.content.Context
import java.util.Locale

/**
 * 应用锁的固定边界与永久禁锁策略。
 *
 * 边界：本功能只是基于无障碍服务的前台拦截，不是 DevicePolicyManager / 系统级强制。
 * 用户在系统里关闭无障碍服务、系统回收服务、强行停止本应用，或使用分屏/通知/其他入口，
 * 都可能绕过拦截；它也不能阻止卸载。这里不宣称系统级安全。
 *
 * 永久禁锁：应用自身、系统设置/界面、权限控制器、安装器、桌面、拨号与紧急呼叫、
 * 支付金融、地图导航、健康医疗、密码/验证器、VPN 等应用既不会出现在设置页的待选列表，
 * 也会在存储层、前台拦截与工具入口三处被[AppLockPolicy.isProtected]拒绝。
 * 判断同时看包名（精确名单 + 包名关键字）和应用显示名关键字，未知或无法解析时保守放行到工具校验，
 * 但对清单内的系统/支付/导航类包名一律拒绝。
 */
object AppLockPolicy {

    /** 给界面、悬浮层、解锁页与工具说明共用的边界文案，避免各处口径漂移。 */
    const val BOUNDARY_NOTICE: String =
        "边界说明：这是基于无障碍服务的前台拦截，不是系统级强制；用户关闭无障碍服务、系统回收服务或强行停止本应用后拦截就会失效，也不能阻止卸载。"

    /**
     * 精确包名黑名单（比较前统一转小写）。参考 Orbis 的 exactDenyList 并补上本应用、
     * 桌面、拨号、紧急呼叫与常见支付/导航/健康/密码管理/认证器/VPN 包名。
     */
    private val EXACT_DENY_PACKAGES: Set<String> = setOf(
        // 应用自身（ApplicationId / debug 后缀 / 模块 namespace）
        "cn.liumingsu.xiaoji",
        "cn.liumingsu.xiaoji.debug",
        "me.rerere.rikkahub",
        // 系统设置与界面
        "com.android.settings",
        "com.android.systemui",
        // 权限控制器
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        // 安装器
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        // 桌面
        "com.miui.home",
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher3",
        "com.sec.android.app.launcher",
        "com.huawei.android.launcher",
        "com.oppo.launcher",
        "com.bbk.launcher2",
        // 拨号 / 电话 / 紧急呼叫 / 通讯核心
        "com.android.phone",
        "com.google.android.dialer",
        "com.android.server.telecom",
        "com.android.emergency",
        "com.samsung.android.dialer",
        "com.android.contacts",
        // 系统商店与 Google 服务
        "com.android.vending",
        "com.google.android.gms",
        // 地图导航
        "com.google.android.apps.maps",
        "com.autonavi.minimap",
        "com.baidu.baidumap",
        // 支付 / 钱包 / 健康 / VPN / 参考实现自身
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.healthdata",
        "com.tailscale.ipn",
        "org.orbis.agent",
        "org.orbis.agent.dev",
        "com.lover.connect",
    )

    /**
     * 包名关键字：先按保守策略拒绝含这些片段的包名（宁可误伤、不放行支付/系统组件）。
     * 注意这是子串匹配，包里带 "phone"、"bank"、"maps" 之类片段的普通应用也可能被误伤；
     * 被拒时工具会明确告知“在永久禁锁名单里”，不会悄悄失败。
     */
    private val DENY_PACKAGE_FRAGMENTS: List<String> = listOf(
        "permissioncontroller",
        "packageinstaller",
        "setupwizard",
        "settings",
        "systemui",
        "launcher",
        "dialer",
        "telecom",
        "phone",
        "emergency",
        "wallet",
        "payment",
        "alipay",
        "tenpay",
        "unionpay",
        "bank",
        "spay",
        "paypal",
        "maps",
        "navigation",
        "minimap",
        "amap",
        "baidumap",
        "health",
        "medical",
        "authenticator",
        "password",
        "vpn",
        "tailscale",
    )

    /**
     * 应用显示名关键字（小写比较）。用于兜住换了包名的系统组件、银行/支付/地图/健康/密码管理器。
     * "设置" 会命中系统设置、权限设置等；"桌面" 命中第三方桌面；"电话" 命中拨号；"支付/银行/..." 命中金融类。
     */
    private val DENY_LABEL_KEYWORDS: List<String> = listOf(
        "设置",
        "系统界面",
        "系统ui",
        "桌面",
        "启动器",
        "权限",
        "安装器",
        "安装向导",
        "软件包安装",
        "拨号",
        "电话",
        "紧急",
        "支付",
        "钱包",
        "银行",
        "证券",
        "股票",
        "基金",
        "理财",
        "保险",
        "信用卡",
        "贷款",
        "网银",
        "地图",
        "导航",
        "健康",
        "医疗",
        "密码",
        "验证器",
        "身份验证",
        "vpn",
    )

    /**
     * 是否属于永久禁锁范围。
     *
     * @param label 已解析的应用显示名；传 null 时由本函数尝试通过 PackageManager 解析。
     *              解析失败时只按包名判断（清单内包名仍会拒绝）。
     */
    fun isProtected(context: Context, pkg: String, label: String? = null): Boolean {
        val normalizedPkg = pkg.trim().lowercase(Locale.ROOT)
        if (normalizedPkg.isEmpty()) return false
        if (normalizedPkg == context.packageName.lowercase(Locale.ROOT)) return true
        if (normalizedPkg in EXACT_DENY_PACKAGES) return true
        if (DENY_PACKAGE_FRAGMENTS.any { normalizedPkg.contains(it) }) return true

        val resolvedLabel = label ?: runCatching {
            val pm = context.applicationContext.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrNull().orEmpty()
        return isProtectedLabel(resolvedLabel)
    }

    /** 仅按显示名做关键字保护；供工具/设置页在已解析 label 时做快速判断。 */
    fun isProtectedLabel(label: String): Boolean {
        val normalizedLabel = label.trim().lowercase(Locale.ROOT)
        if (normalizedLabel.isEmpty()) return false
        return DENY_LABEL_KEYWORDS.any { normalizedLabel.contains(it) }
    }
}
