// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class NumberPadSplitMarginTest {

    private val density = 2f
    private val width = 2000
    private val side = 4f * density

    @Test
    fun `number pad rows follow split outer margin in split posture`() {
        val margin = 52f
        val metrics = metrics(margin)

        val contentRow = metrics.keys.filter { it.top == metrics.keys.filter { key -> !key.spec.isTool }.minOf { key -> key.top } }
        assertEquals(side + margin, contentRow.minOf { it.left }, 0.5f)
        assertEquals(width - side - margin, contentRow.maxOf { it.right }, 0.5f)

        val toolbarRow = metrics.keys.filter { it.spec.isTool }
        assertEquals(side, toolbarRow.minOf { it.left }, 0.5f)
        assertEquals(width - side, toolbarRow.maxOf { it.right }, 0.5f)
    }

    @Test
    fun `number pad stays full width without a split margin`() {
        val metrics = metrics(0f)
        val content = metrics.keys.filter { !it.spec.isTool }
        assertEquals(side, content.minOf { it.left }, 0.5f)
        assertEquals(width - side, content.maxOf { it.right }, 0.5f)
    }

    private fun metrics(marginPx: Float): KeyboardMetrics {
        val layout = KeyboardLayouts.numberPad()
        val height = KeyboardMetricsCalculator.contentHeightPx(layout, 60f, density, 0f)
        return KeyboardMetricsCalculator.compute(
            layout = layout,
            widthPx = width,
            heightPx = height,
            density = density,
            posture = DevicePosture.EXPANDED_FLAT,
            splitTuning = SplitTuning(gapPx = 80f, scale = 1f, marginPx = marginPx),
        )
    }
}
