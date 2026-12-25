// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.min

/** 剪贴板智能建议栏的可点击区域。 */
enum class PasteSuggestionTarget {
    NONE,
    PRIMARY_PASTE,
    FULL_PASTE,
    DISMISS,
}

/** 水平区间 `[left, right]`（像素）。 */
data class HorizontalSpan(
    val left: Float,
    val right: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
}

/**
 * 剪贴板建议栏的单行水平排版与命中区域（纯 Kotlin 几何计算，无 Android 依赖）。
 *
 * 所有坐标均以视图左边缘为 0，单位为像素。
 */
data class PasteSuggestionLayout(
    val totalWidth: Float,
    val primarySpan: HorizontalSpan,
    val fullPasteSpan: HorizontalSpan?,
    val crossCenterX: Float,
    val crossHitLeft: Float,
    val primaryHitSpan: HorizontalSpan,
    val fullPasteHitSpan: HorizontalSpan?,
) {
    /** 给定水平触点 [x]，返回命中的交互目标。 */
    fun hitTest(x: Float): PasteSuggestionTarget {
        if (totalWidth <= 0f) return PasteSuggestionTarget.NONE
        if (x >= crossHitLeft) return PasteSuggestionTarget.DISMISS
        val fullHit = fullPasteHitSpan
        if (fullPasteSpan == null || fullHit == null) {
            return PasteSuggestionTarget.PRIMARY_PASTE
        }
        if (x >= fullHit.left && x < fullHit.right) {
            return PasteSuggestionTarget.FULL_PASTE
        }
        if (x >= primaryHitSpan.left && x < primaryHitSpan.right) {
            return PasteSuggestionTarget.PRIMARY_PASTE
        }
        return PasteSuggestionTarget.NONE
    }

    companion object {
        /**
         * 计算主建议胶囊、可选右侧「完整粘贴」按钮与最右侧收起叉的水平位置。
         *
         * - [showFullPaste] 为假时保持单胶囊居中排版，主胶囊左侧至收起叉均为粘贴区；
         * - [showFullPaste] 为真时优先保住「完整粘贴」单行完整可见且与收起叉留出间距，
         *   主胶囊在剩余宽度内弹性收缩并由视图侧加省略号截断。
         */
        fun compute(
            totalWidth: Float,
            desiredPrimaryWidth: Float,
            minPrimaryWidth: Float,
            showFullPaste: Boolean,
            fullPasteWidth: Float,
            actionGap: Float,
            sideMargin: Float,
            crossEdge: Float,
            crossHitWidth: Float,
            crossGap: Float,
            primaryTouchSlack: Float = 0f,
            fullPasteRightTouchSlack: Float = 0f,
        ): PasteSuggestionLayout? {
            if (totalWidth <= 0f) return null

            val effectiveCrossHitWidth = crossHitWidth.coerceIn(0f, totalWidth)
            val crossHitLeft = (totalWidth - effectiveCrossHitWidth).coerceAtLeast(0f)
            val crossCenterX = (totalWidth - crossEdge).coerceIn(crossHitLeft, totalWidth)

            if (!showFullPaste) {
                val minChip = min(minPrimaryWidth.coerceAtLeast(0f), crossHitLeft)
                val maxSingleWidth = (totalWidth - effectiveCrossHitWidth * 2f)
                    .coerceAtLeast(minChip)
                    .coerceAtMost(crossHitLeft)
                val chipWidth = desiredPrimaryWidth.coerceIn(0f, maxSingleWidth)
                val maxLeft = (crossHitLeft - chipWidth).coerceAtLeast(0f)
                val left = ((totalWidth - chipWidth) / 2f).coerceIn(0f, maxLeft)
                val primarySpan = HorizontalSpan(left, left + chipWidth)
                return PasteSuggestionLayout(
                    totalWidth = totalWidth,
                    primarySpan = primarySpan,
                    fullPasteSpan = null,
                    crossCenterX = crossCenterX,
                    crossHitLeft = crossHitLeft,
                    primaryHitSpan = HorizontalSpan(0f, crossHitLeft),
                    fullPasteHitSpan = null,
                )
            }

            val contentLeft = sideMargin.coerceIn(0f, crossHitLeft)
            val contentRight = (crossHitLeft - crossGap.coerceAtLeast(0f)).coerceAtLeast(contentLeft)
            val availableWidth = (contentRight - contentLeft).coerceAtLeast(0f)

            // 优先保证右侧「完整粘贴」按钮单行完整展示，窄屏下压缩主建议胶囊并由其省略截断
            val effectiveFullWidth = fullPasteWidth.coerceIn(0f, availableWidth)
            val effectiveGap = if (availableWidth > effectiveFullWidth) {
                min(actionGap.coerceAtLeast(0f), availableWidth - effectiveFullWidth)
            } else {
                0f
            }
            val maxPrimaryWidth = (availableWidth - effectiveFullWidth - effectiveGap).coerceAtLeast(0f)
            val effectiveMinPrimary = min(minPrimaryWidth.coerceAtLeast(0f), maxPrimaryWidth)
            val primaryWidth = desiredPrimaryWidth.coerceIn(effectiveMinPrimary, maxPrimaryWidth)

            val groupWidth = primaryWidth + effectiveGap + effectiveFullWidth
            val idealLeft = (totalWidth - groupWidth) / 2f
            val maxGroupLeft = (contentRight - groupWidth).coerceAtLeast(contentLeft)
            val primaryLeft = idealLeft.coerceIn(contentLeft, maxGroupLeft)
            val primaryRight = primaryLeft + primaryWidth
            val fullLeft = primaryRight + effectiveGap
            val fullRight = fullLeft + effectiveFullWidth

            val primarySpan = HorizontalSpan(primaryLeft, primaryRight)
            val fullSpan = HorizontalSpan(fullLeft, fullRight)

            // 相邻胶囊以间隙中点切分命中区，零死区且避免串触
            val splitX = (primaryRight + fullLeft) / 2f
            val primaryHitLeft = (primaryLeft - primaryTouchSlack.coerceAtLeast(0f)).coerceAtLeast(0f)
            val fullHitRight = min(crossHitLeft, fullRight + fullPasteRightTouchSlack.coerceAtLeast(0f))

            return PasteSuggestionLayout(
                totalWidth = totalWidth,
                primarySpan = primarySpan,
                fullPasteSpan = fullSpan,
                crossCenterX = crossCenterX,
                crossHitLeft = crossHitLeft,
                primaryHitSpan = HorizontalSpan(primaryHitLeft, splitX),
                fullPasteHitSpan = HorizontalSpan(splitX, fullHitRight),
            )
        }
    }
}
