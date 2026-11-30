// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class SessionContextTest {

    @Test
    fun `取末尾的连续汉字`() {
        assertEquals("今天天气", SessionContext.tailOf("今天天气"))
    }

    @Test
    fun `遇标点就断开`() {
        assertEquals("我们走吧", SessionContext.tailOf("早上好。我们走吧"))
        assertEquals("", SessionContext.tailOf("好的，"))
    }

    @Test
    fun `字母数字与空格都算断句`() {
        assertEquals("开会", SessionContext.tailOf("meeting 开会"))
        assertEquals("", SessionContext.tailOf("abc123"))
        // 光标前是一个空格，等于刚断了句
        assertEquals("", SessionContext.tailOf("在 "))
    }

    @Test
    fun `超过上限时留末尾那几个字`() {
        val long = "一二三四五六七八九十甲乙丙丁戊己庚辛"
        assertEquals("三四五六七八九十甲乙丙丁戊己庚辛", SessionContext.tailOf(long, 16))
        assertEquals("丙丁戊己庚辛", SessionContext.tailOf(long, 6))
        assertEquals("三四五六七八九十甲乙丙丁戊己庚辛", SessionContext.tailOf(long))
    }

    @Test
    fun `空输入返回空串`() {
        assertEquals("", SessionContext.tailOf(null))
        assertEquals("", SessionContext.tailOf(""))
        assertEquals("", SessionContext.tailOf("今天", 0))
    }
}
