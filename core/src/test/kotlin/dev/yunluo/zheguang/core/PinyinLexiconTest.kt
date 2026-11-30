// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PinyinLexiconTest {

    @Test
    fun 多音字按词读音() {
        assertEquals("chong qing", PinyinLexicon.pinyin("重庆"))
        assertEquals("yin hang", PinyinLexicon.pinyin("银行"))
        assertEquals("hang ye", PinyinLexicon.pinyin("行业"))
        assertEquals("zhang da", PinyinLexicon.pinyin("长大"))
        assertEquals("shui jiao", PinyinLexicon.pinyin("睡觉"))
        assertEquals("chong xin", PinyinLexicon.pinyin("重新"))
        assertEquals("kuai ji", PinyinLexicon.pinyin("会计"))
    }

    @Test
    fun 未收录的词按单字默认读音() {
        assertEquals("zhe guang", PinyinLexicon.pinyin("折光"))
        assertEquals("shu ru fa", PinyinLexicon.pinyin("输入法"))
        assertEquals("yi hui hui", PinyinLexicon.pinyin("一会会"))
    }

    @Test
    fun 查不到读音时返回空() {
        assertNull(PinyinLexicon.pinyin(""))
        assertNull(PinyinLexicon.pinyin(""))
    }
}
