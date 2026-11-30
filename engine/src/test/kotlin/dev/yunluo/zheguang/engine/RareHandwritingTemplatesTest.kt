// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RareHandwritingTemplatesTest {

    /** 每条模板 = 字序号 + keep 组（类序号, 数值），小端。 */
    private fun bin(vararg templates: Pair<Int, List<Pair<Int, Int>>>): ByteArray {
        val keep = templates.first().second.size
        val buffer = ByteBuffer.allocate(templates.size * (2 + keep * 3)).order(ByteOrder.LITTLE_ENDIAN)
        for ((label, entries) in templates) {
            buffer.putShort(label.toShort())
            for ((cls, value) in entries) {
                buffer.putShort(cls.toShort())
                buffer.put(value.toByte())
            }
        }
        return buffer.array()
    }

    @Test
    fun `matching ranks the closest template first`() {
        // 甲 的模板压在 3 号与 5 号类上，乙 压在 7 号类上
        val table = RareHandwritingTemplates.decode(
            labels = "甲乙",
            keep = 2,
            bin = bin(
                0 to listOf(3 to 255, 5 to 128),
                1 to listOf(7 to 255, 9 to 200),
            ),
        )!!
        assertEquals(2, table.templateCount)
        val raw = listOf(3 to 0.5f, 5 to 0.2f, 7 to 0.1f)
        val matched = table.match(raw, limit = 4, minSimilarity = 0.1f)
        assertEquals("甲", matched.first().first)
        assertTrue(matched.any { it.first == "乙" })
    }

    @Test
    fun `buckets are only searched through the query's top classes`() {
        val table = RareHandwritingTemplates.decode(
            labels = "丙",
            keep = 1,
            bin = bin(0 to listOf(7000 to 255)),
        )!!
        // 7000 号类没进查询的前 32 类，模板不会被比到
        val raw = listOf(3 to 0.5f, 5 to 0.2f)
        assertTrue(table.match(raw, limit = 4, minSimilarity = 0.0f).isEmpty())
        // 进了就能命中
        val hit = table.match(listOf(7000 to 0.5f), limit = 4, minSimilarity = 0.0f)
        assertEquals("丙", hit.first().first)
    }

    @Test
    fun `same character keeps its best template`() {
        val table = RareHandwritingTemplates.decode(
            labels = "丁",
            keep = 1,
            bin = bin(
                0 to listOf(3 to 40),
                0 to listOf(3 to 255),
            ),
        )!!
        val hit = table.match(listOf(3 to 0.9f), limit = 4, minSimilarity = 0.0f)
        assertEquals(1, hit.size)
        assertTrue(hit.first().second > 0.5f, "同一字应取更相似的那条，实际 ${hit.first().second}")
    }

    @Test
    fun `broken data decodes to nothing`() {
        assertNull(RareHandwritingTemplates.decode("", 2, ByteArray(8)))
        assertNull(RareHandwritingTemplates.decode("甲", 2, ByteArray(7)))
        assertNull(RareHandwritingTemplates.decode("甲", 0, ByteArray(8)))
    }

    @Test
    fun `empty query returns nothing`() {
        val table = RareHandwritingTemplates.decode("甲", 1, bin(0 to listOf(3 to 255)))!!
        assertTrue(table.match(emptyList(), limit = 4, minSimilarity = 0.0f).isEmpty())
        assertTrue(table.match(listOf(3 to 0f), limit = 4, minSimilarity = 0.0f).isEmpty())
    }
}
