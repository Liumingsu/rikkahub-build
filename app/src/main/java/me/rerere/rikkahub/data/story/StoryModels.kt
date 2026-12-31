package me.rerere.rikkahub.data.story

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** 剧本包类型（book.json 的 type 字段）。 */
object StoryBookType {
    const val MANUAL = "manual"
    const val CLASSIC = "classic"
}

/** 动作/发放目标里表示“所有人”的约定值。 */
const val STORY_TARGET_ALL: String = "all"

/**
 * 剧本包解析用的 Json 配置。
 * 忽略未知字段、容忍缺省值，便于后续剧本包追加字段时旧引擎仍能读。
 */
val StoryJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
    explicitNulls = false
}

/** 与 StoryJson 同配置，额外开启 prettyPrint，用于存档导出。 */
val StoryJsonPretty: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
    explicitNulls = false
    prettyPrint = true
}

/**
 * 剧本包（book.json v2）根模型。
 *
 * 字段以真实剧本包《不能说的秘密》为准；所有字段都给了可选默认值，
 * 缺失时不会解析失败。type=manual 时 clues/spots/votes 等可省略。
 */
@Serializable
data class StoryBook(
    val version: Int = 2,
    val id: String = "",
    val title: String = "",
    val type: String = StoryBookType.MANUAL,
    val players: Int = 0,
    val meta: StoryMeta = StoryMeta(),
    val guide: List<StoryGuidePage> = emptyList(),
    val roles: List<StoryRole> = emptyList(),
    val props: List<StoryProp> = emptyList(),
    val acts: List<StoryAct> = emptyList(),
    val endings: List<StoryEnding> = emptyList(),
    val truth: StoryTruth? = null,
    val clues: List<StoryClue> = emptyList(),
    val spots: List<StorySpot> = emptyList(),
    val votes: List<StoryVote> = emptyList(),
    val npcs: List<StoryNpc> = emptyList(),
) {
    val isManual: Boolean get() = type == StoryBookType.MANUAL
    val isClassic: Boolean get() = type == StoryBookType.CLASSIC

    /** 按 order 升序；order 相同时保持文件中的原始顺序（sortedBy 是稳定排序）。 */
    fun orderedActs(): List<StoryAct> = acts.sortedBy { it.order }

    fun findAct(ref: String): StoryAct? = acts.firstOrNull { it.id == ref }

    fun findRole(ref: String): StoryRole? =
        roles.firstOrNull { it.id == ref }
            ?: roles.firstOrNull { it.name == ref || ref in it.aliases }

    fun findProp(ref: String): StoryProp? =
        props.firstOrNull { it.id == ref } ?: props.firstOrNull { it.name == ref }

    fun findClue(ref: String): StoryClue? =
        clues.firstOrNull { it.id == ref } ?: clues.firstOrNull { it.title == ref }

    fun findEnding(ref: String): StoryEnding? =
        endings.firstOrNull { it.id == ref } ?: endings.firstOrNull { it.name == ref }

    fun findNpc(ref: String): StoryNpc? =
        npcs.firstOrNull { it.id == ref } ?: npcs.firstOrNull { it.name == ref }

    /** 某一角色在指定幕的页（按 n 升序）；actId 为空串时返回该角色全部页。 */
    fun pagesOfRole(roleId: String, actId: String = ""): List<StoryBookPage> =
        roles.firstOrNull { it.id == roleId }
            ?.book
            ?.filter { actId.isBlank() || it.act == actId }
            ?.sortedBy { it.n }
            .orEmpty()

    /** 某一幕里某个动作类型的脚本动作（如 choose_ending 的可选项）。 */
    fun actionsOfAct(actId: String, type: String): List<StoryAction> =
        findAct(actId)?.actions?.filter { it.type.trim() == type }.orEmpty()
}

@Serializable
data class StoryMeta(
    val author: String = "",
    val source: String = "",
    val tags: List<String> = emptyList(),
    val note: String = "",
)

@Serializable
data class StoryGuidePage(
    val page: Int = 0,
    val image: String = "",
    val text: String = "",
)

