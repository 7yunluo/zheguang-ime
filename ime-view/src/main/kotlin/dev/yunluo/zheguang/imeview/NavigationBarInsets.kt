// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.WindowInsets

/**
 * 系统导航栏占用的高度。
 *
 * 输入法窗口压在导航栏底下，键盘底部要自己让出这一段；设置页预览与引导页预览共用同一套判断。
 */
object NavigationBarInsets {

    /** 报上来的高度比这还薄就当手势条，键盘照旧贴到屏幕底。 */
    private const val BUTTON_NAV_MIN_DP = 36f

    /** 一次都没读到窗口 inset 时按三键导航的常见高度兜底。 */
    private const val FALLBACK_DP = 48f

    /** 从这份窗口 inset 里读导航栏底部高度；API 30 以下读不准，当作没读到。 */
    fun reported(insets: WindowInsets?): Int {
        if (insets == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return -1
        return insets.getInsets(WindowInsets.Type.navigationBars()).bottom
    }

    /** 从视图当前的窗口 inset 里读导航栏底部高度。 */
    fun reported(view: View?): Int = reported(view?.rootWindowInsets)

    /**
     * 键盘底部该给导航栏让出的高度。
     *
     * [reportedPx] 是系统报的导航栏高度，-1 表示还没读到。
     */
    fun bottomInsetPx(context: Context, reportedPx: Int): Int {
        val density = context.resources.displayMetrics.density
        val threshold = (BUTTON_NAV_MIN_DP * density).toInt()
        return when {
            // 三键导航各家高度不一样，系统报多少就让多少
            reportedPx >= threshold -> reportedPx
            // 手势条、或者系统已经把窗口让出导航栏
            reportedPx in 0 until threshold -> 0
            // 还没读到 inset：竖屏按三键导航兜底，横屏导航条在侧边
            else -> {
                val landscape = context.resources.configuration.orientation ==
                    Configuration.ORIENTATION_LANDSCAPE
                if (landscape) 0 else (FALLBACK_DP * density).toInt()
            }
        }
    }
}
