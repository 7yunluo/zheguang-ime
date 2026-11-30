// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs

/** 移动光标的四种方式：长按空格再拖、在键盘上直接左右滑、双指在键盘区左右滑、关掉。 */
enum class CursorMoveMode(val code: String, val label: String) {
    SPACE("space", "长按空格"),
    SWIPE("swipe", "键盘滑动"),
    TWO_FINGER("two_finger", "双指滑动"),
    OFF("off", "关闭"),
    ;

    companion object {
        val DEFAULT = SPACE

        /** 下拉列表里的顺序。 */
        val options: List<CursorMoveMode> = entries

        fun of(code: String?): CursorMoveMode = entries.firstOrNull { it.code == code } ?: DEFAULT

        fun indexOf(mode: CursorMoveMode): Int = options.indexOf(mode).coerceAtLeast(0)

        fun at(index: Int): CursorMoveMode = options.getOrNull(index) ?: DEFAULT

        /**
         * 判定双指是否构成「左右滑动移光标」：
         * 两根手指朝同一水平方向各自滑过 [minEachPx]、平均水平位移达到 [minAvgPx]，
         * 且水平位移明显大于垂直位移（至少 1.2 倍），避免双指快打、捏合或竖滑误触。
         */
        fun startsTwoFingerSwipe(
            dx1: Float,
            dy1: Float,
            dx2: Float,
            dy2: Float,
            minAvgPx: Float,
            minEachPx: Float,
        ): Boolean {
            val sameDirection = (dx1 > 0f && dx2 > 0f) || (dx1 < 0f && dx2 < 0f)
            if (!sameDirection) return false
            if (abs(dx1) < minEachPx || abs(dx2) < minEachPx) return false
            val avgDx = (dx1 + dx2) * 0.5f
            val avgDy = (dy1 + dy2) * 0.5f
            return abs(avgDx) >= minAvgPx && abs(avgDx) >= abs(avgDy) * 1.2f
        }
    }
}
