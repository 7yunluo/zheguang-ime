// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 字形输入的「这段码选过什么字」次数表。 */
class ShapeLearnedTest {

    @Test
    fun recordAndPromote() {
        val table = LinkedHashMap<String, MutableMap<String, Int>>()
        assertTrue(ShapeLearned.record(table, "s", "上"))
        assertTrue(ShapeLearned.record(table, "s", "上"))
        assertTrue(ShapeLearned.record(table, "s", "卜"))
        // 候选里本来就有这两个字时，按次数把「上」提到最前
        val candidates = listOf("卜", "上", "小", "口")
        assertEquals(listOf("上", "卜", "小", "口"), ShapeLearned.promote(candidates, table, "s"))
        // 别的码不受影响
        assertEquals(candidates, ShapeLearned.promote(candidates, table, "h"))
        // 候选里没有的词不会被硬塞进去
        assertEquals(candidates, ShapeLearned.promote(candidates, mapOf("s" to mapOf("丁" to 9)), "s"))
    }

    @Test
    fun serializeRoundTrip() {
        val table = LinkedHashMap<String, MutableMap<String, Int>>()
        ShapeLearned.record(table, "h's", "一上")
        ShapeLearned.record(table, "h", "一")
        val text = ShapeLearned.serialize(table)
        val parsed = ShapeLearned.parse(text)
        assertEquals(setOf("h's", "h"), parsed.keys)
        assertEquals(1, parsed["h's"]?.get("一上"))
        assertEquals(1, parsed["h"]?.get("一"))
    }

    @Test
    fun forgetRemovesWord() {
        val table = LinkedHashMap<String, MutableMap<String, Int>>()
        ShapeLearned.record(table, "h", "一")
        ShapeLearned.record(table, "s", "上")
        assertTrue(ShapeLearned.forget(table, "上"))
        assertFalse(ShapeLearned.forget(table, "上"))
        // 空掉的那一桶也要收走
        assertEquals(setOf("h"), table.keys)
        assertEquals<Map<String, Int>?>(mapOf("一" to 1), table["h"])
    }

    @Test
    fun decrementRollsBackSingleLearn() {
        val table = LinkedHashMap<String, MutableMap<String, Int>>()
        ShapeLearned.record(table, "sz", "国")
        ShapeLearned.record(table, "sz", "国")
        assertTrue(ShapeLearned.decrement(table, "sz", "国"))
        assertEquals(1, table["sz"]?.get("国"))
        assertTrue(ShapeLearned.decrement(table, "sz", "国"))
        assertFalse(table.containsKey("sz"))
        assertFalse(ShapeLearned.decrement(table, "sz", "国"))
    }
}
