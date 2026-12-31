package me.rerere.rikkahub.data.phonehome

/**
 * 小手机桌面里三个「假 App」（短信 / 日历 / 相册）用的本地示例数据。
 *
 * 只是摆着看的样子货：不联网、不落库、不读写任何真实数据。
 */

/** 一条短信。 */
data class PhoneSmsMessage(
    val id: String,
    val fromMe: Boolean,
    val text: String,
    val time: String,
)

/** 一个短信会话。 */
data class PhoneSmsThread(
    val id: String,
    val name: String,
    val time: String,
    val messages: List<PhoneSmsMessage>,
) {
    /** 列表页预览的最后一条消息；没有消息时给一句兜底。 */
    val preview: String
        get() = messages.lastOrNull()?.text ?: "还没有消息"
}

/** 日历上的一条安排；[day] 是当月第几天，取 1..28，保证每个月都存在。 */
data class PhoneCalendarEvent(
    val day: Int,
    val time: String,
    val title: String,
    val place: String,
)

/** 示例照片的题材；画面由页面用 Canvas 自己画，不依赖网络和图片文件。 */
enum class PhonePhotoScene {
    Seaside,
    Sunset,
    Garden,
    Coffee,
    Snow,
    Starry,
}

/** 一张示例照片。 */
data class PhonePhoto(
    val id: String,
    val title: String,
    val caption: String,
    val date: String,
    val scene: PhonePhotoScene,
)

val PHONE_SMS_THREADS: List<PhoneSmsThread> = listOf(
    PhoneSmsThread(
        id = "sir",
        name = "先生",
        time = "19:42",
        messages = listOf(
            PhoneSmsMessage("sir-1", false, "晚上想吃什么？我路过菜场，顺便带回去。", "18:06"),
            PhoneSmsMessage("sir-2", true, "想喝番茄牛腩汤，少放点盐。", "18:09"),
            PhoneSmsMessage("sir-3", false, "好，再给你带一盒草莓。", "18:10"),
            PhoneSmsMessage("sir-4", true, "你今天几点回来？", "19:38"),
            PhoneSmsMessage("sir-5", false, "到家了记得跟我说一声。", "19:42"),
        ),
    ),
    PhoneSmsThread(
        id = "flower",
        name = "花店 · 阿禾",
        time = "16:20",
        messages = listOf(
            PhoneSmsMessage("flower-1", false, "你要的白色洋桔梗到了，今天来拿吗？", "16:20"),
        ),
    ),
    PhoneSmsThread(
        id = "express",
        name = "快递",
        time = "11:05",
        messages = listOf(
            PhoneSmsMessage("express-1", false, "您的包裹已放进门口快递柜，记得凭取件码去取。", "11:05"),
        ),
    ),
)

val PHONE_CALENDAR_EVENTS: List<PhoneCalendarEvent> = listOf(
    PhoneCalendarEvent(3, "19:30", "一起去海边看落日", "海边栈道"),
    PhoneCalendarEvent(8, "10:00", "给花圃换土", "小院"),
    PhoneCalendarEvent(14, "20:00", "和先生的电影夜", "客厅"),
    PhoneCalendarEvent(18, "15:00", "取订好的蛋糕", "街角甜品店"),
    PhoneCalendarEvent(23, "09:30", "体检复查", "社区医院"),
    PhoneCalendarEvent(27, "21:00", "一起听电台", "卧室"),
)

val PHONE_PHOTOS: List<PhonePhoto> = listOf(
    PhonePhoto(
        id = "p1",
        title = "海边的傍晚",
        caption = "潮水退下去，沙滩上留下两个人的脚印。",
        date = "12月3日",
        scene = PhonePhotoScene.Seaside,
    ),
    PhonePhoto(
        id = "p2",
        title = "他拍的花",
        caption = "院子里的第一朵花开的时候，他蹲在旁边看了很久。",
        date = "12月8日",
        scene = PhonePhotoScene.Garden,
    ),
    PhonePhoto(
        id = "p3",
        title = "清晨的咖啡",
        caption = "他说今天的豆子有点酸，我觉得刚刚好。",
        date = "12月11日",
        scene = PhonePhotoScene.Coffee,
    ),
    PhonePhoto(
        id = "p4",
        title = "第一场雪",
        caption = "窗外的雪很轻，屋里很暖。",
        date = "12月14日",
        scene = PhonePhotoScene.Snow,
    ),
    PhonePhoto(
        id = "p5",
        title = "星空",
        caption = "关灯以后，窗帘缝里漏进来一点星光。",
        date = "12月15日",
        scene = PhonePhotoScene.Starry,
    ),
    PhonePhoto(
        id = "p6",
        title = "晚霞",
        caption = "回家路上拍到的，云像被烤过一样。",
        date = "12月12日",
        scene = PhonePhotoScene.Sunset,
    ),
)
