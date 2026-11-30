// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.roundToInt

/**
 * 单手模式在屏幕水平方向上的区域划分结果。
 *
 * @param keyboardLeftPx 键盘内容区左边界像素（相对输入视图）
 * @param keyboardWidthPx 键盘内容区宽度像素
 * @param sideLeftPx 空白侧操作栏左边界像素（相对输入视图）
 * @param sideWidthPx 空白侧操作栏宽度像素
 * @param alignRight 键盘是否靠右摆放（true 靠右、空白在左；false 靠左、空白在右）
 * @param effectiveScale 实际生效的键盘宽度占可用内容宽度比例
 */
data class OneHandedBounds(
    val keyboardLeftPx: Int,
    val keyboardWidthPx: Int,
    val sideLeftPx: Int,
    val sideWidthPx: Int,
    val alignRight: Boolean,
    val effectiveScale: Float,
)

/** 单手模式的水平区域与宽度调节纯函数。 */
object OneHandedLayout {

    const val DEFAULT_WIDTH_SCALE = 0.80f
    const val MIN_WIDTH_SCALE = 0.50f
    const val MAX_WIDTH_SCALE = 0.88f
    const val MIN_KEYBOARD_WIDTH_DP = 200f
    const val MIN_SIDE_WIDTH_DP = 52f

    fun compute(
        windowWidthPx: Int,
        cutoutLeftPx: Int = 0,
        cutoutRightPx: Int = 0,
        density: Float,
        widthScale: Float = DEFAULT_WIDTH_SCALE,
        alignRight: Boolean = true,
    ): OneHandedBounds {
        val safeDensity = density.takeIf { it > 0f } ?: 1f
        val safeCutoutLeft = cutoutLeftPx.coerceAtLeast(0)
        val safeCutoutRight = cutoutRightPx.coerceAtLeast(0)
        val contentWidth = (windowWidthPx - safeCutoutLeft - safeCutoutRight).coerceAtLeast(1)
        val minSidePx = (MIN_SIDE_WIDTH_DP * safeDensity).roundToInt().coerceIn(0, contentWidth / 2)
        val minKeyboardPx = (MIN_KEYBOARD_WIDTH_DP * safeDensity).roundToInt()
            .coerceIn(1, (contentWidth - minSidePx).coerceAtLeast(1))
        val maxKeyboardPx = (contentWidth - minSidePx).coerceAtLeast(minKeyboardPx)
        val desired = (contentWidth * widthScale.coerceIn(MIN_WIDTH_SCALE, MAX_WIDTH_SCALE)).roundToInt()
        val keyboardWidthPx = desired.coerceIn(minKeyboardPx, maxKeyboardPx)
        val sideWidthPx = (contentWidth - keyboardWidthPx).coerceAtLeast(0)
        val keyboardLeftPx: Int
        val sideLeftPx: Int
        if (alignRight) {
            sideLeftPx = safeCutoutLeft
            keyboardLeftPx = safeCutoutLeft + sideWidthPx
        } else {
            keyboardLeftPx = safeCutoutLeft
            sideLeftPx = safeCutoutLeft + keyboardWidthPx
        }
        val effectiveScale = keyboardWidthPx.toFloat() / contentWidth.toFloat()
        return OneHandedBounds(
            keyboardLeftPx = keyboardLeftPx,
            keyboardWidthPx = keyboardWidthPx,
            sideLeftPx = sideLeftPx,
            sideWidthPx = sideWidthPx,
            alignRight = alignRight,
            effectiveScale = effectiveScale,
        )
    }

    /**
     * 按拖动手柄的水平增量像素计算新的宽度比例。
     *
     * 以当前实际生效比例为基准，并夹紧到屏幕最小键宽与最小空白宽共同允许的区间，
     * 保证拖动 1:1 跟手且在两端不会出现空转死区。
     */
    fun resizeScale(
        currentEffectiveScale: Float,
        widenDeltaPx: Float,
        windowWidthPx: Int,
        cutoutLeftPx: Int = 0,
        cutoutRightPx: Int = 0,
        density: Float,
    ): Float {
        val safeDensity = density.takeIf { it > 0f } ?: 1f
        val safeCutoutLeft = cutoutLeftPx.coerceAtLeast(0)
        val safeCutoutRight = cutoutRightPx.coerceAtLeast(0)
        val contentWidth = (windowWidthPx - safeCutoutLeft - safeCutoutRight).coerceAtLeast(1)
        val minSidePx = (MIN_SIDE_WIDTH_DP * safeDensity).roundToInt().coerceIn(0, contentWidth / 2)
        val minKeyboardPx = (MIN_KEYBOARD_WIDTH_DP * safeDensity).roundToInt()
            .coerceIn(1, (contentWidth - minSidePx).coerceAtLeast(1))
        val maxKeyboardPx = (contentWidth - minSidePx).coerceAtLeast(minKeyboardPx)
        val minScale = maxOf(MIN_WIDTH_SCALE, minKeyboardPx.toFloat() / contentWidth.toFloat())
        val maxScale = minOf(MAX_WIDTH_SCALE, maxKeyboardPx.toFloat() / contentWidth.toFloat())
            .coerceAtLeast(minScale)
        return (currentEffectiveScale + widenDeltaPx / contentWidth.toFloat()).coerceIn(minScale, maxScale)
    }
}
