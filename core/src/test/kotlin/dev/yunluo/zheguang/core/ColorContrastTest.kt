// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ColorContrastTest {

    @Test
    fun `相对亮度取黑白两端`() {
        assertEquals(0f, ColorContrast.relativeLuminance(0xFF000000.toInt()), 0.001f)
        assertEquals(1f, ColorContrast.relativeLuminance(0xFFFFFFFF.toInt()), 0.001f)
    }

    @Test
    fun `黑白对比度接近最大`() {
        val ratio = ColorContrast.contrastRatio(0xFFFFFFFF.toInt(), 0xFF000000.toInt())
        assertTrue(ratio > 20f)
    }

    @Test
    fun `半透明白叠在黑底上得到中灰`() {
        val result = ColorContrast.composite(0x80FFFFFF.toInt(), 0xFF000000.toInt())
        assertEquals(0xFF808080.toInt(), result)
    }

    @Test
    fun `浅底上的浅色前景会被换成暗色`() {
        val result = ColorContrast.readableOn(0xFFFFFFFF.toInt(), 0xFFEDEDED.toInt())
        assertEquals(ColorContrast.DARK_FOREGROUND, result)
    }

    @Test
    fun `深底上的暗色前景会被换成亮色`() {
        val result = ColorContrast.readableOn(0xFF101010.toInt(), 0xFF1B1D21.toInt())
        assertEquals(ColorContrast.LIGHT_FOREGROUND, result)
    }

    @Test
    fun `强调色按背景调亮或调暗后达到对比度`() {
        val lightBackdrop = 0xFFF5F5F5.toInt()
        val accent = 0xFF8AB4F8.toInt()
        val result = ColorContrast.accentOn(lightBackdrop, accent)
        assertTrue(ColorContrast.contrastRatio(result, lightBackdrop) >= 3f)
    }

    @Test
    fun `中等亮度背景上的强调色也要够清楚`() {
        val backdrop = 0xFFB0B0B0.toInt()
        val result = ColorContrast.accentOn(backdrop, 0xFF8AB4F8.toInt())
        assertTrue(ColorContrast.contrastRatio(result, backdrop) >= 3f)
    }
}
