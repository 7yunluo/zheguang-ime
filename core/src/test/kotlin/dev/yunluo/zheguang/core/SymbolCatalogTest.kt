// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SymbolCatalogTest {

    @Test
    fun `常用固定排第一且符号表为空`() {
        val first = SymbolCatalog.categories.first()
        assertEquals(SymbolCatalog.COMMON_ID, first.id)
        assertEquals("常用", first.title)
        assertTrue(first.symbols.isEmpty())
    }

    @Test
    fun `分类 id 与标题都不重复`() {
        val ids = SymbolCatalog.categories.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        val titles = SymbolCatalog.categories.map { it.title }
        assertEquals(titles.size, titles.distinct().size)
    }

    @Test
    fun `同一分类里没有重复符号与空项`() {
        SymbolCatalog.categories.forEach { category ->
            assertEquals(category.symbols.distinct(), category.symbols, category.id)
            category.symbols.forEach { symbol ->
                assertTrue(symbol.isNotEmpty() && !symbol.contains('\n'), "${category.id}: $symbol")
            }
        }
        assertEquals(SymbolCatalog.defaults.distinct(), SymbolCatalog.defaults)
    }

    @Test
    fun `每个分类都够铺满一屏`() {
        SymbolCatalog.categories.filter { it.id != SymbolCatalog.COMMON_ID }.forEach { category ->
            assertTrue(category.symbols.size >= 20, "${category.id} 只有 ${category.symbols.size} 个")
        }
        assertTrue(SymbolCatalog.defaults.size >= 40)
    }

    @Test
    fun `按 id 能取到分类`() {
        assertEquals("数学", SymbolCatalog.of("math")?.title)
        assertEquals(null, SymbolCatalog.of("没有这个分类"))
    }

    @Test
    fun `常用记录把刚用过的符号挪到最前`() {
        assertEquals(listOf("！", "，", "。"), SymbolCatalog.rememberRecent(listOf("，", "。"), "！"))
        assertEquals(listOf("。", "，"), SymbolCatalog.rememberRecent(listOf("，", "。"), "。"))
        assertEquals(listOf("，", "。"), SymbolCatalog.rememberRecent(listOf("，", "。"), ""))
        assertEquals(listOf("……", "，"), SymbolCatalog.rememberRecent(listOf("，", "……"), "……"))
    }

    @Test
    fun `常用记录最多留 MAX_RECENT 条`() {
        val recent = (0 until SymbolCatalog.MAX_RECENT).map { it.toString() }
        val next = SymbolCatalog.rememberRecent(recent, "新")
        assertEquals(SymbolCatalog.MAX_RECENT, next.size)
        assertEquals("新", next.first())
        assertFalse(next.contains(recent.last()))
        assertEquals(recent[SymbolCatalog.MAX_RECENT - 2], next.last())
    }
}
