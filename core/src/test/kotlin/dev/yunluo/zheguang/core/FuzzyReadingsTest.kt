// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FuzzyReadingsTest {

    @Test
    fun initialRulesSwapBothWays() {
        assertEquals(setOf("si"), FuzzyReadings.alternatives("shi", setOf("sh_s")))
        assertEquals(setOf("shi"), FuzzyReadings.alternatives("si", setOf("sh_s")))
        assertEquals(setOf("zhang"), FuzzyReadings.alternatives("zang", setOf("zh_z")))
    }

    @Test
    fun finalRulesSwapBothWays() {
        assertEquals(setOf("shan"), FuzzyReadings.alternatives("shang", setOf("ang_an")))
        // 单独的「ang」也能落到「an」
        assertEquals(setOf("an"), FuzzyReadings.alternatives("ang", setOf("ang_an")))
        assertEquals(setOf("xing"), FuzzyReadings.alternatives("xin", setOf("ing_in")))
    }

    @Test
    fun initialAndFinalRulesStack() {
        assertEquals(
            setOf("sang", "shan", "san"),
            FuzzyReadings.alternatives("shang", setOf("sh_s", "ang_an")),
        )
    }

    @Test
    fun noRuleGivesNoAlternative() {
        assertTrue(FuzzyReadings.alternatives("shi", emptySet()).isEmpty())
        assertTrue(FuzzyReadings.alternatives("", setOf("sh_s")).isEmpty())
    }

    @Test
    fun ianAndUanAreNotEatenByAngRule() {
        assertTrue("xian" !in FuzzyReadings.alternatives("xiang", setOf("ang_an")))
        assertTrue("xuan" !in FuzzyReadings.alternatives("xuang", setOf("ang_an")))
    }

    @Test
    fun spellingsRelatedComparesSyllableBySyllable() {
        val ids = setOf("eng_en")
        assertTrue(FuzzyReadings.spellingsRelated("nen", "neng", ids))
        assertTrue(FuzzyReadings.spellingsRelated("neng", "nen", ids))
        assertTrue(FuzzyReadings.spellingsRelated("nen'bu'nen", "neng'bu'neng", ids))
        assertTrue(FuzzyReadings.spellingsRelated("nen", "nen", ids))
        // 音节数不一样、或者对上位置不近音都不算
        assertFalse(FuzzyReadings.spellingsRelated("nen'bu", "neng", ids))
        assertFalse(FuzzyReadings.spellingsRelated("nen", "fei", ids))
        // 规则没开时只有完全相同才算
        assertTrue(FuzzyReadings.spellingsRelated("nen", "nen", emptySet()))
        assertFalse(FuzzyReadings.spellingsRelated("nen", "neng", emptySet()))
    }
}
