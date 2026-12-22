package me.rerere.rikkahub.data.pet

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PetEvent(
    val at: Long = System.currentTimeMillis(),
    val action: String = "",
    val message: String = "",
)

@Serializable
data class PetState(
    val name: String = "小团子",
    val adoptedAt: Long = System.currentTimeMillis(),
    /** 0..100 */
    val food: Double = 80.0,
    val water: Double = 80.0,
    val mood: Double = 80.0,
    val health: Double = 100.0,
    /** 上次结算的时间 */
    val settledAt: Long = System.currentTimeMillis(),
    /** 寄养中，掉得慢 */
    val boarding: Boolean = false,
    val events: List<PetEvent> = emptyList(),
) {
    val alive: Boolean get() = health > 0
    /** 一眼看过去的状态词 */
    val moodLabel: String
        get() = when {
            food < 20 -> "饿了"
            water < 20 -> "渴了"
            mood < 20 -> "没精神"
            health < 30 -> "不太舒服"
            mood > 80 && food > 60 -> "开心"
            else -> "还好"
        }
}

internal val petJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 掉状态、涨状态都在这。
 *
 * 按真实流逝的时间算，关掉应用那段时间也算。
 */
object PetRules {
    private const val MAX_EVENTS = 100

    fun advance(state: PetState, now: Long): PetState {
        if (now <= state.settledAt) return state
        val hours = (now - state.settledAt).toDouble() / 3_600_000.0

        // 寄养时掉得慢，饿不死
        val foodRate = if (state.boarding) 1.0 else 4.0
        val waterRate = if (state.boarding) 1.5 else 5.0
        val moodRate = if (state.boarding) 0.5 else 2.0

        val food = (state.food - foodRate * hours).coerceAtLeast(0.0)
        val water = (state.water - waterRate * hours).coerceAtLeast(0.0)
        val mood = (state.mood - moodRate * hours).coerceAtLeast(0.0)

        // 吃得饱喝得够的时候慢慢回血，缺了会掉
        val healthyHours = minOf(
            hours,
            if (foodRate > 0) state.food / foodRate else hours,
            if (waterRate > 0) state.water / waterRate else hours,
        )
        val starvingHours = hours - healthyHours
        val health = ((state.health + healthyHours * 2) - starvingHours * 3).coerceIn(0.0, 100.0)

        return state.copy(food = food, water = water, mood = mood, health = health, settledAt = now)
    }

    fun apply(state: PetState, action: String, now: Long): Pair<PetState, String> {
        val base = advance(state, now)
        val (next, message) = when (action) {
            "feed" -> base.copy(food = (base.food + 30).coerceAtMost(100.0)) to "喂了一顿，吃饱了"
            "water" -> base.copy(water = (base.water + 30).coerceAtMost(100.0)) to "喝了水"
            "pet" -> base.copy(mood = (base.mood + 15).coerceAtMost(100.0)) to "被摸了摸，尾巴摇起来了"
            "play" -> base.copy(
                mood = (base.mood + 25).coerceAtMost(100.0),
                food = (base.food - 5).coerceAtLeast(0.0),
            ) to "玩了一会儿，开心得打滚"
            "tidy" -> base.copy(mood = (base.mood + 5).coerceAtMost(100.0)) to "收拾干净了"
            "sleep" -> base.copy(mood = (base.mood + 20).coerceAtMost(100.0)) to "睡了一觉"
            "board" -> base.copy(boarding = true) to "寄养了，饿得慢一些"
            "return" -> base.copy(boarding = false) to "接回来了"
            else -> base to "没听懂这个动作"
        }
        val event = PetEvent(at = now, action = action, message = message)
        return next.copy(events = (next.events + event).takeLast(MAX_EVENTS)) to message
    }
}
