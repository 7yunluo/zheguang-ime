// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.graphics.Color
import dev.yunluo.zheguang.core.ColorContrast
import dev.yunluo.zheguang.core.KeyAppearance

/**
 * 一颗键面按皮肤与逐键外观算出的绘制样式。
 *
 * @param fillColor 实际键底颜色（含透明度）
 * @param textColor 实际文字颜色
 * @param borderColor 实际描边颜色
 * @param borderWidthPx 描边宽度（px）
 * @param showFill 是否画键底
 * @param showBorder 是否画描边
 */
data class KeySurfaceStyle(
    val fillColor: Int,
    val textColor: Int,
    val borderColor: Int,
    val borderWidthPx: Float,
    val showFill: Boolean,
    val showBorder: Boolean,
)

/** 按 [styleId] 取一颗键面的样式，供不是由 [KeyboardView] 直接绘制的键盘组件复用。 */
fun KeyboardSkin.keySurfaceStyle(styleId: String, density: Float): KeySurfaceStyle {
    val look: KeyAppearance? = appearanceOf(styleId)
    val fillColor = when {
        look?.hasFill == true && look.fillColor != 0 ->
            withAlpha(look.fillColor, look.fillAlpha)

        look?.hasFill == true ->
            withAlpha(effectiveKeyFill, effectiveKeyFillAlpha * look.fillAlpha)

        else -> withAlpha(effectiveKeyFill, effectiveKeyFillAlpha)
    }
    val customizedFill = look?.hasFill == true || keyFillColor != 0
    val textColor = when {
        hasCustomFontColor -> withAlpha(fontColor, Color.alpha(keyText))
        customizedFill || Color.alpha(fillColor) < 255 ->
            ColorContrast.readableOn(ColorContrast.composite(fillColor, effectiveBackdrop), keyText)

        else -> keyText
    }
    val borderWidthPx: Float
    val borderColor: Int
    if (look?.hasBorder == true) {
        borderWidthPx = look.borderWidthDp * density
        borderColor = if (look.borderColor != 0) {
            withAlpha(look.borderColor, look.borderAlpha)
        } else {
            withAlpha(effectiveKeyStroke, effectiveKeyBorderAlpha * look.borderAlpha)
        }
    } else {
        borderWidthPx = effectiveKeyBorderWidthDp * density
        borderColor = withAlpha(effectiveKeyStroke, effectiveKeyBorderAlpha)
    }
    val showBorder = showKeyBackground || keyBorderColor != 0 || look?.hasBorder == true
    return KeySurfaceStyle(
        fillColor = fillColor,
        textColor = textColor,
        borderColor = borderColor,
        borderWidthPx = borderWidthPx,
        showFill = showKeyBackground || keyFillColor != 0 || look?.hasFill == true,
        showBorder = showBorder,
    )
}

/** 按比例乘以颜色原有的 alpha。 */
private fun withAlpha(color: Int, alpha: Float): Int {
    val scaled = (Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
    return (color and 0x00FFFFFF) or (scaled shl 24)
}

/** 按 0–255 的 alpha 换掉颜色透明度。 */
private fun withAlpha(color: Int, alpha: Int): Int =
    (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
