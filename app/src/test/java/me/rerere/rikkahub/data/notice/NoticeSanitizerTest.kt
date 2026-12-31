package me.rerere.rikkahub.data.notice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知清洗纯逻辑单测（P0 #190）。
 *
 * 只覆盖 `NoticeSanitizer` 的纯函数；不依赖 Android / 数据库 / 系统通知。
 * 注意：源码未编译（本环境无 Android SDK：`local.properties` 的 sdk.dir 指向 D:\Android\Sdk 且不存在），
 * 这些用例只做静态核对，未运行。
 */
class NoticeSanitizerTest {

    @Test
    fun `redacts chinese code after keyword`() {
        val result = NoticeSanitizer.redact("【小深】您的验证码是 482913，5 分钟内有效，请勿泄露。")

        assertTrue(result.changed)
        assertTrue(result.text.contains(NoticeLimits.CODE_PLACEHOLDER))
        assertFalse(result.text.contains("482913"))
        assertTrue(result.text.contains("5 分钟内有效"))
    }

    @Test
    fun `redacts chinese code before keyword`() {
        val result = NoticeSanitizer.redact("482913 是您的登录验证码，10 分钟内输入有效。")

        assertTrue(result.changed)
        assertTrue(result.text.contains(NoticeLimits.CODE_PLACEHOLDER))
        assertFalse(result.text.contains("482913"))
        assertTrue(result.text.contains("登录验证码"))
    }

    @Test
    fun `redacts english verification code`() {
        val result = NoticeSanitizer.redact("Your verification code is 7391. Do not share it.")

        assertTrue(result.changed)
        assertFalse(result.text.contains("7391"))
        assertTrue(result.text.contains("Do not share it."))
    }

    @Test
    fun `redacts otp without space separator`() {
        val result = NoticeSanitizer.redact("OTP: 556677")

        assertTrue(result.changed)
        assertFalse(result.text.contains("556677"))
    }

    @Test
    fun `redaction is idempotent`() {
        val once = NoticeSanitizer.redact("验证码：123456，有效期 5 分钟")
        val twice = NoticeSanitizer.redact(once.text)

        assertTrue(once.changed)
        assertEquals(once.text, twice.text)
        assertFalse(twice.changed)
    }

    @Test
    fun `keeps ordinary numbers and ordinary sentences untouched`() {
        val plain = "今晚 8 点吃饭，地点：老王饭店，订单号 20261227，人均 88 元。"
        val result = NoticeSanitizer.redact(plain)

        assertFalse(result.changed)
        assertEquals(plain, result.text)
    }

    @Test
    fun `does not touch keyword when no code token follows`() {
        val plain = "您的验证码已发送，请查收。"
        val result = NoticeSanitizer.redact(plain)

        assertFalse(result.changed)
        assertEquals(plain, result.text)
    }

    @Test
    fun `prepare collapses title to single line and strips control characters`() {
        val prepared = NoticeSanitizer.prepare("  张三\r\n发来\u0007消息\t\t", "第一行\r\n第二行\r第三行")

        assertEquals("张三 发来 消息", prepared.title)
        assertEquals("第一行\n第二行\n第三行", prepared.text)
        assertFalse(prepared.codeRedacted)
    }

    @Test
    fun `prepare hides codes in both title and body and marks codeRedacted`() {
        val prepared = NoticeSanitizer.prepare("验证码 135790", "您的验证码：246810，请勿泄露。")

        assertFalse(prepared.title.contains("135790"))
        assertFalse(prepared.text.contains("246810"))
        assertTrue(prepared.title.contains(NoticeLimits.CODE_PLACEHOLDER))
        assertTrue(prepared.text.contains(NoticeLimits.CODE_PLACEHOLDER))
        assertTrue(prepared.codeRedacted)
    }

    @Test
    fun `takeCodePoints never splits a surrogate pair`() {
        val emoji = "😀😀😀"

        val two = NoticeSanitizer.takeCodePoints(emoji, 2)
        val three = NoticeSanitizer.takeCodePoints(emoji, 3)
        val zero = NoticeSanitizer.takeCodePoints(emoji, 0)
        val empty = NoticeSanitizer.takeCodePoints("", 10)

        assertEquals("😀😀", two.value)
        assertTrue(two.truncated)
        assertEquals(emoji, three.value)
        assertFalse(three.truncated)
        assertEquals("", zero.value)
        assertTrue(zero.truncated)
        assertEquals("", empty.value)
        assertFalse(empty.truncated)
    }

    @Test
    fun `takeCodePoints counts code points not UTF-16 units`() {
        val mixed = "a😀中b"

        val capped = NoticeSanitizer.takeCodePoints(mixed, 3)

        assertEquals("a😀中", capped.value)
        assertTrue(capped.truncated)
        assertEquals(4, NoticeSanitizer.codePointLength(mixed))
    }

    @Test
    fun `prepare marks truncation flags at storage limits`() {
        val longTitle = "标".repeat(NoticeLimits.TITLE_STORE_MAX + 5)
        val longText = "文".repeat(NoticeLimits.TEXT_STORE_MAX + 7)

        val prepared = NoticeSanitizer.prepare(longTitle, longText)

        assertEquals(NoticeLimits.TITLE_STORE_MAX, NoticeSanitizer.codePointLength(prepared.title))
        assertEquals(NoticeLimits.TEXT_STORE_MAX, NoticeSanitizer.codePointLength(prepared.text))
        assertTrue(prepared.titleTruncated)
        assertTrue(prepared.truncated)
    }

    @Test
    fun `prepare does not mark truncation when within limits`() {
        val prepared = NoticeSanitizer.prepare("标题", "正文")

        assertEquals("标题", prepared.title)
        assertEquals("正文", prepared.text)
        assertFalse(prepared.titleTruncated)
        assertFalse(prepared.truncated)
    }
}
