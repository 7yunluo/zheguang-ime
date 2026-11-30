// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KeyboardLayoutsTest {

    private fun leadingKey(chinese: Boolean, typing: Boolean = false): KeySpec =
        KeyboardLayouts.qwerty(chinese = chinese, typing = typing).rows[3].first()

    @Test
    fun `tool notice dot marks the tool key`() {
        val layout = KeyboardLayouts.qwerty(showToolbar = true)
        val tool = layout.rows.first().first()
        assertEquals(KeyAction.TOOL_LAYOUT, tool.action)
        assertTrue(!tool.noticeDot)
        assertTrue(layout.withToolNoticeDot().rows.first().first().noticeDot)
        assertTrue(!layout.withToolNoticeDot(false).rows.first().first().noticeDot)
    }

    @Test
    fun `active tools marks matching toolbar shortcut`() {
        val layout = KeyboardLayouts.qwerty(
            showToolbar = true,
            tools = listOf("tool_handwriting", "tool_emoji"),
        ).withActiveTools(setOf("tool_handwriting"))
        val shortcuts = layout.rows.first().filter { it.action == KeyAction.TOOL_SHORTCUT }
        assertEquals(2, shortcuts.size)
        assertTrue(shortcuts.first { it.toolId == "tool_handwriting" }.active)
        assertTrue(!shortcuts.first { it.toolId == "tool_emoji" }.active)
    }

    @Test
    fun `chinese qwerty shows separator only while typing`() {
        val typing = leadingKey(chinese = true, typing = true)
        assertEquals(KeyAction.SEPARATOR, typing.action)
        assertEquals("分词", typing.label)
        assertEquals(1.5f, typing.weight)
        assertEquals(KeyAction.SHIFT, leadingKey(chinese = true).action)
    }

    @Test
    fun `separator key can be turned off while typing`() {
        val key = KeyboardLayouts.qwerty(chinese = true, typing = true, shiftSeparator = false).rows[3].first()
        assertEquals(KeyAction.SHIFT, key.action)
        assertEquals(KeyIcon.SHIFT, key.icon)
    }

    @Test
    fun `separator moves onto the shift flick when the key is off`() {
        val up = KeyboardLayouts.qwerty(chinese = true, typing = true, shiftSeparator = false).rows[3].first()
        assertEquals("分词", up.hint)
        assertEquals(KeyAction.SEPARATOR, up.swipeUpAction)
        assertEquals(null, up.swipeDownAction)

        // 关掉快捷标点时按上滑算
        val off = KeyboardLayouts.qwerty(
            chinese = true,
            shiftSeparator = false,
            punctuationSwipe = QuickPunctuation.Swipe.OFF,
        ).rows[3].first()
        assertEquals(KeyAction.SEPARATOR, off.swipeUpAction)

        val down = KeyboardLayouts.qwerty(
            chinese = true,
            shiftSeparator = false,
            punctuationSwipe = QuickPunctuation.Swipe.DOWN,
        ).rows[3].first()
        assertEquals(KeyAction.SEPARATOR, down.swipeDownAction)
        assertEquals(null, down.swipeUpAction)

        // 英文下 Shift 不挂分词
        val english = KeyboardLayouts.qwerty(chinese = false, shiftSeparator = false).rows[3].first()
        assertEquals("", english.hint)
        assertEquals(null, english.swipeUpAction)
    }

    @Test
    fun `english qwerty keeps shift first on the shift row`() {
        val key = leadingKey(chinese = false)
        assertEquals(KeyAction.SHIFT, key.action)
        assertEquals(KeyIcon.SHIFT, key.icon)
        assertEquals(1.5f, key.weight)
    }

    @Test
    fun `english comma carries dictionary badge`() {
        val letterMode = KeyboardLayouts.qwerty(chinese = false).rows.last()[2]
        assertEquals(KeyIcon.DICTIONARY, letterMode.badgeIcon)
        assertTrue(!letterMode.badgeActive)

        val wordMode = KeyboardLayouts.qwerty(chinese = false, englishWordMode = true).rows.last()[2]
        assertEquals(KeyIcon.DICTIONARY, wordMode.badgeIcon)
        assertTrue(wordMode.badgeActive)

        val chinese = KeyboardLayouts.qwerty(chinese = true).rows.last()[2]
        assertEquals(null, chinese.badgeIcon)
    }

    @Test
    fun `japanese home row has long vowel key after l`() {
        val row = KeyboardLayouts.qwerty(chinese = false, japanese = true, showToolbar = false).rows[1]
        assertEquals("l", row[row.size - 2].text)
        assertEquals("ー", row.last().label)
        assertEquals(KeyAction.TEXT, row.last().action)
    }

    @Test
    fun `language key carries globe badge`() {
        val key = KeyboardLayouts.qwerty(chinese = false).rows.last()
            .first { it.action == KeyAction.LANGUAGE }
        assertEquals("EN", key.label)
        assertEquals(KeyIcon.LANGUAGE, key.badgeIcon)
    }

    @Test
    fun `language key accepts pair label and active code`() {
        val key = KeyboardLayouts.qwerty(
            chinese = false,
            showToolbar = false,
            languageLabel = "中/英",
            languageCode = "en",
        ).rows.last().first { it.action == KeyAction.LANGUAGE }
        assertEquals("中/英", key.label)
        assertEquals("en", key.languageCode)
        assertEquals(KeyIcon.LANGUAGE, key.badgeIcon)
    }

    @Test
    fun `caps lock icon only appears with shift held`() {
        val caps = KeyboardLayouts.qwerty(shifted = true, chinese = false, caps = true).rows[3].first()
        assertEquals(KeyIcon.CAPS, caps.icon)
        assertTrue(caps.active)
        assertEquals(
            KeyAction.SEPARATOR,
            KeyboardLayouts.qwerty(shifted = true, chinese = true, caps = true, typing = true).rows[3].first().action,
        )
    }
}
