// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 候选区工具栏的入口表与顺序编辑。 */
class ToolBarShortcutsTest {

    @Test
    fun `没设过时用出厂的四个`() {
        assertEquals(ToolBarShortcuts.defaults, ToolBarShortcuts.decode(""))
        assertEquals(4, ToolBarShortcuts.defaults.size)
    }

    @Test
    fun `带前缀的空串表示用户把工具栏清空了`() {
        assertEquals(emptyList<String>(), ToolBarShortcuts.decode(ToolBarShortcuts.encode(emptyList())))
    }

    @Test
    fun `编解码来回一趟不变`() {
        val ids = listOf("tool_language", "tool_emoji", "tool_quick_phrase")
        assertEquals(ids, ToolBarShortcuts.decode(ToolBarShortcuts.encode(ids)))
    }

    @Test
    fun `认不出的 id、重复与超量都清掉`() {
        val raw = ToolBarShortcuts.PREFIX +
            listOf("tool_emoji", "nope", "tool_emoji", "tool_language", "tool_sound", "tool_floating", "tool_handwriting", "tool_night")
                .joinToString(",")
        val decoded = ToolBarShortcuts.decode(raw)
        assertEquals(ToolBarShortcuts.MAX_TOOLS, decoded.size)
        assertTrue("nope" !in decoded)
        assertEquals("tool_emoji", decoded.first())
    }

    @Test
    fun `满了就不再加，重复的也不再加`() {
        val full = List(ToolBarShortcuts.MAX_TOOLS) { ToolBarShortcuts.all[it].id }
        assertEquals(full, ToolBarShortcuts.add(full, "tool_night"))
        assertEquals(listOf("tool_emoji"), ToolBarShortcuts.add(listOf("tool_emoji"), "tool_emoji"))
        assertEquals(listOf("tool_emoji", "tool_night"), ToolBarShortcuts.add(listOf("tool_emoji"), "tool_night"))
    }

    @Test
    fun `拖动交换位置`() {
        val ids = listOf("tool_emoji", "tool_text_edit", "tool_clipboard", "tool_keyboard_layout")
        assertEquals(
            listOf("tool_clipboard", "tool_emoji", "tool_text_edit", "tool_keyboard_layout"),
            ToolBarShortcuts.move(ids, 2, 0),
        )
        assertEquals(ids, ToolBarShortcuts.move(ids, 0, 9))
    }

    @Test
    fun `工具条两端固定，中间按定制的顺序摆`() {
        val row = ToolBarShortcuts.keySpecs(listOf("tool_night", "tool_emoji"))
        assertEquals(KeyAction.TOOL_LAYOUT, row.first().action)
        assertEquals(KeyAction.HIDE, row.last().action)
        assertEquals(4, row.size)
        assertEquals("tool_night", row[1].toolId)
        assertEquals(KeyIcon.NIGHT, row[1].icon)
        assertEquals("tool_emoji", row[2].toolId)
        assertTrue(row.all { it.isTool })
        assertEquals(KeyAction.TOOL_SHORTCUT, row[1].action)
    }

    @Test
    fun `没有图标的入口用短标签画键面`() {
        val doublePinyin = ToolBarShortcuts.keySpecs(listOf(ToolBarShortcuts.DOUBLE_PINYIN))[1]
        assertNull(doublePinyin.icon)
        assertEquals("全", doublePinyin.label)

        val traditional = ToolBarShortcuts.keySpecs(listOf(ToolBarShortcuts.TRADITIONAL))[1]
        assertNull(traditional.icon)
        assertEquals("简", traditional.label)
    }

