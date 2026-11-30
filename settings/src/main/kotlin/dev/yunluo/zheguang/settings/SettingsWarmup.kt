// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.DevicePosture
import dev.yunluo.zheguang.core.KeyboardLayoutKind
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import dev.yunluo.zheguang.core.KeyboardOrientation
import dev.yunluo.zheguang.core.KeyboardThemeMode
import dev.yunluo.zheguang.imeview.BackgroundBlur

/**
 * 设置页与键盘预览的预热：引导页加载时先跑一遍，第一次打开设置页就不用现算。
 *
 * 只填进程内缓存（字体、贴图、背景图）并让相关代码过一遍编译，不写任何设置。
 */
object SettingsWarmup {

    private const val TAG = "SettingsWarmup"

    /** 整套跑一遍；单段失败不影响其它段。 */
    fun warm(context: Context) {
        val app = context.applicationContext
        val startedAt = SystemClock.uptimeMillis()
        val skins = step("skins") { warmSkins(app) }
        val layouts = step("layouts") { warmLayouts(app) }
        val colors = step("colors") { warmColors(app) }
        val presets = step("presets") { warmPresets(app) }
        Log.i(
            TAG,
            "预热完成 皮肤=$skins 布局=$layouts 配色=$colors 预设=$presets " +
                "${SystemClock.uptimeMillis() - startedAt}ms",
        )
    }

    /** 跑一段，返回这一段是否成功。 */
    private fun step(name: String, block: () -> Unit): Boolean =
        runCatching { block() }
            .onFailure { Log.w(TAG, "预热 $name 失败", it) }
            .isSuccess

    /** 八套外观配置各自的皮肤：字体、贴图、背景图与背景图的高斯模糊都会进缓存。 */
    private fun warmSkins(context: Context) {
        for (scope in AppearanceScope.all) {
            val look = ZgSettings.keyboardLook(context, scope)
            val background = look.backgrounds[scope.orientation]
            val image = KeyboardLookSkins.background(context, background.fileName)
            image?.bitmap?.let { bitmap ->
                BackgroundBlur.prewarm(bitmap, background.blur)
            }
            KeyboardLookSkins.skin(
                context = context,
                dark = scope.mode == KeyboardThemeMode.DARK,
                backgroundImage = image,
                look = look,
                boardAlpha = ZgSettings.keyboardAlpha(context, scope),
                cornerRadiusDp = ZgSettings.keyCornerRadius(context, scope),
                boardCornerRadiusDp = ZgSettings.keyboardCornerRadius(context, scope),
                orientation = scope.orientation,
            )
        }
    }

    /** 26 键与九键在横竖屏下的布局与量算。 */
    private fun warmLayouts(context: Context) {
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val shortSide = minOf(metrics.widthPixels, metrics.heightPixels)
        val longSide = maxOf(metrics.widthPixels, metrics.heightPixels)
        for (kind in KeyboardLayoutKind.entries) {
            val spec = previewLayoutSpec(context, kind, showToolbar = true)
            for (widthPx in intArrayOf(shortSide, longSide)) {
                KeyboardMetricsCalculator.compute(
                    layout = spec,
                    widthPx = widthPx,
                    heightPx = longSide,
                    density = density,
                    posture = DevicePosture.COMPACT,
                    keyGapDp = ZgSettings.keyGapDp(context),
                )
            }
        }
    }

    /** 深浅两套配色：系统取色与 LCH 换算都不便宜。 */
    private fun warmColors(context: Context) {
        val seed = KeyboardPalettes.systemSeed(context)
        val source = ZgSettings.keyboardColorSource(context)
        for (dark in booleanArrayOf(true, false)) {
            settingsColors(settingsScheme(source, seed, dark))
        }
    }

    /** 外观页的预设列表。 */
    private fun warmPresets(context: Context) {
        ThemePresets.list(context)
    }
}
