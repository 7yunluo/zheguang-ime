// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OneHandedLayoutTest {

    @Test
    fun `default aligns keyboard to right and places side bar on left`() {
        val bounds = OneHandedLayout.compute(
            windowWidthPx = 1080,
            density = 3f,
            widthScale = 0.80f,
            alignRight = true,
        )
        assertEquals(864, bounds.keyboardWidthPx)
        assertEquals(216, bounds.sideWidthPx)
        assertEquals(0, bounds.sideLeftPx)
        assertEquals(216, bounds.keyboardLeftPx)
        assertTrue(bounds.alignRight)
        assertEquals(0.80f, bounds.effectiveScale, 0.001f)
    }

    @Test
    fun `align left places keyboard on left and side bar on right`() {
        val bounds = OneHandedLayout.compute(
            windowWidthPx = 1080,
            density = 3f,
            widthScale = 0.75f,
            alignRight = false,
        )
        assertEquals(810, bounds.keyboardWidthPx)
        assertEquals(270, bounds.sideWidthPx)
        assertEquals(0, bounds.keyboardLeftPx)
        assertEquals(810, bounds.sideLeftPx)
        assertEquals(false, bounds.alignRight)
    }

    @Test
    fun `landscape side cutouts shift both keyboard and side bar inside safe area`() {
        val rightBounds = OneHandedLayout.compute(
            windowWidthPx = 2400,
            cutoutLeftPx = 120,
            cutoutRightPx = 80,
            density = 3f,
            widthScale = 0.60f,
            alignRight = true,
        )
        // contentWidth = 2200, keyboard = 1320, side = 880
        assertEquals(1320, rightBounds.keyboardWidthPx)
        assertEquals(880, rightBounds.sideWidthPx)
        assertEquals(120, rightBounds.sideLeftPx)
        assertEquals(1000, rightBounds.keyboardLeftPx)

        val leftBounds = OneHandedLayout.compute(
            windowWidthPx = 2400,
            cutoutLeftPx = 120,
            cutoutRightPx = 80,
            density = 3f,
            widthScale = 0.60f,
            alignRight = false,
        )
        assertEquals(120, leftBounds.keyboardLeftPx)
        assertEquals(1440, leftBounds.sideLeftPx)
    }

    @Test
    fun `narrow screen preserves minimum side bar width`() {
        // 320dp * 3 = 960px, 0.88 * 960 = 845px -> side would be 115px < 52*3=156px
        val bounds = OneHandedLayout.compute(
            windowWidthPx = 960,
            density = 3f,
            widthScale = OneHandedLayout.MAX_WIDTH_SCALE,
            alignRight = true,
        )
        assertTrue(bounds.sideWidthPx >= 156)
        assertEquals(960 - 156, bounds.keyboardWidthPx)
        assertEquals(156, bounds.keyboardLeftPx)
    }

    @Test
    fun `narrow keyboard respects minimum keyboard width`() {
        val bounds = OneHandedLayout.compute(
            windowWidthPx = 960,
            density = 3f,
            widthScale = OneHandedLayout.MIN_WIDTH_SCALE,
            alignRight = false,
        )
        // 960 * 0.50 = 480 < 200*3 = 600
        assertEquals(600, bounds.keyboardWidthPx)
        assertEquals(360, bounds.sideWidthPx)
    }

    @Test
    fun `resizeScale moves 1 to 1 and clamps within effective bounds`() {
        val start = OneHandedLayout.compute(
            windowWidthPx = 1000,
            density = 2f,
            widthScale = 0.70f,
            alignRight = true,
        )
        val widened = OneHandedLayout.resizeScale(
            currentEffectiveScale = start.effectiveScale,
            widenDeltaPx = 100f,
            windowWidthPx = 1000,
            density = 2f,
        )
        assertEquals(0.80f, widened, 0.001f)

        val narrowed = OneHandedLayout.resizeScale(
            currentEffectiveScale = start.effectiveScale,
            widenDeltaPx = -150f,
            windowWidthPx = 1000,
            density = 2f,
        )
        assertEquals(0.55f, narrowed, 0.001f)

        // Clamp to max (min side = 52*2 = 104px -> max keyboard = 896px -> 0.896, capped by MAX_WIDTH_SCALE=0.88)
        val clampedMax = OneHandedLayout.resizeScale(
            currentEffectiveScale = 0.80f,
            widenDeltaPx = 500f,
            windowWidthPx = 1000,
            density = 2f,
        )
        assertEquals(OneHandedLayout.MAX_WIDTH_SCALE, clampedMax, 0.001f)

        val clampedMin = OneHandedLayout.resizeScale(
            currentEffectiveScale = 0.60f,
            widenDeltaPx = -500f,
            windowWidthPx = 1000,
            density = 2f,
        )
        assertEquals(OneHandedLayout.MIN_WIDTH_SCALE, clampedMin, 0.001f)
    }

    @Test
    fun `non positive dimensions are handled safely`() {
        val bounds = OneHandedLayout.compute(
            windowWidthPx = 0,
            cutoutLeftPx = -10,
            cutoutRightPx = -5,
            density = 0f,
            widthScale = 2f,
            alignRight = true,
        )
        assertEquals(1, bounds.keyboardWidthPx)
        assertEquals(0, bounds.sideWidthPx)
        assertEquals(0, bounds.keyboardLeftPx)
        assertEquals(0, bounds.sideLeftPx)
    }
}
