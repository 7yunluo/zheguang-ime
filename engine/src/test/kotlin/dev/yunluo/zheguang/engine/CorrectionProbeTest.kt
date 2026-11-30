// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CorrectionProbeTest {

    private val results = mapOf(
        "nihao" to listOf("你好"),
        "nioha" to listOf("你哦哈"),
        "niyoa" to listOf("你哟啊"),
        "zi" to listOf("字"),
    )

    @Test
    fun stopsAtPenaltySpreadAndRecordsReading() {
        val probe = CorrectionProbe(
            fuzzy = emptyList(),
            typo = listOf(
                InputVariant("nixxx", 1.4),
                InputVariant("nihao", 1.5),
                InputVariant("nioha", 1.9),
                InputVariant("niyoa", 2.2),
            ),
            spread = 0.5,
        )
        val asked = ArrayList<String>()
        while (probe.step { asked += it; results[it].orEmpty() }) Unit
        assertTrue(probe.done)
        // 没有候选的变体跳过，可信度阈值从第一条有候选的算起
        assertEquals(listOf("nixxx", "nihao", "nioha"), asked)
        val result = probe.snapshot()
        assertEquals("nihao", result.reading)
        assertEquals(listOf("nihao", "nioha"), result.variants.map { it.first.input })
        assertEquals(setOf("nihao", "nioha"), result.typoInputs)
    }

    @Test
    fun canBeFinishedInSeveralRounds() {
        val probe = CorrectionProbe(
            fuzzy = listOf(InputVariant("zi", 0.35)),
            typo = listOf(InputVariant("nihao", 1.5)),
            spread = 0.5,
        )
        assertTrue(probe.step { results[it].orEmpty() })
        assertFalse(probe.done)
        val partial = probe.snapshot()
        assertEquals(listOf("zi"), partial.variants.map { it.first.input })
        assertTrue(partial.typoInputs.isEmpty())
        while (probe.step { results[it].orEmpty() }) Unit
        val full = probe.snapshot()
        assertEquals(listOf("zi", "nihao"), full.variants.map { it.first.input })
        // 模糊音不算错字纠正
        assertEquals(setOf("nihao"), full.typoInputs)
    }
}
