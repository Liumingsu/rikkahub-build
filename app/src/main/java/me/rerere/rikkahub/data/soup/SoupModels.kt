package me.rerere.rikkahub.data.soup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 一道汤：汤面是问题，汤底是答案。 */
@Serializable
data class SoupPuzzle(
    val id: String,
    val title: String,
    val difficulty: String,
    val surface: String,
    val solution: String,
    val hints: List<String>,
)

@Serializable
data class SoupRecord(
    val puzzleId: String,
    val playedAt: Long = System.currentTimeMillis(),
    val solved: Boolean = false,
    val questions: Int = 0,
    val hintsUsed: Int = 0,
)

/** 没猜完的那碗：记着题目、问了几句、最近几条线索，隔天回来能接着猜。 */
@Serializable
data class SoupCurrent(
    val puzzleId: String = "",
    val title: String = "",
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val questionCount: Int = 0,
    val notes: List<String> = emptyList(),
)

@Serializable
data class SoupState(
    val records: List<SoupRecord> = emptyList(),
    val current: SoupCurrent? = null,
)

internal val soupJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 内置汤库。
 *
 * 都是短篇，够在聊天里一问一答玩完。
 */
object SoupCatalogue {
    private val builtin: List<SoupPuzzle> = listOf(
        SoupPuzzle(
            id = "elevator",
            title = "十二楼",
            difficulty = "轻松",
            surface = "一个女人住在十二楼。每天回家，她都坐电梯到十楼，再走两层楼梯上去。" +
                "可下雨天，她会直接坐到十二楼。为什么？",
            solution = "她个子矮，只够得到十楼的按钮。下雨天她带了伞，用伞尖按到了十二楼。",
            hints = listOf("她身体没有变化。", "电梯本身没坏。", "关键在她手上多了什么东西。"),
        ),
        SoupPuzzle(
            id = "water",
            title = "一杯水",
            difficulty = "轻松",
            surface = "一个男人走进酒吧，要了一杯白水。酒保却掏出一把枪指着他。" +
                "男人说了声谢谢，转身走了。为什么？",
            solution = "他打嗝停不下来，想喝水压一压。酒保用枪吓他，惊吓把他的打嗝治好了，所以他说谢谢。",
            hints = listOf("酒保不是在威胁他。", "男人身体有点小状况。", "那杯水最后没喝。"),
        ),
        SoupPuzzle(
            id = "turtle",
            title = "海龟汤",
            difficulty = "正常",
            surface = "一个男人在餐厅点了一碗海龟汤，喝了一口就哭了。为什么？",
            solution = "他多年前流落荒岛，同伴煮了一锅\"海龟汤\"给他喝，他才活下来。" +
                "现在他尝到真正的海龟汤，发现味道完全不一样——当年那锅不是海龟，是同伴自己的肉。",
            hints = listOf("他哭不是因为难喝。", "这碗汤让他想起很久以前的事。", "当年那锅汤的名字是别人告诉他的。"),
        ),
        SoupPuzzle(
            id = "mirror",
            title = "镜子",
            difficulty = "正常",
            surface = "她每天早上对着镜子化妆。有一天，她看见镜子里的自己先笑了，她吓得跑出了家门。为什么？",
            solution = "那面镜子是双面的。镜子后面是隔壁房间，有人一直在学她的动作。她还没笑，对方先笑了——说明对面是人。",
            hints = listOf("镜子本身有问题。", "她笑之前发生了什么。", "墙的另一边有人。"),
        ),
        SoupPuzzle(
            id = "phone",
            title = "一个电话",
            difficulty = "正常",
            surface = "她一个人住。某天接到一个电话，对方只说了句\"你还好吗\"，她立刻报了警。为什么？",
            solution = "那通电话是从她自己家里另一间房的分机打来的。屋里除了她，还有别人。",
            hints = listOf("电话号码她认得。", "她家里有不止一部电话。", "对方关心她，说明知道她现在的处境。"),
        ),
        SoupPuzzle(
            id = "snow",
            title = "雪地上的脚印",
            difficulty = "正常",
            surface = "雪地上有一串脚印，走到中间就消失了。没有回头的脚印，也没找到人。为什么？",
            solution = "那个人是倒退着走进雪地的。脚印只有一行，是他来时留下的，走的方向和他面朝的方向相反。",
            hints = listOf("人没有消失。", "只有一行脚印这件事很关键。", "方向和他以为的不一样。"),
        ),
        SoupPuzzle(
            id = "song",
            title = "每晚同一首歌",
            difficulty = "困难",
            surface = "她搬进新家，邻居每晚都放同一首歌，从不间断。一周后她报了警。为什么？",
            solution = "那首歌在循环播放，而且是从头开始一遍一遍放。邻居已经去世了，唱片机还在转。",
            hints = listOf("她没见过邻居。", "歌每天都从同一处开始。", "没人换过唱片。"),
        ),
        SoupPuzzle(
            id = "birthday",
            title = "双胞胎的生日",
            difficulty = "困难",
            surface = "一对双胞胎，同一天生日，却不是同一年出生。为什么？",
            solution = "他们在跨年夜的船上出生：一个在十二月三十一日二十三点五十九分，一个在次年一月一日零点零一分。",
            hints = listOf("生日是指月日，不是年份。", "他们出生时不在陆地上。", "中间隔了一分钟。"),
        ),
    )

    /** 云端题库（/rest/soup/pack）拉下来的汤；为空时回落到内置的小题库。 */
    @Volatile
    private var cloud: List<SoupPuzzle> = emptyList()

    val puzzles: List<SoupPuzzle>
        get() = cloud.ifEmpty { builtin }

    val isCloud: Boolean
        get() = cloud.isNotEmpty()

    /** 用云端题库替换；传空列表等于回到内置题库。缓存由 [SoupCloud] 负责。 */
    fun installCloud(list: List<SoupPuzzle>) {
        cloud = list.filter { it.id.isNotBlank() && it.surface.isNotBlank() }
    }

    fun find(id: String): SoupPuzzle? = puzzles.firstOrNull { it.id == id || it.title == id }

    fun unplayed(state: SoupState): List<SoupPuzzle> {
        val played = state.records.map { it.puzzleId }.toSet()
        return puzzles.filterNot { it.id in played }.ifEmpty { puzzles }
    }
}
