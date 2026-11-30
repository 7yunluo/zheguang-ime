// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 工具面板的网格排布。 */
object ToolMenuLayout {

    /** 窄屏每行的入口个数。 */
    const val NARROW_COLUMNS = 4

    /** 宽屏每行的入口个数。 */
    const val WIDE_COLUMNS = 6

    /** 到这个宽度就用宽屏排布。 */
    const val WIDE_WIDTH_DP = 520f

    /** 按可用宽度决定每行几个入口。 */
    fun columnsFor(widthPx: Int, density: Float): Int =
        if (density > 0f && widthPx / density >= WIDE_WIDTH_DP) WIDE_COLUMNS else NARROW_COLUMNS
}
