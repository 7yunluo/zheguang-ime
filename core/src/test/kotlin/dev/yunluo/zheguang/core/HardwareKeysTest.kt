// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class HardwareKeysTest {

    private val idle = HardwareKeyState(HardwareLanguage.CHINESE, composing = false)
    private val typing = HardwareKeyState(HardwareLanguage.CHINESE, composing = true)

    private fun char(c: Char, state: HardwareKeyState) = HardwareKeys.route(HardwareKey.CHAR, c, state)

    @Test
    fun `english passes every key through except language switch`() {
        val english = HardwareKeyState(HardwareLanguage.ENGLISH, composing = false)
        assertEquals(HardwareAction.PassThrough, char('a', english))
        assertEquals(HardwareAction.PassThrough, HardwareKeys.route(HardwareKey.SPACE, ' ', english))
        assertEquals(
            HardwareAction.CycleLanguage,
            HardwareKeys.route(HardwareKey.LANGUAGE_SWITCH, '\u0000', english),
        )
    }

    @Test
    fun `idle chinese composes lowercase and leaves the rest to the app`() {
        assertEquals(HardwareAction.Compose('n'), char('n', idle))
        assertEquals(HardwareAction.PassThrough, char('N', idle))
        assertEquals(HardwareAction.PassThrough, char('3', idle))
        assertEquals(HardwareAction.Punctuation(','), char(',', idle))
        for (key in listOf(HardwareKey.SPACE, HardwareKey.ENTER, HardwareKey.BACKSPACE, HardwareKey.LEFT)) {
            assertEquals(HardwareAction.PassThrough, HardwareKeys.route(key, '\u0000', idle))
        }
    }

    @Test
    fun `composing keys drive the candidate bar`() {
        assertEquals(HardwareAction.Select(0), char('1', typing))
        assertEquals(HardwareAction.Select(8), char('9', typing))
        assertEquals(HardwareAction.Consume, char('0', typing))
        assertEquals(HardwareAction.Page(-1), char('-', typing))
        assertEquals(HardwareAction.Page(1), char('=', typing))
        assertEquals(HardwareAction.Separator, char('\'', typing))
        assertEquals(HardwareAction.CommitThenChar('A'), char('A', typing))
        assertEquals(HardwareAction.CommitThenChar('.'), char('.', typing))
        assertEquals(HardwareAction.CommitHighlighted, HardwareKeys.route(HardwareKey.SPACE, ' ', typing))
        assertEquals(HardwareAction.Return, HardwareKeys.route(HardwareKey.ENTER, '\u0000', typing))
        assertEquals(HardwareAction.Cancel, HardwareKeys.route(HardwareKey.ESCAPE, '\u0000', typing))
        assertEquals(HardwareAction.MoveHighlight(1), HardwareKeys.route(HardwareKey.RIGHT, '\u0000', typing))
        assertEquals(
            HardwareAction.MoveHighlight(-1),
            HardwareKeys.route(HardwareKey.TAB, '\u0000', typing, shift = true),
        )
        assertEquals(HardwareAction.Page(1), HardwareKeys.route(HardwareKey.PAGE_DOWN, '\u0000', typing))
        assertEquals(HardwareAction.Consume, HardwareKeys.route(HardwareKey.OTHER, '\u0000', typing))
    }

    @Test
    fun `semicolon is code only for schemes that use it`() {
        assertEquals(HardwareAction.CommitThenChar(';'), char(';', typing))
        assertEquals(HardwareAction.Compose(';'), char(';', typing.copy(semicolonInCode = true)))
        assertEquals(HardwareAction.Punctuation(';'), char(';', idle.copy(semicolonInCode = true)))
    }

    @Test
    fun `japanese uses dash as long vowel and space to convert`() {
        val japanese = HardwareKeyState(HardwareLanguage.JAPANESE, composing = true)
        assertEquals(HardwareAction.Compose('-'), char('-', japanese))
        assertEquals(HardwareAction.CommitThenChar('\''), char('\'', japanese))
        assertEquals(HardwareAction.JapaneseConvert, HardwareKeys.route(HardwareKey.SPACE, ' ', japanese))
    }

    @Test
    fun `chinese punctuation follows desktop habits`() {
        val none = HardwareKeys.QuoteState()
        assertEquals("，", HardwareKeys.punctuation(',', false, false, none).first)
        assertEquals("、", HardwareKeys.punctuation('\\', false, false, none).first)
        assertEquals("……", HardwareKeys.punctuation('^', false, false, none).first)
        assertEquals("——", HardwareKeys.punctuation('_', false, false, none).first)
        assertEquals("￥", HardwareKeys.punctuation('$', false, false, none).first)
        assertEquals("@", HardwareKeys.punctuation('@', false, false, none).first)
        assertEquals("、", HardwareKeys.punctuation(',', true, false, none).first)
        assertEquals("\\", HardwareKeys.punctuation('\\', true, false, none).first)
    }

    @Test
    fun `dot after a digit stays half width`() {
        val none = HardwareKeys.QuoteState()
        assertEquals(".", HardwareKeys.punctuation('.', false, true, none).first)
        assertEquals(",", HardwareKeys.punctuation(',', false, true, none).first)
        assertEquals("？", HardwareKeys.punctuation('?', false, true, none).first)
    }

    @Test
    fun `quotes alternate between opening and closing`() {
        var state = HardwareKeys.QuoteState()
        val out = buildList {
            repeat(2) {
                val (text, next) = HardwareKeys.punctuation('"', false, false, state)
                add(text)
                state = next
            }
            val (single, next) = HardwareKeys.punctuation('\'', false, false, state)
            add(single)
            state = next
        }
        assertEquals(listOf("“", "”", "‘"), out)
        assertEquals(HardwareKeys.QuoteState(double = false, single = true), state)
    }

    @Test
    fun `shape codes win over candidate selection`() {
        // 注音的大千键位里有数字与 , . ; / -：组字时它们都是编码，不是「选第几个候选」
        val zhuyin = HardwareKeyState(HardwareLanguage.CHINESE, composing = true, codeAlphabet = "1qaz2wsxedcrfv5tgbyhnujm8ik,9ol.0p;/-6347")
        assertEquals(HardwareAction.Compose('1'), char('1', zhuyin))
        assertEquals(HardwareAction.Compose(','), char(',', zhuyin))
        assertEquals(HardwareAction.Compose('6'), char('6', zhuyin))
        // 表外的键照旧：空格上屏、回车交还应用
        assertEquals(HardwareAction.CommitHighlighted, HardwareKeys.route(HardwareKey.SPACE, ' ', zhuyin))
        // 拼音（表为空）不变：数字还是选候选
        assertEquals(HardwareAction.Select(0), char('1', typing))
    }

    @Test
    fun `stroke and cangjie letters start composition from idle`() {
        val stroke = HardwareKeyState(HardwareLanguage.CHINESE, composing = false, codeAlphabet = "hspnz*")
        assertEquals(HardwareAction.Compose('h'), char('h', stroke))
        assertEquals(HardwareAction.Compose('*'), char('*', stroke))
        val zhuyinIdle = HardwareKeyState(HardwareLanguage.CHINESE, composing = false, codeAlphabet = "18")
        assertEquals(HardwareAction.Compose('1'), char('1', zhuyinIdle))
    }
}
