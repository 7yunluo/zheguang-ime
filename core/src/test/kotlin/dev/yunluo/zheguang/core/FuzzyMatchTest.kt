// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FuzzyMatchTest {

    @Test
    fun exactBeatsPrefixBeatsContains() {
        assertTrue(FuzzyMatch.score("退格", "退格") > FuzzyMatch.score("退格", "退格键"))
        assertTrue(FuzzyMatch.score("退格", "退格键") > FuzzyMatch.score("退格", "快速退格"))
        assertTrue(FuzzyMatch.score("退格", "退格时重新生成候选词") > 0)
    }

    @Test
    fun subsequenceMatchesAcrossSeparators() {
        // 全角与空格都归一化掉，字按顺序出现就算命中
        assertTrue(FuzzyMatch.score("shift分词", "Shift 键分词") > 0)
        assertTrue(FuzzyMatch.score("键盘布局", "键盘 布局") == FuzzyMatch.SCORE_EXACT)
        assertEquals(0, FuzzyMatch.score("texiao", "特效"))
    }

    @Test
    fun similarLettersAndWidthsMatch() {
        assertEquals(FuzzyMatch.score("emoji", "Emoji 候选"), FuzzyMatch.score("ＥＭＯＪＩ", "Emoji 候选"))
        assertTrue(FuzzyMatch.score("t9", "9 键 T9") > 0)
    }

    @Test
    fun nothingMatchesUnrelated() {
        assertEquals(0, FuzzyMatch.score("手写", "词库下载"))
        assertEquals(0, FuzzyMatch.score("", "手写"))
    }

    @Test
    fun bestScorePrefersExactAmongMany() {
        val texts = listOf("退格", "长按连删")
        assertEquals(FuzzyMatch.SCORE_EXACT, FuzzyMatch.bestScore("退格", texts))
        assertEquals(0, FuzzyMatch.bestScore("模糊", texts))
    }

    @Test
    fun descriptionsAreSearchable() {
        val summary = "一个字母多按一下或按到旁边，如 woomen 出「我们」"
        assertTrue(FuzzyMatch.score("woomen", summary) > 0)
        assertTrue(FuzzyMatch.score("旁边", summary) > 0)
        assertTrue(FuzzyMatch.score("多按", summary) > 0)
    }

    @Test
    fun distanceSuggestsNearbyTitles() {
        assertEquals(1, FuzzyMatch.distance("退隔", "退格"))
        assertEquals(2, FuzzyMatch.distance("手写识别", "手写"))
        assertEquals(1, FuzzyMatch.maxDistanceFor("退隔"))
        assertEquals(2, FuzzyMatch.maxDistanceFor("智能纠错"))
    }
}
