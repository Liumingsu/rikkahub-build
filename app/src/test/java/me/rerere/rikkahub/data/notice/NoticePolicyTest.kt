package me.rerere.rikkahub.data.notice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知合并 / 清理 / 屏蔽 / 入库工厂 / 审批策略的纯逻辑单测（P0 #190）。
 *
 * 全部是内存函数，不读写 SharedPreferences / 文件 / 系统通知。
 * 注意：源码未编译（本环境无 Android SDK），未运行；仅作静态核对。
 */
class NoticePolicyTest {

    private fun post(
        pkg: String = "com.tencent.mm",
        app: String = "微信",
        title: String = "张三",
        text: String = "今晚吃饭吗",
        at: Long = 10_000L,
        id: Int = 1,
        key: String = "",
        updatedAt: Long = at,
    ) = NoticedPost(
        packageName = pkg,
        appLabel = app,
        title = title,
        text = text,
        at = at,
        id = id,
        key = key,
        updatedAt = updatedAt,
    )

    // ---------- NoticeMerger ----------

    @Test
    fun `same notification key updates in place without duplicating`() {
        val old = post(at = 10_000L, id = 7, text = "旧内容", updatedAt = 10_000L)
        val incoming = post(at = 20_000L, id = 7, text = "新内容", updatedAt = 25_000L)

        val merged = NoticeMerger.merge(listOf(old), incoming)

        assertEquals(1, merged.size)
        assertEquals("新内容", merged[0].text)
        assertEquals(20_000L, merged[0].at)
        assertEquals(25_000L, merged[0].updatedAt)
        assertEquals("com.tencent.mm|7|", merged[0].key)
    }

    @Test
    fun `same key keeps the newer post time when an older duplicate arrives late`() {
        val existing = post(at = 20_000L, id = 7, updatedAt = 30_000L)
        val stale = post(at = 15_000L, id = 7, updatedAt = 16_000L)

        val merged = NoticeMerger.merge(listOf(existing), stale)

        assertEquals(1, merged.size)
        assertEquals(20_000L, merged[0].at)
        assertEquals(30_000L, merged[0].updatedAt)
    }

    @Test
    fun `same key update moves the notification to the front`() {
        val other = post(id = 2, title = "李四", at = 50_000L, updatedAt = 50_000L)
        val target = post(id = 1, title = "张三", at = 10_000L)
        val updated = post(id = 1, title = "张三", at = 60_000L, text = "改期了")

        val merged = NoticeMerger.merge(listOf(other, target), updated)

        assertEquals(2, merged.size)
        assertEquals("改期了", merged[0].text)
        assertEquals("李四", merged[1].title)
    }

    @Test
    fun `same content with different ids within 60s is merged into one`() {
        val first = post(at = 10_000L, id = 1)
        val second = post(at = 50_000L, id = 2, updatedAt = 50_000L)

        val merged = NoticeMerger.merge(listOf(first), second)

        assertEquals(1, merged.size)
        assertEquals(50_000L, merged[0].at)
        assertEquals("com.tencent.mm|2|", merged[0].key)
    }

    @Test
    fun `same content outside 60s stays as two notifications`() {
        val first = post(at = 10_000L, id = 1)
        val second = post(at = 80_000L, id = 2, updatedAt = 80_000L)

        val merged = NoticeMerger.merge(listOf(first), second)

        assertEquals(2, merged.size)
    }

    @Test
    fun `different content with different ids stays separate even within 60s`() {
        val first = post(at = 10_000L, id = 1, text = "第一条")
        val second = post(at = 20_000L, id = 2, text = "第二条")

        val merged = NoticeMerger.merge(listOf(first), second)

        assertEquals(2, merged.size)
        assertEquals("第二条", merged[0].text)
    }

    @Test
    fun `different packages with same content are not merged`() {
        val first = post(pkg = "com.a", app = "A", at = 10_000L, id = 1)
        val second = post(pkg = "com.b", app = "B", at = 20_000L, id = 2)

        val merged = NoticeMerger.merge(listOf(first), second)

        assertEquals(2, merged.size)
    }

