// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeyBubblesTest {

    private fun letter(text: String, label: String, hint: String) = KeySpec(
        KeyAction.TEXT,
        label,
        text,
        hint,
        swipeUp = hint,
    )

    @Test
    fun `中文态字母键长按出大写标点小写`() {
        val cells = KeyBubbles.longPress(letter("a", "A", "~"))
        assertEquals(listOf("A", "~", "a"), cells.map { it.text })
        assertEquals(1, KeyBubbles.defaultIndex(cells))
    }

    @Test
    fun `英文态小写标签同样能出大写`() {
        val cells = KeyBubbles.longPress(letter("q", "q", "1"))
        assertEquals(listOf("Q", "1", "q"), cells.map { it.text })
    }

    @Test
    fun `没有快捷标点时只有大写与小写`() {
        val cells = KeyBubbles.longPress(letter("g", "G", ""))
        assertEquals(listOf("G", "g"), cells.map { it.text })
        assertEquals(0, KeyBubbles.defaultIndex(cells))
    }

    @Test
    fun `数字与工具键没有长按气泡`() {
        assertEquals(emptyList(), KeyBubbles.longPress(letter("2", "ABC", "2")))
        assertEquals(
            emptyList(),
            KeyBubbles.longPress(KeySpec(KeyAction.SHIFT, "⇧", icon = KeyIcon.SHIFT)),
        )
    }

    @Test
    fun `按下气泡取实际提交的字符`() {
        assertEquals("a", KeyBubbles.preview(letter("a", "A", "~")))
        assertEquals("A", KeyBubbles.preview(letter("A", "A", "~")))
        assertEquals("，", KeyBubbles.preview(KeySpec(KeyAction.COMMA, "，")))
    }

    @Test
    fun `九键多字母键帽的按下气泡显示提交的数字`() {
        val key = KeyboardLayouts.nineKey().rows[1][2]
        assertEquals("ABC", key.label)
        assertEquals("2", KeyBubbles.preview(key))
        assertEquals(listOf("A", "B", "C"), KeyBubbles.longPress(key).map { it.text })
    }

    @Test
    fun `字形键的按下气泡显示单字键帽`() {
        assertEquals("一", KeyBubbles.preview(KeyboardLayouts.stroke().rows[1][1]))
        assertEquals("ㄅ", KeyBubbles.preview(KeyboardLayouts.zhuyin().rows[1][0]))
    }

    @Test
    fun `字形键不弹大小写气泡`() {
        val shapeKeys = listOf(
            KeyboardLayouts.stroke().rows[1][1],
            KeyboardLayouts.zhuyin().rows[1][0],
            KeyboardLayouts.cangjie().rows[1][1],
        )
        for (spec in shapeKeys) {
            val kinds = KeyBubbles.longPress(spec).map { it.kind }
            assertTrue(kinds.none { it == KeyBubbleKind.UPPER || it == KeyBubbleKind.LOWER })
        }
    }

    @Test
    fun `空格与工具键不弹按下气泡`() {
        assertNull(KeyBubbles.preview(KeySpec(KeyAction.SPACE, "空格", " ")))
        assertNull(KeyBubbles.preview(KeySpec(KeyAction.TOOL_LAYOUT, "工具", isTool = true)))
        assertNull(KeyBubbles.preview(KeySpec(KeyAction.BACKSPACE, "⌫", icon = KeyIcon.BACKSPACE)))
        assertNull(KeyBubbles.preview(KeySpec(KeyAction.SEPARATOR, "分词")))
    }

    @Test
    fun `退格上滑清空下滑撤销`() {
        assertEquals("清空", KeyBubbles.backspaceSwipe(KeyFlick.UP))
        assertEquals("撤销", KeyBubbles.backspaceSwipe(KeyFlick.DOWN))
    }

    @Test
    fun `长按回车给出提示文字`() {
        assertEquals("换行", KeyBubbles.longPressHint(KeySpec(KeyAction.ENTER, "换行")))
        assertNull(KeyBubbles.longPressHint(KeySpec(KeyAction.SPACE, "空格", " ")))
        assertNull(KeyBubbles.longPressHint(letter("a", "A", "~")))
    }
}
