// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JapaneseRomajiTest {

    @Test
    fun `basic gojuon`() {
        assertEquals("あいうえお", JapaneseRomaji.toKana("aiueo"))
        assertEquals("かきくけこ", JapaneseRomaji.toKana("kakikukeko"))
        assertEquals("しちつふ", JapaneseRomaji.toKana("shichitsufu"))
    }

    @Test
    fun `youon and special sounds`() {
        assertEquals("きゃしゃちゃじゃ", JapaneseRomaji.toKana("kyashachaja"))
        assertEquals("ふぁふぃふぇふぉ", JapaneseRomaji.toKana("fafifefo"))
    }

    @Test
    fun `hatsuon and sokuon`() {
        assertEquals("こんにちは", JapaneseRomaji.toKana("konnichiha"))
        assertEquals("こん", JapaneseRomaji.toKana("konn"))
        assertEquals("ん", JapaneseRomaji.toKana("nn"))
        assertEquals("がっこう", JapaneseRomaji.toKana("gakkou"))
        assertEquals("きって", JapaneseRomaji.toKana("kitte"))
        assertEquals("ちょっと", JapaneseRomaji.toKana("chotto"))
        assertEquals("しんじゅく", JapaneseRomaji.toKana("shinjuku"))
        assertEquals("せんぱい", JapaneseRomaji.toKana("senpai"))
    }

    @Test
    fun `pending romaji stays raw`() {
        assertEquals("かk", JapaneseRomaji.toKana("kak"))
        assertEquals("k", JapaneseRomaji.toKana("k"))
    }

    @Test
    fun `candidates and katakana`() {
        assertEquals(listOf("か", "カ"), JapaneseRomaji.candidates("ka"))
        assertEquals(listOf("かんじ", "カンジ"), JapaneseRomaji.candidates("kanji"))
        assertTrue(JapaneseRomaji.candidates("k").isEmpty())
        assertEquals("コンニチハ", JapaneseRomaji.toKatakana("こんにちは"))
    }

    @Test
    fun `archaic kana`() {
        assertEquals("ゐ", JapaneseRomaji.toKana("wyi"))
        assertEquals("ゑ", JapaneseRomaji.toKana("wye"))
        assertEquals(listOf("ゐ", "ヰ"), JapaneseRomaji.candidates("wyi"))
        assertEquals(listOf("ゑ", "ヱ"), JapaneseRomaji.candidates("wye"))
        assertEquals("ゕ", JapaneseRomaji.toKana("xka"))
        assertEquals("ゖ", JapaneseRomaji.toKana("xke"))
        assertEquals(listOf("ゕ", "ヵ"), JapaneseRomaji.candidates("xka"))
        assertEquals(listOf("ゖ", "ヶ"), JapaneseRomaji.candidates("xke"))
    }

    @Test
    fun `unreadable romaji yields no kana candidate`() {
        assertTrue(JapaneseRomaji.candidates("zya").isEmpty())
        assertTrue(JapaneseRomaji.candidates("z").isEmpty())
    }

    @Test
    fun `uppercase romaji forces katakana`() {
        assertTrue(JapaneseRomaji.forcingKatakana("KA"))
        assertTrue(!JapaneseRomaji.forcingKatakana("ka"))
        assertEquals("カンジ", JapaneseRomaji.kanaOf("KANJI"))
        assertEquals("かんじ", JapaneseRomaji.kanaOf("kanji"))
        assertEquals(listOf("カ"), JapaneseRomaji.candidates("ka".uppercase()))
        assertEquals(listOf("か", "カ"), JapaneseRomaji.candidates("ka"))
    }

    @Test
    fun `kana reading of a candidate matches in either case`() {
        assertEquals("ha", JapaneseRomaji.remainingInput(listOf("キミ"), "kimiha"))
        assertEquals("HA", JapaneseRomaji.remainingInput(listOf("キミ"), "KIMIHA"))
        assertEquals("カ", JapaneseRomaji.toKatakana("か"))
        assertEquals("きみ", JapaneseRomaji.toHiragana("キミ"))
        assertEquals("ゝ", JapaneseRomaji.toHiragana("ヽ"))
    }

    @Test
    fun `partial reading leaves remainder`() {
        assertEquals("ha", JapaneseRomaji.remainingInput(listOf("きみ"), "kimiha"))
        assertEquals("j", JapaneseRomaji.remainingInput(listOf("かん"), "kanj"))
        assertEquals(null, JapaneseRomaji.remainingInput(listOf("きみ"), "kimi"))
    }

    @Test
    fun `backspace removes one kana unit`() {
        assertEquals("ka", JapaneseRomaji.dropLastKana("kan"))
        assertEquals("kan", JapaneseRomaji.dropLastKana("kanji"))
        assertEquals("", JapaneseRomaji.dropLastKana("ka"))
        assertEquals("ka", JapaneseRomaji.dropLastKana("kak"))
    }
}
