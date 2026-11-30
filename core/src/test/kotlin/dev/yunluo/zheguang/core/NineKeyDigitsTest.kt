// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NineKeyDigitsTest {

    @Test
    fun `音节换算成数字码`() {
        assertEquals("9426", NineKeyDigits.digitsOf("xiao"))
        assertEquals("64", NineKeyDigits.digitsOf("ni"))
        assertEquals("", NineKeyDigits.digitsOf("ni hao"))
    }

    @Test
    fun `数字码拆回拼音`() {
        assertEquals("ni hao", NineKeyDigits.toPinyin("64426", "你好"))
        assertEquals("xiao", NineKeyDigits.toPinyin("9426", "小"))
        // 没有词可参考时挑一种合法切法
        assertEquals(2, NineKeyDigits.toPinyin("64426")!!.split(' ').size)
    }

    @Test
    fun `一个码对应多个音节时按词的读音挑`() {
        assertTrue(NineKeyDigits.toPinyin("54") in setOf("ji", "li"))
        assertEquals("li", NineKeyDigits.toPinyin("54", "李"))
    }

    @Test
    fun `拆不开的数字码返回 null`() {
        assertNull(NineKeyDigits.toPinyin("1"))
        assertNull(NineKeyDigits.toPinyin("abc"))
        assertFalse(NineKeyDigits.isDigits(""))
        assertTrue(NineKeyDigits.isDigits("9426"))
    }
}
