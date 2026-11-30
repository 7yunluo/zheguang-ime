// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ToolMenuLayoutTest {

    @Test
    fun `窄屏每行四个`() {
        assertEquals(ToolMenuLayout.NARROW_COLUMNS, ToolMenuLayout.columnsFor(411 * 3, 3f))
        assertEquals(ToolMenuLayout.NARROW_COLUMNS, ToolMenuLayout.columnsFor(360 * 3, 3f))
    }

    @Test
    fun `宽屏每行六个`() {
        assertEquals(ToolMenuLayout.WIDE_COLUMNS, ToolMenuLayout.columnsFor(800 * 3, 3f))
        assertEquals(ToolMenuLayout.WIDE_COLUMNS, ToolMenuLayout.columnsFor(ToolMenuLayout.WIDE_WIDTH_DP.toInt() * 3, 3f))
    }

    @Test
    fun `宽度刚好差一点还是四列`() {
        val justBelow = (ToolMenuLayout.WIDE_WIDTH_DP - 1f) * 3
        assertEquals(ToolMenuLayout.NARROW_COLUMNS, ToolMenuLayout.columnsFor(justBelow.toInt(), 3f))
    }

    @Test
    fun `没有密度信息时退回四列`() {
        assertEquals(ToolMenuLayout.NARROW_COLUMNS, ToolMenuLayout.columnsFor(2000, 0f))
    }
}
