package me.rerere.rikkahub.data.localmemory

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import me.rerere.rikkahub.data.repository.CloudMemory
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 本机记忆为主、云端为备份副本的增量同步。
 *
 * - 每个助手对应一个云端 character；本机条目只与本助手 character 下的云记忆比较。
 * - 不删除任何一方的独有数据：首次对接时云端独有的条目导入本机，本机独有的条目上传云端；
 *   两边正文相同的条目直接建立映射，不重复创建。
 * - 本机更新会覆盖对应云端条目，本机删除会软删对应云端条目（本机优先）。
 * - 网络失败时整轮中止并保留旧映射，不改动任何本机记忆。
 */
object LocalMemorySync {
    private const val STATE_FILE = "local_memory_sync_state.json"
    private const val PREF = "local_memory_sync_prefs"
    private const val KEY_LAST_ATTEMPT = "last_attempt_at"
    private const val MIN_INTERVAL_MS = 15 * 60 * 1000L
    private const val PAGE_SIZE = 200

    private data class Link(val cloudId: Long, val hash: String)
    private data class State(
        val links: MutableMap<String, MutableMap<String, Link>> = mutableMapOf(),
    )

    data class Report(
        val uploaded: Int = 0,
        val updatedCloud: Int = 0,
        val deletedCloud: Int = 0,
        val imported: Int = 0,
        val linked: Int = 0,
        val errors: List<String> = emptyList(),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)
    private val mutex = Mutex()

