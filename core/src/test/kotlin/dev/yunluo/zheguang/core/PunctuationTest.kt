// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class PunctuationTest {

    @Test
    fun `中文输入转中文标点`() {
        assertEquals("， 。 ？ ！ ： ； 、…（）【】《》", Punctuation.convert(", . ? ! : ; 、…()[]<>", true))
        assertEquals("…", Punctuation.convert("...", true))
    }

    @Test
    fun `英文输入转英文标点`() {
        assertEquals(", . ? ! : ; ,...... ( ) [ ] < >", Punctuation.convert("， 。 ？ ！ ： ； 、…… （ ） 【 】 《 》", false))
        assertEquals("......", Punctuation.convert("……", false))
    }

    @Test
    fun `日语输入转日文标点`() {
        assertEquals(
            "、 。 ？ ！ ： ； 、…（）【】《》",
            Punctuation.convert(", . ? ! : ; 、…()[]<>", false, true),
        )
    }

    @Test
    fun `底行逗号句号跟随语言显示`() {
        fun labels(chinese: Boolean): Pair<String, String> {
            val row = KeyboardLayouts.qwerty(chinese = chinese, showToolbar = false).rows.last()
            return row.first { it.action == KeyAction.COMMA }.label to
                row.first { it.action == KeyAction.PERIOD }.label
        }
        assertEquals("，" to "。", labels(true))
        assertEquals("," to ".", labels(false))
        val japanese = KeyboardLayouts.qwerty(chinese = false, japanese = true, showToolbar = false).rows.last()
        assertEquals("、" to "。", japanese.first { it.action == KeyAction.COMMA }.label to
            japanese.first { it.action == KeyAction.PERIOD }.label)
        assertEquals("日", japanese.first { it.action == KeyAction.LANGUAGE }.label)
    }

    @Test
    fun `字母和数字不变`() {
        assertEquals("abc123", Punctuation.convert("abc123", true))
        assertEquals("abc123", Punctuation.convert("abc123", false))
    }

    @Test
    fun `没有中文对应的符号保持原样`() {
        assertEquals("@#$%&*+-=/\\|～", Punctuation.convert("@#$%&*+-=/\\|~", true))
    }
}
