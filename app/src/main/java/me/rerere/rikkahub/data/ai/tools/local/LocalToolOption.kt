package me.rerere.rikkahub.data.ai.tools.local

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed class LocalToolOption {
    @Serializable
    @SerialName("javascript_engine")
    data object JavascriptEngine : LocalToolOption()

    @Serializable
    @SerialName("time_info")
    data object TimeInfo : LocalToolOption()

    @Serializable
    @SerialName("clipboard")
    data object Clipboard : LocalToolOption()

    @Serializable
    @SerialName("tts")
    data object Tts : LocalToolOption()

    @Serializable
    @SerialName("ask_user")
    data object AskUser : LocalToolOption()

    @Serializable
    @SerialName("screen_time")
    data object ScreenTime : LocalToolOption()

    @Serializable
    @SerialName("calendar")
    data object Calendar : LocalToolOption()

    @Serializable
    @SerialName("chart_display")
    data object ChartDisplay : LocalToolOption()
    @Serializable
    @SerialName("image_gen")
    data object ImageGen : LocalToolOption()

    @Serializable
    @SerialName("archive_search")
    data object ArchiveSearch : LocalToolOption()

    @Serializable
    @SerialName("local_memory")
    data object LocalMemory : LocalToolOption()

    @Serializable
    @SerialName("phone_use")
    data object PhoneUse : LocalToolOption()

    @Serializable
    @SerialName("app_lock")
    data object AppLock : LocalToolOption()

    @Serializable
    @SerialName("jingziqi")
    data object Jingziqi : LocalToolOption()

    @Serializable
    @SerialName("chengyu")
    data object Chengyu : LocalToolOption()

    @Serializable
    @SerialName("ershidian")
    data object Ershidian : LocalToolOption()

    @Serializable
    @SerialName("sticker")
    data object Sticker : LocalToolOption()

    @Serializable
    @SerialName("music_together")
    data object MusicTogether : LocalToolOption()

    @Serializable
    @SerialName("dream")
    data object Dream : LocalToolOption()

    @Serializable
    @SerialName("letter")
    data object Letter : LocalToolOption()

    @Serializable
    @SerialName("book_annotate")
    data object BookAnnotate : LocalToolOption()

    @Serializable
    @SerialName("moments")
    data object Moments : LocalToolOption()

    @Serializable
    @SerialName("role_phone")
    data object RolePhone : LocalToolOption()
    @Serializable
    @SerialName("ears")
    data object Ears : LocalToolOption()

    @Serializable
    @SerialName("remote_phone")
    data object RemotePhone : LocalToolOption()

    @Serializable
    @SerialName("notify_user")
    data object NotifyUser : LocalToolOption()

    // 读通知（get_notifications）：默认关闭；敏感读取，每次走审批
    @Serializable
    @SerialName("get_notifications")
    data object GetNotifications : LocalToolOption()

    /** 私密室（#217）：默认关闭；助手只能操作自己名下记录，写入/删除走审批，读取人类记录需受控授权。 */
    @Serializable
    @SerialName("private_room")
    data object PrivateRoom : LocalToolOption()
}