    @Test
    fun `merge caps stored notifications at MAX_STORED and keeps newest first`() {
        val existing = (1..NoticeLimits.MAX_STORED).map { index ->
            post(at = index.toLong(), id = 100 + index, title = "旧 $index", text = "正文 $index")
        }
        val incoming = post(at = 1_000_000L, id = 999, title = "最新", text = "最新正文")

        val merged = NoticeMerger.merge(existing, incoming)

        assertEquals(NoticeLimits.MAX_STORED, merged.size)
        assertEquals("最新", merged.first().title)
        assertFalse(merged.any { it.title == "旧 1" })
    }

    @Test
    fun `old record without key falls back to package id and empty tag`() {
        val legacy = post(pkg = "Com.Tencent.MM", at = 10_000L, id = 7, key = "")
        val incoming = post(pkg = "com.tencent.mm", at = 20_000L, id = 7, key = "com.tencent.mm|7|", text = "更新")

        assertEquals("com.tencent.mm|7|", NoticeMerger.effectiveKey(legacy))

        val merged = NoticeMerger.merge(listOf(legacy), incoming)
        assertEquals(1, merged.size)
        assertEquals("更新", merged[0].text)
    }

    @Test
    fun `notification key lowercases package and keeps tag`() {
        assertEquals("com.tencent.mm|7|chat", NoticePolicy.notificationKey(" Com.Tencent.MM ", 7, " chat "))
        assertEquals("com.tencent.mm|7|", NoticePolicy.notificationKey("com.tencent.mm", 7, null))
    }

    // ---------- 屏蔽 / 应用匹配 ----------

    @Test
    fun `normalizePackages trims lowercases drops blanks and dedupes`() {
        val normalized = NoticePolicy.normalizePackages(listOf(" Com.A ", "com.a", "", "   ", "COM.B"))

        assertEquals(setOf("com.a", "com.b"), normalized)
    }

    @Test
    fun `isBlocked is case insensitive and ignores surrounding blanks`() {
        val blocked = setOf("COM.Blocked")

        assertTrue(NoticePolicy.isBlocked("com.blocked", blocked))
        assertTrue(NoticePolicy.isBlocked(" Com.Blocked ", blocked))
        assertFalse(NoticePolicy.isBlocked("com.allowed", blocked))
        assertFalse(NoticePolicy.isBlocked("", blocked))
    }

    @Test
    fun `matchesApp matches package or app label by full or partial text ignoring case`() {
        val wechat = post(pkg = "com.tencent.mm", app = "微信")

        assertTrue(NoticePolicy.matchesApp(wechat, null))
        assertTrue(NoticePolicy.matchesApp(wechat, "   "))
        assertTrue(NoticePolicy.matchesApp(wechat, "com.tencent.mm"))
        assertTrue(NoticePolicy.matchesApp(wechat, "TENCENT"))
        assertTrue(NoticePolicy.matchesApp(wechat, "微信"))
        assertTrue(NoticePolicy.matchesApp(wechat, " 微 "))
        assertFalse(NoticePolicy.matchesApp(wechat, "支付宝"))
        assertFalse(NoticePolicy.matchesApp(wechat, "com.alipay"))
    }

    // ---------- prune ----------

    @Test
    fun `prune drops expired and invalid records and keeps fresh ones`() {
        val now = 100L * 3_600_000L
        val fresh = post(at = now - 30 * 60_000L, id = 1, title = "新")
        val expired = post(at = now - 2 * 3_600_000L, id = 2, title = "旧")
        val broken = post(at = 0L, id = 3, title = "坏")
        val negative = post(at = -5L, id = 4, title = "负")

        val kept = NoticePolicy.prune(
            posts = listOf(expired, broken, fresh, negative),
            now = now,
            retentionHours = 1,
            blockedPackages = emptySet(),
        )

        assertEquals(listOf("新"), kept.map { it.title })
    }

