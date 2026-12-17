package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.music.CredentialRedactor
import me.rerere.rikkahub.data.music.ListenTogetherInvite
import me.rerere.rikkahub.data.music.ListenTogetherLimits
import me.rerere.rikkahub.data.music.ListenTogetherSession
import me.rerere.rikkahub.data.music.ListenTogetherStore
import me.rerere.rikkahub.data.music.MusicPlayer
import me.rerere.rikkahub.data.music.MusicRecommendations
import me.rerere.rikkahub.data.music.MusicStore
import me.rerere.rikkahub.data.music.NeteaseAccountStore
import me.rerere.rikkahub.data.music.NeteaseApiException
import me.rerere.rikkahub.data.music.NeteaseClient
import me.rerere.rikkahub.data.music.NeteaseComment
import me.rerere.rikkahub.data.music.Track
import me.rerere.rikkahub.data.music.neteaseLyrics
import me.rerere.rikkahub.data.music.neteasePlaylists
import me.rerere.rikkahub.data.music.neteaseSearch
import me.rerere.rikkahub.data.netease.NeteasePlayer
import me.rerere.rikkahub.data.netease.NeteaseSong

/**
 * 一起听歌附带的只读音乐工具：此刻在听、搜歌、歌单、歌词、口味画像、每日歌单。
 *
 * 点歌/切歌这类写操作仍走 music_play / music_control（需要用户确认、request_id 幂等）。
 * 网易云没网/没登录时返回中文提示和空结果，不抛异常、不打印凭据或异常内容。
 */
internal fun buildMusicTogetherTools(context: Context): List<Tool> = listOf(
    nowPlayingTool(context),
    searchTool(context),
    playlistsTool(context),
    lyricsTool(context),
    commentsTool(context),
    privateMessagesTool(context),
    listenTogetherTool(context),
    editTool(context),
    tasteTool(context),
    dailyTool(context),
)

private fun reply(payload: JsonObject): List<UIMessagePart> =
    listOf(UIMessagePart.Text(payload.toString()))

private fun trackJson(track: Track): JsonObject = buildJsonObject {
    put("id", track.id)
    put("title", track.title)
    put("artist", track.artist)
    put("duration_ms", track.durationMs)
}

private fun songJson(song: NeteaseSong): JsonObject = buildJsonObject {
    put("song_id", song.id)
    put("title", song.name)
    put("artist", song.artists)
    put("album", song.album)
    put("duration_ms", song.durationMs)
}

