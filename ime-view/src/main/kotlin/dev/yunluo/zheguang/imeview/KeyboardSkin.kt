// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import dev.yunluo.zheguang.core.KeyAppearance
import dev.yunluo.zheguang.core.KeyboardFonts
import dev.yunluo.zheguang.core.ThemeTokens

/**
 * 键盘皮肤。
 *
 * @param name 皮肤名
 * @param keyboardBackground 键盘背景色
 * @param keyBackground 键底颜色，可带透明度
 * @param keyPressed 按下时的键底颜色
 * @param keyText 键面文字颜色
 * @param keyHint 键面副标签颜色
 * @param keyStroke 键底描边颜色
 * @param accentKey 强调键颜色
 * @param accentKeyPressed 强调键按下颜色
 * @param toolIcon 工具条图标颜色
 * @param candidateBarBackground 候选栏背景色
 * @param candidateText 候选文字颜色
 * @param candidateHighlight 候选选中颜色
 * @param splitLine 分隔线颜色
 * @param popupBackground 按键预览背景色
 * @param popupText 按键预览文字颜色
 * @param cornerRadiusDp 键底圆角
 * @param boardCornerRadiusDp 键盘整块背景与面板的圆角
 * @param keyGapDp 键面视觉间距
 * @param showKeyBackground 是否绘制键底
 * @param backgroundImage 可选背景图
 * @param backgroundImageAlpha 背景图透明度
 * @param backgroundImageDarken 背景图压暗程度，0 为不压暗
 * @param backgroundImageBlur 背景图的高斯模糊程度，0 为不模糊
 * @param backgroundImageScale 背景图相对「cover 铺满键盘面」的缩放
 * @param backgroundImageOffsetX 背景图相对键盘面宽度的水平平移
 * @param backgroundImageOffsetY 背景图相对键盘面高度的垂直平移
 * @param keyFillColor 全局键底颜色，0 表示跟随皮肤
 * @param keyFillAlpha 全局键底不透明度
 * @param keyBorderColor 全局边框颜色，0 表示跟随皮肤
 * @param keyBorderAlpha 全局边框不透明度
 * @param keyBorderWidthDp 全局边框粗细
 * @param keyShadowEnabled 是否绘制按键底部的阴影
 * @param appearances 逐键外观覆盖，键是 KeyStyleIds.of 的结果
 * @param fontFamily 字体族名，见 KeyboardFonts
 * @param customTypeface 从文件导入的字体，非空时优先于 fontFamily
 * @param fontScale 字号缩放，1f 为基准
 * @param candidatePillAlpha 候选气泡的不透明度，1f 为实心，选中那颗比普通候选更实一档
 * @param candidatePillColor 候选气泡的颜色，0 表示按主题强调色与候选文字色自动取
 * @param candidateTextScale 候选字的字号缩放，在 [fontScale] 之外再乘一次
 * @param fontColor 键盘文字颜色，0 表示按背景明暗自动取黑或白
 * @param backdropColor 键盘背后实际可见的颜色（不透明），键面半透明时用它算文字对比度；0 表示跟随键盘底色
 * @param candidateBackdropColor 候选栏背后实际可见的颜色（不透明），0 表示跟随键盘底色
 * @param toolbarBgColor 工具栏背景颜色，0 表示跟随皮肤配色
 * @param toolbarBgAlpha 工具栏背景颜色的不透明度
 * @param toolbarBackgroundImage 工具栏背景图片
 * @param toolbarBgImageAlpha 工具栏背景图片的不透明度
 * @param toolbarBgImageScale 工具栏背景图片的缩放，1f 为恰好盖满工具栏
 * @param toolbarBgImageOffsetX 工具栏背景图片的水平偏移
 * @param toolbarBgImageOffsetY 工具栏背景图片的垂直偏移
 * @param toolbarIconCornerRatio 工具栏图标圆角比例，1f 为圆形，0f 为方形
 * @param toolbarIconScale 工具栏图标大小缩放，1f 为基准
 * @param toolbarIconBorderColor 工具栏图标边框颜色，0 表示跟随皮肤配色
 * @param toolbarIconBorderWidthDp 工具栏图标边框粗细
 * @param toolbarIcons 工具栏各图标的自选图片文件名
 */
