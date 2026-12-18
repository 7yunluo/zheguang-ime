// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContinuationTableTest {

    @Test
    fun `资源随包可用`() {
        assertTrue(ContinuationTable.available)
    }

    @Test
    fun `上下文命中给带概率的候选`() {
        val row = ContinuationTable.candidates("谢谢")
        assertEquals("你", row.first().text)
        // 概率按从高到低排
        assertTrue(row.zipWithNext().all { (a, b) -> a.probability >= b.probability })
        assertTrue(row.first().probability in 0f..1f)
        assertEquals("也", ContinuationTable.candidates("我").first().text)
    }

    @Test
    fun `条数受 limit 约束`() {
        assertEquals(3, ContinuationTable.candidates("谢谢", limit = 3).size)
    }

    @Test
    fun `查不到时返回空表`() {
        assertTrue(ContinuationTable.candidates("").isEmpty())
        assertTrue(ContinuationTable.candidates("zzzz").isEmpty())
    }

    @Test
    fun `整词模式跳过一字回退`() {
        // 「丶」在表里只有一字上下文那一行：普通查询能命中，整词模式不再回退到那里
        assertEquals("东西", ContinuationTable.candidates("丶").first().text)
        assertTrue(ContinuationTable.candidates("丶", wholeWordOnly = true).isEmpty())
    }

    @Test
    fun `完整句首和长句末尾使用不同的搭配`() {
        val start = ContinuationTable.candidatesCascading("我觉得")
        val suffix = ContinuationTable.candidatesCascading("我觉得", sentenceStart = false)
        assertTrue(start.isNotEmpty() && suffix.isNotEmpty())
        assertTrue(start != suffix, "句首记录应当改变后继的概率分布")
        assertEquals(suffix, ContinuationTable.candidatesCascading("。我觉得"))
        assertEquals(start.size, start.distinctBy { it.text }.size)
        assertEquals(start.take(3), ContinuationTable.candidatesCascading("我觉得", limit = 3))
    }

    @Test
    fun `级联回退突破单行条数瓶颈且保持长上下文首选领先`() {
        val singleRow = ContinuationTable.candidates("今天天气", wholeWordOnly = true)
        val cascaded = ContinuationTable.candidatesCascading("今天天气", limit = 16, wholeWordOnly = true)
        assertTrue(cascaded.size > singleRow.size, "级联回退应补齐更多续写候选：single=${singleRow.size}, cascaded=${cascaded.size}")
        if (singleRow.isNotEmpty()) {
            assertEquals(singleRow.first().text, cascaded.first().text)
        }
        assertTrue(cascaded.zipWithNext().all { (a, b) -> a.probability >= b.probability })
    }
}
