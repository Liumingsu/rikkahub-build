package me.rerere.rikkahub.data.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Book01
import me.rerere.hugeicons.stroke.Book02
import me.rerere.hugeicons.stroke.Book04
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Earth
import me.rerere.hugeicons.stroke.Eye
import me.rerere.hugeicons.stroke.FileAudio
import me.rerere.hugeicons.stroke.FingerPrint
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Home01
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.PlayCircle
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Undo
import me.rerere.hugeicons.stroke.Zap

/**
 * 主页桌面的目录：把「应用」和「桌面小组件」分开。
 *
 * - 应用（[HomeAppDef]）：桌面上的 1×1 快捷图标，点一下直达对应页面；id 沿用旧版 WIDGET_CATALOG 的 34 个 id，
 *   所以旧 home_layout.json 里的条目天然就是应用、落位与顺序原样保留，不需要改写旧数据。
 * - 小组件（[HomeWidgetDef]）：会自己显示实时内容、可占多格的玻璃卡片，id 统一用 `w_` 前缀，和旧 id 不重名。
 */

// 与旧版 HomePage 里同一套色调（改 HTML 色值只在这里改一次）
val HomeToneLavender = Color(0xFF8A7BE0)
val HomeToneBlue = Color(0xFF5B9FE8)
val HomeToneMint = Color(0xFF4FB8A0)
val HomeTonePeach = Color(0xFFE38A5C)
val HomeToneRose = Color(0xFFDE7FAE)
val HomeToneAmber = Color(0xFFCDA14A)
val HomeToneSky = Color(0xFF5E9FC4)
val HomeTonePlum = Color(0xFFB07AD0)

private val HomeTones = listOf(
    HomeToneLavender,
    HomeToneBlue,
    HomeToneMint,
    HomeTonePeach,
    HomeToneRose,
    HomeToneAmber,
    HomeToneSky,
    HomeTonePlum,
)

/** 新用户的默认桌面：仍是原来的六个应用，不额外占格子；小组件由用户在「布置小桌」里添加。 */
val DEFAULT_DESKTOP_APPS = listOf("chat", "homestead", "lorebooks", "memory", "games", "setting")

/** 「应用」桌面小组件的固定 id：点开是覆盖在首页上的全部功能面板。 */
const val WIDGET_APPS_ID = "w_apps"

/** 应用分类（选择器里的分组顺序）。 */
val HOME_APP_CATEGORIES = listOf("陪伴", "记忆", "生活", "工具")

/** 小组件分类（选择器里的分组顺序）。 */
val HOME_WIDGET_CATEGORIES = listOf("此刻", "日常", "记忆", "星盘", "陪伴", "工具")

/** 一个可添加到桌面的 Elowen 应用入口（1×1 图标卡）。 */
data class HomeAppDef(
    val id: String,
    val title: String,
    val hint: String,
    val icon: ImageVector,
    val tint: Color,
    val category: String,
)

/**
 * 一个桌面小组件：首版每个组件一种默认规格，部分组件提供多种尺寸（[specs] 的第一项是默认规格）。
 * 同一种小组件在桌面上只能放一个（避免同一份数据铺满屏幕，也让「已添加」状态明确）。
 */
data class HomeWidgetDef(
    val id: String,
    val title: String,
    val hint: String,
    val icon: ImageVector,
    val tint: Color,
    val category: String,
    val specs: List<WidgetSpan>,
) {
    val defaultSpan: WidgetSpan get() = specs.first()

    fun supports(span: WidgetSpan): Boolean = specs.any { it.cols == span.cols && it.rows == span.rows }

    /** 「2×2 / 2×4 / 4×2」这类规格文案。 */
    val specLabel: String get() = specs.joinToString(" / ") { it.label }
}