@Serializable
data class StoryRole(
    val id: String = "",
    val name: String = "",
    val aliases: List<String> = emptyList(),
    val brief: String = "",
    val book: List<StoryBookPage> = emptyList(),
    /**
     * 经典推理本的角色私密设定（沿用旧格式的 private 字段）。
     * 只进入该角色本人席位的上下文，绝不进入其他席位。
     */
    @SerialName("private") val privateText: String = "",
)

@Serializable
data class StoryBookPage(
    val n: Int = 0,
    val act: String = "",
    val image: String = "",
    val text: String = "",
    @SerialName("private") val isPrivate: Boolean = false,
)

@Serializable
data class StoryProp(
    val id: String = "",
    val name: String = "",
    val kind: String = "prop",
    val pages: Int = 0,
    val files: List<String> = emptyList(),
    val text: String = "",
    @SerialName("page_texts") val pageTexts: List<StoryPropPage> = emptyList(),
    val release: StoryRelease? = null,
)

@Serializable
data class StoryPropPage(
    val n: Int = 0,
    val image: String = "",
    val text: String = "",
)

@Serializable
data class StoryRelease(
    val act: String = "",
    val to: String = STORY_TARGET_ALL,
)

@Serializable
data class StoryAct(
    val id: String = "",
    val title: String = "",
    val order: Int = 0,
    val actions: List<StoryAction> = emptyList(),
    val dm: List<StoryDmLine> = emptyList(),
    /** 经典推理旧格式（narrate/branch/host/spot/clue/truth）的块，可选；手册式通常为空。 */
    val blocks: List<StoryBlock> = emptyList(),
)

@Serializable
data class StoryDmLine(
    val at: String = "",
    val text: String = "",
)

@Serializable
data class StoryAction(
    val type: String = "",
    val to: String = "",
    val pages: List<Int> = emptyList(),
    val prop: String = "",
    val options: List<String> = emptyList(),
    val clue: String = "",
    val spot: String = "",
    val vote: String = "",
    val text: String = "",
)

@Serializable
data class StoryBlock(
    val type: String = "",
    val text: String = "",
)

@Serializable
data class StoryEnding(
    val id: String = "",
    val name: String = "",
    val condition: String = "",
    val pages: List<StoryEndingPage> = emptyList(),
)

@Serializable
data class StoryEndingPage(
    val image: String = "",
    val text: String = "",
)

@Serializable
data class StoryTruth(
    val pages: List<StoryEndingPage> = emptyList(),
)

@Serializable
data class StoryClue(
    val id: String = "",
    val title: String = "",
    val text: String = "",
    /** 主持人答案；只可进入主持人资料，绝不进入玩家/NPC 上下文。 */
    val answer: String = "",
    val image: String = "",
    val act: String = "",
    val to: String = "",
)

@Serializable
data class StorySpot(
    val id: String = "",
    val name: String = "",
    val act: String = "",
    val text: String = "",
    val clue: String = "",
    val to: String = "",
)

@Serializable
data class StoryVote(
    val id: String = "",
    val title: String = "",
    val question: String = "",
    val options: List<String> = emptyList(),
    val act: String = "",
    val answer: String = "",
)

@Serializable
data class StoryNpc(
    val id: String = "",
    val name: String = "",
    val brief: String = "",
    /** 给 NPC 席位本人的扮演说明（口吻、立场、知道什么）。 */
    val persona: String = "",
    /** 主持人侧秘密，不进入玩家上下文；NPC 席位默认也不注入，避免越界。 */
    val secret: String = "",
    /** 与某个角色绑定的可选字段。 */
    val roleId: String = "",
)

/** 本地剧本包加载器，不联网；只读 book.json。 */
object StoryBookLoader {
    fun parse(json: String): StoryBook = StoryJson.decodeFromString(StoryBook.serializer(), json)

    fun loadBookFile(file: File): StoryBook = parse(file.readText(Charsets.UTF_8))

    /** 传入 book 目录（其下应有 book.json），返回解析后的剧本包。 */
    fun loadFromDirectory(bookDir: File): StoryBook {
        val bookFile = File(bookDir, "book.json")
        require(bookFile.isFile) { "剧本包目录缺少 book.json：${bookFile.absolutePath}" }
        return loadBookFile(bookFile)
    }
}
