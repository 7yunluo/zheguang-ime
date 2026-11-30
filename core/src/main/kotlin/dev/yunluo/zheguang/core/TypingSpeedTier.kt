// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 输入速度分档，统计页的速度动画按档位换节奏。
 *
 * @param minCharsPerMinute 这一档的最低速度（字/分）
 * @param title 档位名
 */
enum class TypingSpeedTier(val minCharsPerMinute: Int, val title: String) {
    GLIMMER(0, "微光"),
    FIREFLY(20, "流萤"),
    BREEZE(40, "清风"),
    LIGHTNING(60, "疾电"),
    LIGHTSPEED(90, "光速");

    /** 下一档，最高档返回 null。 */
    val next: TypingSpeedTier?
        get() = entries.getOrNull(ordinal + 1)

    companion object {
        /** 速度所在的档位。 */
        fun of(charsPerMinute: Int): TypingSpeedTier =
            entries.last { charsPerMinute >= it.minCharsPerMinute }
    }
}
