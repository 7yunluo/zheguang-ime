// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HandwritingLayoutTest {

    private val density = 3f
    private val widthPx = (411 * density).toInt()
    private val heightPx = (280 * density).toInt()

    private fun metrics(
        layout: KeyboardSpec,
        posture: DevicePosture = DevicePosture.COMPACT,
        topBarPx: Int = 0,
    ): KeyboardMetrics =
        KeyboardMetricsCalculator.compute(
            layout = layout,
            widthPx = widthPx,
            heightPx = heightPx,
            density = density,
            posture = posture,
            topBarPx = topBarPx,
        )

    /** 按键高算出键盘总高再量一遍，和服务里的取值顺序一致。 */
    private fun metricsAtKeyHeight(layout: KeyboardSpec, keyHeightDp: Float): KeyboardMetrics =
        KeyboardMetricsCalculator.compute(
            layout = layout,
            widthPx = widthPx,
            heightPx = KeyboardMetricsCalculator.contentHeightPx(layout, keyHeightDp, density),
            density = density,
            posture = DevicePosture.COMPACT,
        )

    @Test
    fun `pad rect does not move when the toolbar row gives way to the candidate bar`() {
        val toolbar = metrics(KeyboardLayouts.handwriting(showToolbar = true), topBarPx = 0)
        val bar = metrics(
            KeyboardLayouts.handwriting(showToolbar = false),
            topBarPx = (KeyboardMetricsCalculator.CANDIDATE_BAR_DP * density).toInt(),
        )
        val a = assertNotNull(toolbar.boundsOf(KeyAction.HANDWRITING))
        val b = assertNotNull(bar.boundsOf(KeyAction.HANDWRITING))
        assertNear(a.left, b.left)
        assertNear(a.top, b.top)
        assertNear(a.right, b.right)
        assertNear(a.bottom, b.bottom)
        assertNear(toolbar.totalHeight, bar.totalHeight)
    }

    /** 行高是浮点累加出来的，两种状态比位置时留一点余量。 */
    private fun assertNear(expected: Float, actual: Float) {
        assertTrue(abs(expected - actual) < 0.01f, "expected $expected but was $actual")
    }

    @Test
    fun `handwriting keyboard is as tall as the qwerty one`() {
        val handwriting = KeyboardMetricsCalculator.contentHeightPx(
            KeyboardLayouts.handwriting(),
            keyHeightDp = 42f,
            density = density,
        )
        val qwerty = KeyboardMetricsCalculator.contentHeightPx(
            KeyboardLayouts.qwerty(),
            keyHeightDp = 42f,
            density = density,
        )
        // 画布三行随键高、编辑区一行固定默认键高，默认状态下与 26 键四行同高
        assertEquals(qwerty, handwriting)
    }

    @Test
    fun `changing the key height only resizes the drawing area`() {
        val layout = KeyboardLayouts.handwriting(showToolbar = false)
        val small = metricsAtKeyHeight(layout, keyHeightDp = 36f)
        val big = metricsAtKeyHeight(layout, keyHeightDp = 60f)
        val smallPad = assertNotNull(small.boundsOf(KeyAction.HANDWRITING))
        val bigPad = assertNotNull(big.boundsOf(KeyAction.HANDWRITING))
        val smallEdit = assertNotNull(small.boundsOf(KeyAction.SPACE)).height
        val bigEdit = assertNotNull(big.boundsOf(KeyAction.SPACE)).height
        // 编辑区高度钉死在固定值上，画布跟着键高长
        assertEquals(KeyboardLayouts.HANDWRITING_EDIT_ROW_DP * density, smallEdit)
        assertEquals(smallEdit, bigEdit)
        assertTrue(bigPad.height > smallPad.height + 20f * density)
    }

    @Test
    fun `only the drawing rows follow the key height`() {
        assertEquals(
            3f,
            KeyboardMetricsCalculator.scalableContentWeight(KeyboardLayouts.handwriting()),
        )
        assertEquals(
            4f,
            KeyboardMetricsCalculator.scalableContentWeight(KeyboardLayouts.qwerty()),
        )
    }

    @Test
    fun `handwriting pad is a hole beside the delete column`() {
        val result = metrics(KeyboardLayouts.handwriting())
        val pad = assertNotNull(result.boundsOf(KeyAction.HANDWRITING))
        assertEquals(4f * density, pad.left)
        // 右侧留出一列退格，画布不能铺到边
        assertTrue(pad.right < widthPx - 4f * density)
        assertTrue(pad.width > widthPx * 0.7f)
        // 画布之外只剩工具条、退格列与底行，都不与画布重叠
        val others = result.keys.filter { it.spec.action != KeyAction.HANDWRITING }
        assertTrue(others.isNotEmpty())
        others.forEach { key ->
            val overlaps = key.left < pad.right && key.right > pad.left &&
                key.top < pad.bottom && key.bottom > pad.top
            assertTrue(!overlaps, "画布不能和 ${key.spec.action} 重叠")
        }
    }

    @Test
    fun `handwriting pad takes three quarters of the content rows`() {
        val result = metricsAtKeyHeight(KeyboardLayouts.handwriting(showToolbar = false), 42f)
        val pad = assertNotNull(result.boundsOf(KeyAction.HANDWRITING))
        val bottom = result.keys.filter { it.spec.action != KeyAction.HANDWRITING }
            .maxOf { it.bottom }
        // 画布三行、编辑区一行，画布高度约是底行高度的三倍（行间距会让它略少）
        val rowHeight = (bottom - pad.bottom)
        assertTrue(pad.height > rowHeight * 2.5f)
        assertTrue(pad.height < rowHeight * 3.5f)
    }

    @Test
    fun `right column holds delete above the symbol strip`() {
        val result = metrics(KeyboardLayouts.handwriting())
        val pad = assertNotNull(result.boundsOf(KeyAction.HANDWRITING))
        val delete = assertNotNull(result.boundsOf(KeyAction.BACKSPACE))
        val punct = assertNotNull(result.boundsOf(KeyAction.QUICK_PUNCT))
        // 退格在右列最上面，符号条在它下面，两者都不与画布重叠
        assertEquals(delete.left, punct.left)
        assertEquals(delete.right, punct.right)
        assertTrue(delete.bottom <= punct.top + 1f)
        assertTrue(pad.right <= delete.left)
        assertNotNull(result.boundsOf(KeyAction.SPACE))
    }

    @Test
    fun `bottom row follows the edit row preset`() {
        val classic = KeyboardLayouts.handwriting(editRow = EditRow.default(EditRowPreset.CLASSIC))
        val compact = KeyboardLayouts.handwriting(editRow = EditRow.default(EditRowPreset.COMPACT))
        assertEquals(EditRowPreset.CLASSIC.slots, classic.rows.last().size)
        assertEquals(EditRowPreset.COMPACT.slots, compact.rows.last().size)
    }

    @Test
    fun `area weight never drops below the readable minimum`() {
        val spec = KeyboardLayouts.handwriting(areaWeight = 0.2f)
        // 底行是最后一行，工具条是第一行，中间是手写区的几行占位
        val area = spec.rowWeights.drop(1).dropLast(1).sum()
        assertTrue(area >= 1.5f)
    }

    @Test
    fun `bounds helper reports null for an action the layout lacks`() {
        val result = metrics(KeyboardLayouts.handwriting())
        assertNull(result.boundsOf(KeyAction.RETRY))
        assertNull(result.boundsOf(KeyAction.SEGMENT))
    }
}
