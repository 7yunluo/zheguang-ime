// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 当前形态：横竖屏 × 宽窄屏。
 *
 * 宽窄屏用来区分内屏与外屏——折叠屏展开后宽度过 [WIDE_WIDTH_DP] 算宽屏，
 * 合上后的外屏和普通直板机一样是窄屏。
 */
object KeyboardProfile {

    /** 到这个宽度算宽屏（与分体键盘的宽度门槛一致）。 */
    const val WIDE_WIDTH_DP = 600f

    /** 直板机竖屏、折叠屏外屏竖屏。 */
    const val PORTRAIT_NARROW = "portrait-narrow"

    const val PORTRAIT_WIDE = "portrait-wide"
    const val LANDSCAPE_NARROW = "landscape-narrow"
    const val LANDSCAPE_WIDE = "landscape-wide"

    /** 按宽度与横竖给出形态键。 */
    fun key(widthDp: Float, landscape: Boolean): String {
        val wide = widthDp >= WIDE_WIDTH_DP
        return when {
            landscape && wide -> LANDSCAPE_WIDE
            landscape -> LANDSCAPE_NARROW
            wide -> PORTRAIT_WIDE
            else -> PORTRAIT_NARROW
        }
    }
}
