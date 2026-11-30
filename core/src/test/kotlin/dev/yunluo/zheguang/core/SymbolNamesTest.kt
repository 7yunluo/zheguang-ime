// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SymbolNamesTest {

    @Test
    fun `英文名按整串编码命中`() {
        assertEquals("σ", SymbolNames.forInput("sigma"))
        assertEquals("Σ", SymbolNames.forInput("Sigma"))
        assertEquals("σ", SymbolNames.forInput("SIGMA"))
        assertEquals("←", SymbolNames.forInput("left"))
        assertEquals("°", SymbolNames.forInput("degree"))
    }

    @Test
    fun `编码只是名字的一部分时不给`() {
        assertNull(SymbolNames.forInput("sig"))
        assertNull(SymbolNames.forInput("lef"))
        assertNull(SymbolNames.forInput(""))
        assertNull(SymbolNames.forInput("左"))
    }

    @Test
    fun `同一个符号的几种写法都能打`() {
        listOf("alpha", "aerfa").forEach { assertEquals("α", SymbolNames.forInput(it), it) }
        listOf("sigma", "xigema").forEach { assertEquals("σ", SymbolNames.forInput(it), it) }
        // 大写不靠 shift：用 daxie 前缀与大写中文名
        listOf("Alpha", "daxiealpha").forEach { assertEquals("Α", SymbolNames.forInput(it), it) }
        listOf("Sigma", "daxiesigma").forEach { assertEquals("Σ", SymbolNames.forInput(it), it) }
        assertEquals("Σ", SymbolNames.forCandidates(listOf("大写西格玛")))
    }

    @Test
    fun `汉字名按候选词面命中`() {
        assertEquals("←", SymbolNames.forCandidates(listOf("做", "左", "作")))
        assertEquals("←", SymbolNames.forCandidates(listOf("左箭头")))
        assertEquals("∞", SymbolNames.forCandidates(listOf("无穷大", "无穷")))
    }

    @Test
    fun `排在往前看的那几条之外就不给`() {
        val far = List(SymbolNames.LOOKAHEAD) { "我" } + listOf("左箭头")
        assertNull(SymbolNames.forCandidates(far))
        assertNull(SymbolNames.forCandidates(emptyList()))
    }

    @Test
    fun `编码与候选取到的符号一致时不会打架`() {
        assertEquals("←", SymbolNames.match("left", listOf("做", "左")))
        assertEquals("←", SymbolNames.match("zuo", listOf("做", "左")))
    }

    @Test
    fun `表里没有空名字空符号与重复名字`() {
        val names = SymbolNames.latinNames + SymbolNames.hanNames
        assertTrue(names.size >= 200, "只有 ${names.size} 个名字")
        names.forEach { name ->
            assertTrue(name.isNotEmpty() && name.none { it.isWhitespace() }, name)
            val symbol = SymbolNames.symbolOf(name).orEmpty()
            assertTrue(symbol.isNotEmpty(), name)
            assertTrue(symbol.none { it == '\t' || it == '\n' }, name)
        }
        assertEquals(names.size, SymbolNames.latinNames.size + SymbolNames.hanNames.size)
    }
}
