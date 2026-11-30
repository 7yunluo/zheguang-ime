// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.InkPoint
import dev.yunluo.zheguang.core.InkStroke
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class HandwritingChainTest {

    /** 第 [index] 笔，y 就是它的序号，假模型靠它认出「这一段的起止笔画」。 */
    private fun stroke(index: Int, timeMs: Long): InkStroke = InkStroke(
        listOf(
            InkPoint(0f, index.toFloat(), timeMs),
            InkPoint(10f, index.toFloat(), timeMs + 10L),
        ),
    )

    /** 造一板笔迹：每笔间隔 [gapMs]，第 [pauseAt] 笔之前额外停 [pauseMs]。 */
    private fun ink(
        count: Int,
        gapMs: Long,
        pauseAt: Int = -1,
        pauseMs: Long = 0L,
    ): List<InkStroke> {
        val strokes = ArrayList<InkStroke>(count)
        var time = 1_000L
        for (index in 0 until count) {
            if (index > 0) time += gapMs
            if (index == pauseAt) time += pauseMs
            strokes += stroke(index, time)
            time += 10L
        }
        return strokes
    }

    /** 假识别器：按「段包含哪些笔画」给预设候选，没预设的段给低分。 */
    private class FakeModel(
        val total: Int,
        val answers: Map<Pair<Int, Int>, List<HandwritingCandidate>>,
        val fallback: List<HandwritingCandidate> = listOf(HandwritingCandidate("某", 0.05f)),
    ) {
        var calls = 0

        suspend fun predict(strokes: List<InkStroke>): List<HandwritingCandidate> {
            calls++
            val start = strokes.first().points.first().y.toInt()
            val end = start + strokes.size
            return answers[start to end] ?: fallback
        }
    }

    private fun candidates(vararg pairs: Pair<String, Float>) =
        pairs.map { (text, score) -> HandwritingCandidate(text, score) }

    @Test
    fun `whole ink that looks like a character is recognised once`() = runBlocking {
        val strokes = ink(count = 12, gapMs = 100L)
        val model = FakeModel(
            12,
            mapOf(
                (0 to 12) to candidates("赢" to 0.6f),
                (0 to 6) to candidates("部" to 0.9f),
                (6 to 12) to candidates("首" to 0.9f),
            ),
        )
        val segments = HandwritingChain().segment(strokes, 500L, predict = model::predict)
        assertEquals(
            1,
            segments.size,
            "段=${segments.map { it.startStroke to it.strokeCount }} 调用=${model.calls}",
        )
        assertEquals("赢", segments.first().candidates.first().text)
        // 整段一次 + 单段结果一次，不做切点枚举
        assertTrue(model.calls <= 2, "不该枚举切点，实际问了 ${model.calls} 次")
    }

    @Test
    fun `pause between two characters splits them`() = runBlocking {
        val strokes = ink(count = 10, gapMs = 100L, pauseAt = 5, pauseMs = 1_200L)
        val model = FakeModel(
            10,
            mapOf(
                (0 to 10) to candidates("伪" to 0.2f),
                (0 to 5) to candidates("你" to 0.9f),
                (5 to 10) to candidates("好" to 0.85f),
            ),
        )
        val segments = HandwritingChain().segment(strokes, 500L, predict = model::predict)
        assertEquals(2, segments.size)
        assertEquals(listOf("你", "好"), segments.map { it.candidates.first().text })
        assertEquals(listOf(0 to 5, 5 to 10), segments.map { it.startStroke to (it.startStroke + it.strokeCount) })
    }

    @Test
    fun `no pause and no side gap keeps it one segment even when the whole ink scores low`() = runBlocking {
        // 整段分低也不切：切开会把「你」拼成「仃尔」，而两个字的并排会有侧向空隙
        val strokes = ink(count = 8, gapMs = 80L)
        val model = FakeModel(
            8,
            mapOf(
                (0 to 8) to candidates("你" to 0.14f),
                (0 to 4) to candidates("仃" to 0.45f),
                (4 to 8) to candidates("尔" to 0.39f),
            ),
        )
        val segments = HandwritingChain().segment(strokes, 500L, predict = model::predict)
        assertEquals(1, segments.size)
        assertEquals("你", segments.first().candidates.first().text)
    }

    @Test
    fun `weak fragment never turns one shy character into several`() = runBlocking {
        val strokes = ink(count = 2, gapMs = 80L)
        val model = FakeModel(
            2,
            mapOf(
                (0 to 2) to candidates("彐" to 0.4f),
                (0 to 1) to candidates("一" to 0.9f),
                (1 to 2) to candidates("丨" to 0.1f),
            ),
        )
        val segments = HandwritingChain().segment(strokes, 500L, predict = model::predict)
        assertEquals(1, segments.size)
        assertEquals("彐", segments.first().candidates.first().text)
    }

    @Test
    fun `parts that add up to a whole character stay one segment`() = runBlocking {
        val strokes = ink(count = 3, gapMs = 80L)
        val model = FakeModel(
            3,
            mapOf(
                (0 to 3) to candidates("张" to 0.95f),
                (0 to 2) to candidates("弓" to 0.9f),
                (2 to 3) to candidates("卜" to 0.6f),
            ),
        )
        val segments = HandwritingChain().segment(strokes, 500L, predict = model::predict)
        assertEquals(1, segments.size)
        assertEquals("张", segments.first().candidates.first().text)
    }

    @Test
    fun `characters written side by side are split even when the whole ink looks like one`() = runBlocking {
        // 两句「你」「好」并排写在板上：整段被模型认成一个字（分还很高），要靠横向空隙切开
        val strokes = ArrayList<InkStroke>()
        var time = 1_000L
        for (index in 0 until 5) {
            strokes += InkStroke(
                listOf(InkPoint(0f, index.toFloat(), time), InkPoint(40f, index + 90f, time + 10L)),
            )
            time += 100L
        }
        for (index in 5 until 10) {
            strokes += InkStroke(
                listOf(InkPoint(150f, index.toFloat(), time), InkPoint(260f, index + 90f, time + 10L)),
            )
            time += 100L
        }
        val model = FakeModel(
            10,
            mapOf(
                (0 to 10) to candidates("伪" to 0.9f),
                (0 to 5) to candidates("你" to 0.9f),
                (5 to 10) to candidates("好" to 0.8f),
            ),
        )
        val bounds = dev.yunluo.zheguang.core.HandwritingInk.boundsOf(strokes)!!
        assertTrue(
            bounds.width / bounds.height >= 1.7f,
            "测试数据本身要够宽：宽 ${bounds.width} 高 ${bounds.height}",
        )
        val asked = mutableListOf<Int>()
        val segments = HandwritingChain().segment(strokes, 500L, predict = { batch ->
            asked += batch.size
            model.predict(batch)
        })
        assertEquals(
            2,
            segments.size,
            "段=${segments.map { it.startStroke to it.strokeCount }} 问过=$asked 宽 ${bounds.width} 高 ${bounds.height}",
        )
        assertEquals(listOf("你", "好"), segments.map { it.candidates.first().text })
    }

    @Test
    fun `slow steady writing is not split by absolute gaps`() = runBlocking {
        val strokes = ink(count = 17, gapMs = 450L)
        val model = FakeModel(
            17,
            mapOf(
                (0 to 17) to candidates("赢" to 0.6f),
                (0 to 8) to candidates("部" to 0.85f),
                (8 to 17) to candidates("首" to 0.85f),
            ),
        )
        val segments = HandwritingChain().segment(strokes, 500L, predict = model::predict)
        assertEquals(1, segments.size)
    }

    @Test
    fun `long pause still splits when writing is slow`() = runBlocking {
        val strokes = ink(count = 10, gapMs = 400L, pauseAt = 5, pauseMs = 1_200L)
        val model = FakeModel(
            10,
            mapOf(
                (0 to 10) to candidates("伪" to 0.2f),
                (0 to 5) to candidates("你" to 0.9f),
                (5 to 10) to candidates("好" to 0.85f),
            ),
        )
        val segments = HandwritingChain().segment(strokes, 500L, predict = model::predict)
        assertEquals(2, segments.size)
    }

    @Test
    fun `pause setting scales the boundary`() = runBlocking {
        val strokes = ink(count = 10, gapMs = 100L, pauseAt = 5, pauseMs = 500L)
        val model = FakeModel(
            10,
            mapOf(
                (0 to 10) to candidates("好" to 0.6f),
                (0 to 5) to candidates("你" to 0.9f),
                (5 to 10) to candidates("好" to 0.85f),
            ),
        )
        // 停笔 500ms：字间那一下明显长于字内，算换字，切开
        assertEquals(2, HandwritingChain().segment(strokes, 500L, predict = model::predict).size)
        // 停笔调到 2000ms：同一个间隔折算成 147ms，混在字内间隔里看不出停顿，合成一个字
        assertEquals(1, HandwritingChain().segment(strokes, 2_000L, predict = model::predict).size)
    }

    @Test
    fun `first-stroke-only and empty ink`() = runBlocking {
        var calls = 0
        val model: suspend (List<InkStroke>) -> List<HandwritingCandidate> = {
            calls++
            candidates("一" to 0.9f)
        }
        assertTrue(HandwritingChain().segment(emptyList(), 500L, predict = model).isEmpty())
        val single = HandwritingChain().segment(ink(1, 100L), 500L, predict = model)
        assertEquals(1, single.size)
        assertEquals(1, calls)
    }

    @Test
    fun `probe budget keeps worst case bounded`() = runBlocking {
        val strokes = ink(count = 10, gapMs = 80L)
        val model = FakeModel(10, mapOf((0 to 10) to candidates("伪" to 0.2f)))
        val segments = HandwritingChain().segment(strokes, 500L, predict = model::predict)
        // 预算用完就退回整段，不会把 30 多段全认一遍
        assertTrue(model.calls <= 61, "实际 ${model.calls} 次")
        assertEquals(1, segments.size)
    }

    @Test
    fun `overlapped writing jumping back to top splits two characters`() = runBlocking {
        // 第一个字从 y=10 写到 y=90（第 0..2 笔），停 260ms 后跳回 y=15 写第二个字（第 3..5 笔）
        val ys = listOf(10f, 50f, 90f, 15f, 55f, 95f)
        val strokes = ArrayList<InkStroke>(ys.size)
        var time = 1_000L
        for ((index, y) in ys.withIndex()) {
            if (index > 0) time += if (index == 3) 260L else 80L
            strokes += InkStroke(
                listOf(
                    InkPoint(index.toFloat(), y, time),
                    InkPoint(index.toFloat() + 20f, y, time + 10L),
                ),
            )
            time += 10L
        }
        val model = FakeModel(
            6,
            mapOf(
                (0 to 6) to candidates("乱" to 0.15f),
                (0 to 3) to candidates("三" to 0.90f),
                (3 to 6) to candidates("王" to 0.88f),
            ),
        )
        val segments = HandwritingChain().segment(strokes, 500L, predict = { batch ->
            val start = batch.first().points.first().x.toInt()
            val end = start + batch.size
            model.answers[start to end] ?: model.fallback
        })
        assertEquals(2, segments.size)
        assertEquals(listOf("三", "王"), segments.map { it.candidates.first().text })
    }
}
