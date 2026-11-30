// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FormulaCalcTest {

    @Test
    fun `four operations follow precedence`() {
        assertEquals("=2", FormulaCalc.preview("1+1"))
        assertEquals("=7", FormulaCalc.preview("1+2*3"))
        assertEquals("=2.5", FormulaCalc.preview("10/4"))
        assertEquals("=46", FormulaCalc.preview("12+34"))
    }

    @Test
    fun `trailing equals sign shows the bare result`() {
        assertEquals("46", FormulaCalc.preview("12+34="))
        assertEquals("46", FormulaCalc.preview("12+34＝"))
        assertEquals("46", FormulaCalc.preview("12+34 ="))
        assertEquals("3", FormulaCalc.preview("1+2="))
        assertEquals("20", FormulaCalc.preview("200×10%="))
    }

    @Test
    fun `only the text right before the cursor counts`() {
        assertEquals("=46", FormulaCalc.preview("上一个 4+5 就是 12+34"))
        assertEquals("=15", FormulaCalc.preview("1+2=3×5"))
        assertEquals("=46", FormulaCalc.preview("总价 12+34"))
        assertNull(FormulaCalc.preview("12+34 的答案"))
    }

    @Test
    fun `lone numbers and broken formulas give nothing`() {
        assertNull(FormulaCalc.preview("123"))
        assertNull(FormulaCalc.preview("合计：123"))
        assertNull(FormulaCalc.preview(""))
        assertNull(FormulaCalc.preview("1+"))
        assertNull(FormulaCalc.preview("（1+2"))
        assertNull(FormulaCalc.preview("abc"))
        assertNull(FormulaCalc.preview("="))
        assertNull(FormulaCalc.preview("123="))
        assertNull(FormulaCalc.preview("12+34=46"))
    }

    @Test
    fun `signed numbers alone are not formulas`() {
        assertNull(FormulaCalc.preview("-5"))
        assertNull(FormulaCalc.preview("+5"))
        assertNull(FormulaCalc.preview("(-5)"))
        // 负号前有空格，括号仍然是括号，不是「左边有操作数的减号」
        assertNull(FormulaCalc.preview("( -5)"))
        assertNull(FormulaCalc.preview("( - 5)"))
        assertNull(FormulaCalc.preview("-5="))
        // 有前一个操作数时才是减法 / 二元运算
        assertEquals("=3", FormulaCalc.preview("8-5"))
        assertEquals("=3", FormulaCalc.preview("8 - 5"))
        assertEquals("=5", FormulaCalc.preview("3--2"))
        assertEquals("=0.5", FormulaCalc.preview("2^-1"))
    }

    @Test
    fun `fragments inside words are rejected`() {
        assertNull(FormulaCalc.preview("v1.2"))
        assertNull(FormulaCalc.preview("1e3+1"))
        assertNull(FormulaCalc.preview("abc12+3"))
    }

    @Test
    fun `full width operators and symbols`() {
        assertEquals("=46", FormulaCalc.preview("12＋34"))
        assertEquals("=8", FormulaCalc.preview("（1＋3）×2"))
        assertEquals("=3", FormulaCalc.preview("9÷3"))
        assertEquals("=1024", FormulaCalc.preview("2＾10"))
    }

    @Test
    fun `percent at the end is a percentage`() {
        assertEquals("=0.5", FormulaCalc.preview("50%"))
        assertEquals("=20", FormulaCalc.preview("200×10%"))
        assertEquals("=1.5", FormulaCalc.preview("1+50%"))
    }

    @Test
    fun `percent between operands stays modulo`() {
        assertEquals("=5", FormulaCalc.preview("19%7"))
    }

    @Test
    fun `spaces inside the formula are allowed`() {
        assertEquals("=15", FormulaCalc.preview("12 +  3"))
        assertEquals("=15", FormulaCalc.preview("12 +  3 "))
    }

    @Test
    fun `division by zero and other failures give nothing`() {
        assertNull(FormulaCalc.preview("1/0"))
        assertNull(FormulaCalc.preview("1/0="))
        assertNull(FormulaCalc.evaluate("1/0"))
        assertNull(FormulaCalc.evaluate(""))
        assertNull(FormulaCalc.evaluate("1+"))
    }

    @Test
    fun `results keep twelve significant digits`() {
        assertEquals("33.3333333333", FormulaCalc.format(100.0 / 3))
        assertEquals("0.3", FormulaCalc.format(0.1 + 0.2))
        assertEquals("2.5", FormulaCalc.format(10.0 / 4))
        assertEquals("100", FormulaCalc.format(100.0))
        assertEquals("0", FormulaCalc.format(-0.0))
        assertEquals("100000000000000000", FormulaCalc.format(1.0E17))
    }

    @Test
    fun `truncated text never starts mid formula`() {
        val terms = (1..40).joinToString("+") { "1" }
        assertEquals("=40", FormulaCalc.preview(terms))
        assertNull(FormulaCalc.preview(terms.takeLast(FormulaCalc.MAX_SCAN), truncated = true))
        assertEquals("=46", FormulaCalc.preview("合计12+34", truncated = true))
    }

    @Test
    fun `formula reports the matched text and whether it ends with equals`() {
        val plain = assertNotNull(FormulaCalc.trailing("合计 12+34"))
        assertEquals("12+34", plain.text)
        assertEquals(46.0, plain.value)
        assertFalse(plain.afterEquals)
        assertEquals("=46", plain.display)

        val withEquals = assertNotNull(FormulaCalc.trailing("合计 12+34="))
        assertEquals("12+34", withEquals.text)
        assertEquals(46.0, withEquals.value)
        assertTrue(withEquals.afterEquals)
        assertEquals("46", withEquals.display)
    }

    @Test
    fun `time and thousand separators are not formulas`() {
        // 往前紧挨着 , : / 的数字属于同一个记号（时间、千分位、分数），不当独立算式
        assertNull(FormulaCalc.preview("12:30+1"))
        assertNull(FormulaCalc.preview("1,000+2"))
        assertNull(FormulaCalc.preview("a/b+1"))
        // 中文标点与空白仍然是边界
        assertEquals("=3", FormulaCalc.preview("时间：1+2"))
    }
}
