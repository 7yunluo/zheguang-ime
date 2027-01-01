// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 覆盖 core 模块的微软双拼 `;` 滑行键、f↔hu / v↔u 模糊音规则及防单次劫持对数几率个人排序。 */
class CoreGlideFuzzyOrderUpgradesTest {

    @Test
    fun `GlideTrail accepts semicolon as a 26-key glide key for Microsoft double pinyin`() {
        val semiSpec = KeySpec(KeyAction.TEXT, ";", ";")
        assertTrue(GlideTrail.isGlideKey(semiSpec, nineKey = false))
        assertFalse(GlideTrail.isGlideKey(semiSpec, nineKey = true))

        val base = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.qwerty(showToolbar = false),
            widthPx = 1080,
            heightPx = 840,
            density = 3f,
            posture = DevicePosture.COMPACT,
        )
        val lRect = base.keys.first { it.spec.text.equals("l", ignoreCase = true) }
        val semiRect = KeyRect(semiSpec, lRect.right, lRect.top, lRect.right + lRect.width, lRect.bottom)
        val keys = GlideTrail.letterKeys(base.copy(keys = base.keys + semiRect))
        assertEquals(('a'..'z').toSet() + ';', keys.map { it.code }.toSet())
    }

    @Test
    fun `FuzzyPinyin f_hu and v_u generate only valid bidirectional Mandarin syllables`() {
        // f ↔ hu 双向合法音节，不产生非法 huei / huen / huu
        assertEquals(setOf("hua"), FuzzyReadings.alternatives("fa", setOf("f_hu")))
        assertEquals(setOf("fa"), FuzzyReadings.alternatives("hua", setOf("f_hu")))
        assertEquals(setOf("huan"), FuzzyReadings.alternatives("fan", setOf("f_hu")))
        assertEquals(setOf("fan"), FuzzyReadings.alternatives("huan", setOf("f_hu")))
        assertEquals(setOf("huang"), FuzzyReadings.alternatives("fang", setOf("f_hu")))
        assertEquals(setOf("fang"), FuzzyReadings.alternatives("huang", setOf("f_hu")))
        assertEquals(setOf("huo"), FuzzyReadings.alternatives("fo", setOf("f_hu")))
        assertEquals(setOf("fo"), FuzzyReadings.alternatives("huo", setOf("f_hu")))
        assertEquals(setOf("hui"), FuzzyReadings.alternatives("fei", setOf("f_hu")))
        assertEquals(setOf("fei"), FuzzyReadings.alternatives("hui", setOf("f_hu")))
        assertEquals(setOf("hun"), FuzzyReadings.alternatives("fen", setOf("f_hu")))
        assertEquals(setOf("fen"), FuzzyReadings.alternatives("hun", setOf("f_hu")))
        assertEquals(setOf("hu"), FuzzyReadings.alternatives("fu", setOf("f_hu")))
        assertEquals(setOf("fu"), FuzzyReadings.alternatives("hu", setOf("f_hu")))
        assertTrue("huei" !in FuzzyReadings.alternatives("fei", setOf("f_hu")))
        assertTrue("huen" !in FuzzyReadings.alternatives("fen", setOf("f_hu")))

        // v ↔ u 仅覆盖 n/l + v/u(e)，不把 luo 错改成 lvo
        assertEquals(setOf("nu"), FuzzyReadings.alternatives("nv", setOf("v_u")))
        assertEquals(setOf("nv"), FuzzyReadings.alternatives("nu", setOf("v_u")))
        assertEquals(setOf("lu"), FuzzyReadings.alternatives("lv", setOf("v_u")))
        assertEquals(setOf("lv"), FuzzyReadings.alternatives("lu", setOf("v_u")))
        assertEquals(setOf("nue"), FuzzyReadings.alternatives("nve", setOf("v_u")))
        assertEquals(setOf("lve"), FuzzyReadings.alternatives("lue", setOf("v_u")))
        assertTrue(FuzzyReadings.alternatives("luo", setOf("v_u")).isEmpty())
        assertTrue(FuzzyReadings.alternatives("nuan", setOf("v_u")).isEmpty())

        // 声母 f_hu 与韵母 uang_uan / ang_an 叠加
        assertTrue("huang" in FuzzyReadings.alternatives("fan", setOf("f_hu", "uang_uan")))
        assertTrue("fang" in FuzzyReadings.alternatives("fan", setOf("f_hu", "ang_an")))
        assertTrue(FuzzySchema.algebraRules(setOf("f_hu", "v_u")).all { it.startsWith("fuzz/") })
    }

    @Test
    fun `UserPriorityOrder prevents 1-count accidental hijack and computes smooth log-odds utility`() {
        assertFalse(UserPriorityOrder.canClaimTopSlot(count = 1, recentAt = 0L, score = 0.7, inSystemCandidates = true))
        assertTrue(UserPriorityOrder.canClaimTopSlot(count = 2, recentAt = 0L, score = 1.1, inSystemCandidates = true))
        // 30 分钟热槽降级为第 2 位，不再单独赋予第 1 位抢占资格
        assertFalse(UserPriorityOrder.canClaimTopSlot(count = 1, recentAt = 1000L, score = 0.7, inSystemCandidates = true))
        // 收紧 OOV 快车道：count==1 且非近期的偶发导入 OOV 错词不得无条件抢占非空系统首选；
        // 近期刚学（recentAt>0）或重复确认（count>=2）的 OOV 词仍允许竞争第 1 位
        assertFalse(UserPriorityOrder.canClaimTopSlot(count = 1, recentAt = 0L, score = 0.7, inSystemCandidates = false))
        assertTrue(UserPriorityOrder.canClaimTopSlot(count = 1, recentAt = 1000L, score = 0.7, inSystemCandidates = false))
        assertTrue(UserPriorityOrder.canClaimTopSlot(count = 2, recentAt = 0L, score = 1.1, inSystemCandidates = false))
        assertTrue(UserPriorityOrder.canClaimTopSlot(count = 1, recentAt = 0L, score = 2.6, inSystemCandidates = true))
        // 不完整前缀禁止 OOV 与低次词抢占第 1 位
        assertFalse(UserPriorityOrder.canClaimTopSlot(count = 5, recentAt = 1000L, score = 3.5, inSystemCandidates = false, incompletePrefix = true))
        assertFalse(UserPriorityOrder.canClaimTopSlot(count = 10, recentAt = 1000L, score = 3.5, inSystemCandidates = true, incompletePrefix = true))

        val highSys = UserPriorityOrder.combinedUtility(systemWeight = 50_000L, systemRank = 0, personalCount = 0)
        val oneOff = UserPriorityOrder.combinedUtility(systemWeight = 50L, systemRank = 5, personalCount = 1)
        val frequentPersonal = UserPriorityOrder.combinedUtility(systemWeight = 50L, systemRank = 5, personalCount = 8)
        assertTrue(highSys > oneOff, "高频系统词($highSys) 应高于 1 次偶发低频词($oneOff)")
        assertTrue(frequentPersonal > highSys, "高频个人词($frequentPersonal) 应超过系统首选($highSys)")
    }
}
