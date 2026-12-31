package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.anydoor.AnyDoorStore
import me.rerere.rikkahub.data.astro.AstroStore
import me.rerere.rikkahub.data.ears.EarsStore
import me.rerere.rikkahub.data.tarot.TarotDeck
import me.rerere.rikkahub.data.tarot.TarotStore
import java.time.LocalDate

/**
 * 塔罗 / 星盘 / 任意门 / 听声音的只读工具：让先生能看到这些本地页面里已经发生的结果。
 * 只读，不改存档、不触发生成（不会替他抽牌/算运势/写应用）。
 */
internal fun buildExtraReadTools(context: Context): List<Tool> = listOf(
    tarotTodayTool(context),
    astroTodayTool(context),
    anyDoorListTool(context),
    earsRecentTool(context),
)

private fun fmtTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(ms))

private fun tarotTodayTool(context: Context): Tool = Tool(
    name = "tarot_today",
    description = """
        Read today's tarot card in the 塔罗 page (read-only; does not draw or reveal a new card).
        Returns date, card name (zh/en), reversed, revealed, keywords and meaning for the drawn side.
        If she has not drawn a card today yet, returns drawn=false.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(properties = buildJsonObject { }, required = listOf<String>())
    },
    execute = {
        TarotStore.load(context)
        val today = TarotStore.state.value.today
        val card = today?.let { t -> TarotDeck.cards.firstOrNull { it.id == t.cardId } }
        val payload = buildJsonObject {
            put("success", true)
            put("drawn", today != null)
            if (today != null && card != null) {
                put("date", today.date)
                put("card_id", card.id)
                put("name", card.zh)
                put("name_en", card.en)
                put("reversed", today.reversed)
                put("revealed", today.revealed)
                put("keywords", if (today.reversed) card.keywordsReversed else card.keywordsUp)
                put("meaning", if (today.reversed) card.meaningReversed else card.meaningUp)
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun astroTodayTool(context: Context): Tool = Tool(
    name = "astro_today",
    description = """
        Read today's astrology fortune (今日星盘) saved on this phone: profile birthday/zodiac and
        the day's fortune (one-liner, dimension scores, lucky color/number/item, source, date).
        Read-only. Returns has_fortune=false if today's fortune has not been generated yet.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(properties = buildJsonObject { }, required = listOf<String>())
    },
    execute = {
        val st = AstroStore.load(context)
        val f = st.today
        val payload = buildJsonObject {
            put("success", true)
            put("birthday", st.profile.birthday)
            put("zodiac_id", st.profile.zodiacId)
            put("has_fortune", f != null)
            if (f != null) {
                put("today", LocalDate.now().toString())
                put("date", f.date)
                put("stale", f.date != LocalDate.now().toString())
                put("fortune_zodiac_id", f.zodiacId)
                put("one_liner", f.oneLiner)
                put("dimensions", buildJsonArray {
                    f.dimensions.forEach { d ->
                        add(buildJsonObject {
                            put("name", d.name)
                            put("score", d.score)
                            put("text", d.text)
                        })
                    }
                })
                put("lucky_color", f.luckyColor)
                put("lucky_number", f.luckyNumber)
                put("lucky_item", f.luckyItem)
                put("source", f.source)
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun anyDoorListTool(context: Context): Tool = Tool(
    name = "anydoor_list",
    description = """
        List the mini apps she made in 任意门 (AnyDoor), with id, title, prompt, createdAt/updatedAt.
        Optionally pass id to also read that app's generated HTML (truncated), to know what it does.
        Read-only; cannot create or delete apps.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional app id to read its HTML too")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val args = it.jsonObject
        val wantId = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val st = AnyDoorStore.load(context)
        val payload = buildJsonObject {
            put("success", true)
            put("count", st.apps.size)
            put("apps", buildJsonArray {
                st.apps.forEach { app ->
                    add(buildJsonObject {
                        put("id", app.id)
                        put("title", app.title)
                        put("prompt", app.prompt)
                        put("created_at", fmtTime(app.createdAt))
                        put("updated_at", fmtTime(app.updatedAt))
                    })
                }
            })
            if (wantId.isNotEmpty()) {
                val html = AnyDoorStore.readHtml(context, wantId)
                put("html_id", wantId)
                put("html_found", html != null)
                if (html != null) {
                    put("html", html.take(6000))
                    put("html_truncated", html.length > 6000)
                }
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun earsRecentTool(context: Context): Tool = Tool(
    name = "ears_recent",
    description = """
        Read the most recent 听声音 (Ears) results saved on this phone: label, time, duration,
        sound kind (music/voice/...), rough tempo/pitch/pause stats and reason. Read-only, newest first.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "How many recent results, default 5, max 20")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val args = it.jsonObject
        val limit = (args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 5).coerceIn(1, 20)
        val st = EarsStore.load(context)
        val items = st.history.sortedByDescending { it.at }.take(limit)
        val payload = buildJsonObject {
            put("success", true)
            put("total", st.history.size)
            put("items", buildJsonArray {
                items.forEach { r ->
                    add(buildJsonObject {
                        put("id", r.id)
                        put("at", fmtTime(r.at))
                        put("label", r.label)
                        put("duration_ms", r.durationMs)
                        put("sound_kind", r.soundKind)
                        put("sound_kind_reason", r.soundKindReason)
                        put("bpm", r.bpm)
                        put("pitch_hz", r.pitchHz)
                        put("syllables_per_minute", r.syllablesPerMinute)
                        put("pause_count", r.pauseCount)
                        put("mean_db", r.meanDb)
                        put("peak_db", r.peakDb)
                    })
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