    @Test
    fun `动态状态按简繁、双拼和深浅色同步快捷工具栏与菜单显示`() {
        val darkOn = ToolBarShortcuts.State(
            traditional = true,
            doublePinyin = true,
            doublePinyinScheme = "小鹤",
            dark = true,
        )
        assertNull(ToolBarShortcuts.iconOf(ToolBarShortcuts.TRADITIONAL, darkOn))
        assertEquals("繁", ToolBarShortcuts.cellLabelOf(ToolBarShortcuts.TRADITIONAL, darkOn))
        assertNull(ToolBarShortcuts.iconOf(ToolBarShortcuts.DOUBLE_PINYIN, darkOn))
        assertEquals("小", ToolBarShortcuts.cellLabelOf(ToolBarShortcuts.DOUBLE_PINYIN, darkOn))
        assertEquals(KeyIcon.LIGHT, ToolBarShortcuts.iconOf(ToolBarShortcuts.NIGHT, darkOn))
        assertEquals("浅色模式", ToolBarShortcuts.labelOf(ToolBarShortcuts.NIGHT, darkOn))

        val emptyScheme = ToolBarShortcuts.State(doublePinyin = true, doublePinyinScheme = "")
        assertEquals("双", ToolBarShortcuts.cellLabelOf(ToolBarShortcuts.DOUBLE_PINYIN, emptyScheme))

        val lightOff = ToolBarShortcuts.State()
        assertEquals("简", ToolBarShortcuts.cellLabelOf(ToolBarShortcuts.TRADITIONAL, lightOff))
        assertEquals("全", ToolBarShortcuts.cellLabelOf(ToolBarShortcuts.DOUBLE_PINYIN, lightOff))
        assertEquals(KeyIcon.NIGHT, ToolBarShortcuts.iconOf(ToolBarShortcuts.NIGHT, lightOff))
        assertEquals("深色模式", ToolBarShortcuts.labelOf(ToolBarShortcuts.NIGHT, lightOff))

        val layout = KeyboardLayouts.qwerty(
            showToolbar = true,
            tools = listOf(ToolBarShortcuts.TRADITIONAL, ToolBarShortcuts.DOUBLE_PINYIN, ToolBarShortcuts.NIGHT),
        ).withToolState(darkOn)
        val shortcuts = layout.rows.first().filter { it.action == KeyAction.TOOL_SHORTCUT }
        assertNull(shortcuts[0].icon)
        assertEquals("繁", shortcuts[0].label)
        assertNull(shortcuts[1].icon)
        assertEquals("小", shortcuts[1].label)
        assertEquals(KeyIcon.LIGHT, shortcuts[2].icon)
    }

    @Test
    fun `单手模式入口带有图标与短标签`() {
        val spec = ToolBarShortcuts.keySpecs(listOf("tool_one_handed"))[1]
        assertEquals(KeyIcon.ONE_HANDED, spec.icon)
        assertEquals("单手", spec.label)
        assertEquals("单手模式", ToolBarShortcuts.labelOf("tool_one_handed"))
    }

    @Test
    fun `两端固定入口带有稳定 toolId 且左端默认七七头像`() {
        val row = ToolBarShortcuts.keySpecs(ToolBarShortcuts.defaults)
        assertEquals(ToolBarShortcuts.MENU, row.first().toolId)
        assertEquals(KeyIcon.APP, row.first().icon)
        assertEquals(ToolBarShortcuts.HIDE, row.last().toolId)
        assertEquals(ToolBarShortcuts.MENU, ToolBarShortcuts.idOf(row.first()))
        assertEquals(ToolBarShortcuts.HIDE, ToolBarShortcuts.idOf(row.last()))
        assertEquals(
            ToolBarShortcuts.MENU,
            ToolBarShortcuts.idOf(KeySpec(KeyAction.TOOL_LAYOUT, "工具", isTool = true)),
        )
    }

    @Test
    fun `可自定义图标按位置给槽位而不是工具`() {
        val entries = ToolBarShortcuts.customizableEntries(listOf("tool_voice", "tool_emoji"))
        assertEquals(listOf(ToolBarShortcuts.MENU, "slot_1", "slot_2", ToolBarShortcuts.HIDE), entries.map { it.id })
        val slots = ToolBarShortcuts.keySpecs(listOf("tool_emoji", "tool_voice")).map { ToolBarShortcuts.idOf(it) }
        assertEquals(listOf(ToolBarShortcuts.MENU, "slot_1", "slot_2", ToolBarShortcuts.HIDE), slots)
    }

    @Test
    fun `工具栏逐图标图片表编解码来回一致`() {
        val icons = linkedMapOf(
            ToolBarShortcuts.MENU to ToolBarShortcuts.BUILTIN_GRID,
            "tool_emoji" to "toolbar_icon_1.png",
            ToolBarShortcuts.HIDE to "toolbar_icon_2.webp",
        )
        val encoded = ToolbarIconCodec.encode(icons)
        assertEquals(icons, ToolbarIconCodec.decode(encoded))
        assertEquals(emptyMap<String, String>(), ToolbarIconCodec.decode("invalid_line\n|no_id\nno_file|"))
    }
}
