// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class CandidateBarBoundsTest {

    @Test
    fun `default full width normal keyboard has zero insets`() {
        val bounds = CandidateBarBounds.compute(
            totalWidthPx = 1080,
            keyboardLeftPx = 0,
            keyboardWidthPx = 1080,
            floating = false,
            split = false,
        )
        assertEquals(CandidateBarBounds(0, 0, 0, 0, 1080), bounds)
    }

    @Test
    fun `narrowed normal keyboard shifted right uses scrollable start inset`() {
        val bounds = CandidateBarBounds.compute(
            totalWidthPx = 1080,
            keyboardLeftPx = 162,
            keyboardWidthPx = 918,
            floating = false,
            split = false,
            safeLeftPx = 0,
        )
        assertEquals(CandidateBarBounds(0, 162, 0, 162, 918), bounds)
    }

    @Test
    fun `narrowed normal keyboard shifted left aligns right inset and content`() {
        val bounds = CandidateBarBounds.compute(
            totalWidthPx = 1080,
            keyboardLeftPx = 0,
            keyboardWidthPx = 918,
            floating = false,
            split = false,
            safeLeftPx = 0,
        )
        assertEquals(CandidateBarBounds(0, 0, 162, 0, 918), bounds)
    }

    @Test
    fun `narrowed normal keyboard centered splits scrollable start and right insets`() {
        val bounds = CandidateBarBounds.compute(
            totalWidthPx = 1080,
            keyboardLeftPx = 81,
            keyboardWidthPx = 918,
            floating = false,
            split = false,
            safeLeftPx = 0,
        )
        assertEquals(CandidateBarBounds(0, 81, 81, 81, 918), bounds)
    }

    @Test
    fun `landscape side cutout keeps non-scrollable bar left inset`() {
        val bounds = CandidateBarBounds.compute(
            totalWidthPx = 2400,
            keyboardLeftPx = 100,
            keyboardWidthPx = 2300,
            floating = false,
            split = false,
            safeLeftPx = 100,
        )
        assertEquals(CandidateBarBounds(100, 0, 0, 100, 2300), bounds)
    }

    @Test
    fun `landscape cutout plus shifted right separates safe left from scrollable start`() {
        val bounds = CandidateBarBounds.compute(
            totalWidthPx = 2400,
            keyboardLeftPx = 220,
            keyboardWidthPx = 2000,
            floating = false,
            split = false,
            safeLeftPx = 100,
        )
        assertEquals(CandidateBarBounds(100, 120, 180, 220, 2000), bounds)
    }

    @Test
    fun `split keyboard applies symmetrical margin with scrollable start`() {
        val withMargin = CandidateBarBounds.compute(
            totalWidthPx = 2100,
            keyboardLeftPx = 0,
            keyboardWidthPx = 2100,
            floating = false,
            split = true,
            splitMarginPx = 60,
        )
        assertEquals(CandidateBarBounds(0, 60, 60, 60, 1980), withMargin)

        val zeroMargin = CandidateBarBounds.compute(
            totalWidthPx = 2100,
            keyboardLeftPx = 0,
            keyboardWidthPx = 2100,
            floating = false,
            split = true,
            splitMarginPx = 0,
        )
        assertEquals(CandidateBarBounds(0, 0, 0, 0, 2100), zeroMargin)
    }

    @Test
    fun `floating keyboard keeps bar insets zero while aligning content bounds`() {
        val bounds = CandidateBarBounds.compute(
            totalWidthPx = 1080,
            keyboardLeftPx = 140,
            keyboardWidthPx = 760,
            floating = true,
            split = false,
            safeLeftPx = 50,
        )
        assertEquals(CandidateBarBounds(0, 0, 0, 140, 760), bounds)
    }

    @Test
    fun `out of range inputs are clamped safely`() {
        val negativeLeft = CandidateBarBounds.compute(
            totalWidthPx = 1080,
            keyboardLeftPx = -40,
            keyboardWidthPx = 900,
            floating = false,
            split = false,
            safeLeftPx = -10,
        )
        assertEquals(CandidateBarBounds(0, 0, 180, 0, 900), negativeLeft)

        val overflowLeft = CandidateBarBounds.compute(
            totalWidthPx = 1080,
            keyboardLeftPx = 300,
            keyboardWidthPx = 900,
            floating = false,
            split = false,
            safeLeftPx = 250,
        )
        assertEquals(CandidateBarBounds(180, 0, 0, 180, 900), overflowLeft)

        val oversizedSplitMargin = CandidateBarBounds.compute(
            totalWidthPx = 100,
            keyboardLeftPx = 0,
            keyboardWidthPx = 100,
            floating = false,
            split = true,
            splitMarginPx = 80,
        )
        assertEquals(CandidateBarBounds(0, 49, 49, 49, 2), oversizedSplitMargin)

        val nonPositiveTotal = CandidateBarBounds.compute(
            totalWidthPx = 0,
            keyboardLeftPx = 10,
            keyboardWidthPx = 0,
            floating = false,
            split = false,
        )
        assertEquals(CandidateBarBounds(0, 0, 0, 0, 1), nonPositiveTotal)
    }
}