    /** 聊天请求创建工具时顺手触发；15 分钟内最多一次，不阻塞生成。 */
    fun trigger(context: Context, assistants: List<Assistant>) {
        if (!MemoryCloudClient.isConfigured()) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_ATTEMPT, 0L) < MIN_INTERVAL_MS) return
        if (!busy.compareAndSet(false, true)) return
        prefs.edit().putLong(KEY_LAST_ATTEMPT, now).apply()
        scope.launch {
            try {
                syncAll(app, assistants)
            } catch (_: Throwable) {
                // 后台同步失败不影响聊天，也不清空任何一方数据
            } finally {
                busy.set(false)
            }
        }
    }

    /** 供显式“立即同步”调用；网络错误会作为 Report.errors 返回，不抛给调用方。 */
    suspend fun syncAll(context: Context, assistants: List<Assistant>): Report = mutex.withLock {
        val app = context.applicationContext
        val state = load(app)
        var report = Report()
        for (assistant in assistants) {
            val character = CloudMemoryIdentity.characterFor(assistant)
            val result = runCatching { syncOne(app, assistant, character, state) }
            report = result.fold(
                onSuccess = { r ->
                    Report(
                        uploaded = report.uploaded + r.uploaded,
                        updatedCloud = report.updatedCloud + r.updatedCloud,
                        deletedCloud = report.deletedCloud + r.deletedCloud,
                        imported = report.imported + r.imported,
                        linked = report.linked + r.linked,
                        errors = report.errors + r.errors,
                    )
                },
                onFailure = { e -> report.copy(errors = report.errors + "${assistant.name}: ${e.message ?: "同步失败"}") },
            )
            save(app, state)
        }
        report
    }

    private suspend fun syncOne(
        context: Context,
        assistant: Assistant,
        character: String,
        state: State,
    ): Report {
        val cloud = listCloudByCharacter(character)
        val assistantId = assistant.id.toString()
        val locals = LocalMemoryStore.list(context, assistantId, includeDeleted = true)
        val links = state.links.getOrPut(assistantId) { mutableMapOf() }
        val usedCloud = mutableSetOf<Long>()
        val localIds = locals.mapTo(mutableSetOf()) { it.id }
        var uploaded = 0
        var updatedCloud = 0
        var deletedCloud = 0
        var imported = 0
        var linked = 0
        val errors = mutableListOf<String>()

        for (entry in locals) {
            val hash = entryHash(entry)
            val link = links[entry.id]
            if (entry.status == LocalMemoryStatus.DELETED) {
                if (link != null) {
                    val cloudItem = cloud.firstOrNull { it.id.toLongOrNull() == link.cloudId }
                    if (cloudItem != null) {
                        // 即使本轮云端删除成功，快照里仍留着这条；标记已处理，避免下面把同一条又导入回本机。
                        usedCloud += link.cloudId
                        val ok = runCatching { MemoryCloudClient.delete(link.cloudId, "本机已删除", character = character) }.getOrDefault(false)
                        if (ok) {
                            deletedCloud++
                            links.remove(entry.id)
                        } else {
                            // 失败时保留映射，下次重试，不能让云端旧条目在后续导入阶段“复活”。
                            errors += "删除云端 #${link.cloudId} 失败"
                        }
                    } else {
                        links.remove(entry.id)
                    }
                }
                continue
            }
            val existing = link?.let { l -> cloud.firstOrNull { it.id.toLongOrNull() == l.cloudId } }
            if (existing != null) {
                val existingId = existing.id.toLongOrNull() ?: continue
                usedCloud += existingId
                if (link != null && link.hash == hash) continue
                val title = existing.title.ifBlank { entry.summary.take(18) }
                val ok = runCatching {
                    MemoryCloudClient.update(
                        id = existingId,
                        content = entry.content,
                        title = title,
                        tags = entry.tags,
                        importance = if (entry.important) 4 else 3,
                        pinned = entry.pinned,
                        reason = "本机记忆同步",
                        character = character,
                    )
                }.getOrDefault(false)
                if (ok) {
                    links[entry.id] = Link(existingId, hash)
                    updatedCloud++
                } else errors += "更新云端 #${existing.id} 失败"
                continue
            }
            // 首次对接或映射丢失：正文相同的云记忆直接认领，避免重复创建
            val match = cloud.firstOrNull {
                val cid = it.id.toLongOrNull()
                cid != null && cid !in usedCloud && normalize(it.content) == normalize(entry.content)
            }
            if (match != null) {
                val matchId = match.id.toLongOrNull() ?: continue
                usedCloud += matchId
                val ok = runCatching {
                    MemoryCloudClient.update(
                        id = matchId,
                        content = entry.content,
                        title = entry.summary.take(18),
                        tags = entry.tags,
                        importance = if (entry.important) 4 else 3,
                        pinned = entry.pinned,
                        reason = "本机记忆同步：建立映射",
                        character = character,
                    )
                }.getOrDefault(false)
                if (ok) {
                    links[entry.id] = Link(matchId, hash)
                    linked++
                } else errors += "认领云端 #${match.id} 失败"
                continue
            }
            val newId = runCatching {
                MemoryCloudClient.write(
                    content = entry.content,
                    layer = "experience",
                    title = entry.summary.take(18),
                    tags = entry.tags,
                    importance = if (entry.important) 4 else 3,
                    source = if (character == CloudMemoryIdentity.JIAREN) "jiaren" else "shen",
                    character = character,
                    pinned = entry.pinned,
                )
            }.getOrNull()
            if (newId != null) {
                links[entry.id] = Link(newId, hash)
                uploaded++
            } else errors += "上传本机记忆 ${entry.id.take(8)} 失败"
        }
        // 本机已不存在的条目（例如旧映射指向另一角色）：只解除映射，不动云端数据
        links.keys.removeAll { it !in localIds }

        for (item in cloud) {
            if (item.id.toLongOrNull() in usedCloud || item.content.isBlank()) continue
            val created = runCatching {
                LocalMemoryStore.create(
                    context = context,
                    assistantId = assistantId,
                    draft = LocalMemoryDraft(
                        content = item.content,
                        summary = item.title.takeIf { it.isNotBlank() },
                        tags = item.tags,
                        pinned = item.pinned,
                        important = (item.importance ?: 0) >= 4,
                    ),
                    source = LocalMemoryPolicy.SOURCE_MODEL,
                    actor = LocalMemoryPolicy.ACTOR_MODEL,
                )
            }.getOrNull()
            if (created != null) {
                val cloudId = item.id.toLongOrNull() ?: continue
                links[created.id] = Link(cloudId, entryHash(created))
                imported++
            } else errors += "导入云端 #${item.id} 失败"
        }
        return Report(uploaded, updatedCloud, deletedCloud, imported, linked, errors)
    }

    private suspend fun listCloudByCharacter(character: String): List<CloudMemory> {
        val out = ArrayList<CloudMemory>()
        var offset = 0
        var guard = 0
        while (guard++ < 100) {
            val page = MemoryCloudClient.searchPage(q = "", k = PAGE_SIZE, offset = offset, character = character)
            if (page.items.isEmpty()) break
            out += page.items.filter { it.character == character }
            offset += page.items.size
            if (offset >= page.total) break
        }
        return out
    }

    private fun normalize(text: String): String = text.trim().replace(Regex("\\s+"), " ")

    private fun entryHash(entry: LocalMemoryEntry): String {
        val raw = listOf(
            entry.content,
            entry.summary,
            entry.tags.joinToString("\u0001"),
            entry.pinned.toString(),
            entry.important.toString(),
        ).joinToString("\u0000")
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun load(context: Context): State {
        val file = File(context.filesDir, STATE_FILE)
        if (!file.isFile) return State()
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val state = State()
            val assistants = root.optJSONObject("assistants") ?: JSONObject()
            for (assistantId in assistants.keys()) {
                val obj = assistants.optJSONObject(assistantId) ?: continue
                val map = mutableMapOf<String, Link>()
                for (localId in obj.keys()) {
                    val link = obj.optJSONObject(localId) ?: continue
                    map[localId] = Link(link.optLong("cloudId"), link.optString("hash"))
                }
                state.links[assistantId] = map
            }
            state
        }.getOrDefault(State())
    }

    private fun save(context: Context, state: State) {
        val assistants = JSONObject()
        state.links.forEach { (assistantId, links) ->
            val obj = JSONObject()
            links.forEach { (localId, link) ->
                obj.put(localId, JSONObject().put("cloudId", link.cloudId).put("hash", link.hash))
            }
            assistants.put(assistantId, obj)
        }
        val root = JSONObject().put("assistants", assistants)
        val target = File(context.filesDir, STATE_FILE)
        val temp = File(context.filesDir, "$STATE_FILE.tmp")
        runCatching {
            temp.writeText(root.toString(), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.writeText(root.toString(), Charsets.UTF_8)
                temp.delete()
            }
        }
    }
}
