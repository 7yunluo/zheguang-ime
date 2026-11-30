// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CursorMoveModeTest {

    @Test
    fun `没设过或存的值不认识时回落到长按空格`() {
        assertEquals(CursorMoveMode.SPACE, CursorMoveMode.of(null))
        assertEquals(CursorMoveMode.SPACE, CursorMoveMode.of(""))
        assertEquals(CursorMoveMode.SPACE, CursorMoveMode.of("drag"))
    }

    @Test
    fun `四个取值各有各的码`() {
        assertEquals(CursorMoveMode.SWIPE, CursorMoveMode.of("swipe"))
        assertEquals(CursorMoveMode.TWO_FINGER, CursorMoveMode.of("two_finger"))
        assertEquals(CursorMoveMode.OFF, CursorMoveMode.of("off"))
        assertEquals(4, CursorMoveMode.options.map { it.code }.toSet().size)
    }

    @Test
    fun `下拉下标与取值互相对应，越界回落到默认`() {
        CursorMoveMode.options.forEachIndexed { index, mode ->
            assertEquals(index, CursorMoveMode.indexOf(mode))
            assertEquals(mode, CursorMoveMode.at(index))
        }
        assertEquals(CursorMoveMode.DEFAULT, CursorMoveMode.at(-1))
        assertEquals(CursorMoveMode.DEFAULT, CursorMoveMode.at(9))
    }

    @Test
    fun `双指同向水平滑动超过阈值时触发移光标`() {
        assertTrue(CursorMoveMode.startsTwoFingerSwipe(20f, 2f, 16f, -3f, minAvgPx = 14f, minEachPx = 8f))
        assertTrue(CursorMoveMode.startsTwoFingerSwipe(-18f, 4f, -12f, 2f, minAvgPx = 14f, minEachPx = 8f))
    }

    @Test
    fun `双指反向捏合、单指不动、竖向滑动或位移不足时不触发`() {
        // 反向捏合 / 撑开
        assertFalse(CursorMoveMode.startsTwoFingerSwipe(24f, 0f, -24f, 0f, minAvgPx = 14f, minEachPx = 8f))
        // 一指不动一指滑动（双指快打误触）
        assertFalse(CursorMoveMode.startsTwoFingerSwipe(2f, 0f, 30f, 0f, minAvgPx = 14f, minEachPx = 8f))
        // 竖向滑动为主
        assertFalse(CursorMoveMode.startsTwoFingerSwipe(16f, 20f, 16f, 20f, minAvgPx = 14f, minEachPx = 8f))
        // 平均位移不足
        assertFalse(CursorMoveMode.startsTwoFingerSwipe(10f, 0f, 10f, 0f, minAvgPx = 14f, minEachPx = 8f))
    }
}