private fun nowPlayingTool(context: Context): Tool = Tool(
    name = "music_now_playing",
    description = """
        Read what is playing right now (local library player or Netease preview) with position and duration.
        Read-only. Use it before talking about the current song.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val local = MusicPlayer.nowPlaying.value
        val localPlaying = MusicPlayer.isPlaying.value
        val remote = NeteasePlayer.currentSong.value
        val remotePlaying = NeteasePlayer.playingId.value != null
        val promptEnabled = ListenTogetherStore.currentConfig(context).enabled
        reply(buildJsonObject {
            put("success", true)
            put("prompt_enabled", promptEnabled)
            when {
                local != null && localPlaying -> {
                    put("source", "local")
                    put("title", local.title)
                    put("artist", local.artist)
                    put("position_ms", MusicPlayer.currentPositionMs())
                    put("duration_ms", local.durationMs)
                    put("is_playing", true)
                }
                remote != null && remotePlaying -> {
                    put("source", "netease")
                    put("title", remote.name)
                    put("artist", remote.artists)
                    put("position_ms", NeteasePlayer.currentPositionMs())
                    put("duration_ms", remote.durationMs)
                    put("is_playing", true)
                }
                local != null -> {
                    put("source", "local")
                    put("title", local.title)
                    put("artist", local.artist)
                    put("position_ms", MusicPlayer.currentPositionMs())
                    put("duration_ms", local.durationMs)
                    put("is_playing", false)
                }
                else -> {
                    put("source", "none")
                    put("is_playing", false)
                    put("message", "现在没有在放歌")
                }
            }
        })
    },
)

private fun searchTool(context: Context): Tool = Tool(
    name = "music_search",
    description = """
        Search music by title or artist. Searches her local library and (when available) Netease Cloud Music.
        Returns a friendly empty result when offline or not logged in. Read-only.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "Song title, artist or keyword")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "Max results per source, 1-20 (default 5)")
                })
                put("remote", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Also search Netease Cloud Music (default true)")
                })
            },
            required = listOf("query"),
        )
    },
    execute = {
        val args = it.jsonObject
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) {
            return@Tool reply(buildJsonObject {
                put("success", false)
                put("message", "要搜什么？给个歌名或歌手就行")
                put("local", buildJsonArray {})
                put("netease", buildJsonArray {})
            })
        }
        val limit = (args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 5).coerceIn(1, 20)
        val config = ListenTogetherStore.currentConfig(context)
        val wantRemote = (args["remote"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true) &&
            config.remoteEnabled
        val state = MusicStore.load(context)
        val local = state.tracks.filter { track ->
            track.title.contains(query, ignoreCase = true) ||
                track.artist.contains(query, ignoreCase = true) ||
                track.id == query
        }.take(limit)
        var note = ""
        val remoteSongs = if (wantRemote) {
            val result = neteaseSearch(context, query, limit)
            if (result.isFailure) {
                note = "网易云那边暂时连不上（可能没网、没登录或服务不可用），下面只有本地结果"
                emptyList()
            } else {
                result.getOrNull().orEmpty()
            }
        } else {
            if (!config.remoteEnabled) note = "网易云搜索已经关了，只搜了本地曲库"
            emptyList()
        }
        if (remoteSongs.isEmpty() && local.isEmpty() && note.isEmpty()) {
            note = "本地和网易云都没找到「$query」，换个关键词试试吧"
        }
        reply(buildJsonObject {
            put("success", true)
            put("query", query)
            put("local", buildJsonArray { local.forEach { add(trackJson(it)) } })
            put("netease", buildJsonArray { remoteSongs.forEach { add(songJson(it)) } })
            if (note.isNotBlank()) put("message", note)
        })
    },
)

private fun playlistsTool(context: Context): Tool = Tool(
    name = "music_playlists",
    description = """
        List her local music playlists with their tracks (favorites are the tracks collected in playlists)
        and, when available, Netease Cloud playlists. Read-only.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("remote", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Also list Netease Cloud playlists (default true)")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val args = it.jsonObject
        val config = ListenTogetherStore.currentConfig(context)
        val wantRemote = (args["remote"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true) &&
            config.remoteEnabled
        val state = MusicStore.load(context)
        val favoriteIds = state.playlists.values.flatten().toSet()
        var note = ""
        val remotePlaylists = if (wantRemote) {
            val result = neteasePlaylists(context)
            if (result.isFailure) {
                note = "网易云歌单暂时拿不到（可能没网、没登录或服务不可用），下面是本地歌单"
                emptyList()
            } else {
                result.getOrNull().orEmpty()
            }
        } else {
            if (!config.remoteEnabled) note = "网易云功能已关闭，只显示本地歌单"
            emptyList()
        }
        reply(buildJsonObject {
            put("success", true)
            put("favorites_count", state.tracks.count { it.id in favoriteIds })
            put("playlists", buildJsonArray {
                state.playlists.forEach { (name, ids) ->
                    add(buildJsonObject {
                        put("name", name)
                        put("count", ids.size)
                        put("tracks", buildJsonArray {
                            ids.forEach { id ->
                                state.tracks.firstOrNull { it.id == id }?.let { add(trackJson(it)) }
                            }
                        })
                    })
                }
            })
            put("netease_playlists", buildJsonArray {
                remotePlaylists.forEach { playlist ->
                    add(buildJsonObject {
                        put("playlist_id", playlist.id)
                        put("name", playlist.name)
                        put("track_count", playlist.trackCount)
                    })
                }
            })
            if (note.isNotBlank()) put("message", note)
        })
    },
)

private fun lyricsTool(context: Context): Tool = Tool(
    name = "music_lyrics",
    description = """
        Read the lyrics of a Netease Cloud song by song_id (get song_id via music_search). Read-only.
        Returns a friendly message when offline, not logged in or the song has no lyrics.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("song_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Netease song id from music_search")
                })
            },
            required = listOf("song_id"),
        )
    },
    execute = {
        val songId = it.jsonObject["song_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (songId.isEmpty()) {
            return@Tool reply(buildJsonObject {
                put("success", false)
                put("lyrics", "")
                put("message", "需要网易云的 song_id，先用 music_search 搜一下这首歌吧")
            })
        }
        val result = neteaseLyrics(context, songId)
        val lyrics = result.getOrNull()?.trim().orEmpty()
        if (result.isFailure || lyrics.isEmpty()) {
            reply(buildJsonObject {
                put("success", false)
                put("song_id", songId)
                put("lyrics", "")
                put("message", "没拿到歌词：可能没网、没登录，或者这首歌暂时没有歌词")
            })
        } else {
            reply(buildJsonObject {
                put("success", true)
                put("song_id", songId)
                put("lyrics", lyrics)
            })
        }
    },
)

