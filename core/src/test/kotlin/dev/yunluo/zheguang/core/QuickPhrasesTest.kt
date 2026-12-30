// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QuickPhrasesTest {

    private val hello = QuickPhrase("打招呼", "你好，我是七七。")

    @Test
    fun `encode and decode round trip keeps multi line text`() {
        val items = listOf(hello, QuickPhrase("地址", "第一行\n第二行"))
        assertEquals(items, QuickPhrases.decode(QuickPhrases.encode(items)))
    }

    @Test
    fun `encode keeps everything on one line per phrase`() {
        val encoded = QuickPhrases.encode(listOf(QuickPhrase("两行", "甲\n乙\t丙\\丁")))
        assertEquals(1, encoded.split("\n").size)
        assertTrue('\\' in encoded)
        assertEquals(listOf(QuickPhrase("两行", "甲\n乙\t丙\\丁")), QuickPhrases.decode(encoded))
    }

    @Test
    fun `decode skips empty text and keeps title-less items`() {
        val raw = QuickPhrases.encode(listOf(QuickPhrase("", "只有内容"), QuickPhrase("标题", "")))
        assertEquals(listOf(QuickPhrase("", "只有内容")), QuickPhrases.decode(raw))
    }

    @Test
    fun `decode tolerates single column legacy text`() {
        assertEquals(listOf(QuickPhrase("", "旧格式")), QuickPhrases.decode("旧格式"))
    }

    @Test
    fun `clean folds line breaks out of the title`() {
        val added = QuickPhrases.add(emptyList(), "  名\n称\t  ", "  内容  ")
        assertEquals(listOf(QuickPhrase("名 称", "内容")), added)
    }

    @Test
    fun `add rejects blank text`() {
        assertNull(QuickPhrases.add(emptyList(), "标题", "   "))
        assertEquals(1, QuickPhrases.add(emptyList(), "标题", "内容")?.size)
    }

    @Test
    fun `update remove and move only touch valid indexes`() {
        val items = listOf(hello, QuickPhrase("第二", "二"), QuickPhrase("第三", "三"))
        assertEquals(QuickPhrase("改过", "新内容"), QuickPhrases.update(items, 0, "改过", "新内容")?.first())
        assertNull(QuickPhrases.update(items, 3, "改过", "新内容"))
        assertEquals(listOf(hello, QuickPhrase("第三", "三")), QuickPhrases.remove(items, 1))
        assertEquals(listOf(items[1], hello, items[2]), QuickPhrases.move(items, 1, 0))
        assertNull(QuickPhrases.move(items, 1, 1))
    }

    @Test
    fun `label returns full title or full text when title is blank`() {
        assertEquals("打招呼", hello.label)
        val longTitle = "这是一个超过十个字而且不应该被截断的快捷短语名称"
        assertEquals(longTitle, QuickPhrase(longTitle, "内容").label)
        val longText = "这是一条没有设置名字的长快捷短语内容，应该完整显示不要截断。"
        assertEquals(longText, QuickPhrase("", longText).label)
        assertEquals("第一行\n第二行", QuickPhrase("   ", "第一行\n第二行").label)
    }
}
