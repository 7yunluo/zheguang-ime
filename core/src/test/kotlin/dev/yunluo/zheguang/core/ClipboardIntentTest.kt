// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClipboardIntentTest {

    private val t0 = 1_700_000_000_000L

    @Test
    fun `extracts Chinese and English OTP verification codes with 2-minute TTL and sensitivity`() {
        val cnSms = assertNotNull(
            ClipboardIntent.extract(
                text = "【招商银行】您的验证码是482916，5分钟内有效，请勿泄露给他人。",
                nowMs = t0 + 30_000L,
                copyStampMs = t0,
            ),
        )
        assertEquals(ClipboardIntentKind.OTP, cnSms.kind)
        assertEquals("482916", cnSms.primaryText)
        assertEquals("验证码", cnSms.badge)
        assertTrue(cnSms.sensitive)
        assertTrue(cnSms.extracted)
        assertEquals(ClipboardIntent.OTP_TTL_MS, cnSms.ttlMs)

        val enSms = assertNotNull(
            ClipboardIntent.extract(
                text = "Your GitHub verification code is 739104. It expires in 10 minutes.",
                nowMs = t0 + 10_000L,
                copyStampMs = t0,
            ),
        )
        assertEquals(ClipboardIntentKind.OTP, enSms.kind)
        assertEquals("739104", enSms.primaryText)

        val leadingCode = assertNotNull(
            ClipboardIntent.extract(
                text = "849201 is your login code for Acme.",
                nowMs = t0,
                copyStampMs = t0,
            ),
        )
        assertEquals("849201", leadingCode.primaryText)

        val bareSensitive = assertNotNull(
            ClipboardIntent.extract(
                text = "602418",
                nowMs = t0,
                copyStampMs = t0,
                isSystemSensitive = true,
            ),
        )
        assertEquals(ClipboardIntentKind.OTP, bareSensitive.kind)
        assertEquals("602418", bareSensitive.primaryText)
        assertFalse(bareSensitive.extracted)

        // 超过 2 分钟自动过期不再展示
        assertNull(
            ClipboardIntent.extract(
                text = "【招商银行】您的验证码是482916，5分钟内有效",
                nowMs = t0 + ClipboardIntent.OTP_TTL_MS + 1_000L,
                copyStampMs = t0,
            ),
        )
    }

    @Test
    fun `does not confuse years amounts or durations with OTP codes`() {
        val text = "【通知】您2026年消费5000元，验证码将于300秒后刷新：918273"
        val res = assertNotNull(ClipboardIntent.extract(text, nowMs = t0, copyStampMs = t0))
        assertEquals(ClipboardIntentKind.OTP, res.kind)
        assertEquals("918273", res.primaryText)
    }

    @Test
    fun `extracts URLs phones and courier tracking numbers cleanly`() {
        val url = assertNotNull(
            ClipboardIntent.extract(
                text = "推荐看下这个仓库 https://github.com/7yunluo/zheguang-ime。",
                nowMs = t0 + 60_000L,
                copyStampMs = t0,
            ),
        )
        assertEquals(ClipboardIntentKind.URL, url.kind)
        assertEquals("https://github.com/7yunluo/zheguang-ime", url.primaryText)
        assertEquals("链接", url.badge)
        assertTrue(url.extracted)

        val phone = assertNotNull(
            ClipboardIntent.extract(
                text = "联系王师傅 +86 138-1234-5678 安排收件",
                nowMs = t0,
                copyStampMs = t0,
            ),
        )
        assertEquals(ClipboardIntentKind.PHONE, phone.kind)
        assertEquals("13812345678", phone.primaryText)
        assertEquals("电话", phone.badge)

        val sfTracking = assertNotNull(
            ClipboardIntent.extract(
                text = "您的顺丰包裹已发出，单号 SF1423987654321 请注意查收",
                nowMs = t0,
                copyStampMs = t0,
            ),
        )
        assertEquals(ClipboardIntentKind.TRACKING, sfTracking.kind)
        assertEquals("SF1423987654321", sfTracking.primaryText)
        assertEquals("单号", sfTracking.badge)

        val numericTracking = assertNotNull(
            ClipboardIntent.extract(
                text = "中通快递运单号：78392019485721",
                nowMs = t0,
                copyStampMs = t0,
            ),
        )
        assertEquals(ClipboardIntentKind.TRACKING, numericTracking.kind)
        assertEquals("78392019485721", numericTracking.primaryText)

        // 动态密码归类为敏感 OTP
        val dynPwd = assertNotNull(
            ClipboardIntent.extract(
                text = "【银行通知】本次交易动态密码：518392，请勿告知他人",
                nowMs = t0,
                copyStampMs = t0,
            ),
        )
        assertEquals(ClipboardIntentKind.OTP, dynPwd.kind)
        assertEquals("518392", dynPwd.primaryText)
        assertTrue(dynPwd.sensitive)

        // 邮箱地址提取
        val email = assertNotNull(
            ClipboardIntent.extract(
                text = "请把简历发到 hr.team@example.org 谢谢",
                nowMs = t0,
                copyStampMs = t0,
            ),
        )
        assertEquals(ClipboardIntentKind.EMAIL, email.kind)
        assertEquals("hr.team@example.org", email.primaryText)
        assertEquals("邮箱", email.badge)

        // 会议号提取（腾讯会议 / Zoom 9-11 位数字）
        val meeting = assertNotNull(
            ClipboardIntent.extract(
                text = "下午三点腾讯会议，会议号：824-519-3042，请准时参加",
                nowMs = t0,
                copyStampMs = t0,
            ),
        )
        assertEquals(ClipboardIntentKind.MEETING, meeting.kind)
        assertEquals("8245193042", meeting.primaryText)
        assertEquals("会议", meeting.badge)
    }

    @Test
    fun `plain text expires after 5-minute normal TTL`() {
        val valid = assertNotNull(
            ClipboardIntent.extract("普通剪贴板文字", nowMs = t0 + 4 * 60_000L, copyStampMs = t0),
        )
        assertEquals(ClipboardIntentKind.PLAIN, valid.kind)
        assertEquals("", valid.badge)
        assertFalse(valid.sensitive)

        val expired = ClipboardIntent.extract(
            "普通剪贴板文字",
            nowMs = t0 + ClipboardIntent.NORMAL_TTL_MS + 1_000L,
            copyStampMs = t0,
        )
        assertNull(expired)
    }

    @Test
    fun `address containing phone number offers full paste with full original address`() {
        val address = "张三 13812345678 北京市朝阳区建国路88号"
        val res = assertNotNull(ClipboardIntent.extract(address, nowMs = t0, copyStampMs = t0))
        assertEquals(ClipboardIntentKind.PHONE, res.kind)
        assertEquals("13812345678", res.primaryText)
        assertEquals(address, res.rawText)
        assertEquals("电话", res.badge)
        assertTrue(res.extracted)
        assertTrue(res.hasFullPaste)

        val multilineAddress = "收货人：李四\n手机：+86 139-8765-4321\n地址：上海市浦东新区张江路88号\n"
        val multilineRes = assertNotNull(ClipboardIntent.extract(multilineAddress, nowMs = t0, copyStampMs = t0))
        assertEquals(ClipboardIntentKind.PHONE, multilineRes.kind)
        assertEquals("13987654321", multilineRes.primaryText)
        assertEquals(multilineAddress, multilineRes.rawText)
        assertTrue(multilineRes.hasFullPaste)
    }

    @Test
    fun `extracted OTP URL email meeting and tracking enable full paste with original text`() {
        val sms = "【招商银行】您的验证码是482916，5分钟内有效，请勿泄露给他人。"
        val otp = assertNotNull(ClipboardIntent.extract(sms, nowMs = t0, copyStampMs = t0))
        assertEquals("482916", otp.primaryText)
        assertEquals(sms, otp.rawText)
        assertTrue(otp.hasFullPaste)

        val linkMsg = "推荐看下这个仓库 https://github.com/7yunluo/zheguang-ime。"
        val url = assertNotNull(ClipboardIntent.extract(linkMsg, nowMs = t0, copyStampMs = t0))
        assertEquals("https://github.com/7yunluo/zheguang-ime", url.primaryText)
        assertEquals(linkMsg, url.rawText)
        assertTrue(url.hasFullPaste)

        val emailMsg = "请把简历发到 hr.team@example.org 谢谢"
        val email = assertNotNull(ClipboardIntent.extract(emailMsg, nowMs = t0, copyStampMs = t0))
        assertEquals("hr.team@example.org", email.primaryText)
        assertEquals(emailMsg, email.rawText)
        assertTrue(email.hasFullPaste)

        val meetingMsg = "下午三点腾讯会议，会议号：824-519-3042，请准时参加"
        val meeting = assertNotNull(ClipboardIntent.extract(meetingMsg, nowMs = t0, copyStampMs = t0))
        assertEquals("8245193042", meeting.primaryText)
        assertEquals(meetingMsg, meeting.rawText)
        assertTrue(meeting.hasFullPaste)
    }

    @Test
    fun `standalone phone OTP URL email and plain text hide full paste button`() {
        val standalonePhone = assertNotNull(ClipboardIntent.extract("13812345678", nowMs = t0, copyStampMs = t0))
        assertEquals(ClipboardIntentKind.PHONE, standalonePhone.kind)
        assertEquals("13812345678", standalonePhone.primaryText)
        assertFalse(standalonePhone.hasFullPaste)

        val paddedPhone = assertNotNull(ClipboardIntent.extract("  13812345678\n", nowMs = t0, copyStampMs = t0))
        assertEquals(ClipboardIntentKind.PHONE, paddedPhone.kind)
        assertEquals("13812345678", paddedPhone.primaryText)
        assertFalse(paddedPhone.hasFullPaste)

        val standaloneOtp = assertNotNull(
            ClipboardIntent.extract("602418", nowMs = t0, copyStampMs = t0, isSystemSensitive = true),
        )
        assertEquals(ClipboardIntentKind.OTP, standaloneOtp.kind)
        assertFalse(standaloneOtp.hasFullPaste)

        val standaloneUrl = assertNotNull(
            ClipboardIntent.extract("https://github.com/7yunluo/zheguang-ime", nowMs = t0, copyStampMs = t0),
        )
        assertEquals(ClipboardIntentKind.URL, standaloneUrl.kind)
        assertFalse(standaloneUrl.hasFullPaste)

        val standaloneEmail = assertNotNull(
            ClipboardIntent.extract("hr.team@example.org", nowMs = t0, copyStampMs = t0),
        )
        assertEquals(ClipboardIntentKind.EMAIL, standaloneEmail.kind)
        assertFalse(standaloneEmail.hasFullPaste)

        val plain = assertNotNull(ClipboardIntent.extract("普通剪贴板文字", nowMs = t0, copyStampMs = t0))
        assertEquals(ClipboardIntentKind.PLAIN, plain.kind)
        assertFalse(plain.hasFullPaste)

        val paddedPlain = assertNotNull(ClipboardIntent.extract("  普通剪贴板文字  ", nowMs = t0, copyStampMs = t0))
        assertEquals(ClipboardIntentKind.PLAIN, paddedPlain.kind)
        assertFalse(paddedPlain.hasFullPaste)
    }

    @Test
    fun `full paste callback commits raw text with CLIPBOARD_PASTE and dismisses suggestion for local cloud and sensitive`() {
        val address = "张三 13812345678 北京市朝阳区建国路88号"
        val intent = assertNotNull(ClipboardIntent.extract(address, nowMs = t0, copyStampMs = t0))

        // 本地剪贴板：点击主胶囊粘贴提取出的电话，点击「完整粘贴」粘贴完整地址并收起建议
        val localSlot = ClipboardPasteSlot()
        val localSuggestion = ClipboardPasteSuggestion.fromIntent(
            intent = intent,
            stamp = t0,
            fromCloud = false,
            sensitive = false,
            rawText = address,
        )
        assertTrue(localSuggestion.hasFullPaste)
        localSlot.show(localSuggestion)

        val primaryCommit = assertNotNull(localSlot.commit(full = false))
        assertEquals("13812345678", primaryCommit.text)
        assertEquals(address, primaryCommit.rawText)
        assertEquals(CommitSource.CLIPBOARD_PASTE, primaryCommit.source)
        assertFalse(primaryCommit.isFullPaste)
        assertNull(localSlot.active)
        assertNull(localSlot.commit(full = true))

        localSlot.show(localSuggestion)
        val fullCommit = assertNotNull(localSlot.commit(full = true))
        assertEquals(address, fullCommit.text)
        assertEquals(address, fullCommit.rawText)
        assertEquals(CommitSource.CLIPBOARD_PASTE, fullCommit.source)
        assertTrue(fullCommit.isFullPaste)
        assertFalse(fullCommit.fromCloud)
        assertNull(localSlot.active)

        // 验证剪贴板完整粘贴通过 CommitSource.CLIPBOARD_PASTE 排除在打字统计之外
        val stats = TypingStatsSession { "2026-05-01" }
        stats.commit(fullCommit.text, 1_000L, trackWord = true, trackToday = true, source = fullCommit.source)
        assertTrue(stats.drain().isEmpty())

        // 云端剪贴板：保留 rawText 与 fromCloud 标记，完整粘贴同样交付全文并收起
        val cloudSlot = ClipboardPasteSlot()
        val cloudSuggestion = ClipboardPasteSuggestion.fromIntent(
            intent = intent,
            stamp = t0 + 5_000L,
            fromCloud = true,
            sensitive = false,
            rawText = address,
        )
        assertTrue(cloudSuggestion.hasFullPaste)
        cloudSlot.show(cloudSuggestion)
        val cloudFullCommit = assertNotNull(cloudSlot.commit(full = true))
        assertEquals(address, cloudFullCommit.text)
        assertEquals(address, cloudFullCommit.rawText)
        assertTrue(cloudFullCommit.fromCloud)
        assertEquals(CommitSource.CLIPBOARD_PASTE, cloudFullCommit.source)
        assertNull(cloudSlot.active)

        // 系统敏感短信验证码：同样支持完整粘贴原始短信并收起
        val sms = "【银行通知】您的验证码是482916，请勿泄露。"
        val smsIntent = assertNotNull(
            ClipboardIntent.extract(sms, nowMs = t0, copyStampMs = t0, isSystemSensitive = true),
        )
        val sensitiveSlot = ClipboardPasteSlot()
        val sensitiveSuggestion = ClipboardPasteSuggestion.fromIntent(
            intent = smsIntent,
            stamp = t0,
            fromCloud = false,
            sensitive = true,
            rawText = sms,
        )
        assertTrue(sensitiveSuggestion.hasFullPaste)
        sensitiveSlot.show(sensitiveSuggestion)
        val sensitiveFullCommit = assertNotNull(sensitiveSlot.commit(full = true))
        assertEquals(sms, sensitiveFullCommit.text)
        assertTrue(sensitiveFullCommit.sensitive)
        assertEquals(CommitSource.CLIPBOARD_PASTE, sensitiveFullCommit.source)
        assertNull(sensitiveSlot.active)
    }
}
