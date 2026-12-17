package me.rerere.rikkahub.data.bluetears

import android.content.Context
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 一种心情，带一套海面颜色：深水、近岸、荧光。
 *
 * 颜色用 ARGB 的 Long 存（0xFFRRGGBB），页面里再转成 Compose 的 Color。
 */
data class BlueEmotion(
    val id: String,
    val name: String,
    val hint: String,
    val deep: Long,
    val mid: Long,
    val glow: Long,
)

/** 一次选心情留下的记录。 */
@Serializable
data class EmotionRecord(
    val id: String = Uuid.random().toString(),
    val at: Long = System.currentTimeMillis(),
    val emotionId: String,
)

/** 一只漂流瓶。 */
@Serializable
data class Bottle(
    val id: String = Uuid.random().toString(),
    val at: Long = System.currentTimeMillis(),
    val emotionId: String,
    val text: String,
)

@Serializable
data class BlueTearsState(
    val currentEmotionId: String = "",
    val history: List<EmotionRecord> = emptyList(),
    val bottles: List<Bottle> = emptyList(),
)

/** 16 种情绪（蓝眼泪的十六情绪测线）：每一种配一套夜色海面的颜色。 */
val BLUE_EMOTIONS: List<BlueEmotion> = listOf(
    BlueEmotion("calm", "平静", "像退潮后的海面，什么都不必说。", 0xFF06263F, 0xFF0E4B6B, 0xFF4FD8E8),
    BlueEmotion("tender", "温柔", "有风很轻，有人很想抱抱你。", 0xFF2A1F3D, 0xFF6D4E8A, 0xFFF2B5D4),
    BlueEmotion("happy", "开心", "浪花都在发亮，想把好心情分你一半。", 0xFF0A2E3A, 0xFF117E8C, 0xFF7FF7D4),
    BlueEmotion("flutter", "心动", "一想起你，整片海都泛起粉色的光。", 0xFF2B1030, 0xFF7B2D6B, 0xFFFF9AD5),
    BlueEmotion("hopeful", "期待", "明天还没来，但已经有点想见它了。", 0xFF0B2440, 0xFF1C5B9E, 0xFF8CD8FF),
    BlueEmotion("content", "满足", "此刻这样就很好，不用再添什么。", 0xFF17262E, 0xFF2E6B5E, 0xFFBFE8B0),
    BlueEmotion("grateful", "感恩", "记得有人对你好，心里暖了一下。", 0xFF221F2E, 0xFF5B4B7A, 0xFFFFD59E),
    BlueEmotion("sad", "难过", "海水有点凉，想哭也没关系。", 0xFF0B1626, 0xFF244063, 0xFF7FA6CC),
    BlueEmotion("lonely", "孤独", "整片海只有自己的回声，我在这里陪你。", 0xFF0A1220, 0xFF1B2A45, 0xFF6C8FB8),
    BlueEmotion("wronged", "委屈", "有些话没说出口，先被浪花轻轻接住。", 0xFF1A1A2E, 0xFF3D3D6B, 0xFFB3A6E8),
    BlueEmotion("anxious", "焦虑", "心里起风了，先慢慢呼吸，看一会儿浪。", 0xFF241A14, 0xFF6B3F2A, 0xFFFFB37A),
    BlueEmotion("tired", "疲惫", "走了一天，让海替你保管一下力气。", 0xFF14181C, 0xFF33424D, 0xFFA9BFC2),
    BlueEmotion("lost", "迷茫", "雾还没散，但荧光会照出脚下一小片路。", 0xFF131A26, 0xFF3A4A63, 0xFFC7D6F2),
    BlueEmotion("irritated", "烦躁", "风浪有些吵，把它们交给我，慢慢平。", 0xFF2A1216, 0xFF7A2A33, 0xFFFF9C8A),
    BlueEmotion("empty", "空落", "心里像缺了一块，潮水正慢慢填回来。", 0xFF0D1014, 0xFF2B3138, 0xFFA8B4B8),
    BlueEmotion("missing", "怀念", "旧时光像远处的灯，还亮着一点暖色。", 0xFF1B1A2A, 0xFF4A3F6B, 0xFFE8C8A0),
)

internal val blueTearsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 蓝眼泪的本地存档：filesDir/bluetears/state.json。
 *
 * 情绪、心情历史、漂流瓶都存在这一份里。文件缺失或损坏就当空的，不崩；
 * 损坏的旧文件会先另存一份（最多留最近两份）再回落空状态，不直接覆盖原文件。
 */
object BlueTearsStore {
    private const val FILE_NAME = "state.json"
    const val MAX_HISTORY = 200
    const val MAX_BOTTLES = 100

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "bluetears/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    fun findEmotion(id: String): BlueEmotion? = BLUE_EMOTIONS.firstOrNull { it.id == id }

    @Synchronized
    fun load(context: Context): BlueTearsState {
        val f = file(context)
        if (!f.exists()) return BlueTearsState()
        return runCatching {
            blueTearsJson.decodeFromString<BlueTearsState>(f.readText())
        }.getOrElse {
            runCatching {
                val bad = File(f.parentFile, "state.json.bad-${System.currentTimeMillis()}")
                f.copyTo(bad, overwrite = true)
                f.parentFile?.listFiles { child -> child.name.startsWith("state.json.bad-") }
                    ?.sortedByDescending { it.name }
                    ?.drop(2)
                    ?.forEach { old -> old.delete() }
            }
            BlueTearsState()
        }
    }

    @Synchronized
    fun save(context: Context, state: BlueTearsState) {
        runCatching {
            val target = file(context)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(blueTearsJson.encodeToString(state))
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    /** 选一个心情：记下当前情绪和一条历史。同一个心情重复点不重复记。 */
    @Synchronized
    fun selectEmotion(context: Context, emotionId: String): BlueTearsState {
        if (findEmotion(emotionId) == null) return load(context)
        val state = load(context)
        if (state.currentEmotionId == emotionId) return state
        val next = state.copy(
            currentEmotionId = emotionId,
            history = (state.history + EmotionRecord(emotionId = emotionId)).takeLast(MAX_HISTORY),
        )
        save(context, next)
        return next
    }

    /** 放一只漂流瓶。空内容不记，返回 null。 */
    @Synchronized
    fun addBottle(context: Context, text: String, emotionId: String = ""): Bottle? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val state = load(context)
        val validEmotion = findEmotion(emotionId)?.id
            ?: findEmotion(state.currentEmotionId)?.id
            ?: BLUE_EMOTIONS.first().id
        val bottle = Bottle(emotionId = validEmotion, text = clean)
        save(
            context,
            state.copy(bottles = (state.bottles + bottle).takeLast(MAX_BOTTLES)),
        )
        return bottle
    }

    /** 丢掉一只瓶子。找不到就算了。 */
    @Synchronized
    fun removeBottle(context: Context, bottleId: String) {
        val state = load(context)
        val left = state.bottles.filterNot { it.id == bottleId }
        if (left.size != state.bottles.size) {
            save(context, state.copy(bottles = left))
        }
    }
}
