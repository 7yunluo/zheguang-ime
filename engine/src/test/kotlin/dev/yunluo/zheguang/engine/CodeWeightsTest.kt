// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CodeWeightsTest {

    @Test
    fun keepsTheHighestWeightPerCode() {
        val weights = CodeWeights.of(
            sequenceOf(
                "women" to 1000,
                "women" to 5000,
                "nihao" to 300,
            ),
        )
        assertEquals(2, weights.size)
        assertEquals(5000, weights.weightOf("women"))
        assertEquals(300, weights.weightOf("nihao"))
        // 表里没有的读音返回 0
        assertEquals(0, weights.weightOf("womenn"))
        assertEquals(0, weights.weightOf(""))
    }

    @Test
    fun dropsTheColdestReadings() {
        val weights = CodeWeights.of(
            sequenceOf(
                "hot" to CodeWeights.MIN_WEIGHT,
                "cold" to CodeWeights.MIN_WEIGHT - 1,
            ),
        )
        assertEquals(1, weights.size)
        assertEquals(CodeWeights.MIN_WEIGHT, weights.weightOf("hot"))
        assertEquals(0, weights.weightOf("cold"))
    }

    @Test
    fun readsTheRimeDictionaryBody() {
        val weights = CodeWeights.fromRimeDict(
            sequenceOf(
                "# Rime dictionary",
                "name: test",
                "...",
                "我们\two men\t474118",
                "沃本\two ben\t4470",
                "太冷门\two men\t3",
            ).asSequence(),
        )
        assertEquals(474118, weights.weightOf("women"))
        assertEquals(4470, weights.weightOf("woben"))
        // 同一个读音只留最大值，「太冷门」那条被丢掉
        assertTrue(weights.size >= 2)
        assertTrue(weights.weightOf("women") > weights.weightOf("woben"))
    }

    @Test
    fun emptyTableNeverHits() {
        assertEquals(0, CodeWeights.EMPTY.weightOf("women"))
        assertEquals(0, CodeWeights.EMPTY.size)
    }
}