private fun tasteTool(context: Context): Tool = Tool(
    name = "music_taste",
    description = """
        Summarize her music taste from the local library, playlists/favorites and listening history. Read-only.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        reply(buildJsonObject {
            put("success", true)
            put("profile", MusicRecommendations.tasteProfile(context))
        })
    },
)

private fun dailyTool(context: Context): Tool = Tool(
    name = "music_daily",
    description = """
        Get today's 5-10 song daily playlist picked from local favorites (fallback: whole library),
        preferring songs not played in the last 7 days and matching the current time period.
        Read-only and deterministic for the day.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val playlist = MusicRecommendations.dailyPlaylist(context)
        reply(buildJsonObject {
            put("success", true)
            put("date", playlist.date)
            put("period", playlist.period)
            put("count", playlist.tracks.size)
            put("tracks", buildJsonArray { playlist.tracks.forEach { add(trackJson(it)) } })
            if (playlist.note.isNotBlank()) put("note", playlist.note)
            if (playlist.tracks.isEmpty()) put("message", playlist.note)
        })
    },
)

private fun commentJson(comment: NeteaseComment): JsonObject = buildJsonObject {
    put("id", comment.id)
    put("user", comment.user)
    put("content", comment.content)
    put("liked_count", comment.likedCount)
    put("time_ms", comment.timeMs)
}

private fun remoteFailure(prefix: String, error: Throwable): String {
    val detail = (error as? NeteaseApiException)?.message
        ?.let { CredentialRedactor.redact(it) }
        .orEmpty()
    return if (detail.isNotBlank()) "$prefix：$detail" else "$prefix：可能没网、没登录或服务不可用"
}

