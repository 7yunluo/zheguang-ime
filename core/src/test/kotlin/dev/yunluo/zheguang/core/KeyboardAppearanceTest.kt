// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyboardAppearanceTest {

    private val letters26 = "abcdefghijklmnopqrstuvwxyz".map { "TEXT:$it" }

    @Test
    fun `26 键布局的定制 id 按出现顺序`() {
        val ids = KeyStyleIds.idsIn(KeyboardLayouts.qwerty(chinese = true, typing = true))
        assertEquals(
            listOf(
                "TEXT:q", "TEXT:w", "TEXT:e", "TEXT:r", "TEXT:t",
                "TEXT:y", "TEXT:u", "TEXT:i", "TEXT:o", "TEXT:p",
                "TEXT:a", "TEXT:s", "TEXT:d", "TEXT:f", "TEXT:g",
                "TEXT:h", "TEXT:j", "TEXT:k", "TEXT:l",
                "SHIFT",
                "TEXT:z", "TEXT:x", "TEXT:c", "TEXT:v", "TEXT:b", "TEXT:n", "TEXT:m",
                "BACKSPACE",
                "SYMBOLS", "NUMPAD", "COMMA", "SPACE", "PERIOD", "LANGUAGE", "SEND",
            ),
            ids,
        )
    }

    @Test
    fun `26 键待机时首键同样是 SHIFT`() {
        val typing = KeyStyleIds.idsIn(KeyboardLayouts.qwerty(chinese = true, typing = true))
        val idle = KeyStyleIds.idsIn(KeyboardLayouts.qwerty(chinese = true, typing = false))
        assertEquals(typing, idle)
        assertFalse(KeyAction.SEPARATOR.name in typing)
    }

    @Test
    fun `分词键与 Shift 用同一个 id`() {
        val separator = KeySpec(KeyAction.SEPARATOR, "分词", weight = 1.5f)
        val shift = KeySpec(KeyAction.SHIFT, "⇧", weight = 1.5f, icon = KeyIcon.SHIFT)
        assertEquals("SHIFT", KeyStyleIds.of(separator))
        assertEquals("SHIFT", KeyStyleIds.of(shift))
    }

    @Test
    fun `九键布局的定制 id`() {
        val ids = KeyStyleIds.idsIn(KeyboardLayouts.nineKey(chinese = true))
        assertEquals(
            listOf(
                "QUICK_PUNCT",
                "SEGMENT", "T9:2", "T9:3", "BACKSPACE",
                "T9:4", "T9:5", "T9:6", "RETRY",
                "T9:7", "T9:8", "T9:9", "TEXT:0",
                "SYMBOLS", "NUMPAD", "SPACE", "LANGUAGE", "SEND",
            ),
            ids,
        )
    }

    @Test
    fun `数字页的定制 id`() {
        val ids = KeyStyleIds.idsIn(KeyboardLayouts.numberPad())
        assertEquals(
            listOf(
                "QUICK_PUNCT", "TEXT:1", "TEXT:2", "TEXT:3", "BACKSPACE",
                "TEXT:4", "TEXT:5", "TEXT:6", "TEXT:.",
                "TEXT:7", "TEXT:8", "TEXT:9", "TEXT:@",
                "SYMBOLS", "NUMPAD", "TEXT:0", "SPACE", "SEND",
            ),
            ids,
        )
    }

    @Test
    fun `idsIn 跳过工具条键与占位键`() {
        val ids = KeyStyleIds.idsIn(KeyboardLayouts.qwerty(chinese = false, typing = false))
        listOf("TOOL_LAYOUT", "EMOJI", "TEXT_EDIT", "CLIPBOARD", "KEYBOARD_LAYOUT", "HIDE", "QUICK_PUNCT")
            .forEach { assertFalse(it in ids, "不该出现：$it") }
        assertEquals(ids.distinct(), ids)
        assertTrue("SPACE" in ids)
    }

    @Test
    fun `分组把字母、九键组与数字算进输入键盘`() {
        letters26.forEach { assertEquals(KeyGroup.ALPHA, KeyStyleIds.groupOf(it), it) }
        assertEquals(KeyGroup.ALPHA, KeyStyleIds.groupOf("T9:2"))
        assertEquals(KeyGroup.ALPHA, KeyStyleIds.groupOf("T9:9"))
        (0..9).forEach { assertEquals(KeyGroup.ALPHA, KeyStyleIds.groupOf("TEXT:$it")) }
    }

    @Test
    fun `分组把动作键与非字母文本键算进编辑区`() {
        listOf("SHIFT", "BACKSPACE", "ENTER", "SPACE", "COMMA", "PERIOD", "SYMBOLS", "NUMPAD", "SEND", "SEGMENT")
            .forEach { assertEquals(KeyGroup.EDIT, KeyStyleIds.groupOf(it), it) }
        listOf("TEXT:-", "TEXT:.", "TEXT:，", "TEXT:ABC").forEach {
            assertEquals(KeyGroup.EDIT, KeyStyleIds.groupOf(it), it)
        }
    }

    @Test
    fun `26 键布局里的键都能对上可定制的键位`() {
        val missing = KeyStyleIds.idsIn(KeyboardLayouts.qwerty()).filter { it !in KeyStyleIds.allIds }
        assertTrue(missing.isEmpty(), "多了没登记的键：$missing")
    }

    @Test
    fun `逐键外观表能原样存取`() {
        val source = mapOf(
            "TEXT:q" to KeyAppearance(borderColor = 0xFF2196F3.toInt(), borderWidthDp = 2f, borderAlpha = 0.5f),
            "SPACE" to KeyAppearance(fillColor = 0x1B1B1F, fillAlpha = 0.3f),
            "TEXT:b" to KeyAppearance(
                stickerFile = "key_1700000000000.png",
                stickerScale = 0.8f,
                stickerRotation = -30f,
                stickerAlpha = 0.6f,
                stickerCenterX = 0.25f,
                stickerCenterY = 0.75f,
            ),
        )
        val decoded = KeyAppearanceCodec.decode(KeyAppearanceCodec.encode(source))
        assertEquals(source.keys, decoded.keys)
        source.forEach { (id, value) ->
            val actual = decoded.getValue(id)
            assertEquals(value.borderColor, actual.borderColor)
            assertEquals(value.borderWidthDp, actual.borderWidthDp)
            assertEquals(value.borderAlpha, actual.borderAlpha)
            assertEquals(value.fillColor, actual.fillColor)
            assertEquals(value.fillAlpha, actual.fillAlpha)
            assertEquals(value.stickerFile, actual.stickerFile)
            assertEquals(value.stickerScale, actual.stickerScale)
            assertEquals(value.stickerRotation, actual.stickerRotation)
            assertEquals(value.stickerAlpha, actual.stickerAlpha)
            assertEquals(value.stickerCenterX, actual.stickerCenterX)
            assertEquals(value.stickerCenterY, actual.stickerCenterY)
        }
    }

    @Test
    fun `没设过的键不会被存下来`() {
        assertEquals("", KeyAppearanceCodec.encode(mapOf("SHIFT" to KeyAppearance())))
        assertEquals(emptyMap(), KeyAppearanceCodec.decode(""))
    }

    @Test
    fun `只改粗细或不透明度也算定制`() {
        assertTrue(KeyAppearance(borderWidthDp = 4f).hasBorder)
        assertTrue(KeyAppearance(borderAlpha = 0.5f).hasBorder)
        assertTrue(KeyAppearance(fillAlpha = 0.4f).hasFill)
        listOf(
            KeyAppearance(borderWidthDp = 4f),
            KeyAppearance(borderAlpha = 0.5f),
            KeyAppearance(fillAlpha = 0.4f),
            KeyAppearance(stickerScale = 1.2f),
        ).forEach { assertFalse(it.isEmpty) }
        // 设了边框色又把粗细拖到 0：仍算有边框覆盖，只是这条边框画不出来
        val hidden = KeyAppearance(borderColor = 0xFFF44336.toInt(), borderWidthDp = 0f)
        assertTrue(hidden.hasBorder)
        assertFalse(hidden.isEmpty)
    }

    @Test
    fun `背景图大小不小于铺满且拖不出图片范围`() {
        // 横图铺在 1000x400 的键盘上：cover 后宽 1000，高 500，只能上下各挪 0.125
        val board = KeyboardBackgroundImage(scale = 0.5f, offsetX = 0.8f, offsetY = -0.9f)
            .coveringBoard(imageWidth = 2000f, imageHeight = 1000f, boardWidth = 1000f, boardHeight = 400f)
        assertEquals(1f, board.scale)
        assertEquals(0f, board.offsetX)
        assertEquals(-0.125f, board.offsetY, 0.0001f)
        // 放大两倍后左右能挪半个键盘宽，范围里的值保持不动
        val zoomed = KeyboardBackgroundImage(scale = 2f, offsetX = 0.3f, offsetY = 0.2f)
            .coveringBoard(imageWidth = 2000f, imageHeight = 1000f, boardWidth = 1000f, boardHeight = 400f)
        assertEquals(0.3f, zoomed.offsetX, 0.0001f)
        assertEquals(0.2f, zoomed.offsetY, 0.0001f)
        val edge = zoomed.copy(offsetX = 5f).coveringBoard(2000f, 1000f, 1000f, 400f)
        assertEquals(0.5f, edge.offsetX, 0.0001f)
    }

    @Test
    fun `横竖屏背景各自保存`() {
        val portrait = KeyboardBackgroundImage(fileName = "portrait.jpg", scale = 1.2f)
        val landscape = KeyboardBackgroundImage(fileName = "landscape.jpg", scale = 2f, offsetX = 0.3f)
        val backgrounds = KeyboardBackgrounds()
            .with(KeyboardOrientation.PORTRAIT, portrait)
            .with(KeyboardOrientation.LANDSCAPE, landscape)
        assertEquals(portrait, backgrounds[KeyboardOrientation.PORTRAIT])
        assertEquals(landscape, backgrounds[KeyboardOrientation.LANDSCAPE])
        assertEquals(portrait, backgrounds.portrait)
        assertEquals(landscape, backgrounds.landscape)
    }

    @Test
    fun `只设边框色或键底色也算定制并能存下来`() {
        val borderOnly = KeyAppearance(borderColor = 0xFFF44336.toInt())
        val fillOnly = KeyAppearance(fillColor = 0xFF2196F3.toInt())
        assertTrue(borderOnly.hasBorder)
        assertFalse(borderOnly.isEmpty)
        assertFalse(fillOnly.isEmpty)
        val source = mapOf("SHIFT" to borderOnly, "SPACE" to fillOnly)
        assertEquals(source, KeyAppearanceCodec.decode(KeyAppearanceCodec.encode(source)))
    }

    @Test
    fun `只改粗细的按键也能存下来`() {
        val source = mapOf("TEXT:q" to KeyAppearance(borderWidthDp = 4f, fillAlpha = 0.4f))
        assertEquals(source, KeyAppearanceCodec.decode(KeyAppearanceCodec.encode(source)))
    }

    @Test
    fun `字母键顺序按 QWERTY 三行排`() {
        assertEquals(
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
            KeyStyleIds.letterRows[0].map { it.label.lowercase() },
        )
        assertEquals(9, KeyStyleIds.letterRows[1].size)
        assertEquals(7, KeyStyleIds.letterRows[2].size)
        assertEquals(26, KeyStyleIds.letters.size)
    }

    @Test
    fun `字体表带窄体且识别不了的名字回落到默认`() {
        assertTrue(KeyboardFonts.families.any { it.first == "sans-serif-condensed" })
        assertEquals(KeyboardFonts.DEFAULT, KeyboardFonts.normalize("不存在"))
        assertEquals(KeyboardFonts.CUSTOM, KeyboardFonts.normalize(KeyboardFonts.CUSTOM))
        assertEquals(KeyboardFonts.DEFAULT, KeyboardFonts.normalize(KeyboardFonts.DEFAULT))
        assertEquals(KeyboardFonts.families.first().second, KeyboardFonts.labelOf("不存在"))
        assertEquals("自选字体", KeyboardFonts.labelOf(KeyboardFonts.CUSTOM))
    }
}
