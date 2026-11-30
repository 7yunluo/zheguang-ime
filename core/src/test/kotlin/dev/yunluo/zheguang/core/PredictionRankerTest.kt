// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PredictionRankerTest {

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
