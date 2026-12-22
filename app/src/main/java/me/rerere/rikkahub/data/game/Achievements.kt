package me.rerere.rikkahub.data.game

/**
 * 成就定义。
 *
 * metric 指向账户里的计量名，threshold 是达成门槛：
 * - total_plays：累计玩过的局数（由 [GameAccountStore.enterGame] 累加）
 * - total_earned：累计获得的积分（含成就奖励）
 * - 其余计量（tarot_invites / fish_catches / fish_species / legendary_fish）存在账户的 counters 里
 *
 * 定义本身不落盘；账户里只记录已解锁成就的 id 与时间。已解锁的成就不会再触发奖励。
 */
data class AchievementDef(
    val id: String,
    val title: String,
    val description: String,
    val metric: String,
    val threshold: Int,
    val rewardPoints: Int,
)

object Achievements {
    const val METRIC_TOTAL_PLAYS = "total_plays"
    const val METRIC_TOTAL_EARNED = "total_earned"
    const val METRIC_TAROT_INVITES = "tarot_invites"
    const val METRIC_FISH_CATCHES = "fish_catches"
    const val METRIC_FISH_SPECIES = "fish_species"
    const val METRIC_LEGENDARY_FISH = "legendary_fish"

    val ALL: List<AchievementDef> = listOf(
        AchievementDef(
            id = "first_play",
            title = "第一次开局",
            description = "在游戏大厅打开任意一个小游戏",
            metric = METRIC_TOTAL_PLAYS,
            threshold = 1,
            rewardPoints = 5,
        ),
        AchievementDef(
            id = "play_10",
            title = "游戏厅常客",
            description = "累计玩满 10 局",
            metric = METRIC_TOTAL_PLAYS,
            threshold = 10,
            rewardPoints = 15,
        ),
        AchievementDef(
            id = "play_50",
            title = "游戏厅老朋友",
            description = "累计玩满 50 局",
            metric = METRIC_TOTAL_PLAYS,
            threshold = 50,
            rewardPoints = 40,
        ),
        AchievementDef(
            id = "fish_first",
            title = "第一尾鱼",
            description = "在池塘钓到第一条鱼",
            metric = METRIC_FISH_CATCHES,
            threshold = 1,
            rewardPoints = 10,
        ),
        AchievementDef(
            id = "fish_10",
            title = "池塘熟手",
            description = "累计钓到 10 条鱼",
            metric = METRIC_FISH_CATCHES,
            threshold = 10,
            rewardPoints = 20,
        ),
        AchievementDef(
            id = "fish_species_10",
            title = "鱼图鉴 · 十种",
            description = "图鉴里集齐 10 种鱼",
            metric = METRIC_FISH_SPECIES,
            threshold = 10,
            rewardPoints = 30,
        ),
        AchievementDef(
            id = "fish_legendary",
            title = "传说捕手",
            description = "钓到一条传说鱼",
            metric = METRIC_LEGENDARY_FISH,
            threshold = 1,
            rewardPoints = 50,
        ),
        AchievementDef(
            id = "tarot_first",
            title = "今日一牌",
            description = "把今天的塔罗牌发给先生解读",
            metric = METRIC_TAROT_INVITES,
            threshold = 1,
            rewardPoints = 10,
        ),
        AchievementDef(
            id = "tarot_7",
            title = "星象读者",
            description = "累计邀请先生解牌 7 次",
            metric = METRIC_TAROT_INVITES,
            threshold = 7,
            rewardPoints = 30,
        ),
        AchievementDef(
            id = "points_100",
            title = "百点玩家",
            description = "累计获得 100 积分",
            metric = METRIC_TOTAL_EARNED,
            threshold = 100,
            rewardPoints = 20,
        ),
        AchievementDef(
            id = "points_500",
            title = "五百点玩家",
            description = "累计获得 500 积分",
            metric = METRIC_TOTAL_EARNED,
            threshold = 500,
            rewardPoints = 50,
        ),
    )

    private val byId: Map<String, AchievementDef> = ALL.associateBy { it.id }

    fun find(id: String): AchievementDef? = byId[id]

    /** 某个计量的当前值。 */
    fun metricValue(state: GameAccountState, metric: String): Int = when (metric) {
        METRIC_TOTAL_PLAYS -> state.records.values.sumOf { it.plays }
        METRIC_TOTAL_EARNED -> state.totalEarned
        else -> state.counters[metric] ?: 0
    }

    fun isUnlocked(state: GameAccountState, def: AchievementDef): Boolean =
        state.achievements.containsKey(def.id)

    /** 展示用进度（不超过门槛）。 */
    fun progress(state: GameAccountState, def: AchievementDef): Int =
        metricValue(state, def.metric).coerceIn(0, def.threshold)

    /** 现在够格、但还没解锁的成就。 */
    fun eligible(state: GameAccountState): List<AchievementDef> =
        ALL.filter { def ->
            !state.achievements.containsKey(def.id) &&
                metricValue(state, def.metric) >= def.threshold
        }
}
