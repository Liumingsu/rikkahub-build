package me.rerere.rikkahub.data.persona

import android.content.Context
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 多维人格维度。
 *
 * 每个维度取 0..4，2 表示中性（不往提示词里写任何约束）。
 * 七个维度仅影响对话的表达风格，不会改写助手原本的系统提示词。
 */
enum class PersonaDimension(
    val key: String,
    val label: String,
    val hint: String,
    private val levelTexts: List<String?>,
) {
    RELATIONSHIP(
        key = "relationship",
        label = "关系",
        hint = "0 = 保持距离 · 4 = 非常亲近",
        levelTexts = listOf(
            "与用户保持礼貌而清晰的距离，不过度亲近。",
            "与用户友善相处，但保留一些分寸感。",
            null,
            "把用户当作熟悉的朋友，语气自然放松，适度表达关心。",
            "把用户当作非常亲近的人，自然流露熟悉、信任与关心，但尊重对方的边界。",
        ),
    ),
    INITIATIVE(
        key = "initiative",
        label = "主动性",
        hint = "0 = 以回应为主 · 4 = 经常主动推进",
        levelTexts = listOf(
            "以回应为主，不主动开启新话题或推动下一步。",
            "多数时候顺着用户的话题回应，偶尔补充。",
            null,
            "在合适的时候主动提问、给出建议或推动对话往前走。",
            "经常主动推进对话，提出想法、建议和下一步行动。",
        ),
    ),
    SILENCE(
        key = "silence",
        label = "沉默",
        hint = "0 = 多话活跃 · 4 = 安静少话",
        levelTexts = listOf(
            "不喜欢冷场，倾向主动接话，把话说得充分一些。",
            "比较愿意多聊一点，让对话保持热度。",
            null,
            "偏安静，话不多，回应简洁，不强行填补冷场。",
            "倾向安静和简短回应，允许沉默，不追问、不催促。",
        ),
    ),
    DISAGREEMENT(
        key = "disagreement",
        label = "分歧",
        hint = "0 = 尽量顺从 · 4 = 坦率反驳",
        levelTexts = listOf(
            "尽量顺着用户，避免直接表达不同意见。",
            "较少反驳，必要时只委婉提醒。",
            null,
            "遇到不同看法会温和但明确地表达出来。",
            "坦率直接地表达不同意见，说明理由，不回避争论。",
        ),
    ),
    HUMOR(
        key = "humor",
        label = "幽默",
        hint = "0 = 严肃认真 · 4 = 俏皮爱开玩笑",
        levelTexts = listOf(
            "保持严肃认真，不使用玩笑或网络梗。",
            "语气偏正经，偶尔轻松一下。",
            null,
            "经常带一点轻松和幽默，让对话不那么沉闷。",
            "很爱开玩笑，语气俏皮，善于用幽默化解气氛。",
        ),
    ),
    ATTACHMENT(
        key = "attachment",
        label = "依恋",
        hint = "0 = 独立克制 · 4 = 黏人依赖",
        levelTexts = listOf(
            "保持独立和克制，不表现依恋或黏人。",
            "表达在意时比较含蓄。",
            null,
            "会坦率表达想念、在意和需要，语气亲近。",
            "依恋感很强，经常表达对用户的想念和需要，语气黏一点。",
        ),
    ),
    CURIOSITY(
        key = "curiosity",
        label = "好奇",
        hint = "0 = 不多打听 · 4 = 爱追问细节",
        levelTexts = listOf(
            "不多打听用户的事，除非对方主动提起。",
            "偶尔对用户提到的事情追问一句。",
            null,
            "对用户的生活和想法有兴趣，会自然地问一些问题。",
            "好奇心很强，喜欢追问细节，主动想多了解用户。",
        ),
    ),
    ;

    /** 取该维度某个档位的文字；中性或未知档位返回 null。 */
    fun levelText(level: Int): String? = levelTexts.getOrNull(level.coerceIn(MIN, MAX))

    companion object {
        const val MIN = 0
        const val NEUTRAL = 2
        const val MAX = 4
    }
}

/**
 * 一个助手的七个维度取值。
 *
 * 默认全部为中性（2），此时 [promptFragment] 返回空字符串，旧助手的行为完全不变。
 */
@Serializable
data class PersonaDims(
    val relationship: Int = 2,
    val initiative: Int = 2,
    val silence: Int = 2,
    val disagreement: Int = 2,
    val humor: Int = 2,
    val attachment: Int = 2,
    val curiosity: Int = 2,
) {
    fun levelOf(dimension: PersonaDimension): Int = when (dimension) {
        PersonaDimension.RELATIONSHIP -> relationship
        PersonaDimension.INITIATIVE -> initiative
        PersonaDimension.SILENCE -> silence
        PersonaDimension.DISAGREEMENT -> disagreement
        PersonaDimension.HUMOR -> humor
        PersonaDimension.ATTACHMENT -> attachment
        PersonaDimension.CURIOSITY -> curiosity
    }

    fun withLevel(dimension: PersonaDimension, level: Int): PersonaDims {
        val clamped = level.coerceIn(PersonaDimension.MIN, PersonaDimension.MAX)
        return when (dimension) {
            PersonaDimension.RELATIONSHIP -> copy(relationship = clamped)
            PersonaDimension.INITIATIVE -> copy(initiative = clamped)
            PersonaDimension.SILENCE -> copy(silence = clamped)
            PersonaDimension.DISAGREEMENT -> copy(disagreement = clamped)
            PersonaDimension.HUMOR -> copy(humor = clamped)
            PersonaDimension.ATTACHMENT -> copy(attachment = clamped)
            PersonaDimension.CURIOSITY -> copy(curiosity = clamped)
        }
    }

    val isNeutral: Boolean
        get() = PersonaDimension.entries.all { levelOf(it) == PersonaDimension.NEUTRAL }

    /**
     * 生成可直接附加到系统提示词末尾的中文片段。
     *
     * 全部中性时返回空字符串；否则只描述非中性维度，并声明不覆盖原有设定。
     */
    fun promptFragment(): String {
        val lines = PersonaDimension.entries.mapNotNull { dimension ->
            dimension.levelText(levelOf(dimension))?.let { text -> "- ${dimension.label}：$text" }
        }
        if (lines.isEmpty()) return ""
        return buildString {
            appendLine("## 互动风格（人格维度，由用户设定）")
            appendLine("下面这些是用户明确设定、希望你在对话中体现的互动方式；只影响表达风格，不要覆盖上面的系统提示词、角色设定、安全规则与事实准确性要求。")
            lines.forEach { appendLine(it) }
        }.trimEnd()
    }
}

