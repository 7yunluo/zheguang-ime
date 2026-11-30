// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YueSyllablesTest {

    @Test
    fun tableLoadsFromResources() {
        assertEquals(729, YueSyllables.all.size)
        assertEquals(YueSyllables.all.toSet(), YueSyllables.set)
        // 纯小写字母、已排序
        assertTrue(YueSyllables.all.all { syllable -> syllable.all { it in 'a'..'z' } })
        assertEquals(YueSyllables.all.sorted(), YueSyllables.all)
    }

    @Test
    fun splitCutsLongestSyllableFirst() {
        assertEquals(listOf("nei", "hou"), YueSyllables.split("neihou"))
        assertEquals(listOf("nei"), YueSyllables.split("nei"))
        // m / ng 这种没有韵母的音节
        assertEquals(listOf("m", "goi"), YueSyllables.split("mgoi"))
        assertEquals(listOf("ngo"), YueSyllables.split("ngo"))
        assertEquals(listOf("ng"), YueSyllables.split("ng"))
        // aa 这种长音节不会被切成 a + a
        assertEquals(listOf("aa"), YueSyllables.split("aa"))
        assertEquals(listOf("aai", "nei"), YueSyllables.split("aainei"))
        // 大小写照切
        assertEquals(listOf("nei", "hou"), YueSyllables.split("NEIHOU"))
    }

    @Test
    fun splitRejectsWhatItCannotCut() {
        assertNull(YueSyllables.split(""))
        assertNull(YueSyllables.split("nei hou"))
        assertNull(YueSyllables.split("nei'hou"))
        assertNull(YueSyllables.split("nei5"))
        // 有音节开头后面接不上
        assertNull(YueSyllables.split("neib"))
    }

    @Test
    fun toneDigitAndStrip() {
        assertEquals(5, YueSyllables.toneDigitOf("nei5"))
        assertEquals(4, YueSyllables.toneDigitOf("jyut4"))
        assertEquals(0, YueSyllables.toneDigitOf("nei"))
        assertEquals("nei", YueSyllables.stripTone("nei5"))
        assertEquals("nei", YueSyllables.stripTone("nei"))
    }

    @Test
    fun inputCodeReplacesToneWithKeys() {
        // 声调按键位换算：1→v 2→x 3→q 4→vv 5→xx 6→qq
        assertEquals("neixx houx", YueSyllables.inputCodeOf("nei5 hou2"))
        assertEquals("neiv", YueSyllables.inputCodeOf("nei1"))
        assertEquals("neix", YueSyllables.inputCodeOf("nei2"))
        assertEquals("neiq", YueSyllables.inputCodeOf("nei3"))
        assertEquals("neivv", YueSyllables.inputCodeOf("nei4"))
        assertEquals("neixx", YueSyllables.inputCodeOf("nei5"))
        assertEquals("neiqq", YueSyllables.inputCodeOf("nei6"))
        // 不带声调的原样保留
        assertEquals("nei hou", YueSyllables.inputCodeOf("nei hou"))
        // 音节内的 ' 分隔符留着
        assertEquals("neixx'hou", YueSyllables.inputCodeOf("nei5'hou"))
    }

    @Test
    fun syllableCountReadsInputCodes() {
        assertEquals(1, YueSyllables.syllableCountOf("nei"))
        assertEquals(2, YueSyllables.syllableCountOf("neihou"))
        assertEquals(2, YueSyllables.syllableCountOf("nei'hou"))
        assertEquals(2, YueSyllables.syllableCountOf("neiv'hou"))
        assertEquals(2, YueSyllables.syllableCountOf("neiv hou"))
        assertEquals(2, YueSyllables.syllableCountOf("nei5hou2"))
        assertEquals(1, YueSyllables.syllableCountOf("mv"))
        assertEquals(2, YueSyllables.syllableCountOf("mgoi"))
        assertEquals(0, YueSyllables.syllableCountOf(""))
        assertEquals(0, YueSyllables.syllableCountOf("xyz"))
        assertEquals(0, YueSyllables.syllableCountOf("neib"))
    }

    @Test
    fun boundarySyllablesAreInTheTable() {
        val boundary = listOf(
            "a", "e", "m", "o", "ng",
            "aa", "aai", "aau", "aam", "aan", "aang", "aap", "aat", "aak",
            "et", "goe", "goek", "goeng", "hoeng",
            "jyu", "jyun", "jyut", "syu", "syut", "ceot",
            "gwaang", "kwaang", "gwaa", "kwaa",
        )
        assertEquals(29, boundary.size)
        for (syllable in boundary) {
            assertTrue(syllable in YueSyllables.set, "音节表里缺 $syllable")
            assertEquals(listOf(syllable), YueSyllables.split(syllable), "切不开 $syllable")
        }
    }
}
