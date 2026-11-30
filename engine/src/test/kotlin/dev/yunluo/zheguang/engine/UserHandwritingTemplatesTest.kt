// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UserHandwritingTemplatesTest {

    private fun entries(vararg pairs: Pair<Int, Float>) = pairs.toList()

    @Test
    fun `learned template matches the same ink again`() {
        val table = UserHandwritingTemplates.empty()
        table.add("犇", entries(3 to 0.8f, 5 to 0.6f))
        val hit = table.match(entries(3 to 0.8f, 5 to 0.6f), limit = 3, minSimilarity = 0.85f)
        assertEquals("犇", hit.first().first)
        assertTrue(hit.first().second > 0.99f, "同一份特征应该几乎完全重合，实际 ${hit.first().second}")
    }

    @Test
    fun `unfamiliar ink is not matched`() {
        val table = UserHandwritingTemplates.empty()
        table.add("犇", entries(3 to 0.8f, 5 to 0.6f))
        assertTrue(table.match(entries(100 to 0.9f), limit = 3, minSimilarity = 0.85f).isEmpty())
    }

    @Test
    fun `same character keeps only the newest templates`() {
        val table = UserHandwritingTemplates.empty()
        repeat(UserHandwritingTemplates.MAX_PER_WORD + 2) { index ->
            table.add("犇", entries(index to 1f))
        }
        assertEquals(UserHandwritingTemplates.MAX_PER_WORD, table.count)
        // 最早的几条被丢掉了，最新的还在
        assertTrue(table.match(entries(0 to 1f), 3, 0.5f).isEmpty())
        assertTrue(table.match(entries(UserHandwritingTemplates.MAX_PER_WORD + 1 to 1f), 3, 0.5f).isNotEmpty())
    }

    @Test
    fun `removing one word keeps the others`() {
        val table = UserHandwritingTemplates.empty()
        table.add("犇", entries(3 to 1f))
        table.add("垚", entries(7 to 1f))
        assertTrue(table.remove("犇"))
        assertEquals(1, table.count)
        assertTrue(table.remove(""))
        assertEquals(0, table.count)
    }

    @Test
    fun `templates survive a save and load round trip`() {
        val table = UserHandwritingTemplates.empty()
        table.add("犇", entries(3 to 0.8f, 5 to 0.6f))
        val restored = UserHandwritingTemplates.parse(table.serialize())
        assertEquals(1, restored.count)
        assertEquals("犇", restored.match(entries(3 to 0.8f, 5 to 0.6f), 3, 0.85f).first().first)
    }

    @Test
    fun `broken lines are skipped`() {
        val restored = UserHandwritingTemplates.parse("坏行\n犇\t3,0.5\n\n\t1,1\n")
        assertEquals(1, restored.count)
    }

    @Test
    fun `features keep the strongest classes and normalise them`() {
        val raw = listOf(7 to 0.5f, 9 to 0.3f, 11 to 0.2f)
        val entries = HandwritingFeatures.templateEntries(raw, keep = 2)
        assertEquals(listOf(7, 9), entries.map { it.first })
        val norm = kotlin.math.sqrt(entries.sumOf { (it.second * it.second).toDouble() })
        // 归一化按全部候选算，只取前 2 项时模长小于 1：sqrt(0.5 + 0.3)
        assertTrue(kotlin.math.abs(norm - 0.894) < 1e-2, "前两项的模长应约 0.894，实际 $norm")
    }
}
