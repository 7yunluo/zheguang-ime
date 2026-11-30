// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackspaceBehaviorTest {

    @Test
    fun `没滑够一个单位不算删除`() {
        assertEquals(0, BackspaceSwipe.units(-20f, thresholdPx = 48f, stepPx = 30f))
        assertEquals(0, BackspaceSwipe.units(0f, thresholdPx = 48f, stepPx = 30f))
    }

    @Test
    fun `滑过阈值就删一个单位，之后按步长累加`() {
        assertEquals(1, BackspaceSwipe.units(-48f, thresholdPx = 48f, stepPx = 30f))
        assertEquals(2, BackspaceSwipe.units(-78f, thresholdPx = 48f, stepPx = 30f))
        assertEquals(3, BackspaceSwipe.units(-110f, thresholdPx = 48f, stepPx = 30f))
    }

    @Test
    fun `滑得再远也不会超过上限`() {
        assertEquals(BackspaceSwipe.MAX_UNITS, BackspaceSwipe.units(-100_000f, thresholdPx = 48f, stepPx = 30f))
    }

    @Test
    fun `步长为零时不删`() {
        assertEquals(0, BackspaceSwipe.units(-500f, thresholdPx = 48f, stepPx = 0f))
    }

    @Test
    fun `连删速度夹在设定范围内`() {
        assertEquals(BackspaceSpeed.MIN_INTERVAL_MS, BackspaceSpeed.clamp(1))
        assertEquals(BackspaceSpeed.MAX_INTERVAL_MS, BackspaceSpeed.clamp(9999))
        assertEquals(BackspaceSpeed.DEFAULT_INTERVAL_MS, BackspaceSpeed.clamp(BackspaceSpeed.DEFAULT_INTERVAL_MS))
    }

    @Test
    fun `每秒字数与间隔能互相换算`() {
        assertEquals(10f, BackspaceSpeed.charsPerSecond(100))
        assertEquals(100, BackspaceSpeed.intervalOf(10f))
    }

    @Test
    fun `刚上屏的那个字在光标前才接管退格`() {
        assertTrue(BackspaceRecall.takesOver("今天一直", "直"))
        assertTrue(BackspaceRecall.takesOver("一直", "直"))
        assertFalse(BackspaceRecall.takesOver("今天一直好", "直"))
        assertFalse(BackspaceRecall.takesOver("", "直"))
        assertFalse(BackspaceRecall.takesOver(null, "直"))
        assertFalse(BackspaceRecall.takesOver("一直", ""))
    }

    @Test
    fun `逐字重出候选按字配音节，最后一个字排在前面`() {
        val steps = BackspaceRecall.steps("今天", listOf("jin", "tian")) { it.uppercase() }
        assertEquals(listOf(BackspaceRecall.Step("天", "TIAN"), BackspaceRecall.Step("今", "JIN")), steps)
    }

    @Test
    fun `字数与音节数对不上就不重出`() {
        assertEquals(emptyList(), BackspaceRecall.steps("今天", listOf("jin")) { it })
        assertEquals(emptyList(), BackspaceRecall.steps("", emptyList()) { it })
    }

    @Test
    fun `有音节编不出码就整批不重出`() {
        assertEquals(emptyList(), BackspaceRecall.steps("今天", listOf("jin", "tian")) { if (it == "jin") "" else it })
    }
}
