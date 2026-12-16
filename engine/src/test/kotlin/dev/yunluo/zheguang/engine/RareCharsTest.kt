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
    fun `生僻字表与主词库互补且不再漏收常用字表外的黑洞字`() {
        val yue = RareChars.charsOf("yue").toSet()
        assertTrue(yue.isNotEmpty())
        // 主词库已收录的单字读音不重复进入生僻字表
        for (inDict in listOf("月", "越", "约", "玥", "钺", "樾", "岄")) {
            assertFalse(inDict in yue, "$inDict 已在主词库 yue 下，不该重复出现在生僻字表")
        }
        // 曾因 common_chars.txt 错位落空、主词库未收录的字现在可由生僻字表兜底
        assertTrue("拚" in RareChars.charsOf("pan") || "拚" in RareChars.charsOf("pin"))
        assertTrue("揹" in RareChars.charsOf("bei"))
        assertTrue("菓" in RareChars.charsOf("guo"))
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
        assertEquals("lue", syllable("lue"))
        assertEquals("nue", syllable("nue"))
        assertEquals("nun", syllable("nun"))
        assertEquals("hng", syllable("hng"))
        assertEquals(RareChars.charsOf("ju"), RareChars.charsOf("jv"))
        assertEquals(RareChars.charsOf("xue"), RareChars.charsOf("xve"))
        assertTrue(RareChars.charsOf("lue").isNotEmpty())
        assertEquals(RareChars.charsOf("lve"), RareChars.charsOf("lue"))
        assertTrue(RareChars.charsOf("nue").isNotEmpty())
        assertEquals(RareChars.charsOf("nve"), RareChars.charsOf("nue"))
        assertTrue("媆" in RareChars.charsOf("nun"))
        assertTrue("哼" in RareChars.charsOf("hng"))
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
