// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FuzzyPinyinRulesTest {

    @Test
    fun defaultIsNoRule() {
        assertTrue(FuzzyPinyinRules.DEFAULT_IDS.isEmpty())
    }

    @Test
    fun idsAreUnique() {
        assertEquals(FuzzyPinyinRules.ALL.size, FuzzyPinyinRules.ALL.map { it.id }.toSet().size)
        assertEquals(13, FuzzyPinyinRules.ALL.size)
    }

    @Test
    fun normalizeKeepsTableOrderAndDropsUnknown() {
        val normalized = FuzzyPinyinRules.normalize(setOf("eng_en", "nope", "zh_z", "v_u", "f_hu"))
        assertEquals(listOf("zh_z", "f_hu", "eng_en", "v_u"), normalized.toList())
        assertTrue(FuzzyPinyinRules.normalize(emptySet()).isEmpty())
    }

    @Test
    fun initialsAndFinalsSplitTheTable() {
        assertEquals(7, FuzzyPinyinRules.INITIALS.size)
        assertEquals(6, FuzzyPinyinRules.FINALS.size)
        assertEquals("z ↔ zh", FuzzyPinyinRules.byId("zh_z")?.title)
        assertEquals("n ↔ l", FuzzyPinyinRules.byId("n_l")?.title)
        assertEquals("f ↔ hu", FuzzyPinyinRules.byId("f_hu")?.title)
        assertEquals("an ↔ ang", FuzzyPinyinRules.byId("ang_an")?.title)
        assertEquals("v ↔ u", FuzzyPinyinRules.byId("v_u")?.title)
        assertNull(FuzzyPinyinRules.byId("nope"))
    }
}
