// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 颜色对比度计算。
 *
 * 前景直接画在背景图上时，用实际背景的亮度挑出看得清的文字与强调色。
 */
object ColorContrast {

    /** 亮色前景，落在深色背景上。 */
    val LIGHT_FOREGROUND = 0xFFEDEDED.toInt()

    /** 暗色前景，落在浅色背景上。 */
    val DARK_FOREGROUND = 0xFF1B1D21.toInt()

    /** WCAG 相对亮度，0 为黑、1 为白。 */
    fun relativeLuminance(color: Int): Float {
        fun channel(value: Int): Float {
            val channelValue = value / 255f
            return if (channelValue <= 0.03928f) {
                channelValue / 12.92f
            } else {
                ((channelValue + 0.055f) / 1.055f).pow(2.4f)
            }
        }
        return 0.2126f * channel((color shr 16) and 0xFF) +
            0.7152f * channel((color shr 8) and 0xFF) +
            0.0722f * channel(color and 0xFF)
    }

    /** WCAG 对比度，1–21。 */
    fun contrastRatio(first: Int, second: Int): Float {
        val a = relativeLuminance(first)
        val b = relativeLuminance(second)
        return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
    }

    /** 把带透明度的 [overlay] 叠到不透明的 [backdrop] 上。 */
    fun composite(overlay: Int, backdrop: Int): Int {
        val alpha = ((overlay ushr 24) and 0xFF) / 255f
        if (alpha <= 0f) return backdrop
        if (alpha >= 1f) return (overlay and 0x00FFFFFF) or (0xFF shl 24)
        return (0xFF shl 24) or (blendChannel(overlay, backdrop, 16, alpha) shl 16) or
            (blendChannel(overlay, backdrop, 8, alpha) shl 8) or
            blendChannel(overlay, backdrop, 0, alpha)
    }

    /** 与 [backdrop] 的对比度不足 3:1 时换成黑或白。 */
    fun readableOn(backdrop: Int, preferred: Int): Int {
        if (contrastRatio(preferred, backdrop) >= MIN_CONTRAST) return preferred
        val light = LIGHT_FOREGROUND
        val dark = DARK_FOREGROUND
        return if (contrastRatio(light, backdrop) >= contrastRatio(dark, backdrop)) light else dark
    }

    /** 保持色相，把 [accent] 调亮或调暗到与 [backdrop] 有 3:1 对比度。 */
    fun accentOn(backdrop: Int, accent: Int): Int {
        if (contrastRatio(accent, backdrop) >= MIN_CONTRAST) return accent
        val light = LIGHT_FOREGROUND
        val dark = DARK_FOREGROUND
        // 目标取黑/白里对这块背景更清楚的那个，避免中等亮度背景越调越糊
        val target = if (contrastRatio(light, backdrop) >= contrastRatio(dark, backdrop)) light else dark
        var best = accent
        for (step in 1..BLEND_STEPS) {
            val candidate = blend(accent, target, step / BLEND_STEPS.toFloat())
            if (contrastRatio(candidate, backdrop) >= MIN_CONTRAST) return candidate
            if (contrastRatio(candidate, backdrop) > contrastRatio(best, backdrop)) best = candidate
        }
        return if (contrastRatio(target, backdrop) > contrastRatio(best, backdrop)) target else best
    }

    /** 按比例混合两个不透明颜色，[fraction] 为 0 时取 [from]。 */
    fun blend(from: Int, to: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        return (0xFF shl 24) or
            (blendLinear((from shr 16) and 0xFF, (to shr 16) and 0xFF, t) shl 16) or
            (blendLinear((from shr 8) and 0xFF, (to shr 8) and 0xFF, t) shl 8) or
            blendLinear(from and 0xFF, to and 0xFF, t)
    }

    private fun blendChannel(overlay: Int, backdrop: Int, shift: Int, alpha: Float): Int =
        blendLinear((backdrop shr shift) and 0xFF, (overlay shr shift) and 0xFF, alpha)

    private fun blendLinear(from: Int, to: Int, fraction: Float): Int =
        (from + (to - from) * fraction).toInt().coerceIn(0, 255)

    /** 前景与背景至少达到这个对比度。 */
    private const val MIN_CONTRAST = 3f

    /** 强调色向黑或白靠拢的最大步数。 */
    private const val BLEND_STEPS = 10
}
