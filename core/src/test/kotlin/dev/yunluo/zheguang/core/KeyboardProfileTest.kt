// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class KeyboardProfileTest {

    @Test
    fun `直板机竖屏与外屏竖屏都是窄屏竖屏`() {
        assertEquals(KeyboardProfile.PORTRAIT_NARROW, KeyboardProfile.key(411f, landscape = false))
        assertEquals(KeyboardProfile.PORTRAIT_NARROW, KeyboardProfile.key(400f, landscape = false))
    }

    @Test
    fun `展开后的内屏竖屏是宽屏竖屏`() {
        assertEquals(KeyboardProfile.PORTRAIT_WIDE, KeyboardProfile.key(674f, landscape = false))
    }

    @Test
    fun `横屏按宽度分宽窄`() {
        assertEquals(KeyboardProfile.LANDSCAPE_WIDE, KeyboardProfile.key(817f, landscape = true))
        assertEquals(KeyboardProfile.LANDSCAPE_NARROW, KeyboardProfile.key(411f, landscape = true))
    }

    @Test
    fun `宽度门槛正好是分体键盘那条线`() {
        assertEquals(
            KeyboardProfile.PORTRAIT_WIDE,
            KeyboardProfile.key(KeyboardProfile.WIDE_WIDTH_DP, landscape = false),
        )
        assertEquals(
            KeyboardProfile.PORTRAIT_NARROW,
            KeyboardProfile.key(KeyboardProfile.WIDE_WIDTH_DP - 1f, landscape = false),
        )
    }
}
