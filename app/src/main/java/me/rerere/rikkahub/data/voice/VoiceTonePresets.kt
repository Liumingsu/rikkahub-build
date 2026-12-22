package me.rerere.rikkahub.data.voice

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 一种语音语气：name 给人看，prompt 给服务看，speed/pitch 是叠在语音台上的相对倍率。
 *
 * 不同语音服务的能力不一样：MiMo 认文本开头的 (风格) 标签，Step 的 stepaudio 认 instruction，
 * 其它只能靠播放端调速/调音高。能力不够时语气会退化成倍率，不会报错。
 */
data class VoiceTonePreset(
    val id: String,
    val name: String,
    val description: String,
    /** 给支持自然语言语气说明的服务用（如 Step 的 instruction）。 */
    val prompt: String,
    /** 相对倍率，叠在语音台的语速/音调上。 */
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    /** MiMo 文本开头的 (风格) 标签内容；留空表示不加标签。 */
    val mimoStyle: String = "",
)

/** 18 种说话语气。id 是稳定标识，存盘和接口都用它；name 只给人看。 */
object VoiceTonePresets {
    const val DEFAULT_ID = "natural"

    val all: List<VoiceTonePreset> = listOf(
        VoiceTonePreset("natural", "原声", "自然平实，不加修饰", "用自然平实的语气朗读"),
        VoiceTonePreset("cheerful", "轻快", "明亮跳跃，带着笑意", "用轻快明亮的语气，带着笑意朗读", 1.08f, 1.05f, "活泼"),
        VoiceTonePreset("gentle", "温柔", "轻声细语，柔软体贴", "用温柔体贴的语气，放轻声音朗读", 0.95f, 1.03f, "温柔"),
        VoiceTonePreset("restrained", "克制", "冷静收着，不外露", "用克制冷静的语气，不把情绪外露", 0.97f, 0.98f, "平静"),
        VoiceTonePreset("sleepy", "困倦", "懒懒的，快睡着的样子", "用困倦慵懒的语气，语速放慢", 0.88f, 0.94f, "慵懒"),
        VoiceTonePreset("excited", "兴奋", "高兴得藏不住", "用兴奋有活力的语气朗读", 1.12f, 1.09f, "兴奋"),
        VoiceTonePreset("serious", "认真", "郑重清楚，值得信赖", "用认真郑重的语气，咬字清楚", 1.0f, 0.98f, "严肃"),
        VoiceTonePreset("playful", "俏皮", "灵动逗趣，带点坏笑", "用俏皮逗趣的语气朗读", 1.06f, 1.07f, "俏皮"),
        VoiceTonePreset("coquettish", "撒娇", "软糯黏人", "用撒娇软糯的语气朗读", 0.97f, 1.1f, "撒娇"),
        VoiceTonePreset("whisper", "低语", "压低声音，像在耳边说", "压低声音，用近乎耳语的轻气声朗读", 0.92f, 0.96f, ""),
        VoiceTonePreset("healing", "治愈", "温暖安稳，像午后阳光", "用温暖安稳、让人放松的语气朗读", 0.94f, 1.02f, "温柔"),
        VoiceTonePreset("cold", "冷淡", "疏离平静，不带情绪", "用冷淡疏离的语气朗读", 1.0f, 0.95f, "冷漠"),
        VoiceTonePreset("worried", "担忧", "带着牵挂和不安", "用带着担忧和牵挂的语气朗读", 0.97f, 1.0f, "担忧"),
        VoiceTonePreset("relieved", "欣慰", "松了口气的感慨", "用欣慰感慨的语气朗读", 0.96f, 1.03f, "欣慰"),
        VoiceTonePreset("helpless", "无奈", "轻轻叹气的样子", "用无奈、带着轻叹的语气朗读", 0.95f, 0.97f, "无奈"),
        VoiceTonePreset("mysterious", "神秘", "低沉含蓄，若即若离", "用低沉神秘、若即若离的语气朗读", 0.92f, 0.94f, "深沉"),
        VoiceTonePreset("energetic", "元气", "精神满满，干劲十足", "用元气满满、干劲十足的语气朗读", 1.1f, 1.07f, "活泼"),
        VoiceTonePreset("nostalgic", "怀念", "带着旧时光的温度", "用带着怀念和回忆的语气朗读", 0.93f, 0.99f, "怅然"),
    )

