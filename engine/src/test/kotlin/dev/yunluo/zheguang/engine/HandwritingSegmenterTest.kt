// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.InkPoint
import dev.yunluo.zheguang.core.InkStroke
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HandwritingSegmenterTest {

    /** y 小于 50 的笔画属于第一个字，其余属于第二个字；[xBase] 控制横向位置。 */
    private fun stroke(band: Int, startMs: Long, lengthMs: Long = 40L, xBase: Float = 0f): InkStroke {
        val y = if (band == 0) 10f else 110f
        // 斜着画一笔，整段才有一点高度（横向空隙的判据要按高度算）
        return InkStroke(
            listOf(
                InkPoint(xBase, y, startMs),
                InkPoint(xBase + 10f, y + 10f, startMs + lengthMs / 2),
                InkPoint(xBase + 20f, y + 20f, startMs + lengthMs),
            ),
        )
    }

    private fun charBand(stroke: InkStroke): Int = if (stroke.points.first().y < 50f) 0 else 1

    /** 按「笔画属于哪个字、数量够不够」打分的假识别器。 */
    private fun predictor(firstNeeds: Int, secondNeeds: Int): suspend (List<InkStroke>) -> List<HandwritingCandidate> =
        { batch ->
            val bands = batch.map(::charBand).distinct()
            when {
                batch.isEmpty() -> emptyList()
                bands.size > 1 -> listOf(HandwritingCandidate("乱", 0.05f))
                else -> {
                    val need = if (bands.single() == 0) firstNeeds else secondNeeds
                    val text = if (bands.single() == 0) "甲" else "乙"
                    listOf(HandwritingCandidate(text, if (batch.size >= need) 0.9f else 0.2f))
                }
            }
        }

    @Test
    fun `one character stays one segment`() = runBlocking {
        val strokes = (0 until 5).map { stroke(0, it * 80L) }
        val segments = HandwritingSegmenter.segment(strokes, 500L, predictor(5, 4))
        assertEquals(1, segments.size)
        assertEquals("甲", segments.single().first().text)
    }

    @Test
    fun `two halves that only read well together are merged by score`() = runBlocking {
        // 整段只有 0.4（过不了 0.5 的先验），两半各自 0.3 / 0.35，合起来比两半都像字 → 合回一个字
        val strokes = (0 until 4).map { stroke(0, it * 80L) } +
            (0 until 3).map { stroke(0, 3000L + it * 80L) }
        val partial = { count: Int -> if (count >= 7) 0.40f else 0.30f + count * 0.02f }
        val segments = HandwritingSegmenter.segment(strokes, 500L) { batch ->
            listOf(HandwritingCandidate("甲", partial(batch.size)))
        }
        assertEquals(1, segments.size)
        assertEquals(0.40f, segments.single().first().score)
    }

    @Test
    fun `slow written character is merged back`() = runBlocking {
        // 同一个字写到第三笔时停了 900ms，已经超过换字停顿
        val strokes = listOf(
            stroke(0, 0),
            stroke(0, 80),
            stroke(0, 160),
            stroke(0, 1060),
            stroke(0, 1140),
        )
        // 停顿切出了两块，但两块横向完全重叠（同一个字内部），切块阶段就并回去了
        assertEquals(1, HandwritingSegmenter.splitByGap(strokes, 500L).size)
        val segments = HandwritingSegmenter.segment(strokes, 500L, predictor(5, 4))
        assertEquals(1, segments.size)
        assertEquals("甲", segments.single().first().text)
    }

    @Test
    fun `two characters with a pause stay split`() = runBlocking {
        // 第二个字写在右边，横向错开
        val strokes = (0 until 5).map { stroke(0, it * 80L) } +
            (0 until 4).map { stroke(1, 2000L + it * 80L, xBase = 120f) }
        val segments = HandwritingSegmenter.segment(strokes, 500L, predictor(5, 4))
        assertEquals(2, segments.size)
        assertEquals(listOf("甲", "乙"), segments.map { it.first().text })
    }

    @Test
    fun `two fast characters are split by the one char prior`() = runBlocking {
        val strokes = (0 until 5).map { stroke(0, it * 60L) } +
            (0 until 4).map { stroke(1, 300L + it * 60L, xBase = 120f) }
        // 没有时间停顿，靠横向空隙切开
        assertEquals(2, HandwritingSegmenter.splitByGap(strokes, 500L).size)
        val segments = HandwritingSegmenter.segment(strokes, 500L, predictor(5, 4))
        assertEquals(2, segments.size)
        assertEquals(listOf("甲", "乙"), segments.map { it.first().text })
    }

    @Test
    fun `side by side characters split without any pause`() = runBlocking {
        // 两个字并排、笔间隔都很短，只靠横向空隙切开
        val strokes = (0 until 4).map { stroke(0, it * 40L, xBase = 0f) } +
            (0 until 4).map { stroke(0, 200L + it * 40L, xBase = 120f) }
        assertEquals(2, HandwritingSegmenter.splitByGap(strokes, 500L).size)
    }

    @Test
    fun `overlapping halves are never split even if each reads like a character`() = runBlocking {
        // 一个字被写成两段、笔画互相重叠：整段认不出、两半各自都很像字，也不许切成两个字
        val strokes = (0 until 3).map { stroke(0, it * 80L) } +
            (0 until 3).map { stroke(0, 500L + it * 80L) }
        val segments = HandwritingSegmenter.segment(strokes, 500L) { batch ->
            listOf(HandwritingCandidate(if (batch.size >= 6) "乱" else "丁", if (batch.size >= 6) 0.05f else 0.95f))
        }
        assertEquals(1, segments.size)
    }

    @Test
    fun `garbage whole never becomes a single character`() = runBlocking {
        // 整段认不出、也切不出两个像样的字时，仍然把整段交回去而不是丢空
        val strokes = listOf(stroke(0, 0), stroke(1, 4000))
        val segments = HandwritingSegmenter.segment(strokes, 500L) { batch ->
            listOf(HandwritingCandidate("乱", 0.05f))
        }
        assertEquals(1, segments.size)
        assertEquals("乱", segments.single().first().text)
    }

    @Test
    fun `single stroke and empty ink`() = runBlocking {
        assertTrue(HandwritingSegmenter.segment(emptyList(), 500L, predictor(1, 1)).isEmpty())
        val one = HandwritingSegmenter.segment(listOf(stroke(0, 0)), 500L, predictor(1, 1))
        assertEquals(1, one.size)
    }

    @Test
    fun `gaps are measured between strokes`() {
        val strokes = listOf(stroke(0, 0, lengthMs = 100), stroke(0, 400), stroke(0, 500))
        assertEquals(listOf(300L, 60L), HandwritingSegmenter.gapsOf(strokes))
    }
}
