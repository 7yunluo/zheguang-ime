// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MaterialColorTest {

    private val seed = 0xFF4285F4.toInt()

    @Test
    fun `生成的配色都是不透明实色`() {
        listOf(true, false).forEach { dark ->
            val scheme = MaterialSchemes.tonalSpot(seed, dark)
            allColors(scheme).forEach { color ->
                assertEquals(0xFF, (color ushr 24) and 0xFF, "颜色必须不透明：${hex(color)}")
            }
        }
    }

    @Test
    fun `浅色主色比深色主色暗`() {
        val light = MaterialSchemes.tonalSpot(seed, dark = false)
        val dark = MaterialSchemes.tonalSpot(seed, dark = true)
        assertTrue(luminance(light.primary) < luminance(dark.primary))
        // 深浅色方案里键面都该比键盘底色亮，键面才浮得出来
        assertTrue(luminance(light.keyBackground()) > luminance(light.keyboardBackground()))
        assertTrue(luminance(dark.keyBackground()) > luminance(dark.keyboardBackground()))
    }

    @Test
    fun `种子色的色相被保留`() {
        val blue = MaterialSchemes.tonalSpot(0xFF4285F4.toInt(), dark = false)
        val red = MaterialSchemes.tonalSpot(0xFFE53935.toInt(), dark = false)
        assertTrue(hueOf(blue.primary) in 255.0..315.0, "蓝种子应给出蓝主色，实际 ${hex(blue.primary)}")
        assertTrue(hueOf(red.primary) < 60.0 || hueOf(red.primary) > 330.0, "红种子应给出红主色，实际 ${hex(red.primary)}")
    }

    @Test
    fun `同一个种子每次生成的配色一致`() {
        assertEquals(
            MaterialSchemes.tonalSpot(seed, dark = false),
            MaterialSchemes.tonalSpot(seed, dark = false),
        )
    }

    @Test
    fun `灰色种子给出接近无彩的配色`() {
        val scheme = MaterialSchemes.tonalSpot(0xFF9E9E9E.toInt(), dark = false)
        assertTrue(chromaOf(scheme.primary) < 12.0, "灰种子的主色彩度应该很低，实际 ${chromaOf(scheme.primary)}")
    }

    @Test
    fun `配色映射到键盘配色时强调键用主色`() {
        val scheme = MaterialSchemes.tonalSpot(seed, dark = false)
        val tokens = scheme.toThemeTokens()
        assertEquals(scheme.primary, tokens.accentKey)
        assertEquals(scheme.onSurface, tokens.keyText)
        assertEquals(scheme.outline, tokens.keyHint)
        assertEquals(scheme.primary, tokens.candidateHighlight)
        // 候选栏本身透明，露出键盘底色
        assertEquals(0, tokens.candidateBarBackground ushr 24)
        assertTrue(tokens.keyPressed != tokens.keyBackground, "按下态要和键面区分开")
    }

    @Test
    fun `调色板的 tone 越大越亮`() {
        val palette = GeneratedPalette(hue = 250f, chroma = 48f)
        val tones = listOf(10, 30, 50, 70, 90)
        tones.zipWithNext().forEach { (low, high) ->
            assertTrue(luminance(palette.tone(low)) < luminance(palette.tone(high)), "$low 应比 $high 暗")
        }
        assertEquals(0xFF000000.toInt(), palette.tone(0))
        assertEquals(0xFFFFFFFF.toInt(), palette.tone(100))
    }

    @Test
    fun `预设色板里的种子都能生成配色`() {
        assertTrue(PaletteSeeds.presets.size >= 8)
        PaletteSeeds.presets.forEach { color ->
            val scheme = MaterialSchemes.tonalSpot(color, dark = false)
            allColors(scheme).forEach { value ->
                assertEquals(0xFF, (value ushr 24) and 0xFF)
            }
        }
    }

    @Test
    fun `从一组颜色里挑彩度最高的当种子`() {
        val seed = MaterialSchemes.seedOf(listOf(0xFF9E9E9E.toInt(), 0xFF4285F4.toInt(), 0xFFBDBDBD.toInt()))
        assertEquals(0xFF4285F4.toInt(), seed)
        assertEquals(PaletteSeeds.DEFAULT, MaterialSchemes.seedOf(emptyList()))
    }

    private fun MaterialScheme.keyBackground(): Int = toThemeTokens().keyBackground

    private fun MaterialScheme.keyboardBackground(): Int = toThemeTokens().keyboardBackground

    private fun allColors(scheme: MaterialScheme): List<Int> = listOf(
        scheme.primary, scheme.onPrimary, scheme.primaryContainer, scheme.onPrimaryContainer,
        scheme.secondaryContainer, scheme.onSecondaryContainer, scheme.surface,
        scheme.surfaceContainerLowest, scheme.surfaceContainerLow, scheme.surfaceContainer,
        scheme.surfaceContainerHigh, scheme.surfaceContainerHighest, scheme.onSurface,
        scheme.surfaceVariant, scheme.onSurfaceVariant, scheme.outline, scheme.outlineVariant,
        scheme.inverseSurface, scheme.inverseOnSurface,
    )

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val v = ((color shr shift) and 0xFF) / 255.0
            return if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private fun hueOf(color: Int): Double = lchOf(color)[2]

    private fun chromaOf(color: Int): Double = lchOf(color)[1]

    private fun lchOf(color: Int): DoubleArray = ColorMath.lch(color)

    private fun hex(color: Int): String = "#%08X".format(color)
}