    @Test
    fun `prune accepts the exact retention boundary but drops one ms older`() {
        val now = 10 * 3_600_000L
        val onBoundary = post(at = now - 1 * 3_600_000L, id = 1, title = "边界")
        val justOutside = post(at = now - 1 * 3_600_000L - 1L, id = 2, title = "超时")

        val kept = NoticePolicy.prune(listOf(onBoundary, justOutside), now, 1, emptySet())

        assertEquals(listOf("边界"), kept.map { it.title })
    }

    @Test
    fun `prune drops blocked packages regardless of case`() {
        val now = 10_000L
        val blocked = post(pkg = "com.blocked", app = "广告", at = now, id = 1)
        val allowed = post(pkg = "com.allowed", app = "正常", at = now, id = 2)

        val kept = NoticePolicy.prune(listOf(blocked, allowed), now, 24, setOf("COM.BLOCKED"))

        assertEquals(listOf("正常"), kept.map { it.appLabel })
    }

    @Test
    fun `prune dedupes records sharing a key keeping the newest`() {
        val now = 100_000L
        val older = post(at = 90_000L, id = 1, text = "旧", updatedAt = 90_000L)
        val newer = post(at = 90_000L, id = 1, text = "新", updatedAt = 95_000L)

        val kept = NoticePolicy.prune(listOf(older, newer), now, 24, emptySet())

        assertEquals(1, kept.size)
        assertEquals("新", kept[0].text)
    }

    @Test
    fun `prune dedupes same content within 60s but keeps it after the window`() {
        val now = 1_000_000L
        val a = post(at = 900_000L, id = 1)
        val b = post(at = 930_000L, id = 2)
        val c = post(at = 970_000L, id = 3)

        val withinWindow = NoticePolicy.prune(listOf(a, b), now, 24, emptySet())
        val afterWindow = NoticePolicy.prune(listOf(a, c), now, 24, emptySet())

        assertEquals(1, withinWindow.size)
        assertEquals(2, afterWindow.size)
    }

    @Test
    fun `prune sorts newest first and caps at maxStored`() {
        val now = 1_000_000L
        val posts = listOf(
            post(at = now - 3_000L, id = 1, title = "第三"),
            post(at = now - 1_000L, id = 2, title = "第一"),
            post(at = now - 2_000L, id = 3, title = "第二"),
        )

        val kept = NoticePolicy.prune(posts, now, 24, emptySet(), maxStored = 2)

        assertEquals(listOf("第一", "第二"), kept.map { it.title })
        assertTrue(NoticePolicy.prune(posts, now, 24, emptySet(), maxStored = 0).isEmpty())
    }

    @Test
    fun `prune sanitizes unknown retention hours to default 24h`() {
        val now = 100L * 3_600_000L
        val twoHoursOld = post(at = now - 2 * 3_600_000L, title = "两小时前")

        val kept = NoticePolicy.prune(listOf(twoHoursOld), now, retentionHours = 999, blockedPackages = emptySet())

        assertEquals(1, kept.size)
        assertEquals(24, NoticePolicy.sanitizeRetentionHours(999))
        assertEquals(1, NoticePolicy.sanitizeRetentionHours(1))
        assertEquals(168, NoticePolicy.sanitizeRetentionHours(168))
    }

    // ---------- NoticePostFactory ----------

    @Test
    fun `factory rejects blank package or completely empty notification`() {
        val now = 50_000L

        assertNull(NoticePostFactory.build("  ", "微信", "标题", "正文", now, 1, null, now))
        assertNull(NoticePostFactory.build("com.a", "A", "  ", "  ", now, 1, null, now))
    }

    @Test
    fun `factory fills defaults for label time and key`() {
        val now = 50_000L
        val built = NoticePostFactory.build(
            packageName = " com.tencent.mm ",
            appLabel = "",
            rawTitle = "张三",
            rawText = "今晚吃饭吗",
            at = 0L,
            id = 7,
            tag = "chat",
            now = now,
        )

        assertNotNull(built)
        built!!
        assertEquals("com.tencent.mm", built.packageName)
        assertEquals("com.tencent.mm", built.appLabel)
        assertEquals(now, built.at)
        assertEquals(now, built.updatedAt)
        assertEquals("com.tencent.mm|7|chat", built.key)
        assertFalse(built.codeRedacted)
        assertFalse(built.truncated)
        assertFalse(built.titleTruncated)
    }

