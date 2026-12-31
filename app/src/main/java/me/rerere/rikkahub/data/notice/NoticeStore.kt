package me.rerere.rikkahub.data.notice

import android.content.Context
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 通知记录：小机监听别的应用弹了什么，存最近这些条。
 *
 * 保留现有本地展示与清空能力，并在其上增强（全部纯逻辑在 [NoticePolicy] / [NoticeMerger]）：
 * - 默认关闭：`NoticePrefs.collectionEnabled=false` 时 [record] 直接丢弃，不写盘（监听器也提前 return）；
 * - 采集前检查总开关、暂停状态与按包名屏蔽；保留时长（默认 24h，可配 1h–7d，最多 200 条）在每次读写时清理；
 * - 同一通知（包名 + id + tag）更新/重复回调合并为一条；60 秒内同内容重复通知也合并；
 * - [clear] 同时删除缓存文件、记录 `cleared_at`、撤销全部会话免问授权；之后查询返回空并带 cleared 标记；
 * - 旧版 `notice/recent.json` 记录可直接解码（新字段有默认值，旧 key 用 `包名|id|` 兜底合并）。
 */
object NoticeStore {
    private const val FILE = "notice/recent.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    @Volatile
    private var cache: List<NoticedPost> = emptyList()

    @Volatile
    private var loaded = false

    /** 内存中的当前记录（最新在前）；只读快照。 */
    fun snapshot(): List<NoticedPost> = cache

    /**
     * 从磁盘载入并立即按当前策略（保留时长 / 屏蔽 / 清空时间不参与清理但查询会看）清理；
     * 旧记录若被清理会同步写回（空了就删文件）。
     */
    fun load(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            val file = fileOf(ctx)
            val raw = runCatching {
                if (file.exists()) json.decodeFromString<List<NoticedPost>>(file.readText()) else emptyList()
            }.getOrDefault(emptyList())
            val pruned = NoticePolicy.prune(
                posts = raw,
                now = System.currentTimeMillis(),
                retentionHours = NoticePrefs.retentionHours(ctx),
                blockedPackages = NoticePrefs.blockedPackages(ctx),
            )
            cache = pruned
            loaded = true
            if (pruned != raw) persist(ctx, pruned)
        }
    }

    /**
     * 记录一条已清洗的通知。
     *
     * @return true 表示该通知仍在保留列表里；false 表示被总开关/暂停/屏蔽拒绝，或已过期未保留。
     * 注意：调用方（监听器）负责在入库前用 [NoticePostFactory] 清洗/隐藏验证码；这里再跑一遍策略与合并。
     */
    fun record(context: Context, post: NoticedPost): Boolean {
        val ctx = context.applicationContext
        synchronized(lock) {
            ensureLoaded(ctx)
            if (!NoticePrefs.isCollecting(ctx)) return false
            val blocked = NoticePrefs.blockedPackages(ctx)
            if (NoticePolicy.isBlocked(post.packageName, blocked)) return false

            val merged = NoticeMerger.merge(cache, post)
            val pruned = NoticePolicy.prune(
                posts = merged,
                now = System.currentTimeMillis(),
                retentionHours = NoticePrefs.retentionHours(ctx),
                blockedPackages = blocked,
            )
            cache = pruned
            persist(ctx, pruned)
            return pruned.any { NoticeMerger.effectiveKey(it) == NoticeMerger.effectiveKey(post) }
        }
    }

    /**
     * 按当前保留时长 / 屏蔽列表重新清理内存和磁盘（设置页改保留时长、加/取消屏蔽后调用）。
     * 取消屏蔽不会找回已清掉的旧记录，只影响之后收到的通知。
     */
    fun applyPolicy(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            ensureLoaded(ctx)
            val pruned = NoticePolicy.prune(
                posts = cache,
                now = System.currentTimeMillis(),
                retentionHours = NoticePrefs.retentionHours(ctx),
                blockedPackages = NoticePrefs.blockedPackages(ctx),
            )
            if (pruned != cache) {
                cache = pruned
                persist(ctx, pruned)
            }
        }
    }

    /**
     * 全部清掉并让之后的查询返回空：删除磁盘缓存、记录 cleared_at 并撤销全部会话免问授权。
     * 不直接改暂停开关（页面入口「全部清掉并暂停监听」会同时调用 [NoticePrefs.setPaused]）。
     */
    fun clear(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            cache = emptyList()
            loaded = true
            runCatching { fileOf(ctx).delete() }
            NoticePrefs.markCleared(ctx, System.currentTimeMillis())
            NoticePrefs.revokeAllSessionGrants(ctx)
        }
    }

    /** 最近这些天里，某个应用弹了几次。（保留旧接口；本地展示计数用） */
    fun countByApp(since: Long): Map<String, Int> =
        cache.filter { it.at >= since }
            .groupBy { it.appLabel.ifBlank { it.packageName } }
            .mapValues { it.value.size }

    private fun ensureLoaded(context: Context) {
        if (!loaded) load(context)
    }

    private fun fileOf(context: Context): File = File(context.applicationContext.filesDir, FILE)

    private fun persist(context: Context, posts: List<NoticedPost>) {
        runCatching {
            val file = fileOf(context)
            if (posts.isEmpty()) {
                if (file.exists()) file.delete()
                return@runCatching
            }
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(posts))
        }
    }
}
