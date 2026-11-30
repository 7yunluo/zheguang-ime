// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.InkPoint
import dev.yunluo.zheguang.core.InkStroke
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HandwritingVariantsTest {

    private fun stroke(vararg points: Pair<Float, Float>, timeBase: Long = 0L): InkStroke =
        InkStroke(points.mapIndexed { index, (x, y) -> InkPoint(x, y, timeBase + index * 10L) })

    @Test
    fun `original order always comes first`() {
        val strokes = listOf(stroke(0f to 0f, 10f to 0f), stroke(0f to 10f, 10f to 10f))
        val variants = HandwritingVariants.of(strokes)
        assertEquals(strokes, variants.first())
        assertTrue(variants.size >= 2)
    }

    @Test
    fun `single stroke without direction has only one variant`() {
        // 一笔一个点：倒序都跟原序一样，去重后只剩原序
        val strokes = listOf(stroke(5f to 5f))
        assertEquals(listOf(strokes), HandwritingVariants.of(strokes))
    }

    @Test
    fun `two strokes produce stroke order and direction variants`() {
        val first = stroke(0f to 0f, 10f to 0f)
        val second = stroke(0f to 10f, 10f to 10f)
        val variants = HandwritingVariants.of(listOf(first, second))
        assertEquals(4, variants.size)
        assertEquals(listOf(second, first), variants[1])
        assertEquals(listOf(InkStroke(first.points.reversed()), InkStroke(second.points.reversed())), variants[2])
        assertEquals(
            listOf(InkStroke(second.points.reversed()), InkStroke(first.points.reversed())),
            variants[3],
        )
    }

    @Test
    fun `empty ink has no variants`() {
        assertTrue(HandwritingVariants.of(emptyList()).isEmpty())
        assertTrue(HandwritingVariants.of(listOf(InkStroke(emptyList()))).isEmpty())
    }

    @Test
    fun `radical block swap restores right-then-left component order`() {
        val right1 = stroke(60f to 10f, 80f to 10f)
        val right2 = stroke(70f to 10f, 70f to 50f)
        val left1 = stroke(10f to 10f, 30f to 10f)
        val left2 = stroke(20f to 10f, 20f to 50f)
        // 用户先写了右偏旁、再写了左偏旁
        val written = listOf(right1, right2, left1, left2)
        val expected = listOf(left1, left2, right1, right2)
        assertEquals(expected, HandwritingVariants.swapRadicalBlocks(written))
        assertTrue(HandwritingVariants.of(written).contains(expected))
    }

    @Test
    fun `inserted stroke restoration puts missed top stroke back at the start`() {
        val middle = stroke(10f to 40f, 50f to 40f)
        val bottom = stroke(10f to 80f, 50f to 80f)
        val missedTop = stroke(10f to 5f, 50f to 5f)
        // 漏了最上面那横，最后补了一笔（倒插笔）
        val written = listOf(middle, bottom, missedTop)
        val expected = listOf(missedTop, middle, bottom)
        assertEquals(expected, HandwritingVariants.restoreInsertedStroke(written))
        assertTrue(HandwritingVariants.of(written).contains(expected))
    }
}
