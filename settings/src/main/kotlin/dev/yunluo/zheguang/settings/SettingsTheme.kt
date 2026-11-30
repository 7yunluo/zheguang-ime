// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.yunluo.zheguang.core.MaterialScheme
import dev.yunluo.zheguang.core.MaterialSchemes
import dev.yunluo.zheguang.core.PaletteSeeds
import top.yukonga.miuix.kmp.basic.SliderColors
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * 设置页用的 M3 配色，和键盘配色同一个来源。
 */
internal fun settingsScheme(source: String, seed: Int, dark: Boolean): MaterialScheme =
    MaterialSchemes.tonalSpot(seed, dark)

/**
 * 把 M3 角色套到 Miuix 的配色上，让设置页跟着键盘配色走。
 *
 * 覆盖看得见的那几组（主色、容器、背景、文字、描边、禁用态），
 * 错误色这类语义色沿用 Miuix 默认值。
 */
internal fun settingsColors(scheme: MaterialScheme): Colors {
    val primary = Color(scheme.primary)
    val onSurface = Color(scheme.onSurface)
    val onSurfaceVariant = Color(scheme.onSurfaceVariant)
    val base = if (scheme.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = Color(scheme.primary),
        onPrimary = Color(scheme.onPrimary),
        primaryContainer = Color(scheme.primaryContainer),
        onPrimaryContainer = Color(scheme.onPrimaryContainer),
        primaryVariant = Color(scheme.primaryContainer),
        onPrimaryVariant = Color(scheme.onPrimaryContainer),
        secondary = Color(scheme.onSurfaceVariant),
        onSecondary = Color(scheme.surface),
        secondaryContainer = Color(scheme.secondaryContainer),
        onSecondaryContainer = Color(scheme.onSecondaryContainer),
        secondaryVariant = Color(scheme.surfaceVariant),
        onSecondaryVariant = Color(scheme.onSurfaceVariant),
        background = Color(scheme.surface),
        onBackground = Color(scheme.onSurface),
        onBackgroundVariant = Color(scheme.onSurfaceVariant),
        surface = Color(scheme.surface),
        onSurface = Color(scheme.onSurface),
        surfaceVariant = Color(scheme.surfaceVariant),
        onSurfaceSecondary = Color(scheme.onSurfaceVariant),
        onSurfaceVariantSummary = Color(scheme.onSurfaceVariant),
        onSurfaceVariantActions = Color(scheme.onSurfaceVariant),
        surfaceContainer = Color(scheme.surfaceContainer),
        onSurfaceContainer = Color(scheme.onSurface),
        onSurfaceContainerVariant = Color(scheme.onSurfaceVariant),
        surfaceContainerHigh = Color(scheme.surfaceContainerHigh),
        onSurfaceContainerHigh = Color(scheme.onSurface),
        surfaceContainerHighest = Color(scheme.surfaceContainerHighest),
        onSurfaceContainerHighest = Color(scheme.onSurface),
        outline = Color(scheme.outline),
        dividerLine = Color(scheme.outlineVariant),
        sliderBackground = Color(scheme.surfaceContainerHighest),
        sliderKeyPoint = Color(scheme.primary),
        sliderKeyPointForeground = Color(scheme.onPrimary),
        // M3 没有三级色，Miuix 下拉弹窗那几处借用它，接到二级容器上
        secondaryContainerVariant = Color(scheme.surfaceVariant),
        onSecondaryContainerVariant = onSurfaceVariant,
        tertiaryContainer = Color(scheme.secondaryContainer),
        onTertiaryContainer = Color(scheme.onSecondaryContainer),
        tertiaryContainerVariant = Color(scheme.surfaceVariant),
        // 禁用态一律由主题色派生，Miuix 默认那套蓝灰跟任何种子色都对不上
        disabledPrimary = primary.copy(alpha = 0.30f),
        disabledOnPrimary = Color(scheme.onPrimary).copy(alpha = 0.70f),
        disabledSecondary = Color(scheme.surfaceVariant),
        disabledOnSecondary = onSurfaceVariant.copy(alpha = 0.60f),
        disabledPrimaryButton = primary.copy(alpha = 0.20f),
        disabledOnPrimaryButton = primary.copy(alpha = 0.55f),
        disabledSecondaryVariant = Color(scheme.surfaceContainerHighest),
        disabledOnSecondaryVariant = onSurfaceVariant.copy(alpha = 0.55f),
        disabledPrimarySlider = primary.copy(alpha = 0.38f),
        disabledOnSurface = onSurface.copy(alpha = 0.35f),
    )
}

/** 默认种子色的配色，色板还没读到时兜底。 */
internal fun fallbackScheme(dark: Boolean): MaterialScheme =
    MaterialSchemes.tonalSpot(PaletteSeeds.DEFAULT, dark)

/** 滑块配色：启用态与禁用态都取当前主题色。 */
@Composable
internal fun themeSliderColors(): SliderColors {
    val scheme = MiuixTheme.colorScheme
    return SliderDefaults.sliderColors(
        foregroundColor = scheme.primary,
        disabledForegroundColor = scheme.primary.copy(alpha = 0.38f),
        backgroundColor = scheme.sliderBackground,
        disabledBackgroundColor = scheme.sliderBackground,
        thumbColor = scheme.onPrimary,
        disabledThumbColor = scheme.onPrimary,
        keyPointColor = scheme.sliderKeyPoint,
        keyPointForegroundColor = scheme.sliderKeyPointForeground,
    )
}
