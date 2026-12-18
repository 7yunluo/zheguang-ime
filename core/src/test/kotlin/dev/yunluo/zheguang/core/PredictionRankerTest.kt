// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import dev.yunluo.zheguang.core.PredictionRanker.Candidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PredictionRankerTest {
    @Test
    fun `联想固定首选且同一次推理能把第九位的词提到首屏`() {
        val words = listOf("证", "吗", "我", "工资", "钱", "啊", "了", "吧", "奖金")
        val candidates = words.map { Candidate(it, 1.0) }
        val ranked = PredictionRanker.rerankNextWords("等我领了", candidates) { context, batch ->
            assertEquals("等我领了", context)
            assertEquals(words, batch)
            floatArrayOf(-10f, -6f, -6f, -1f, -3f, -7f, -8f, -9f, -2f)
        }
        assertEquals(listOf("证", "工资", "奖金", "钱", "吗", "我", "啊", "了", "吧"), ranked.map { it.word })
    }

    @Test
    fun `模型需要更大分差才能超过融合权重高的词`() {
        val candidates = PredictionFusion.mergeScored(
            contexts = emptyList(),
            rime = listOf("工资", "奖金", "钱"),
            personal = null,
            wholeWord = true,
        )
        val ranked = PredictionRanker.rerankNextWords("等我领了", candidates) { _, _ ->
            floatArrayOf(-4f, -3f, -2f)
        }
        assertSame(candidates, ranked)
    }

    @Test
    fun `只有首屏外的顺序变化时跳过刷新`() {
        val candidates = listOf("一", "二", "三", "四", "五", "六", "七").map { Candidate(it, 1.0) }
        val ranked = PredictionRanker.rerankNextWords("上文", candidates) { _, _ ->
            floatArrayOf(-1f, -2f, -3f, -4f, -5f, -9f, -6f)
        }
        assertSame(candidates, ranked)
    }

    @Test
    fun `联想批次同时限制词数和总字数，批次外的词保持原位`() {
        for ((word, limit) in listOf("词" to 16, "长词组" to 10)) {
            val candidates = List(20) { Candidate(word, 1.0) }
            val ranked = PredictionRanker.rerankNextWords("上文", candidates) { _, batch ->
                assertEquals(limit, batch.size)
                FloatArray(limit) { it.toFloat() }
            }
            assertSame(candidates[limit - 1], ranked[1])
            assertSame(candidates[limit], ranked[limit])
        }
    }

    @Test
    fun `联想缺上文或候选不足时跳过打分，超时异常和微小分差沿用原序`() {
        val words = listOf("好的", "啊", "吧").map { Candidate(it, 1.0) }
        assertEquals(words, PredictionRanker.rerankNextWords("", words) { _, _ -> error("缺上文") })
        assertEquals(words.take(2), PredictionRanker.rerankNextWords("我", words.take(2)) { _, _ -> error("仅两个词") })
        for (scores in listOf(null, floatArrayOf(1f), floatArrayOf(0f, 0f, Float.NaN), floatArrayOf(0f, 0f, 0.3f))) {
            assertSame(words, PredictionRanker.rerankNextWords("我", words) { _, _ -> scores })
        }
    }

    private fun signal(weight: Double, vararg entries: Pair<String, Double>) =
        PredictionRanker.Signal(weight, entries.toList())

    @Test
    fun `两路都支撑的词排在单路高分之前`() {
        val ranked = PredictionRanker.rank(
            listOf(
                signal(1.0, "甲" to 1.0, "乙" to 0.5),
                signal(0.8, "乙" to 1.0, "丙" to 0.5),
            ),
            3,
        )
        // 乙：0.8 + 0.5 = 1.3，甲：1.0，丙：0.4
        assertEquals(listOf("乙", "甲", "丙"), ranked)
    }

    @Test
    fun `多路叠加能压过单路的最高分`() {
        val ranked = PredictionRanker.rank(
            listOf(
                signal(1.0, "甲" to 1.0),
                signal(0.8, "乙" to 1.0),
                signal(2.0, "乙" to 0.9),
            ),
            2,
        )
        assertEquals("乙", ranked.first())
    }

    @Test
    fun `单路时保持路内顺序`() {
        val ranked = PredictionRanker.rank(
            listOf(signal(1.0, "一" to 3.0, "二" to 2.0, "三" to 1.0)),
            8,
        )
        assertEquals(listOf("一", "二", "三"), ranked)
    }

    @Test
    fun `原始分的量纲不影响结果`() {
        val small = PredictionRanker.rank(listOf(signal(1.0, "一" to 0.001, "二" to 0.002)), 2)
        val large = PredictionRanker.rank(listOf(signal(1.0, "一" to 10.0, "二" to 20.0)), 2)
        assertEquals(small, large)
        assertEquals(listOf("二", "一"), small)
    }

    @Test
    fun `空信号与零权重被忽略`() {
        val ranked = PredictionRanker.rank(
            listOf(
                PredictionRanker.Signal(1.0, emptyList()),
                signal(0.0, "甲" to 1.0),
                signal(1.0, "乙" to 1.0),
            ),
            8,
        )
        assertEquals(listOf("乙"), ranked)
    }

    @Test
    fun `重词只出现一次`() {
        val ranked = PredictionRanker.rank(
            listOf(signal(1.0, "甲" to 1.0), signal(1.0, "甲" to 1.0)),
            8,
        )
        assertEquals(listOf("甲"), ranked)
    }

    @Test
    fun `超过上限时截断`() {
        val ranked = PredictionRanker.rank(
            listOf(signal(1.0, "一" to 3.0, "二" to 2.0, "三" to 1.0)),
            2,
        )
        assertEquals(2, ranked.size)
        assertTrue(ranked.containsAll(listOf("一", "二")))
    }
}
