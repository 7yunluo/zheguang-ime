// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QuickPunctuationTest {

    @Test
    fun `defaults cover every letter key`() {
        val spec = KeyboardLayouts.qwerty(showToolbar = false)
        val letters = spec.rows.flatten().filter { it.action == KeyAction.TEXT && it.text.length == 1 }
        assertTrue(letters.size >= 26)
        letters.forEach { key ->
            assertEquals(QuickPunctuation.defaults[key.text[0]], key.swipeUp)
            assertEquals(key.swipeUp, key.hint)
        }
    }

    @Test
    fun `default table follows the shipped keyboard rows`() {
        assertEquals(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            QuickPunctuation.rows[0].map { QuickPunctuation.defaults.getValue(it) },
        )
        assertEquals(
            listOf("~", "!", "@", "%", "‘", "“", "”", "’", "?"),
            QuickPunctuation.rows[1].map { QuickPunctuation.defaults.getValue(it) },
        )
        assertEquals(
            listOf("(", ")", "-", "_", ":", ";", "/"),
            QuickPunctuation.rows[2].map { QuickPunctuation.defaults.getValue(it) },
        )
    }

    @Test
    fun `custom value replaces the default`() {
        val spec = KeyboardLayouts.qwerty(
            showToolbar = false,
            punctuation = QuickPunctuation.defaults + ('q' to "，"),
        )
        val first = spec.rows.first().first()
        assertEquals("，", first.swipeUp)
        assertEquals("，", first.hint)
        assertEquals("2", spec.rows.first()[1].swipeUp)
    }

    @Test
    fun `empty value turns the flick off`() {
        val spec = KeyboardLayouts.qwerty(showToolbar = false, punctuation = QuickPunctuation.defaults + ('q' to ""))
        assertEquals("", spec.rows.first().first().swipeUp)
    }

    @Test
    fun `parse keeps known keys only`() {
        val parsed = QuickPunctuation.parse("a=，\nb=x\nzz=!\nbad")
        assertEquals(mapOf('a' to "，", 'b' to "x"), parsed)
    }

    @Test
    fun `encode then parse round trips`() {
        val values = mapOf('q' to "？", 'w' to "", 'm' to "……")
        val raw = QuickPunctuation.encode(values)
        assertEquals(values, QuickPunctuation.parse(raw))
    }

    @Test
    fun `resolve merges custom on defaults`() {
        val resolved = QuickPunctuation.resolve("q=？")
        assertEquals("？", resolved['q'])
        assertEquals(QuickPunctuation.defaults['w'], resolved['w'])
        assertEquals(QuickPunctuation.defaults, QuickPunctuation.resolve(""))
    }

    @Test
    fun `normalize drops newlines and extra length`() {
        assertEquals("，。", QuickPunctuation.normalize("，\n。"))
        assertEquals(QuickPunctuation.MAX_LENGTH, QuickPunctuation.normalize("12345").length)
    }

    @Test
    fun `normalize cuts by character and keeps emoji whole`() {
        val two = "😀😀"
        assertEquals(two, QuickPunctuation.normalize(two))
        val four = two + two
        val cut = QuickPunctuation.normalize(four)
        assertEquals("😀😀😀", cut)
        assertEquals(QuickPunctuation.MAX_LENGTH, cut.codePointCount(0, cut.length))
    }

    @Test
    fun `nine key left column is a punctuation slot`() {
        val spec = KeyboardLayouts.nineKey(showToolbar = false)
        val slots = spec.rows.flatten().filter { it.action == KeyAction.QUICK_PUNCT }
        assertEquals(3, slots.size)
        slots.forEach { assertEquals("", it.text) }
    }

    @Test
    fun `number pad left column is a symbol strip slot`() {
        val spec = KeyboardLayouts.numberPad()
        val slots = spec.rows.flatten().filter { it.action == KeyAction.QUICK_PUNCT }
        assertEquals(3, slots.size)
        slots.forEach { assertEquals("", it.text) }
        val nine = KeyboardLayouts.nineKey(showToolbar = false).rows.flatten()
            .first { it.action == KeyAction.QUICK_PUNCT }
        assertEquals(nine.weight, slots.first().weight)
    }

    @Test
    fun `numpad strip falls back to math symbols`() {
        assertTrue("+" in QuickPunctuation.numpadDefaults)
        assertTrue("×" in QuickPunctuation.numpadDefaults)
        assertEquals(QuickPunctuation.numpadDefaults, QuickPunctuation.resolveNumpad(""))
        val values = listOf("+", "×", "％")
        assertEquals(values, QuickPunctuation.resolveNumpad(QuickPunctuation.encodeStrip(values)))
    }

    @Test
    fun `符号条的增删改一次只动一项`() {
        val entries = listOf("+", "-", "×")
        assertEquals(listOf("+", "÷", "×"), QuickPunctuation.editStripItem(entries, 1, "÷"))
        assertEquals(null, QuickPunctuation.editStripItem(entries, 3, "÷"))
        assertEquals(listOf("+", "-", "×", "÷"), QuickPunctuation.appendStripItem(entries, "÷"))
        assertEquals(null, QuickPunctuation.appendStripItem(entries, ""))
        assertEquals(listOf("-", "×", "+"), QuickPunctuation.moveStripItem(entries, 0, 2))
        assertEquals(null, QuickPunctuation.moveStripItem(entries, 0, 0))
        assertEquals(listOf("+", "×"), QuickPunctuation.removeStripItem(entries, 1))
        assertEquals(null, QuickPunctuation.removeStripItem(listOf("+"), 0))
        assertEquals(null, QuickPunctuation.removeStripItem(entries, 5))
    }

    @Test
    fun `符号条加满后不再接受新项`() {
        val full = (0 until QuickPunctuation.STRIP_MAX_ITEMS).map { it.toString() }
        assertEquals(null, QuickPunctuation.appendStripItem(full, "新"))
        assertEquals(QuickPunctuation.STRIP_MAX_ITEMS, QuickPunctuation.parseStrip(QuickPunctuation.encodeStrip(full)).size)
    }

    @Test
    fun `nine list round trips and falls back to defaults`() {
        val values = listOf("，", "！", "……")
        assertEquals(values, QuickPunctuation.parseStrip(QuickPunctuation.encodeStrip(values)))
        assertEquals(QuickPunctuation.nineDefaults, QuickPunctuation.resolveNine(""))
        assertEquals(values, QuickPunctuation.resolveNine(QuickPunctuation.encodeStrip(values)))
    }

    @Test
    fun `nine list drops blank lines and caps the size`() {
        assertEquals(listOf("，", "。"), QuickPunctuation.parseStrip("，\n\n。\n"))
        val many = (1..20).map { "，" }
        assertEquals(QuickPunctuation.STRIP_MAX_ITEMS, QuickPunctuation.parseStrip(QuickPunctuation.encodeStrip(many)).size)
    }

    @Test
    fun `nine list keeps cleared items`() {
        val values = listOf("，", "", "？")
        assertEquals(values, QuickPunctuation.parseStrip(QuickPunctuation.encodeStrip(values)))
        assertEquals(values, QuickPunctuation.resolveNine(QuickPunctuation.encodeStrip(values)))
    }

    @Test
    fun `nine list with only a cleared item is still configured`() {
        val raw = QuickPunctuation.encodeStrip(listOf(""))
        assertTrue(raw.isNotEmpty())
        assertEquals(listOf(""), QuickPunctuation.parseStrip(raw))
        assertEquals(listOf(""), QuickPunctuation.resolveNine(raw))
        assertEquals("", QuickPunctuation.encodeStrip(emptyList()))
    }

    @Test
    fun `触发方式决定字母键上滑还是下滑，关闭时键上不显示标点`() {
        fun keyQ(swipe: QuickPunctuation.Swipe) = KeyboardLayouts.qwerty(showToolbar = false, punctuationSwipe = swipe)
            .rows.flatten().first { it.text == "q" }
        keyQ(QuickPunctuation.Swipe.UP).let {
            assertEquals("1", it.hint)
            assertEquals("1", it.swipeUp)
            assertEquals("", it.swipeDown)
        }
        keyQ(QuickPunctuation.Swipe.DOWN).let {
            assertEquals("1", it.hint)
            assertEquals("", it.swipeUp)
            assertEquals("1", it.swipeDown)
        }
        keyQ(QuickPunctuation.Swipe.OFF).let {
            assertEquals("1", it.hint)
            assertEquals("", it.swipeUp)
            assertEquals("", it.swipeDown)
        }
        assertEquals(QuickPunctuation.Swipe.UP, QuickPunctuation.Swipe.of(null))
        assertEquals(QuickPunctuation.Swipe.DOWN, QuickPunctuation.Swipe.of("down"))
    }

    @Test
    fun `触发距离夹在可调范围里，坏值回落出厂值`() {
        assertEquals(1f, QuickPunctuation.FLICK_RATIO_DEFAULT)
        assertEquals(QuickPunctuation.FLICK_RATIO_DEFAULT, QuickPunctuation.flickRatio(QuickPunctuation.FLICK_RATIO_DEFAULT))
        assertEquals(QuickPunctuation.FLICK_RATIO_MIN, QuickPunctuation.flickRatio(0.05f))
        assertEquals(QuickPunctuation.FLICK_RATIO_MAX, QuickPunctuation.flickRatio(3f))
        assertEquals(QuickPunctuation.FLICK_RATIO_DEFAULT, QuickPunctuation.flickRatio(Float.NaN))
        assertEquals(1.2f, QuickPunctuation.flickRatio(1.2f))
    }
}
