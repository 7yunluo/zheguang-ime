// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 智能纠错强度：控制全拼纠错词在有合法原读法时，需要常见多少倍才允许排到第一位。
 */
enum class CorrectionStrength(val id: String, val label: String) {
    /** 照着打出来的字母读得通时，纠错词永不抢占第一名，只放到后面供挑选。 */
    NEVER("never", "不抢第一"),

    /** 默认推荐：几乎不改坏正常输入，仅极高频错词允许提至首位。 */
    CAREFUL("careful", "保守"),

    /** 平衡纠错与原拼写，常见错词可排第一。 */
    STANDARD("standard", "标准"),

    /** 更积极地把纠错词提到第一，偶发误伤生僻词。 */
    EAGER("eager", "积极"),
    ;

    companion object {
        val DEFAULT: CorrectionStrength = CAREFUL

        fun of(id: String?): CorrectionStrength = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}
