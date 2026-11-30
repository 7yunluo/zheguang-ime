// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EmailSuffixesTest {

    @Test
    fun `matches bare at-sign and user@`() {
        val bare = EmailSuffixes.match("@")
        assertEquals("", bare?.prefix)
        assertEquals(EmailSuffixes.DEFAULT_SUFFIXES, bare?.suffixes)

        val withUser = EmailSuffixes.match("alice_123@")
        assertEquals("", withUser?.prefix)
        assertEquals(EmailSuffixes.DEFAULT_SUFFIXES, withUser?.suffixes)
    }

    @Test
    fun `filters suffixes by domain prefix`() {
        val g = EmailSuffixes.match("alice@g")
        assertEquals("g", g?.prefix)
        assertEquals(listOf("gmail.com"), g?.suffixes)

        val upperG = EmailSuffixes.match("alice@GM")
        assertEquals("GM", upperG?.prefix)
        assertEquals(listOf("gmail.com"), upperG?.suffixes)

        val digits = EmailSuffixes.match("12345@1")
        assertEquals("1", digits?.prefix)
        assertEquals(listOf("163.com", "126.com", "139.com", "189.cn"), digits?.suffixes)
    }

    @Test
    fun `returns null when already complete, unmatched, or no at-sign`() {
        assertNull(EmailSuffixes.match(""))
        assertNull(EmailSuffixes.match("alice"))
        assertNull(EmailSuffixes.match("alice@qq.com"))
        assertNull(EmailSuffixes.match("alice@qq.com "))
        assertNull(EmailSuffixes.match("alice@unknown"))
        assertNull(EmailSuffixes.match("@@"))
    }

    @Test
    fun `computes completion for empty, lowercase, and uppercase prefixes`() {
        assertEquals(
            EmailSuffixes.Completion(deleteBefore = 0, insertText = "qq.com"),
            EmailSuffixes.completion("", "qq.com"),
        )
        assertEquals(
            EmailSuffixes.Completion(deleteBefore = 0, insertText = "mail.com"),
            EmailSuffixes.completion("g", "gmail.com"),
        )
        assertEquals(
            EmailSuffixes.Completion(deleteBefore = 2, insertText = "gmail.com"),
            EmailSuffixes.completion("GM", "gmail.com"),
        )
    }
}