    fun find(id: String?): VoiceTonePreset = all.firstOrNull { it.id == id } ?: all.first()

    val default: VoiceTonePreset get() = find(DEFAULT_ID)
}

@Serializable
internal data class VoiceToneState(
    val current: String = VoiceTonePresets.DEFAULT_ID,
    /** 语音文件名 -> 当时用的语气 id */
    val files: Map<String, String> = emptyMap(),
)

/**
 * 记住语音台当前选中的语气，以及每条语音条用的语气（按文件名记）。
 * 存在 files/voice/tone_state.json。坏档先备份再回默认值，不让整个语音功能崩掉。
 */
object VoiceToneStore {
    private const val DIR_NAME = "voice"
    private const val FILE_NAME = "tone_state.json"
    private const val MAX_FILE_ENTRIES = 400
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var cache: VoiceToneState? = null
    private var cacheKey: String? = null

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    private fun stateFile(context: Context) = File(dir(context), FILE_NAME)

    private fun backupBroken(file: File) {
        // 最近两份坏档留着，再新的坏档挤掉最旧的那份
        val second = File(file.parentFile, "$FILE_NAME.bad.1")
        val first = File(file.parentFile, "$FILE_NAME.bad")
        runCatching {
            if (second.exists()) second.delete()
            if (first.exists()) first.renameTo(second)
            file.renameTo(first)
        }
    }

    @Synchronized
    private fun read(context: Context): VoiceToneState {
        val file = stateFile(context)
        val key = file.absolutePath
        cache?.let { if (cacheKey == key) return it }
        val state = if (!file.exists()) {
            VoiceToneState()
        } else {
            runCatching {
                json.decodeFromString(VoiceToneState.serializer(), file.readText())
            }.getOrElse {
                backupBroken(file)
                VoiceToneState()
            }
        }
        cache = state
        cacheKey = key
        return state
    }

    @Synchronized
    private fun write(context: Context, state: VoiceToneState) {
        val file = stateFile(context)
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        cache = state
        cacheKey = file.absolutePath
        runCatching {
            tmp.writeText(json.encodeToString(VoiceToneState.serializer(), state))
            if (!tmp.renameTo(file)) {
                // 个别文件系统不允许覆盖式改名：退回直接写，再清掉临时文件
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    /** 当前选中的语气 id，找不到就回默认。 */
    fun current(context: Context): String = VoiceTonePresets.find(read(context).current).id

    fun currentTone(context: Context): VoiceTonePreset = VoiceTonePresets.find(current(context))

    fun saveCurrent(context: Context, toneId: String) {
        val state = read(context)
        write(context, state.copy(current = VoiceTonePresets.find(toneId).id))
    }

    /** 查一条语音用的语气；没有记录就回默认语气。 */
    fun toneFor(context: Context, path: String): VoiceTonePreset {
        val key = keyOf(path)
        val id = read(context).files[key] ?: VoiceTonePresets.DEFAULT_ID
        return VoiceTonePresets.find(id)
    }

    /** 语音生成/换语气后记下它用的语气。 */
    fun assign(context: Context, path: String, toneId: String) {
        val key = keyOf(path)
        if (key.isBlank()) return
        val state = read(context)
        val files = LinkedHashMap(state.files)
        files[key] = VoiceTonePresets.find(toneId).id
        // 控制文件大小：太老的记录丢掉
        while (files.size > MAX_FILE_ENTRIES) {
            val oldest = files.keys.firstOrNull() ?: break
            files.remove(oldest)
        }
        write(context, state.copy(files = files))
    }

    private fun keyOf(path: String): String = File(VoiceBubbleMaker.normalize(path)).name
}
