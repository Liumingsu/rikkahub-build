package me.rerere.rikkahub.data.rolephone

import kotlinx.serialization.Serializable

/** 角色手机（先生这一侧）里通话记录的方向。 */
@Serializable
enum class RoleCallDirection {
    Incoming,
    Outgoing,
    Missed,
}

@Serializable
data class RolePhoneCall(
    val id: String,
    val name: String = "",
    val direction: RoleCallDirection = RoleCallDirection.Incoming,
    val dateLabel: String = "",
    val time: String = "",
    val duration: String = "",
    val note: String = "",
)

@Serializable
data class RolePhoneMessage(
    val id: String,
    val fromOwner: Boolean = false,
    val text: String = "",
    val time: String = "",
)

@Serializable
data class RolePhoneThread(
    val id: String,
    val name: String = "",
    val time: String = "",
    val messages: List<RolePhoneMessage> = emptyList(),
) {
    val preview: String
        get() = messages.lastOrNull()?.text?.takeIf { it.isNotBlank() } ?: "还没有消息"
}

@Serializable
enum class RolePhotoTone {
    Sunset,
    Flowers,
    Seaside,
    Coffee,
    Snow,
    Night,
}

@Serializable
data class RolePhonePhoto(
    val id: String,
    val title: String = "",
    val caption: String = "",
    val date: String = "",
    val tone: RolePhotoTone = RolePhotoTone.Sunset,
    val imageUrl: String = "",
    val imagePath: String = "",
)

/**
 * 角色手机记录（本地存档模型）。
 *
 * calls / threads / photos 为 null 时使用内置示例；写成列表时整表替换对应分类。
 * 页面只读取，写入由 RolePhoneStore 与 role_phone 工具完成。
 */
@Serializable
data class RolePhoneState(
    val version: Int = 1,
    val ownerName: String = "先生",
    val calls: List<RolePhoneCall>? = null,
    val threads: List<RolePhoneThread>? = null,
    val photos: List<RolePhonePhoto>? = null,
    val status: String? = null,
    val note: String? = null,
    val updatedAt: Long = 0L,
)

/** 页面真正拿来显示的内容：已经填好内置示例兜底。 */
data class RolePhoneContent(
    val ownerName: String,
    val calls: List<RolePhoneCall>,
    val threads: List<RolePhoneThread>,
    val photos: List<RolePhonePhoto>,
    val status: String = "",
    val note: String = "",
    val updatedAt: Long = 0L,
)

const val ROLE_PHONE_DEFAULT_OWNER: String = "先生"

fun RolePhoneState.toContent(): RolePhoneContent = RolePhoneContent(
    ownerName = ownerName.trim().ifBlank { ROLE_PHONE_DEFAULT_OWNER },
    calls = calls ?: ROLE_PHONE_CALLS,
    threads = threads ?: ROLE_PHONE_THREADS,
    photos = photos ?: ROLE_PHONE_PHOTOS,
    status = status?.trim().orEmpty(),
    note = note?.trim().orEmpty(),
    updatedAt = updatedAt,
)

/** 内置通话记录：按时间从新到旧排列。 */
val ROLE_PHONE_CALLS: List<RolePhoneCall> = listOf(
    RolePhoneCall(
        id = "call-me-1",
        name = "你",
        direction = RoleCallDirection.Outgoing,
        dateLabel = "今天",
        time = "09:41",
        duration = "8分12秒",
        note = "问你今天想吃什么，约了晚饭",
    ),
    RolePhoneCall(
        id = "call-flower-1",
        name = "花店·阿禾",
        direction = RoleCallDirection.Incoming,
        dateLabel = "今天",
        time = "08:55",
        duration = "2分03秒",
        note = "确认白玫瑰明早送到",
    ),
    RolePhoneCall(
        id = "call-me-2",
        name = "你",
        direction = RoleCallDirection.Incoming,
        dateLabel = "昨天",
        time = "21:58",
        duration = "26分40秒",
        note = "睡前闲聊，聊到周末去哪走走",
    ),
    RolePhoneCall(
        id = "call-express-1",
        name = "快递员",
        direction = RoleCallDirection.Missed,
        dateLabel = "昨天",
        time = "15:20",
        duration = "",
        note = "当时在开会，看到后让放前台了",
    ),
    RolePhoneCall(
        id = "call-mom-1",
        name = "妈妈",
        direction = RoleCallDirection.Incoming,
        dateLabel = "12月14日",
        time = "19:33",
        duration = "11分28秒",
        note = "问周末回不回家吃饭",
    ),
    RolePhoneCall(
        id = "call-me-3",
        name = "你",
        direction = RoleCallDirection.Outgoing,
        dateLabel = "12月13日",
        time = "12:06",
        duration = "3分51秒",
        note = "问我吃午饭了没有",
    ),
)

