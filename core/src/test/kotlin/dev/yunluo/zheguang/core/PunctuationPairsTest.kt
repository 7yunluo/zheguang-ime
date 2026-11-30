// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PunctuationPairsTest {

    @Test
    fun `中英文左括号都补右半边`() {
        assertEquals(')', PunctuationPairs.closingOf("("))
        assertEquals('）', PunctuationPairs.closingOf("（"))
        assertEquals(']', PunctuationPairs.closingOf("["))
        assertEquals('】', PunctuationPairs.closingOf("【"))
        assertEquals('》', PunctuationPairs.closingOf("《"))
        assertEquals('」', PunctuationPairs.closingOf("「"))
        assertEquals('”', PunctuationPairs.closingOf("“"))
    }

    @Test
    fun `右半边和普通标点不补`() {
        assertNull(PunctuationPairs.closingOf(")"))
        assertNull(PunctuationPairs.closingOf("）"))
        assertNull(PunctuationPairs.closingOf("，"))
        assertNull(PunctuationPairs.closingOf("、"))
        assertNull(PunctuationPairs.closingOf("\""))
    }

    @Test
    fun `多字符不补`() {
        assertNull(PunctuationPairs.closingOf("(("))
        assertNull(PunctuationPairs.closingOf(""))
        assertNull(PunctuationPairs.closingOf("..."))
    }

    @Test
    fun `右半边能认出来`() {
        assertEquals(true, PunctuationPairs.isClosing(")"))
        assertEquals(true, PunctuationPairs.isClosing("）"))
        assertEquals(true, PunctuationPairs.isClosing("》"))
        assertEquals(true, PunctuationPairs.isClosing("”"))
        assertEquals(false, PunctuationPairs.isClosing("("))
        assertEquals(false, PunctuationPairs.isClosing("，"))
        assertEquals(false, PunctuationPairs.isClosing("))"))
        assertEquals(false, PunctuationPairs.isClosing(""))
    }

    @Test
    fun `转换后的中文标点照样配得上`() {
        assertEquals('）', PunctuationPairs.closingOf(Punctuation.convert("(", true)))
        assertEquals('》', PunctuationPairs.closingOf(Punctuation.convert("<", true)))
        assertEquals(')', PunctuationPairs.closingOf(Punctuation.convert("(", false)))
    }
}
