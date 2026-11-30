// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import dev.yunluo.zheguang.core.MaterialScheme
import dev.yunluo.zheguang.core.MaterialSchemes
import dev.yunluo.zheguang.core.PaletteSeeds
import dev.yunluo.zheguang.core.ThemeTokens

/**
 * 键盘配色的取舍。
 *
 * 设置页与输入法共用这一份：跟随系统主题色时从系统调色板取种子色，
 * 自选时用设置里存的种子色，两者都走 M3 的 tonal spot 方案生成整套配色。
 */
object KeyboardPalettes {

    /** 当前该用深色还是浅色：先看外观模式，跟随系统时读系统夜间模式。 */
    fun isDark(context: Context): Boolean = when (ZgSettings.themeMode(context)) {
        ZgSettings.THEME_DARK -> true
        ZgSettings.THEME_LIGHT -> false
        else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    /** 当前的 M3 配色。 */
    fun scheme(context: Context, dark: Boolean = isDark(context)): MaterialScheme =
        MaterialSchemes.tonalSpot(seed(context), dark)

    /** 当前键盘配色。 */
    fun tokens(context: Context, dark: Boolean = isDark(context)): ThemeTokens =
        scheme(context, dark).toThemeTokens()

    /** 按配色来源与种子色算配色，设置页预览用它，免得直接读 prefs 不触发重组。 */
    fun tokensOf(source: String, seed: Int, dark: Boolean): ThemeTokens =
        MaterialSchemes.tonalSpot(seed, dark).toThemeTokens()

    /** 生成配色用的种子色。 */
    fun seed(context: Context): Int =
        if (ZgSettings.keyboardColorSource(context) == ZgSettings.COLOR_SOURCE_CUSTOM) {
            ZgSettings.keyboardSeedColor(context)
        } else {
            systemSeed(context)
        }

    /**
     * 系统主题色取种子：系统给了整套色调板，挑彩度最高的那一档。
     * Android 12 以下没有取色，退回默认色。
     */
    fun systemSeed(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return PaletteSeeds.DEFAULT
        val ramps = intArrayOf(
            android.R.color.system_accent1_100,
            android.R.color.system_accent1_200,
            android.R.color.system_accent1_300,
            android.R.color.system_accent1_400,
            android.R.color.system_accent1_500,
            android.R.color.system_accent1_600,
            android.R.color.system_accent1_700,
        )
        val colors = ramps.toList().mapNotNull { id -> runCatching { context.getColor(id) }.getOrNull() }
        return if (colors.isEmpty()) PaletteSeeds.DEFAULT else MaterialSchemes.seedOf(colors)
    }
}
