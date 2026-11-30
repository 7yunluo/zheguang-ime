// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyllableSegmenterTest {

    private val segmenter = PinyinSegmenter(Syllables.ALL)

    @Test
    fun syllableTableHas411Entries() {
        assertEquals(411, Syllables.BASE.size)
        assertEquals(Syllables.BASE.size + Syllables.EXTRA.size, Syllables.ALL.size)
    }

    @Test
    fun segmentsCommonWords() {
        assertEquals(listOf("ni", "hao"), segmenter.segment("nihao"))
        assertEquals(listOf("wo", "men"), segmenter.segment("women"))
        assertEquals(listOf("ming", "tian"), segmenter.segment("mingtian"))
        assertEquals(listOf("xian", "zai"), segmenter.segment("xianzai"))
    }

    @Test
    fun keepsAmbiguousSplitsInCandidates() {
        val splits = segmenter.segmentAll("xian", 8).map { it.syllables }
        assertTrue(splits.any { it == listOf("xian") })
        assertTrue(splits.any { it == listOf("xi", "an") })
    }

    @Test
    fun rejectsInvalidInput() {
        assertNull(segmenter.segment("abc"))
        assertNull(segmenter.segment(""))
    }

    @Test
    fun splitBacktracksPastLongerSyllable() {
        assertEquals(PinyinSegmenter.Split(listOf("xin", "guan"), ""), segmenter.split("xinguan"))
        assertEquals(PinyinSegmenter.Split(listOf("jian", "guan"), ""), segmenter.split("jianguan"))
        assertEquals(PinyinSegmenter.Split(listOf("wen", "guan"), ""), segmenter.split("wenguan"))
        assertEquals(PinyinSegmenter.Split(listOf("di", "er"), ""), segmenter.split("dier"))
        assertEquals(PinyinSegmenter.Split(listOf("xian"), ""), segmenter.split("xian"))
        assertEquals(PinyinSegmenter.Split(listOf("a"), ""), segmenter.split("a"))
        assertEquals(PinyinSegmenter.Split(emptyList(), ""), segmenter.split(""))
    }

    @Test
    fun splitKeepsUnbreakableRest() {
        assertEquals(PinyinSegmenter.Split(listOf("ni", "ha"), "p"), segmenter.split("nihap"))
        assertEquals(PinyinSegmenter.Split(listOf("ni"), "h"), segmenter.split("nih"))
        assertEquals(PinyinSegmenter.Split(emptyList(), "ws"), segmenter.split("ws"))
    }
}
