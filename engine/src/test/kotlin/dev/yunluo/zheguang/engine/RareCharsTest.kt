// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class RareCharsTest {

    @Test
    fun `表能读出来且按音节取到汉字`() {
        assertTrue(RareChars.available)
        val yi = RareChars.charsOf("yi")
        assertTrue(yi.size > 100, "yi 的生僻字只有 ${yi.size} 个")
        // 每个候选都是一条独立的字，不是一串
        assertTrue(yi.all { it.codePointCount(0, it.length) == 1 })
        assertEquals(yi.size, yi.toSet().size, "同一个字在同一个音节里不该出现两次")
        assertTrue(RareChars.charsOf("zzz").isEmpty())
    }

    @Test
    fun `生僻字里没有常用字表里的字`() {
        val common = CandidateOrder.loadCommonChars()
        assertTrue(common.isNotEmpty())
        val rare = RareChars.charsOf("hu")
        assertTrue(rare.isNotEmpty())
        for (word in rare) {
            val codePoint = word.codePointAt(0)
            val inCommon = codePoint <= 0x9FFF && codePoint.toChar() in common
            assertFalse(inCommon, "$word 在常用字表里，不该当生僻字")
        }
    }

    @Test
    fun `全拼只有一个完整音节时才给生僻字`() {
        fun syllable(input: String) =
            RareChars.singleSyllable(input, doublePinyin = false, DoublePinyinScheme.XIAOHE, PreeditText.SEPARATOR[0])

        assertEquals("yi", syllable("yi"))
        assertEquals("a", syllable("a"))
        assertEquals("e", syllable("e"))
        assertEquals("m", syllable("m"))
        assertEquals("jv", syllable("jv"))
        assertEquals("xve", syllable("xve"))
        assertEquals(RareChars.charsOf("ju"), RareChars.charsOf("jv"))
        assertEquals(RareChars.charsOf("xue"), RareChars.charsOf("xve"))
        // 多音节、没打完的音、纯辅音都不给
        assertNull(syllable("yiyi"))
        assertNull(syllable("nih"))
        assertNull(syllable("zh"))
        // 九键还留着数字
        assertNull(syllable("2"))
    }

    @Test
    fun `双拼按两键一个音节解`() {
        val syllable = RareChars.singleSyllable(
            "ni",
            doublePinyin = true,
            DoublePinyinScheme.XIAOHE,
            PreeditText.SEPARATOR[0],
        )
        assertEquals("ni", syllable)
        assertNotNull(syllable)
        // 双拼只剩一个键时音节没打完
        assertNull(
            RareChars.singleSyllable(
                "n",
                doublePinyin = true,
                DoublePinyinScheme.XIAOHE,
                PreeditText.SEPARATOR[0],
            ),
        )
    }
}