private fun commentsTool(context: Context): Tool = Tool(
    name = "music_comments",
    description = """
        Read comments for a Netease Cloud song by song_id (get song_id via music_search).
        Read-only. Returns hot and latest comments with a friendly message when offline or not logged in.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("song_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Netease song id from music_search")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "Max latest comments, 1-20 (default 10)")
                })
            },
            required = listOf("song_id"),
        )
    },
    execute = {
        val args = it.jsonObject
        val songId = args["song_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (songId.isEmpty()) {
            return@Tool reply(buildJsonObject {
                put("success", false)
                put("message", "需要网易云的 song_id，先用 music_search 搜一下这首歌吧")
            })
        }
        val config = ListenTogetherStore.currentConfig(context)
        if (!config.remoteEnabled) {
            return@Tool reply(buildJsonObject {
                put("success", false)
                put("song_id", songId)
                put("message", "网易云功能已经关了，先在音乐页打开「允许访问网易云」")
            })
        }
        val limit = (args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 10).coerceIn(1, 20)
        val result = NeteaseClient.comments(context, songId, limit)
        val page = result.getOrNull()
        if (page == null) {
            val error = result.exceptionOrNull()
            reply(buildJsonObject {
                put("success", false)
                put("song_id", songId)
                put("message", remoteFailure("没拿到评论", error ?: IllegalStateException()))
            })
        } else {
            reply(buildJsonObject {
                put("success", true)
                put("song_id", songId)
                put("hot", buildJsonArray { page.hot.forEach { add(commentJson(it)) } })
                put("latest", buildJsonArray { page.latest.forEach { add(commentJson(it)) } })
            })
        }
    },
)

private fun privateMessagesTool(context: Context): Tool = Tool(
    name = "music_private_messages",
    description = """
        Read recent Netease private messages from a partner UID (default: the partner UID in Music settings)
        and flag listen-together invitations. Read-only: never sends messages or accepts invitations.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("uid", buildJsonObject {
                    put("type", "string")
                    put("description", "Partner UID; defaults to the partner UID in Music settings")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "Max messages, 1-20 (default 8)")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val args = it.jsonObject
        val account = NeteaseAccountStore.current(context)
        val uid = args["uid"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { account.partnerUid }
        if (uid.isEmpty()) {
            return@Tool reply(buildJsonObject {
                put("success", false)
                put("read_only", true)
                put("message", "先在音乐页「一起听歌」里填伙伴 UID，或者直接传 uid")
            })
        }
        val config = ListenTogetherStore.currentConfig(context)
        if (!config.remoteEnabled) {
            return@Tool reply(buildJsonObject {
                put("success", false)
                put("read_only", true)
                put("message", "网易云功能已经关了，先在音乐页打开「允许访问网易云」")
            })
        }
        val limit = (args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 8).coerceIn(1, 20)
        val result = NeteaseClient.privateMessages(context, uid, limit)
        result.fold(
            onSuccess = { messages ->
                reply(buildJsonObject {
                    put("success", true)
                    put("uid", uid)
                    put("read_only", true)
                    put("invites", buildJsonArray {
                        messages.forEach { message ->
                            val invite = message.invite ?: return@forEach
                            add(buildJsonObject {
                                put("message_id", message.id)
                                put("room_id", invite.roomId)
                                put("inviter_id", invite.inviterId)
                                put("time_ms", message.timeMs)
                            })
                        }
                    })
                    put("messages", buildJsonArray {
                        messages.forEach { message ->
                            add(buildJsonObject {
                                put("id", message.id)
                                put("from_uid", message.fromUid)
                                put("time_ms", message.timeMs)
                                put("type", message.type)
                                put("text", message.content)
                                put("is_invite", message.invite != null)
                            })
                        }
                    })
                })
            },
            onFailure = { error ->
                reply(buildJsonObject {
                    put("success", false)
                    put("read_only", true)
                    put("message", remoteFailure("私信没拿到", error))
                })
            },
        )
    },
)

private fun listenTogetherTool(context: Context): Tool = Tool(
    name = "music_listen_together",
    description = """
        Listen-together control. Actions: status and invitations are read-only; accept and leave are writes
        that require user approval, confirm=true and a fresh request_id. accept needs room_id and inviter_id
        (get them from action=invitations); only the configured partner UID is accepted.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("status"))
                        add(JsonPrimitive("invitations"))
                        add(JsonPrimitive("accept"))
                        add(JsonPrimitive("leave"))
                    })
                })
                put("room_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Listen-together room id from an invitation")
                })
                put("inviter_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Inviter UID (must equal the configured partner UID)")
                })
                put("request_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Idempotency key, 8-80 chars; required for accept and leave")
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Must be true for accept and leave; set it only after the user approved")
                })
            },
            required = listOf("action"),
        )
    },
    needsApproval = { args ->
        val action = (args as? JsonObject)?.get("action")
            ?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        action == "accept" || action == "leave"
    },
    execute = {
        val args = it.jsonObject
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        when (action) {
            "status" -> {
                val snapshot = ListenTogetherSession.snapshot(context)
                val cfg = ListenTogetherStore.currentConfig(context)
                reply(buildJsonObject {
                    put("success", true)
                    put("in_room", snapshot.inRoom)
                    put("room_id", snapshot.roomId)
                    put("inviter_id", snapshot.inviterId)
                    put("last_heartbeat_ms", snapshot.lastHeartbeatAtMs)
                    put("heartbeat_interval_ms", cfg.heartbeatIntervalMs.coerceIn(10_000L, 60_000L))
                    put("song_change_min_interval_ms", cfg.songChangeMinIntervalMs.coerceAtLeast(30_000L))
                    put("watch_invites", cfg.watchInvites)
                    put("auto_accept_invites", cfg.autoAcceptInvites)
                    if (snapshot.message.isNotBlank()) put("message", snapshot.message)
                })
            }
            "invitations" -> {
                val account = NeteaseAccountStore.current(context)
                if (account.partnerUid.isBlank() || account.cookie.isBlank()) {
                    return@Tool reply(buildJsonObject {
                        put("success", false)
                        put("message", "先在音乐页「一起听歌」里填好伙伴 UID 和 Cookie")
                    })
                }
                val result = NeteaseClient.privateMessages(context, account.partnerUid, 8)
                result.fold(
                    onSuccess = { messages ->
                        reply(buildJsonObject {
                            put("success", true)
                            put("invitations", buildJsonArray {
                                messages.forEach { message ->
                                    val invite = message.invite ?: return@forEach
                                    add(buildJsonObject {
                                        put("message_id", message.id)
                                        put("room_id", invite.roomId)
                                        put("inviter_id", invite.inviterId)
                                        put("time_ms", message.timeMs)
                                    })
                                }
                            })
                        })
                    },
                    onFailure = { error ->
                        reply(buildJsonObject {
                            put("success", false)
                            put("message", remoteFailure("邀请没拿到", error))
                        })
                    },
                )
            }
            "accept", "leave" -> {
                val confirm = args["confirm"]?.jsonPrimitive?.contentOrNull
                    ?.toBooleanStrictOrNull() == true
                if (!confirm) {
                    return@Tool reply(buildJsonObject {
                        put("success", false)
                        put("action", action)
                        put("message", "这是写操作，需要先请用户确认，再带 confirm=true 执行")
                    })
                }
                val requestId = ListenTogetherLimits.validRequestId(
                    args["request_id"]?.jsonPrimitive?.contentOrNull,
                )
                if (requestId == null) {
                    return@Tool reply(buildJsonObject {
                        put("success", false)
                        put("action", action)
                        put("message", "需要 request_id（8-80 个字符，同一件事重复调用只执行一次）")
                    })
                }
                if (action == "accept") {
                    val roomId = args["room_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val inviterId = args["inviter_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (roomId.isEmpty() || inviterId.isEmpty()) {
                        return@Tool reply(buildJsonObject {
                            put("success", false)
                            put("action", action)
                            put("message", "接受邀请需要 room_id 和 inviter_id；可以先调 action=invitations 看最近收到的邀请")
                        })
                    }
                    val invite = ListenTogetherInvite(roomId = roomId, inviterId = inviterId)
                    val (success, message) = ListenTogetherStore.runOnce(
                        context,
                        requestId,
                        "music_together_accept",
                    ) {
                        val result = ListenTogetherSession.accept(context, invite)
                        if (result.isSuccess) {
                            true to "已进入一起听房间 ${invite.roomId}"
                        } else {
                            false to (result.exceptionOrNull()?.message
                                ?.takeIf { it.isNotBlank() }
                                ?: "没能进入一起听房间")
                        }
                    }
                    reply(buildJsonObject {
                        put("success", success)
                        put("request_id", requestId)
                        put("action", action)
                        put("message", message)
                        if (!success) put("error", message)
                    })
                } else {
                    val (success, message) = ListenTogetherStore.runOnce(
                        context,
                        requestId,
                        "music_together_leave",
                    ) {
                        ListenTogetherSession.leave(context)
                        true to "已退出一起听，心跳停了"
                    }
                    reply(buildJsonObject {
                        put("success", success)
                        put("request_id", requestId)
                        put("action", action)
                        put("message", message)
                        if (!success) put("error", message)
                    })
                }
            }
            else -> reply(buildJsonObject {
                put("success", false)
                put("message", "只支持 status / invitations / accept / leave")
            })
        }
    },
)

private fun editTool(context: Context): Tool = Tool(
    name = "music_edit",
    description = """
        Edit her Netease Cloud Music (write). Actions: create_playlist (name), add_to_playlist and
        remove_from_playlist (playlist_id + song_ids), post_comment (song_id + content, max 140 chars).
        Requires user approval, confirm=true and a fresh request_id. Disabled unless the user turns on
        "允许 AI 修改网易云" in Music settings; check music_playlists for playlist ids and music_search for song ids.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("request_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Idempotency key, 8-80 chars; one id per edit")
                })
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("create_playlist"))
                        add(JsonPrimitive("add_to_playlist"))
                        add(JsonPrimitive("remove_from_playlist"))
                        add(JsonPrimitive("post_comment"))
                    })
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Must be true; set it only after the user approved")
                })
                put("name", buildJsonObject {
                    put("type", "string")
                    put("description", "New playlist name, 1-60 chars (create_playlist)")
                })
                put("playlist_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Target playlist id from music_playlists")
                })
                put("song_ids", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject { put("type", "string") })
                    put("description", "Netease song ids, 1-100 per call")
                })
                put("song_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Netease song id for post_comment")
                })
                put("content", buildJsonObject {
                    put("type", "string")
                    put("description", "Comment text, 1-140 chars")
                })
            },
            required = listOf("request_id", "action"),
        )
    },
    needsApproval = { true },
    execute = {
        val args = it.jsonObject
        val requestId = ListenTogetherLimits.validRequestId(
            args["request_id"]?.jsonPrimitive?.contentOrNull,
        )
            ?: return@Tool reply(buildJsonObject {
                put("success", false)
                put("message", "需要 request_id（8-80 个字符，同一件事重复调用只执行一次）")
            })
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val confirm = args["confirm"]?.jsonPrimitive?.contentOrNull
            ?.toBooleanStrictOrNull() == true
        if (!confirm) {
            return@Tool reply(buildJsonObject {
                put("success", false)
                put("action", action)
                put("message", "这是写操作，需要先请用户确认，再带 confirm=true 执行")
            })
        }
        val config = ListenTogetherStore.currentConfig(context)
        if (!config.remoteEnabled) {
            return@Tool reply(buildJsonObject {
                put("success", false)
                put("action", action)
                put("message", "网易云功能已经关了，先在音乐页打开「允许访问网易云」")
            })
        }
        if (!config.allowRemoteWrites) {
            return@Tool reply(buildJsonObject {
                put("success", false)
                put("action", action)
                put("message", "改歌单/发评论默认关闭，请先去音乐页打开「允许 AI 修改网易云」")
            })
        }
        val (success, message) = ListenTogetherStore.runOnce(
            context,
            requestId,
            "music_edit:$action",
        ) {
            when (action) {
                "create_playlist" -> {
                    val name = args["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val result = NeteaseClient.createPlaylist(context, name)
                    result.fold(
                        onSuccess = { id ->
                            true to if (id.isNotBlank()) "已创建歌单（id $id）" else "已创建歌单"
                        },
                        onFailure = { error ->
                            false to remoteFailure("创建歌单没成功", error)
                        },
                    )
                }
                "add_to_playlist", "remove_from_playlist" -> {
                    val playlistId = args["playlist_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val songIds = (args["song_ids"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { id -> id.isNotEmpty() } }
                        .orEmpty()
                    if (playlistId.isEmpty() || songIds.isEmpty()) {
                        false to "需要 playlist_id 和至少一个 song_ids"
                    } else {
                        val result = if (action == "add_to_playlist") {
                            NeteaseClient.addPlaylistTracks(context, playlistId, songIds)
                        } else {
                            NeteaseClient.removePlaylistTracks(context, playlistId, songIds)
                        }
                        result.fold(
                            onSuccess = {
                                true to if (action == "add_to_playlist") {
                                    "已把 ${songIds.size} 首歌加入歌单"
                                } else {
                                    "已从歌单移出 ${songIds.size} 首歌"
                                }
                            },
                            onFailure = { error ->
                                false to remoteFailure("改歌单没成功", error)
                            },
                        )
                    }
                }
                "post_comment" -> {
                    val songId = args["song_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val content = args["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val result = NeteaseClient.postComment(context, songId, content)
                    result.fold(
                        onSuccess = { true to "评论已经发出" },
                        onFailure = { error -> false to remoteFailure("评论没发出去", error) },
                    )
                }
                else -> false to "只支持 create_playlist / add_to_playlist / remove_from_playlist / post_comment"
            }
        }
        reply(buildJsonObject {
            put("success", success)
            put("request_id", requestId)
            put("action", action)
            put("message", message)
            if (!success) put("error", message)
        })
    },
)
