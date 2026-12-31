package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.music.ListenTogetherLimits
import me.rerere.rikkahub.data.music.ListenTogetherStore
import me.rerere.rikkahub.data.music.MusicPlayer
import me.rerere.rikkahub.data.music.MusicStore
import me.rerere.rikkahub.data.music.neteaseSearch
import me.rerere.rikkahub.data.netease.NeteasePlayer
import me.rerere.rikkahub.data.netease.NeteaseSong

/**
 * 音乐：它能选歌、切歌、停。
 */
internal fun buildMusicTools(context: Context): List<Tool> = listOf(
    musicListTool(context),
    musicPlayTool(context),
    musicControlTool(context),
)

private fun musicListTool(context: Context): Tool = Tool(
    name = "music_list",
    description = """
        List the tracks in her local music library (曲库).
        Call it before playing something so you know what is actually there.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val state = MusicStore.load(context)
        val payload = buildJsonObject {
            put("success", true)
            put("count", state.tracks.size)
            put("tracks", buildJsonArray {
                state.tracks.forEach { track ->
                    add(
                        buildJsonObject {
                            put("id", track.id)
                            put("title", track.title)
                            put("duration_ms", track.durationMs)
                        }
                    )
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun musicPlayTool(context: Context): Tool = Tool(
    name = "music_play",
    description = """
        Play a song: from her local library by title or id, or from Netease Cloud Music by song_id
        (or a title that falls back to Netease search when the local library has no match).
        Requires request_id (8-80 chars: letters/digits/_ - : .) so the same request is never executed twice.
        The user must approve before it runs. Never deletes playlists or clears the queue.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("request_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Idempotency key, 8-80 chars (letters/digits/_ - : .). Reuse the same id when retrying")
                })
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "Track title or id in the local library; if not found locally, searched on Netease")
                })
                put("song_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Netease Cloud song id (from music_search); takes priority over title")
                })
                put("source", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("local"))
                        add(kotlinx.serialization.json.JsonPrimitive("netease"))
                    })
                })
            },
            required = listOf("request_id"),
        )
    },
    needsApproval = { true },
    execute = {
        val args = it.jsonObject
        val requestId = ListenTogetherLimits.validRequestId(args["request_id"]?.jsonPrimitive?.contentOrNull)
            ?: return@Tool listOf(UIMessagePart.Text(
                buildJsonObject {
                    put("success", false)
                    put("error", "request_id 需要 8-80 个字符（字母、数字或 _ - : .），用来防止重复执行")
                }.toString()
            ))
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val songId = args["song_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val source = args["source"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val config = ListenTogetherStore.currentConfig(context)
        val (success, message) = ListenTogetherStore.runOnce(context, requestId, "music_play") {
            val wantRemote = source == "netease" || songId.isNotEmpty()
            if (wantRemote) {
                if (!config.remoteEnabled) {
                    false to "网易云播放已经关了，可以在音乐页的「一起听歌」里打开；本地曲库还能正常点歌"
                } else {
                    val song: NeteaseSong? = when {
                        songId.isNotEmpty() -> NeteaseSong(
                            id = songId,
                            name = title.ifBlank { "网易云歌曲" },
                            artists = "",
                            album = "",
                            durationMs = 0L,
                            pageUrl = "https://music.163.com/song?id=$songId",
                        )
                        title.isNotEmpty() -> neteaseSearch(context, title, 1).getOrNull()?.firstOrNull()
                        else -> null
                    }
                    if (song == null) {
                        false to "没找到这首网易云的歌（可能没网、没登录，或者歌名不对）；也可以先从本地曲库点歌"
                    } else {
                        NeteasePlayer.play(song)
                        true to "已请网易云试听：《${song.name}》${if (song.artists.isNotBlank()) " — ${song.artists}" else ""}"
                    }
                }
            } else {
                val state = MusicStore.load(context)
                if (state.tracks.isEmpty()) {
                    false to "本地曲库是空的，先去音乐页导入几首歌吧"
                } else {
                    val track = when {
                        title.isEmpty() -> state.tracks.first()
                        else -> state.tracks.firstOrNull {
                            it.title.contains(title, ignoreCase = true) || it.id == title
                        } ?: state.tracks.firstOrNull { it.artist.contains(title, ignoreCase = true) }
                    }
                    when {
                        track != null -> {
                            MusicPlayer.play(context, track)
                            val error = MusicPlayer.lastError.value
                            if (!error.isNullOrBlank()) {
                                false to error
                            } else {
                                true to "开始播放：《${track.title}》${if (track.artist.isNotBlank()) " — ${track.artist}" else ""}"
                            }
                        }
                        title.isNotEmpty() && source != "local" -> {
                            if (config.remoteEnabled) {
                                val found = neteaseSearch(context, title, 1).getOrNull()?.firstOrNull()
                                if (found != null) {
                                    NeteasePlayer.play(found)
                                    true to "本地没有「$title」，改成请网易云试听：《${found.name}》"
                                } else {
                                    false to "本地曲库里没有「$title」，网易云也没搜到（可能没网或没登录）"
                                }
                            } else {
                                false to "本地曲库里没有「$title」；网易云搜索也关了，可以先用 music_search 看看本地有什么"
                            }
                        }
                        title.isNotEmpty() -> false to "本地曲库里没有「$title」"
                        else -> false to "要点哪首歌？给个标题或 song_id 吧"
                    }
                }
            }
        }
        val payload = buildJsonObject {
            put("success", success)
            put("request_id", requestId)
            put("playing", MusicPlayer.nowPlaying.value?.title ?: NeteasePlayer.currentSong.value?.name.orEmpty())
            put("source", if (NeteasePlayer.playingId.value != null) "netease" else if (MusicPlayer.nowPlaying.value != null) "local" else "none")
            put("message", message)
            if (!success) put("error", message)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun musicControlTool(context: Context): Tool = Tool(
    name = "music_control",
    description = """
        Control playback: "pause" | "resume" | "next" | "previous" | "stop".
        Requires request_id (8-80 chars) so the same request is never executed twice.
        The user must approve before it runs. Never deletes playlists or clears the queue.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("request_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Idempotency key, 8-80 chars (letters/digits/_ - : .). Reuse the same id when retrying")
                })
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("pause"))
                        add(kotlinx.serialization.json.JsonPrimitive("resume"))
                        add(kotlinx.serialization.json.JsonPrimitive("next"))
                        add(kotlinx.serialization.json.JsonPrimitive("previous"))
                        add(kotlinx.serialization.json.JsonPrimitive("stop"))
                    })
                })
            },
            required = listOf("request_id", "action"),
        )
    },
    needsApproval = { true },
    execute = {
        val args = it.jsonObject
        val requestId = ListenTogetherLimits.validRequestId(args["request_id"]?.jsonPrimitive?.contentOrNull)
            ?: return@Tool listOf(UIMessagePart.Text(
                buildJsonObject {
                    put("success", false)
                    put("error", "request_id 需要 8-80 个字符（字母、数字或 _ - : .），用来防止重复执行")
                }.toString()
            ))
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (action !in setOf("pause", "resume", "next", "previous", "stop")) {
            return@Tool listOf(UIMessagePart.Text(
                buildJsonObject {
                    put("success", false)
                    put("error", "只支持 pause / resume / next / previous / stop")
                }.toString()
            ))
        }
        val (success, message) = ListenTogetherStore.runOnce(context, requestId, "music_control") {
            val remote = NeteasePlayer.playingId.value != null
            when {
                remote && action == "stop" -> {
                    NeteasePlayer.stop()
                    true to "已停止网易云的试听"
                }
                remote -> {
                    false to "网易云正在试听，暂时只能停止；想换歌请用 music_play 点一首新的"
                }
                action == "pause" -> {
                    if (MusicPlayer.isPlaying.value) {
                        MusicPlayer.toggle(context)
                        true to "已暂停"
                    } else {
                        false to "现在没有在放的歌"
                    }
                }
                action == "resume" -> {
                    val current = MusicPlayer.nowPlaying.value
                    if (current != null && !MusicPlayer.isPlaying.value) {
                        MusicPlayer.toggle(context)
                        true to "继续播放：《${current.title}》"
                    } else {
                        false to "现在没有停在某首歌上"
                    }
                }
                action == "next" -> {
                    if (MusicPlayer.nowPlaying.value == null) {
                        false to "现在没有队列可以切"
                    } else {
                        MusicPlayer.next(context)
                        true to "切到下一首：《${MusicPlayer.nowPlaying.value?.title.orEmpty()}》"
                    }
                }
                action == "previous" -> {
                    if (MusicPlayer.nowPlaying.value == null) {
                        false to "现在没有队列可以切"
                    } else {
                        MusicPlayer.previous(context)
                        true to "切到上一首：《${MusicPlayer.nowPlaying.value?.title.orEmpty()}》"
                    }
                }
                action == "stop" -> {
                    MusicPlayer.stop()
                    true to "已停止播放"
                }
                else -> false to "不支持的操作：$action"
            }
        }
        val payload = buildJsonObject {
            put("success", success)
            put("request_id", requestId)
            put("action", action)
            put("playing", MusicPlayer.nowPlaying.value?.title ?: NeteasePlayer.currentSong.value?.name.orEmpty())
            put("is_playing", MusicPlayer.isPlaying.value || NeteasePlayer.playingId.value != null)
            put("message", message)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