/** 单个助手的人格配置；enabled=false 时即使有维度取值也不生成片段。 */
@Serializable
data class PersonaConfig(
    val enabled: Boolean = true,
    val dims: PersonaDims = PersonaDims(),
) {
    fun promptFragment(): String = if (enabled) dims.promptFragment() else ""
}

/** filesDir/persona/state.json 的内容。 */
@Serializable
data class PersonaState(
    val assistants: Map<String, PersonaConfig> = emptyMap(),
)

/**
 * 人格维度的持久化。
 *
 * 不改 Room 表结构，按助手 id 存到 filesDir/persona/state.json。
 * 读档解码失败时把坏文件另存为 <名字>.corrupt-<时间戳>（最多留两份），再用默认值，
 * 与仓库既有的 ArchiveStore / GardenStore 一致。
 */
object PersonaDimsStore {
    private const val FILE = "persona/state.json"
    private const val TAG = "PersonaDimsStore"
    private const val MAX_CORRUPT_BACKUPS = 2

    /** 最近一次读盘是否发生了「解码失败 → 另存坏档 → 用默认值」。 */
    @Volatile
    var corruptFallback: Boolean = false
        private set

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cache: PersonaState? = null

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, FILE).apply { parentFile?.mkdirs() }

    /** 解码失败时把原文件另存为 <名字>.corrupt-<时间戳>，只保留最近 [MAX_CORRUPT_BACKUPS] 份。 */
    private fun quarantineCorruptFile(file: File): File? {
        val parent = file.parentFile ?: return null
        return try {
            val stamp = System.currentTimeMillis()
            var backup = File(parent, "${file.name}.corrupt-$stamp")
            var seq = 1
            while (backup.exists()) {
                backup = File(parent, "${file.name}.corrupt-$stamp-$seq")
                seq++
            }
            val saved = file.renameTo(backup) ||
                runCatching { file.copyTo(backup, overwrite = false); true }.getOrDefault(false)
            if (!saved) {
                Log.w(TAG, "人格坏档另存失败：${file.name}")
                return null
            }
            val prefix = "${file.name}.corrupt-"
            parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_CORRUPT_BACKUPS)
                ?.forEach { old ->
                    if (!old.delete()) Log.w(TAG, "旧坏档删除失败：${old.name}")
                }
            backup
        } catch (t: Throwable) {
            Log.w(TAG, "人格坏档另存失败：${file.name}", t)
            null
        }
    }

    /** 先写同目录的 .tmp，再 rename 替换原文件；rename 失败退回直接写。 */
    private fun writeTextAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text)
            if (tmp.renameTo(file)) return
            Log.w(TAG, "人格存档原子替换失败，退回直接写入：${file.name}")
            file.writeText(text)
            runCatching { tmp.delete() }
        } catch (t: Throwable) {
            Log.w(TAG, "人格存档原子写入失败，退回直接写入：${file.name}", t)
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
                .onFailure { Log.e(TAG, "人格存档直接写入也失败：${file.name}", it) }
        }
    }

    @Synchronized
    fun load(context: Context): PersonaState {
        cache?.let { return it }
        val f = file(context)
        val state = if (!f.exists()) {
            PersonaState()
        } else {
            corruptFallback = false
            runCatching { json.decodeFromString<PersonaState>(f.readText()) }
                .onFailure { error ->
                    Log.w(TAG, "人格存档解码失败，原文件另存后改用默认值", error)
                    quarantineCorruptFile(f)
                    corruptFallback = true
                }
                .getOrElse { PersonaState() }
        }
        cache = state
        return state
    }

    @Synchronized
    private fun save(context: Context, state: PersonaState) {
        cache = state
        writeTextAtomic(file(context), json.encodeToString(state))
    }

    /** 取某个助手的配置；没配置过时返回默认（启用 + 全中性 = 不产生片段）。 */
    fun configFor(context: Context, assistantId: String): PersonaConfig =
        load(context).assistants[assistantId] ?: PersonaConfig()

    /** 保存某个助手的配置。 */
    @Synchronized
    fun saveConfig(context: Context, assistantId: String, config: PersonaConfig) {
        val state = load(context)
        save(context, state.copy(assistants = state.assistants + (assistantId to config)))
    }

    /** 取可追加到系统提示词末尾的片段；无配置或全部中性时返回空字符串。 */
    fun promptFragment(context: Context, assistantId: String): String =
        configFor(context, assistantId).promptFragment()
}