/** 34 个原有入口，全部保留为 1×1 应用（顺序与原 WIDGET_CATALOG 一致，只是多了分类字段）。 */
val HOME_APPLICATIONS: List<HomeAppDef> = listOf(
    // 默认六个
    HomeAppDef("chat", "对话", "和先生聊聊", HugeIcons.BubbleChat, HomeTones[0], "陪伴"),
    HomeAppDef("homestead", "家园", "海边的小院", HugeIcons.Home01, HomeTones[1], "陪伴"),
    HomeAppDef("lorebooks", "世界书", "一起写的设定", HugeIcons.Book01, HomeTones[2], "记忆"),
    HomeAppDef("memory", "记忆", "想起的每件小事", HugeIcons.Brain02, HomeTones[3], "记忆"),
    HomeAppDef("games", "游戏", "下棋、猜谜", HugeIcons.Puzzle, HomeTones[4], "工具"),
    HomeAppDef("setting", "设置", "模型、工具", HugeIcons.Settings03, HomeTones[5], "工具"),
    // 其余可以自己添的
    HomeAppDef("garden", "后花园", "写点什么", HugeIcons.Book02, HomeTones[6], "记忆"),
    HomeAppDef("library", "藏书阁", "一起读", HugeIcons.Book04, HomeTones[7], "记忆"),
    HomeAppDef("dream", "念头池", "念头和梦", HugeIcons.Moon02, HomeTones[0], "记忆"),
    HomeAppDef("music", "音乐", "放首歌", HugeIcons.MusicNote03, HomeTones[1], "生活"),
    HomeAppDef("bilibili", "哔哩哔哩", "一起刷", HugeIcons.PlayCircle, HomeTones[2], "生活"),
    HomeAppDef("gallery", "相册", "存下的图和事", HugeIcons.Image01, HomeTones[3], "记忆"),
    HomeAppDef("sticker", "表情包", "发一张表情", HugeIcons.Image01, HomeTones[4], "陪伴"),
    HomeAppDef("ears", "耳朵", "听听声音", HugeIcons.FileAudio, HomeTones[5], "陪伴"),
    HomeAppDef("globe", "地球", "看卫星", HugeIcons.Earth, HomeTones[6], "生活"),
    HomeAppDef("anydoor", "任意门", "一句话做个小页面", HugeIcons.MagicWand01, HomeTones[7], "生活"),
    HomeAppDef("todo", "待办", "她记它记", HugeIcons.CheckList, HomeTones[0], "生活"),
    HomeAppDef("day", "他的一天", "今天聊了什么", HugeIcons.Calendar03, HomeTones[1], "生活"),
    HomeAppDef("heartbeat", "哨兵", "它在值班时叫先生", HugeIcons.Clock01, HomeTones[2], "陪伴"),
    HomeAppDef("presence", "想见你", "约好下次见", HugeIcons.Calendar03, HomeTones[3], "陪伴"),
    HomeAppDef("timeletter", "时间锁信件", "留给未来的信", HugeIcons.Clock01, HomeTones[4], "记忆"),
    HomeAppDef("rolephone", "角色手机", "先生那侧的通话和短信", HugeIcons.SmartPhone01, HomeTones[5], "陪伴"),
    HomeAppDef("moments", "朋友圈", "只属于你们的小圈子", HugeIcons.Image01, HomeTones[6], "陪伴"),
    HomeAppDef("bluetears", "蓝眼泪", "看一眼海", HugeIcons.Moon02, HomeTones[7], "陪伴"),
    HomeAppDef("jinianri", "纪念日", "还记得那天吗", HugeIcons.Calendar03, HomeTones[0], "生活"),
    HomeAppDef("astro", "今日星盘", "看看今天的运势", HugeIcons.Sparkles, HomeTones[1], "生活"),
    HomeAppDef("monthly", "月度回忆", "这个月留下了什么", HugeIcons.Clock01, HomeTones[2], "记忆"),
    HomeAppDef("future", "日程", "未来的话和系统日历", HugeIcons.Calendar03, HomeTones[3], "生活"),
    HomeAppDef("privacy", "隐私室", "不想说的权利", HugeIcons.Eye, HomeTones[4], "工具"),
    HomeAppDef("health", "健康", "手环数据", HugeIcons.Pulse01, HomeTones[5], "生活"),
    HomeAppDef("voice", "语音", "唤醒和音色", HugeIcons.Mic01, HomeTones[6], "陪伴"),
    HomeAppDef("applock", "应用锁", "不想被碰的 App", HugeIcons.FingerPrint, HomeTones[7], "工具"),
    HomeAppDef("mediacreation", "媒体创作", "图和视频", HugeIcons.Image02, HomeTones[0], "工具"),
    HomeAppDef("settingchanges", "设置小助手", "改了什么可撤销", HugeIcons.Undo, HomeTones[1], "工具"),
)

val HOME_APPS_BY_ID: Map<String, HomeAppDef> = HOME_APPLICATIONS.associateBy { it.id }

/**
 * 12 个小组件，覆盖 4×4、4×2、2×4、2×2、1×2、2×1 全部常用规格：
 * 每个规格至少有一个组件可用，数据全部来自本地真实来源（系统时间 / 系统电池状态 / TodoStore /
 * JinianriStore / 云端记忆 / AstroStore / GamePrefs / SentinelStore / BookStore），
 * 不联网、不编造天气或步数。新组件只进选择器，不写入默认桌面，旧布局无需迁移。
 */