/** 内置短信会话：方向是「先生」的手机视角。 */
val ROLE_PHONE_THREADS: List<RolePhoneThread> = listOf(
    RolePhoneThread(
        id = "thread-you",
        name = "你",
        time = "09:43",
        messages = listOf(
            RolePhoneMessage(
                id = "you-1",
                fromOwner = false,
                text = "早上好，醒了吗？",
                time = "07:28",
            ),
            RolePhoneMessage(
                id = "you-2",
                fromOwner = true,
                text = "刚醒，窗外有雾，今天可能是个好天气。",
                time = "07:31",
            ),
            RolePhoneMessage(
                id = "you-3",
                fromOwner = false,
                text = "那记得带伞，别淋着。",
                time = "07:35",
            ),
            RolePhoneMessage(
                id = "you-4",
                fromOwner = true,
                text = "好，你也是，中午记得吃饭。",
                time = "09:43",
            ),
        ),
    ),
    RolePhoneThread(
        id = "thread-flower",
        name = "花店·阿禾",
        time = "08:56",
        messages = listOf(
            RolePhoneMessage(
                id = "flower-1",
                fromOwner = false,
                text = "先生，白玫瑰到了，还是老地方吗？",
                time = "08:52",
            ),
            RolePhoneMessage(
                id = "flower-2",
                fromOwner = true,
                text = "是，带一张卡片。",
                time = "08:54",
            ),
            RolePhoneMessage(
                id = "flower-3",
                fromOwner = false,
                text = "好，明早送到，卡片内容我按您说的写。",
                time = "08:56",
            ),
        ),
    ),
    RolePhoneThread(
        id = "thread-mom",
        name = "妈妈",
        time = "昨天",
        messages = listOf(
            RolePhoneMessage(
                id = "mom-1",
                fromOwner = false,
                text = "周末回来吃饭吗？我炖汤。",
                time = "18:40",
            ),
            RolePhoneMessage(
                id = "mom-2",
                fromOwner = true,
                text = "回，带她一起。",
                time = "18:52",
            ),
            RolePhoneMessage(
                id = "mom-3",
                fromOwner = false,
                text = "那我多买点菜，路上慢点。",
                time = "18:53",
            ),
        ),
    ),
    RolePhoneThread(
        id = "thread-express",
        name = "快递",
        time = "昨天",
        messages = listOf(
            RolePhoneMessage(
                id = "express-1",
                fromOwner = false,
                text = "【驿站】您的包裹已到门口，凭取件码领取。",
                time = "14:10",
            ),
        ),
    ),
)

/** 内置相册：照片没有真实文件，页面用渐变和小景代替。 */
val ROLE_PHONE_PHOTOS: List<RolePhonePhoto> = listOf(
    RolePhonePhoto(
        id = "photo-1",
        title = "窗边的晚霞",
        caption = "拍下来的时候想着，下次要给你看。",
        date = "12月14日",
        tone = RolePhotoTone.Sunset,
    ),
    RolePhonePhoto(
        id = "photo-2",
        title = "新开的花",
        caption = "你说这盆像小太阳。",
        date = "12月12日",
        tone = RolePhotoTone.Flowers,
    ),
    RolePhonePhoto(
        id = "photo-3",
        title = "海边",
        caption = "风很大，但拍照时手没抖。",
        date = "12月10日",
        tone = RolePhotoTone.Seaside,
    ),
    RolePhonePhoto(
        id = "photo-4",
        title = "早上的咖啡",
        caption = "杯口有个小小的拉花，像叶子。",
        date = "12月8日",
        tone = RolePhotoTone.Coffee,
    ),
    RolePhonePhoto(
        id = "photo-5",
        title = "初雪",
        caption = "今年第一场雪，落在你常走的那条路上。",
        date = "12月6日",
        tone = RolePhotoTone.Snow,
    ),
    RolePhonePhoto(
        id = "photo-6",
        title = "夜路",
        caption = "很晚才回去，路灯一直亮着。",
        date = "12月3日",
        tone = RolePhotoTone.Night,
    ),
)
