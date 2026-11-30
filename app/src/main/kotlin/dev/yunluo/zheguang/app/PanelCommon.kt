// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import dev.yunluo.zheguang.imeview.KeyboardSkin

/** dp 换算。 */
internal fun Context.panelDp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

/**
 * 面板文字的键盘字体与字号缩放。
 *
 * 面板视图只拿得到配色，字体单独传进来，才能跟着键盘字体一起变。
 *
 * @param typeface 键盘字体，null 表示保持视图原来的默认字体
 * @param scale 字号缩放
 */
class KeyboardFont(val typeface: Typeface?, val scale: Float = 1f) {

    /** 把字体与缩放后的字号套到按钮、标签这类控件上。 */
    fun applyTo(textView: TextView, baseSizeSp: Float) {
        typeface?.let { textView.typeface = it }
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSizeSp * scale)
    }

    /** 自绘文字用的实际字号。 */
    fun sizeOf(baseSizePx: Float): Float = baseSizePx * scale

    companion object {

        /** 系统默认字体，原样不动。 */
        val Default = KeyboardFont(null)

        /** 按键盘皮肤取字体与字号缩放。 */
        fun of(skin: KeyboardSkin): KeyboardFont = KeyboardFont(skin.typeface(), skin.fontScale)
    }
}

/** 面板卡片底色，随皮肤明暗取与键盘背景协调的色值。 */
internal fun KeyboardSkin.panelCardColor(): Int {
    val ratio = if (isDarkSurface()) 0.08f else 0.72f
    return ColorUtils.setAlphaComponent(
        ColorUtils.blendARGB(keyboardBackground, 0xFFFFFFFF.toInt(), ratio),
        0xFF,
    )
}

/** 面板卡片按下色。 */
internal fun KeyboardSkin.panelCardPressedColor(): Int {
    return if (isDarkSurface()) {
        ColorUtils.blendARGB(panelCardColor(), 0xFFFFFFFF.toInt(), 0.10f)
    } else {
        ColorUtils.blendARGB(panelCardColor(), keyPressed, 0.70f)
    }
}

/** 按皮肤明暗判断面板底色。 */
internal fun KeyboardSkin.isDarkSurface(): Boolean {
    val color = keyboardBackground
    val r = Color.red(color)
    val g = Color.green(color)
    val b = Color.blue(color)
    return (0.299f * r + 0.587f * g + 0.114f * b) / 255f < 0.5f
}

/** 生成带按下态的圆角背景。 */
internal fun panelStateBackground(
    context: Context,
    normalColor: Int,
    pressedColor: Int,
    radiusDp: Int,
    strokeColor: Int,
): StateListDrawable {
    val normal = roundedDrawable(context, normalColor, radiusDp, strokeColor)
    val pressed = roundedDrawable(context, pressedColor, radiusDp, strokeColor)
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), pressed)
        addState(intArrayOf(), normal)
    }
}

/** 生成带按下态的圆形背景。 */
internal fun panelCircleBackground(
    context: Context,
    normalColor: Int,
    pressedColor: Int,
    strokeColor: Int,
): StateListDrawable {
    val normal = circleDrawable(context, normalColor, strokeColor)
    val pressed = circleDrawable(context, pressedColor, strokeColor)
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), pressed)
        addState(intArrayOf(), normal)
    }
}

/** 生成圆形背景。 */
internal fun circleDrawable(
    context: Context,
    color: Int,
    strokeColor: Int,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(color)
    setStroke(context.panelDp(1), strokeColor)
}

/** 生成圆角背景。 */
internal fun roundedDrawable(
    context: Context,
    color: Int,
    radiusDp: Int,
    strokeColor: Int,
): GradientDrawable = GradientDrawable().apply {
    cornerRadius = context.panelDp(radiusDp).toFloat()
    setColor(color)
    setStroke(context.panelDp(1), strokeColor)
}

/** 给矢量图标着色。 */
internal fun ImageView.panelTint(color: Int) {
    imageTintList = ColorStateList.valueOf(color)
}
