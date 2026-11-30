// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HandwritingTest {

    private fun stroke(vararg xy: Pair<Float, Float>, startMs: Long = 0L, stepMs: Long = 10L): InkStroke =
        InkStroke(xy.mapIndexed { index, (x, y) -> InkPoint(x, y, startMs + index * stepMs) })

    /** 一条横线：从 (0,0) 到 (100,0)，共 11 个点。 */
    private fun line(startMs: Long = 0L): InkStroke =
        stroke(*(0..10).map { it * 10f to 0f }.toTypedArray(), startMs = startMs)

    @Test
    fun `bounds cover every point of every stroke`() {
        val bounds = HandwritingInk.boundsOf(
            listOf(
                stroke(10f to 20f, 30f to 40f),
                stroke(-5f to 50f, 60f to 5f),
            ),
        )
        assertNotNull(bounds)
        assertEquals(-5f, bounds.left)
        assertEquals(5f, bounds.top)
        assertEquals(60f, bounds.right)
        assertEquals(50f, bounds.bottom)
        assertNull(HandwritingInk.boundsOf(emptyList()))
        assertNull(HandwritingInk.boundsOf(listOf(InkStroke(emptyList()))))
    }

    @Test
    fun `resample keeps short strokes and thins long ones`() {
        val short = stroke(0f to 0f, 1f to 1f, 2f to 2f)
        assertEquals(3, HandwritingInk.resample(short, 8).size)

        val long = HandwritingInk.resample(line(), 8)
        assertEquals(8, long.size)
        assertEquals(0f, long.first().x)
        assertEquals(100f, long.last().x)
        // 按下标取样：11 点的横线取到第 0 1 3 4 6 7 9 10 个点
        assertEquals(40f, long[3].x)
    }

    @Test
    fun `features fit the fixed input length`() {
        val long = (0 until 40).map { stroke(*(0..10).map { step -> step * 10f to it * 5f }.toTypedArray()) }
        val features = HandwritingInk.features(long)
        assertEquals(HandwritingInk.FIXED_LEN * HandwritingInk.FEATURE_DIM, features.size)
        assertEquals(HandwritingInk.FIXED_LEN, HandwritingInk.validSteps(long))
        assertEquals(HandwritingInk.FIXED_LEN, HandwritingInk.mask(long).count { it.toInt() == 1 })
    }

    @Test
    fun `features normalize the ink box to unit square`() {
        val two = listOf(stroke(10f to 10f, 30f to 10f), stroke(10f to 50f, 30f to 50f))
        val features = HandwritingInk.features(two)
        val bounds = assertNotNull(HandwritingInk.boundsOf(two))
        val (firstX, firstY) = HandwritingInk.normalizePoint(two[0].points.first(), bounds)
        assertEquals(0f, firstX)
        assertEquals(0f, firstY)
        assertEquals(0f, features[0])
        assertEquals(0f, features[1])
    }

    @Test
    fun `pen down flag closes every stroke`() {
        val two = listOf(stroke(0f to 0f, 10f to 0f, 20f to 0f), stroke(0f to 10f, 10f to 10f))
        val features = HandwritingInk.features(two)
        val dim = HandwritingInk.FEATURE_DIM
        // 第 0..2 步是第一笔的三点（落笔标志 1、1、0），第 3..4 步是第二笔的两点（1、0）
        assertEquals(1f, features[0 * dim + 4])
        assertEquals(1f, features[1 * dim + 4])
        assertEquals(0f, features[2 * dim + 4])
        assertEquals(1f, features[3 * dim + 4])
        assertEquals(0f, features[4 * dim + 4])
        // 没有笔迹的步数保持补零
        assertEquals(0f, features[5 * dim + 4])
    }

    @Test
    fun `dx keeps counting across strokes`() {
        val two = listOf(stroke(0f to 0f, 50f to 0f), stroke(100f to 50f, 100f to 60f))
        val bounds = assertNotNull(HandwritingInk.boundsOf(two))
        val features = HandwritingInk.features(two)
        val dim = HandwritingInk.FEATURE_DIM
        assertEquals(0f, features[2])
        // 第二笔首点的 dx 是「上一笔末点 → 本笔首点」的跳变，不按笔归零
        assertEquals((100f - 50f) / bounds.width, features[2 * dim + 2], 1e-4f)
    }

    @Test
    fun `group by pause splits on a long gap`() {
        // 每笔从 startMs 起 11 个点、间隔 10ms，笔内跨度 100ms
        val first = line(startMs = 0)
        val second = line(startMs = 400)
        val groups = HandwritingInk.groupByPause(listOf(first, second), pauseMs = 500)
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].size)

        val third = line(startMs = 1200)
        val split = HandwritingInk.groupByPause(listOf(first, second, third), pauseMs = 500)
        assertEquals(2, split.size)
        assertEquals(2, split[0].size)
        assertEquals(1, split[1].size)
        assertTrue(HandwritingInk.groupByPause(emptyList(), pauseMs = 500).isEmpty())
    }

    @Test
    fun `corner count grows with zigzag`() {
        val flat = line()
        // Douglas-Peucker 至少保留两端，平直的笔就是 2 个
        assertEquals(2, HandwritingInk.cornerCount(flat, eps = 1f))
        val zigzag = stroke(0f to 0f, 10f to 20f, 20f to 0f, 30f to 20f, 40f to 0f, 50f to 20f, 60f to 0f, 70f to 20f)
        assertTrue(HandwritingInk.cornerCount(zigzag, eps = 1f) >= HandwritingInk.CURSIVE_CORNERS)
        assertTrue(HandwritingInk.sampleTargetFor(zigzag, inkSize = 70f) > HandwritingInk.SAMPLE_PER_STROKE)
        assertEquals(HandwritingInk.SAMPLE_PER_STROKE, HandwritingInk.sampleTargetFor(flat, inkSize = 100f))
    }

    @Test
    fun `single tap counts as one stroke`() {
        val tap = stroke(20f to 20f)
        assertEquals(1, HandwritingInk.validSteps(listOf(tap)))
        assertTrue(!HandwritingInk.isEmpty(listOf(tap)))
        assertTrue(HandwritingInk.isEmpty(emptyList()))
    }

    @Test
    fun `renderImage rasterizes strokes identically regardless of stroke order`() {
        val horizontal = stroke(10f to 30f, 50f to 30f)
        val vertical = stroke(30f to 10f, 30f to 50f)
        val normal = assertNotNull(HandwritingInk.renderImage(listOf(horizontal, vertical)))
        val reversed = assertNotNull(
            HandwritingInk.renderImage(
                listOf(InkStroke(vertical.points.reversed()), InkStroke(horizontal.points.reversed())),
            ),
        )
        assertEquals(HandwritingInk.IMAGE_HEIGHT, normal.height)
        assertEquals(normal.width, reversed.width)
        assertEquals(3 * normal.height * normal.width, normal.tensor.size)
        // 图像渲染与笔顺及单笔方向完全无关，倒插笔或反画出来的像素应当逐点一致
        assertTrue(normal.tensor.contentEquals(reversed.tensor))
        assertTrue(normal.tensor.any { it < 0f }, "笔迹经过的像素应被染黑（< 0）")
    }

    @Test
    fun `engine mode resolves known codes and falls back to fusion`() {
        assertEquals(HandwritingEngineMode.FUSION, HandwritingEngineMode.of(null))
        assertEquals(HandwritingEngineMode.FUSION, HandwritingEngineMode.of("unknown"))
        assertEquals(HandwritingEngineMode.PPOCRV5, HandwritingEngineMode.of("ppocrv5"))
        assertEquals(HandwritingEngineMode.OCHWPRO, HandwritingEngineMode.of("ochwpro"))
        assertEquals(HandwritingEngineMode.FUSION, HandwritingEngineMode.of("mlkit"))
    }

    @Test
    fun `keyboard handwriting requires sliding out of at least two keys before starting ink`() {
        // 每个键宽 40px，双键阈值为 80px
        val keyAt: (Float, Float) -> Any? = { x, _ -> (x / 40f).toInt() }
        val twoKeySlop = 80f

        // 1. 仍在第一个键内（x: 20 -> 35）
        val insideFirst = stroke(20f to 20f, 35f to 20f).points
        assertTrue(!HandwritingTouch.crossedStartThreshold(insideFirst, twoKeySlop, keyAt))

        // 2. 滑出第一个键进入第二个键（x: 20 -> 75，只滑出了 1 个键）
        val insideSecond = stroke(20f to 20f, 45f to 20f, 75f to 20f).points
        assertTrue(!HandwritingTouch.crossedStartThreshold(insideSecond, twoKeySlop, keyAt))

        // 3. 滑出第一个键与第二个键进入第三个键（x: 20 -> 45 -> 82，经过键 0、1、2）
        val enteredThird = stroke(20f to 20f, 45f to 20f, 82f to 20f).points
        assertTrue(HandwritingTouch.crossedStartThreshold(enteredThird, twoKeySlop, keyAt))

        // 4. 在三键交界角点附近微抖（虽然碰了 3 个键，但距离不足 1.5 个键宽）
        val cornerJitter = listOf(
            InkPoint(39f, 39f, 0L),
            InkPoint(41f, 39f, 10L),
            InkPoint(41f, 41f, 20L),
        )
        assertTrue(!HandwritingTouch.crossedStartThreshold(cornerJitter, twoKeySlop) { x, y ->
            "${(x / 40f).toInt()}_${(y / 40f).toInt()}"
        })

        // 5. 在超宽单键（如空格）上滑满两个键宽（x: 10 -> 92）
        val wideKeySlide = stroke(10f to 20f, 50f to 20f, 92f to 20f).points
        assertTrue(HandwritingTouch.crossedStartThreshold(wideKeySlide, twoKeySlop) { _, _ -> "SPACE" })
    }
}