    @Test
    fun `factory keeps original post time and hides verification code before storage`() {
        val now = 90_000L
        val built = NoticePostFactory.build(
            packageName = "com.tencent.mm",
            appLabel = "微信",
            rawTitle = "登录验证",
            rawText = "您的验证码是 654321，请勿告知他人。",
            at = 60_000L,
            id = 7,
            tag = null,
            now = now,
        )

        assertNotNull(built)
        built!!
        assertEquals(60_000L, built.at)
        assertEquals(now, built.updatedAt)
        assertTrue(built.codeRedacted)
        assertFalse(built.text.contains("654321"))
        assertTrue(built.text.contains(NoticeLimits.CODE_PLACEHOLDER))
    }

    @Test
    fun `factory truncates app label to limit`() {
        val longLabel = "应用".repeat(100)
        val built = NoticePostFactory.build("com.a", longLabel, "标题", "正文", 1_000L, 1, null, 1_000L)

        assertNotNull(built)
        assertEquals(NoticeLimits.APP_LABEL_MAX, NoticeSanitizer.codePointLength(built!!.appLabel))
    }

    // ---------- 审批策略 / 免问授权 ----------

    @Test
    fun `approval is required whenever collection is off, paused, bypass off, or grant expired`() {
        val now = 1_000_000L

        assertTrue(NoticeApprovalPolicy.requiresApproval(false, false, true, now + 60_000L, now))
        assertTrue(NoticeApprovalPolicy.requiresApproval(true, true, true, now + 60_000L, now))
        assertTrue(NoticeApprovalPolicy.requiresApproval(true, false, false, now + 60_000L, now))
        assertTrue(NoticeApprovalPolicy.requiresApproval(true, false, true, 0L, now))
        assertTrue(NoticeApprovalPolicy.requiresApproval(true, false, true, now, now))
        assertTrue(NoticeApprovalPolicy.requiresApproval(true, false, true, now - 1L, now))
    }

    @Test
    fun `approval is skipped only for a live grant when bypass is enabled`() {
        val now = 1_000_000L

        assertFalse(NoticeApprovalPolicy.requiresApproval(true, false, true, now + 1L, now))
        assertFalse(NoticeApprovalPolicy.requiresApproval(true, false, true, now + 60_000L, now))
    }

    @Test
    fun `grantExpiry clamps minutes to 1 through 60 and defaults invalid values to 15`() {
        val now = 1_000_000L
        val minute = 60_000L

        assertEquals(now + 5 * minute, NoticeApprovalPolicy.grantExpiry(now, 5))
        assertEquals(now + 60 * minute, NoticeApprovalPolicy.grantExpiry(now, 60))
        assertEquals(now + 15 * minute, NoticeApprovalPolicy.grantExpiry(now, 0))
        assertEquals(now + 15 * minute, NoticeApprovalPolicy.grantExpiry(now, 61))
        assertEquals(now + 15 * minute, NoticeApprovalPolicy.grantExpiry(now, -3))
    }

    @Test
    fun `grants prune expired entries and resolve only the matching conversation`() {
        val now = 1_000_000L
        val grants = mapOf("conv-a" to now + 60_000L, "conv-b" to now - 1L, " " to now + 60_000L)

        val pruned = NoticeGrants.prune(grants, now)

        assertEquals(setOf("conv-a"), pruned.keys)
        assertEquals(now + 60_000L, NoticeGrants.activeExpiry(grants, "conv-a", now))
        assertEquals(0L, NoticeGrants.activeExpiry(grants, "conv-b", now))
        assertEquals(0L, NoticeGrants.activeExpiry(grants, "conv-missing", now))
        assertEquals(0L, NoticeGrants.activeExpiry(grants, "  ", now))
    }
}