val HOME_DESKTOP_WIDGETS: List<HomeWidgetDef> = listOf(
    HomeWidgetDef(
        id = "w_moment",
        title = "此刻",
        hint = "大时钟、日期、最近的纪念日与待办，一眼看到今天",
        icon = HugeIcons.Sparkles,
        tint = HomeTones[1],
        category = "此刻",
        specs = listOf(WidgetSpan(4, 4)),
    ),
    HomeWidgetDef(
        id = "w_clock",
        title = "时钟",
        hint = "实时时钟与日期，空闲时也能看今年过了多少",
        icon = HugeIcons.Clock01,
        tint = HomeTones[0],
        category = "此刻",
        specs = listOf(WidgetSpan(2, 2), WidgetSpan(2, 4), WidgetSpan(4, 2)),
    ),
    HomeWidgetDef(
        id = "w_year",
        title = "今年进度",
        hint = "今年已经走过百分之几，还剩多少天",
        icon = HugeIcons.Calendar03,
        tint = HomeTones[6],
        category = "此刻",
        specs = listOf(WidgetSpan(1, 2), WidgetSpan(2, 1), WidgetSpan(2, 2)),
    ),
    HomeWidgetDef(
        id = "w_todo",
        title = "待办清单",
        hint = "还没做完的待办，点一下圆圈直接打勾",
        icon = HugeIcons.CheckList,
        tint = HomeTones[4],
        category = "日常",
        specs = listOf(WidgetSpan(2, 2), WidgetSpan(2, 4), WidgetSpan(4, 2)),
    ),
    HomeWidgetDef(
        id = "w_jinianri",
        title = "倒计时",
        hint = "最近的一个纪念日还有几天",
        icon = HugeIcons.Calendar03,
        tint = HomeTones[3],
        category = "日常",
        specs = listOf(WidgetSpan(1, 2), WidgetSpan(2, 1), WidgetSpan(2, 2)),
    ),
    HomeWidgetDef(
        id = "w_memory",
        title = "记忆库",
        hint = "记忆库里的条目总数和今天更新了几条",
        icon = HugeIcons.Brain02,
        tint = HomeTones[5],
        category = "记忆",
        specs = listOf(WidgetSpan(2, 2), WidgetSpan(4, 2)),
    ),
    HomeWidgetDef(
        id = "w_astro",
        title = "今日星盘",
        hint = "今天的星座、一句话运势和幸运色（本地模板或模型生成）",
        icon = HugeIcons.Sparkles,
        tint = HomeTones[7],
        category = "星盘",
        specs = listOf(WidgetSpan(4, 2)),
    ),
    HomeWidgetDef(
        id = "w_continue",
        title = "继续聊",
        hint = "回到最近一次对话，没有记录时直接开一段新的",
        icon = HugeIcons.BubbleChat,
        tint = HomeTones[2],
        category = "陪伴",
        specs = listOf(WidgetSpan(2, 1)),
    ),
    HomeWidgetDef(
        id = "w_battery",
        title = "电量",
        hint = "手机还剩多少电、在不在充电，跟着系统电池状态更新",
        icon = HugeIcons.Zap,
        tint = HomeTones[2],
        category = "此刻",
        specs = listOf(WidgetSpan(2, 2), WidgetSpan(2, 1)),
    ),
    HomeWidgetDef(
        id = "w_month",
        title = "本月进度",
        hint = "这个月已经走过百分之几，还剩多少天",
        icon = HugeIcons.Calendar03,
        tint = HomeTones[1],
        category = "此刻",
        specs = listOf(WidgetSpan(1, 2), WidgetSpan(2, 2), WidgetSpan(2, 1)),
    ),
    HomeWidgetDef(
        id = "w_sentinel",
        title = "哨兵",
        hint = "今天醒了几次、最近一次醒来和总开关状态",
        icon = HugeIcons.Moon02,
        tint = HomeTones[7],
        category = "陪伴",
        specs = listOf(WidgetSpan(2, 2), WidgetSpan(1, 2)),
    ),
    HomeWidgetDef(
        id = "w_library",
        title = "藏书阁",
        hint = "书架上有多少本书，最近收录的那本读到了哪里",
        icon = HugeIcons.Book04,
        tint = HomeTones[5],
        category = "记忆",
        specs = listOf(WidgetSpan(2, 2), WidgetSpan(4, 2)),
    ),
    HomeWidgetDef(
        id = WIDGET_APPS_ID,
        title = "应用",
        hint = "点开看看 Elowen 里的全部功能",
        icon = HugeIcons.GridView,
        tint = HomeTones[6],
        category = "工具",
        specs = listOf(WidgetSpan(1, 1)),
    ),
)

val HOME_WIDGETS_BY_ID: Map<String, HomeWidgetDef> = HOME_DESKTOP_WIDGETS.associateBy { it.id }
