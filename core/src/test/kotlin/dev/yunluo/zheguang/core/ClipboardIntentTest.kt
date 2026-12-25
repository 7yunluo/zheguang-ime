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
}
