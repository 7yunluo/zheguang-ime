// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WlTextParserTest {

    private fun parseLine(line: String): UserWordEntry? = WlTextParser.parseLine(line)

    @Test
    fun readsSogouPinyinText() {
        val entry = parseLine("'ni'hao 你好")
        assertEquals("你好", entry?.word)
        assertEquals("ni hao", entry?.pinyin)
        assertEquals(1, entry?.count)
    }

    @Test
    fun readsQqPinyinText() {
        val entry = parseLine("ni'hao 你好 123")
        assertEquals("你好", entry?.word)
        assertEquals("ni hao", entry?.pinyin)
        assertEquals(123, entry?.count)
    }

    @Test
    fun readsBaiduMobileText() {
        val entry = parseLine("你好 ni|hao 100")
        assertEquals("你好", entry?.word)
        assertEquals("ni hao", entry?.pinyin)
        assertEquals(100, entry?.count)
    }

    @Test
    fun readsBaiduParenText() {
        val entry = parseLine("百度输入法(bai|du|shu|ru|fa) 2")
        assertEquals("百度输入法", entry?.word)
        assertEquals("bai du shu ru fa", entry?.pinyin)
        assertEquals(2, entry?.count)
    }

    @Test
    fun readsGooglePinyinText() {
        val entry = parseLine("你好\t100ni hao")
        assertEquals("你好", entry?.word)
        assertEquals("ni hao", entry?.pinyin)
        assertEquals(100, entry?.count)
    }

    @Test
    fun readsInterleavedText() {
        val entry = parseLine("你ni好hao")
        assertEquals("你好", entry?.word)
        assertEquals("ni hao", entry?.pinyin)
    }

    @Test
    fun readsFitText() {
        val entry = parseLine("ni'hao,你好")
        assertEquals("你好", entry?.word)
        assertEquals("ni hao", entry?.pinyin)
    }

    @Test
    fun fillsPinyinFromLexicon() {
        val sina = parseLine("nihao 你好")
        assertEquals("你好", sina?.word)
        assertEquals("ni hao", sina?.pinyin)

        val wubi = parseLine("abcd 你好")
        assertEquals("你好", wubi?.word)
        assertEquals("ni hao", wubi?.pinyin)
    }

    @Test
    fun readsWordOnlyList() {
        val entry = parseLine("你好")
        assertEquals("你好", entry?.word)
        assertEquals("ni hao", entry?.pinyin)
    }

    @Test
    fun skipsNonEntryLines() {
        assertNull(parseLine(""))
        assertNull(parseLine("# 注释"))
        assertNull(parseLine("name: 测试"))
        assertNull(parseLine("---"))
        assertNull(parseLine("一".repeat(500)))
    }

    @Test
    fun rejectsProse() {
        val prose = listOf(
            "今天天气不错，我们出去走走吧。",
            "他说明天会下雨，记得带伞。",
            "这本书我看了三遍，每遍都有新发现。",
        )
        assertFalse(WlTextParser.looksLike(prose))
    }

    @Test
    fun recognisesVariantFile() {
        val lines = listOf("'ni'hao 你好", "'shi'jie 世界", "'jian'pan 键盘", "'shu'ru'fa 输入法")
        assertTrue(WlTextParser.looksLike(lines))
        assertEquals(4, WlTextParser.parse(lines).size)
    }
}
