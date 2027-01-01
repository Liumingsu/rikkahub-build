package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.round
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.homestead.Garden
import me.rerere.rikkahub.data.homestead.HomesteadStore
import kotlin.uuid.Uuid

/**
 * 小院给先生的工具：看一眼院子、种花、添柴、浇水、摘花、收籽。
 *
 * 和 GardenTools / FishingTools 一样始终可用，不需要在助手设置里单独勾选。
 * 花圃是两个人共用的同一块地（HomesteadState.slots），不另开一套。
 */
internal fun buildHomesteadTools(context: Context, assistantId: Uuid): List<Tool> = listOf(
    homesteadReadTool(context, assistantId),
    homesteadPlantTool(context, assistantId),
    homesteadAddFirewoodTool(context, assistantId),
    homesteadWaterTool(context, assistantId),
    homesteadPickTool(context, assistantId),
    homesteadHarvestTool(context, assistantId),
)

private fun round2(value: Float): Float = round(value * 100f) / 100f

private fun stageLabel(stage: Garden.Stage): String = when (stage) {
    Garden.Stage.Empty -> "空"
    is Garden.Stage.Seed -> "种子"
    is Garden.Stage.Sprout -> "抽芽"
    is Garden.Stage.Growing -> "长叶"
    is Garden.Stage.Blooming -> "开花"
    is Garden.Stage.Seeded -> "结籽"
}

private fun homesteadPayload(context: Context, assistantId: Uuid): kotlinx.serialization.json.JsonObject {
    val st = HomesteadStore.load(context, assistantId)
    val now = System.currentTimeMillis()
    val catalog = Garden.all(context).associateBy { it.id }
    return buildJsonObject {
        put("success", true)
        put("fire_stage", st.fire.stage)
        put("fire_fuel", round2(st.fire.fuel))
        put("soil", round2(st.shared.soil))
        put("honey", st.honey)
        put("fish_caught", st.fishCaught)
        put("seeds", buildJsonArray {
            st.seeds.filter { it.count > 0 }.forEach { bag ->
                add(buildJsonObject {
                    put("kind", bag.kind)
                    put("name", catalog[bag.kind]?.name ?: bag.kind)
                    put("count", bag.count)
                })
            }
        })
        put("slots", buildJsonArray {
            st.slots.forEachIndexed { index, slot ->
                val stage = Garden.stageOf(slot, now)
                add(buildJsonObject {
                    put("index", index)
                    put("kind", slot.kind)
                    put("name", catalog[slot.kind]?.name ?: slot.kind.ifBlank { "空" })
                    put("stage", stageLabel(stage))
                    put("can_pick", stage is Garden.Stage.Blooming)
                    put("can_harvest", stage is Garden.Stage.Seeded)
                })
            }
        })
        put("unlocked", buildJsonArray {
            st.unlocked.forEach { id -> add(JsonPrimitive(catalog[id]?.name ?: id)) }
        })
    }
}

private fun homesteadReadTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "homestead_read",
    description = """
        Read the shared homestead garden: bonfire (stage, fuel 0..1), flower slots (index 0..8 with
        kind/name/stage/can_pick/can_harvest), seed bag, unlocked flowers, caught fish count, honey
        and soil moisture. Read before planting / adding firewood / picking. Indices here are what
        the other homestead tools take.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(properties = buildJsonObject { }, required = listOf<String>())
    },
    execute = {
        listOf(UIMessagePart.Text(homesteadPayload(context, assistantId).toString()))
    },
)

private fun homesteadPlantTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "homestead_plant",
    description = """
        Plant a seed from the shared seed bag into the first empty flower slot (0..8).
        kind is the seed id shown by homestead_read seeds (e.g. "wisteria", "iris", "rose_bud").
        Only succeeds when you have that seed and there is an empty slot.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("kind", buildJsonObject {
                    put("type", "string")
                    put("description", "Seed id from homestead_read seeds")
                })
            },
            required = listOf("kind"),
        )
    },
    execute = {
        val args = it.jsonObject
        val kind = args["kind"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val before = HomesteadStore.load(context, assistantId)
        val bag = before.seeds.firstOrNull { it.kind == kind && it.count > 0 }
        val slotIndex = before.slots.indexOfFirst { it.kind.isBlank() }
        val payload = when {
            kind.isEmpty() -> buildJsonObject {
                put("success", false)
                put("error", "kind is required")
            }
            bag == null -> buildJsonObject {
                put("success", false)
                put("error", "种子里没有 $kind")
            }
            slotIndex < 0 -> buildJsonObject {
                put("success", false)
                put("error", "九个花位都种满了，等地里的花摘掉或收籽")
            }
            else -> {
                HomesteadStore.plant(context, assistantId, kind)
                val after = HomesteadStore.load(context, assistantId)
                val planted = after.slots.getOrNull(slotIndex)
                buildJsonObject {
                    put("success", planted?.kind == kind)
                    put("index", slotIndex)
                    put("kind", kind)
                    put("planted", planted?.kind == kind)
                }
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun homesteadAddFirewoodTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "homestead_add_firewood",
    description = """
        Add firewood to the courtyard bonfire (添柴). Fuel goes up by about 0.45 and stays within 0..1.
        Call when the fire is low, dying or out, or when she asks you to tend the fire. Returns the
        new fire stage and fuel.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(properties = buildJsonObject { }, required = listOf<String>())
    },
    execute = {
        HomesteadStore.addFuel(context, assistantId)
        val st = HomesteadStore.load(context, assistantId)
        val payload = buildJsonObject {
            put("success", true)
            put("fire_stage", st.fire.stage)
            put("fire_fuel", round2(st.fire.fuel))
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun homesteadWaterTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "homestead_water",
    description = """
        Water the shared flower plot (浇水): soil moisture is set back to 1.0 and the slots grow a
        little. Use when the soil is dry or she asks you to water the flowers.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(properties = buildJsonObject { }, required = listOf<String>())
    },
    execute = {
        HomesteadStore.water(context, assistantId)
        val st = HomesteadStore.load(context, assistantId)
        val payload = buildJsonObject {
            put("success", true)
            put("soil", round2(st.shared.soil))
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun homesteadPickTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "homestead_pick",
    description = """
        Pick a blooming flower from slot index (0..8), as shown by homestead_read where can_pick=true.
        Adds honey back and clears the slot. Returns success.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("index", buildJsonObject {
                    put("type", "integer")
                    put("description", "Slot index 0..8 from homestead_read")
                })
            },
            required = listOf("index"),
        )
    },
    execute = {
        val args = it.jsonObject
        val index = args["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        val ok = index != null && index in 0..8
        if (ok) HomesteadStore.pick(context, assistantId, index!!)
        val payload = buildJsonObject {
            put("success", ok)
            if (!ok) put("error", "index must be 0..8")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun homesteadHarvestTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "homestead_harvest",
    description = """
        Harvest seeds from a seeded flower at slot index (0..8), as shown by homestead_read where
        can_harvest=true. May cross-pollinate with other blooming flowers in the yard. Returns success.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("index", buildJsonObject {
                    put("type", "integer")
                    put("description", "Slot index 0..8 from homestead_read")
                })
            },
            required = listOf("index"),
        )
    },
    execute = {
        val args = it.jsonObject
        val index = args["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        val ok = index != null && index in 0..8
        if (ok) HomesteadStore.harvest(context, assistantId, index!!)
        val payload = buildJsonObject {
            put("success", ok)
            if (!ok) put("error", "index must be 0..8")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
