// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 候选栏与预编辑胶囊在水平方向上对齐键盘内容区所需的留白与位置。
 *
 * @param barLeftInsetPx 候选栏左侧不可滚入的安全留白像素（如横屏侧边刘海，悬浮与分体为 0）
 * @param candidateStartInsetPx 候选列表在 scrollX=0 时的起始留白像素（向左滚动时允许滚到最左边缘）
 * @param barRightInsetPx 候选栏相对键盘表面右侧额外留出的像素（悬浮时表面已收窄，故为 0）
 * @param contentLeftPx 键盘内容区在输入法根视图中的左边界像素（供预编辑胶囊对齐）
 * @param contentWidthPx 键盘内容区的有效宽度像素（至少为 1）
 */
data class CandidateBarBounds(
    val barLeftInsetPx: Int,
    val candidateStartInsetPx: Int,
    val barRightInsetPx: Int,
    val contentLeftPx: Int,
    val contentWidthPx: Int,
) {
    companion object {
        fun compute(
            totalWidthPx: Int,
            keyboardLeftPx: Int,
            keyboardWidthPx: Int,
            floating: Boolean,
            split: Boolean,
            splitMarginPx: Int = 0,
            safeLeftPx: Int = 0,
        ): CandidateBarBounds {
            val total = totalWidthPx.coerceAtLeast(1)
            val width = keyboardWidthPx.coerceIn(1, total)
            val left = keyboardLeftPx.coerceIn(0, total - width)
            if (floating) {
                return CandidateBarBounds(
                    barLeftInsetPx = 0,
                    candidateStartInsetPx = 0,
                    barRightInsetPx = 0,
                    contentLeftPx = left,
                    contentWidthPx = width,
                )
            }
            if (split) {
                val margin = splitMarginPx.coerceIn(0, (total - 1) / 2)
                return CandidateBarBounds(
                    barLeftInsetPx = 0,
                    candidateStartInsetPx = margin,
                    barRightInsetPx = margin,
                    contentLeftPx = margin,
                    contentWidthPx = (total - margin * 2).coerceAtLeast(1),
                )
            }
            val barLeft = safeLeftPx.coerceIn(0, left)
            val startInset = (left - barLeft).coerceAtLeast(0)
            val rightInset = (total - left - width).coerceAtLeast(0)
            return CandidateBarBounds(
                barLeftInsetPx = barLeft,
                candidateStartInsetPx = startInset,
                barRightInsetPx = rightInset,
                contentLeftPx = left,
                contentWidthPx = width,
            )
        }
    }
}