data class KeyboardSkin(
    val name: String,
    val keyboardBackground: Int,
    val keyBackground: Int,
    val keyPressed: Int,
    val keyText: Int,
    val keyHint: Int,
    val keyStroke: Int,
    val accentKey: Int,
    val accentKeyPressed: Int,
    val toolIcon: Int,
    val candidateBarBackground: Int,
    val candidateText: Int,
    val candidateHighlight: Int,
    val splitLine: Int,
    val popupBackground: Int,
    val popupText: Int,
    val cornerRadiusDp: Float = 12f,
    val boardCornerRadiusDp: Float = 12f,
    val keyGapDp: Float = 2f,
    val showKeyBackground: Boolean = true,
    val backgroundImage: Drawable? = null,
    val backgroundImageAlpha: Int = 255,
    val backgroundImageDarken: Float = 0f,
    val backgroundImageBlur: Float = 0f,
    val backgroundImageScale: Float = 1f,
    val backgroundImageOffsetX: Float = 0f,
    val backgroundImageOffsetY: Float = 0f,
    val keyFillColor: Int = 0,
    val keyFillAlpha: Float = 1f,
    val keyBorderColor: Int = 0,
    val keyBorderAlpha: Float = 1f,
    val keyBorderWidthDp: Float = 1f,
    val keyShadowEnabled: Boolean = true,
    val appearances: Map<String, KeyAppearance> = emptyMap(),
    val fontFamily: String = KeyboardFonts.DEFAULT,
    val customTypeface: Typeface? = null,
    val fontScale: Float = 1f,
    val candidatePillAlpha: Float = 1f,
    val candidatePillColor: Int = 0,
    val candidateTextScale: Float = 1f,
    val fontColor: Int = 0,
    val backdropColor: Int = 0,
    val candidateBackdropColor: Int = 0,
    val toolbarBgColor: Int = 0,
    val toolbarBgAlpha: Float = 1f,
    val toolbarBackgroundImage: Drawable? = null,
    val toolbarBgImageAlpha: Float = 1f,
    val toolbarBgImageScale: Float = 1f,
    val toolbarBgImageOffsetX: Float = 0f,
    val toolbarBgImageOffsetY: Float = 0f,
    val toolbarIconCornerRatio: Float = 1f,
    val toolbarIconScale: Float = 1f,
    val toolbarIconBorderColor: Int = 0,
    val toolbarIconBorderWidthDp: Float = 1f,
    val toolbarIcons: Map<String, String> = emptyMap(),
) {

    /** 设了字体颜色就以它为准，否则交给背景明暗去挑黑或白。 */
    val hasCustomFontColor: Boolean get() = fontColor != 0

    /** 实际可见的背景色：没算过背景图时退回键盘底色。 */
    val effectiveBackdrop: Int
        get() = if (backdropColor != 0) {
            backdropColor
        } else {
            (keyboardBackground and 0x00FFFFFF) or (0xFF shl 24)
        }

    /** 候选栏实际可见的背景色：没算过时退回键盘背景色。 */
    val effectiveCandidateBackdrop: Int
        get() = if (candidateBackdropColor != 0) candidateBackdropColor else effectiveBackdrop

    /** 实际使用的键底颜色：设了全局键底色就用它，否则跟随皮肤。 */
    val effectiveKeyFill: Int get() = if (keyFillColor != 0) keyFillColor else keyBackground

    /** 实际使用的键底不透明度。 */
    val effectiveKeyFillAlpha: Float get() = keyFillAlpha

    /** 实际使用的边框颜色。 */
    val effectiveKeyStroke: Int get() = if (keyBorderColor != 0) keyBorderColor else keyStroke

    /** 实际使用的边框粗细。 */
    val effectiveKeyBorderWidthDp: Float get() = keyBorderWidthDp

    /** 实际使用的边框不透明度。 */
    val effectiveKeyBorderAlpha: Float get() = keyBorderAlpha

    /** 单个键的外观覆盖，没有就返回 null。 */
    fun appearanceOf(keyId: String): KeyAppearance? = appearances[keyId]

    /** 键面字体：导入的字体优先，其次按族名创建。 */
    fun typeface(): Typeface? = customTypeface ?: when (fontFamily) {
        KeyboardFonts.DEFAULT -> null
        else -> Typeface.create(fontFamily, Typeface.NORMAL)
    }

    /** 转成键盘配色。 */
    fun toThemeTokens(): ThemeTokens = ThemeTokens(
        keyboardBackground = keyboardBackground,
        keyBackground = keyBackground,
        keyPressed = keyPressed,
        keyHint = keyHint,
        keyText = keyText,
        candidateBarBackground = candidateBarBackground,
        candidateText = candidateText,
        candidateHighlight = candidateHighlight,
        splitLine = splitLine,
        accentKey = accentKey,
        accentKeyPressed = accentKeyPressed,
        keyStroke = keyStroke,
        toolIcon = toolIcon,
    )

    /** 设定键盘整块背景底色的不透明度，按键不受影响。 */
    fun withBoardAlpha(alpha: Float): KeyboardSkin {
        val backgroundAlpha = (alpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        return copy(keyboardBackground = (keyboardBackground and 0x00FFFFFF) or (backgroundAlpha shl 24))
    }

    companion object {

        /** 深色玻璃。 */
        fun darkGlass(): KeyboardSkin = KeyboardSkin(
            name = "深色玻璃",
            keyboardBackground = 0xF21B1B1D.toInt(),
            keyBackground = 0x30FFFFFF,
            keyPressed = 0x66FFFFFF,
            keyText = 0xFFFFFFFF.toInt(),
            keyHint = 0x8AFFFFFF.toInt(),
            keyStroke = 0x24FFFFFF,
            accentKey = 0xFF3D7EFF.toInt(),
            accentKeyPressed = 0xFF6B9BFF.toInt(),
            toolIcon = 0xD9FFFFFF.toInt(),
            candidateBarBackground = 0x00000000,
            candidateText = 0xFFEDEDED.toInt(),
            candidateHighlight = 0xFF8AB4F8.toInt(),
            splitLine = 0x1FFFFFFF,
            popupBackground = 0xFF3A3D45.toInt(),
            popupText = 0xFFFFFFFF.toInt(),
            cornerRadiusDp = 12f,
            keyGapDp = 2f,
        )

        /** 浅色。 */
        fun light(): KeyboardSkin = KeyboardSkin(
            name = "浅色",
            keyboardBackground = 0xF2F2F3F5.toInt(),
            keyBackground = 0xFFFFFFFF.toInt(),
            keyPressed = 0xFFD8DBE1.toInt(),
            keyText = 0xFF1B1D21.toInt(),
            keyHint = 0xFF7A7F87.toInt(),
            keyStroke = 0x14000000,
            accentKey = 0xFF3D7EFF.toInt(),
            accentKeyPressed = 0xFF6B9BFF.toInt(),
            toolIcon = 0xDD1B1D21.toInt(),
            candidateBarBackground = 0x00000000,
            candidateText = 0xFF1B1D21.toInt(),
            candidateHighlight = 0xFF1A73E8.toInt(),
            splitLine = 0x14000000,
            popupBackground = 0xFFFFFFFF.toInt(),
            popupText = 0xFF1B1D21.toInt(),
            cornerRadiusDp = 12f,
            keyGapDp = 2f,
        )

        /** 极简透明。 */
        fun minimal(): KeyboardSkin = KeyboardSkin(
            name = "极简透明",
            keyboardBackground = 0x40000000,
            keyBackground = 0x00000000,
            keyPressed = 0x40FFFFFF,
            keyText = 0xFFFFFFFF.toInt(),
            keyHint = 0xB3FFFFFF.toInt(),
            keyStroke = 0x00000000,
            accentKey = 0xCC3D7EFF.toInt(),
            accentKeyPressed = 0xFF6B9BFF.toInt(),
            toolIcon = 0xE6FFFFFF.toInt(),
            candidateBarBackground = 0x00000000,
            candidateText = 0xFFFFFFFF.toInt(),
            candidateHighlight = 0xFF8AB4F8.toInt(),
            splitLine = 0x33FFFFFF,
            popupBackground = 0xE63A3D45.toInt(),
            popupText = 0xFFFFFFFF.toInt(),
            cornerRadiusDp = 9f,
            keyGapDp = 1.5f,
            showKeyBackground = false,
        )

        /** 按明暗取默认皮肤。 */
        fun default(dark: Boolean): KeyboardSkin = if (dark) darkGlass() else light()

        /** 三套内置皮肤。 */
        fun builtins(): List<KeyboardSkin> = listOf(darkGlass(), light(), minimal())

        /** 从键盘配色生成皮肤。 */
        fun fromThemeTokens(tokens: ThemeTokens): KeyboardSkin = KeyboardSkin(
            name = "主题",
            keyboardBackground = tokens.keyboardBackground,
            keyBackground = tokens.keyBackground,
            keyPressed = tokens.keyPressed,
            keyText = tokens.keyText,
            keyHint = tokens.keyHint,
            keyStroke = tokens.keyStroke,
            accentKey = tokens.accentKey,
            accentKeyPressed = tokens.accentKeyPressed,
            toolIcon = tokens.toolIcon,
            candidateBarBackground = tokens.candidateBarBackground,
            candidateText = tokens.candidateText,
            candidateHighlight = tokens.candidateHighlight,
            splitLine = tokens.splitLine,
            popupBackground = popupBackgroundFor(tokens),
            popupText = popupTextFor(tokens),
            cornerRadiusDp = 12f,
            keyGapDp = 2f,
        )

        private fun popupBackgroundFor(tokens: ThemeTokens): Int {
            val dark = luminance(tokens.keyboardBackground) < 0.5f
            return if (dark) 0xFF3A3D45.toInt() else 0xFFFFFFFF.toInt()
        }

        private fun popupTextFor(tokens: ThemeTokens): Int {
            val dark = luminance(tokens.keyboardBackground) < 0.5f
            return if (dark) 0xFFFFFFFF.toInt() else 0xFF1B1D21.toInt()
        }

        private fun luminance(color: Int): Float {
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }
    }
}

/** 键盘配色转皮肤。 */
fun ThemeTokens.toKeyboardSkin(): KeyboardSkin = KeyboardSkin.fromThemeTokens(this)

/**
 * 把键盘字体与字号套到任意 TextView 上。
 *
 * 面板按钮、候选字这些不是 Canvas 画出来的文字，靠它跟键盘保持一致。
 *
 * @param baseSizeSp 这个 TextView 原本的字号，会按键盘字号缩放一起放大缩小
 */
fun KeyboardSkin.applyToTextView(textView: android.widget.TextView, baseSizeSp: Float) {
    // 换回默认字体时也要覆盖掉上一次的字体，所以直接赋值而不是判空
    textView.typeface = typeface()
    textView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, baseSizeSp * fontScale)
}
