// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserWordCodeTest {

    @Test
    fun `全拼把音节直接拼起来`() {
        assertEquals("nihao", UserWordCode.full("ni hao"))
        assertEquals("zhongguo", UserWordCode.full("zhong guo"))
        assertEquals("", UserWordCode.full(""))
    }

    @Test
    fun `双拼按方案编码`() {
        assertEquals("nihc", UserWordCode.double("ni hao", DoublePinyinScheme.XIAOHE))
        assertEquals("nihk", UserWordCode.double("ni hao", DoublePinyinScheme.ZIRANMA))
        assertEquals("nihk", UserWordCode.double("ni hao", DoublePinyinScheme.MICROSOFT))
        assertEquals("vsgo", UserWordCode.double("zhong guo", DoublePinyinScheme.XIAOHE))
    }

    @Test
    fun `没有空格的拼音先切音节再编码`() {
        assertEquals("nihc", UserWordCode.double("nihao", DoublePinyinScheme.XIAOHE))
        assertEquals("bwjk", UserWordCode.double("beijing", DoublePinyinScheme.XIAOHE))
        assertEquals("nihao", UserWordCode.full("nihao"))
    }

    @Test
    fun `九键音节换成数字`() {
        assertEquals("64426", UserWordCode.nineDigits("ni hao"))
        assertEquals("94664486", UserWordCode.nineDigits("zhong guo"))
        assertEquals("", UserWordCode.nineDigits(""))
    }

    @Test
    fun `九键输入串里已确认的音节也换成数字`() {
        assertEquals("64426", UserWordCode.digitsOfNineInput("64426"))
        assertEquals("9426", UserWordCode.digitsOfNineInput("xi'26"))
        assertEquals("94664486", UserWordCode.digitsOfNineInput("zhong'guo"))
        assertNull(UserWordCode.digitsOfNineInput("x1"))
        assertNull(UserWordCode.digitsOfNineInput(""))
    }

    @Test
    fun `音节合法才是拼音`() {
        assertTrue(UserWordCode.validSyllables(listOf("li", "zhi", "yan")))
        assertTrue(UserWordCode.validSyllables(listOf("n")))
        assertTrue(UserWordCode.validSyllables(UserWordCode.syllables("zhe guang shu ru fa")))
        // 英文词与切不开的串不是拼音
        assertFalse(UserWordCode.validSyllables(listOf("hello")))
        assertFalse(UserWordCode.validSyllables(listOf("li", "zhy")))
        assertFalse(UserWordCode.validSyllables(emptyList()))
    }

    @Test
    fun `双拼置顶码包含末音节单声母`() {
        assertEquals(listOf("wuwu", "wuw"), UserWordCode.doubleCodes("wu wu", DoublePinyinScheme.XIAOHE))
        assertEquals(listOf("uihz", "uih"), UserWordCode.doubleCodes("shi hou", DoublePinyinScheme.XIAOHE))
        assertEquals(listOf("uiih", "uii"), UserWordCode.doubleCodes("shi chang", DoublePinyinScheme.XIAOHE))
        assertEquals(listOf("wu"), UserWordCode.doubleCodes("wu", DoublePinyinScheme.XIAOHE))
    }

    @Test
    fun `全拼置顶码包含末音节单声母且避开完整音节碰撞`() {
        assertEquals(listOf("wuwu", "wuw"), UserWordCode.fullCodes("wu wu"))
        assertEquals(listOf("shihou", "shih"), UserWordCode.fullCodes("shi hou"))
        assertEquals(listOf("shichang", "shic", "shich"), UserWordCode.fullCodes("shi chang"))
        // shen + g = sheng（完整音节），不作为单声母码写出
        assertEquals(listOf("shengan"), UserWordCode.fullCodes("shen gan"))
        // 零声母没有声母键，不补单声母码
        assertEquals(listOf("xian"), UserWordCode.fullCodes("xi an"))
        assertEquals(listOf("wu"), UserWordCode.fullCodes("wu"))
    }

    @Test
    fun `模糊音展开双拼与全拼置顶码`() {
        assertEquals(
            listOf("nf"),
            UserWordCode.fuzzyPriorityCodes("nf", fullPinyin = false, DoublePinyinScheme.XIAOHE, emptySet()),
        )
        assertEquals(
            listOf("nf", "ng"),
            UserWordCode.fuzzyPriorityCodes("nf", fullPinyin = false, DoublePinyinScheme.XIAOHE, setOf("eng_en")),
        )
        assertEquals(
            listOf("si", "ui"),
            UserWordCode.fuzzyPriorityCodes("si", fullPinyin = false, DoublePinyinScheme.XIAOHE, setOf("sh_s")),
        )
        assertEquals(
            listOf("nfbunf", "nfbung", "ngbunf", "ngbung"),
            UserWordCode.fuzzyPriorityCodes("nfbunf", fullPinyin = false, DoublePinyinScheme.XIAOHE, setOf("eng_en")),
        )
        assertEquals(
            listOf("ngb", "nfb"),
            UserWordCode.fuzzyPriorityCodes("ngb", fullPinyin = false, DoublePinyinScheme.XIAOHE, setOf("eng_en")),
        )
        assertEquals(
            listOf("nen", "neng"),
            UserWordCode.fuzzyPriorityCodes("nen", fullPinyin = true, DoublePinyinScheme.XIAOHE, setOf("eng_en")),
        )
        assertEquals(
            listOf("shib", "sib"),
            UserWordCode.fuzzyPriorityCodes("shib", fullPinyin = true, DoublePinyinScheme.XIAOHE, setOf("sh_s")),
        )
        assertEquals(
            listOf("xuesheng"),
            UserWordCode.fuzzyPriorityCodes("xvesheng", fullPinyin = true, DoublePinyinScheme.XIAOHE, emptySet()),
        )
        assertEquals(listOf("ju"), UserWordCode.syllables("jv"))
        assertEquals(listOf("xue", "sheng"), UserWordCode.syllables("xvesheng"))
    }
}
