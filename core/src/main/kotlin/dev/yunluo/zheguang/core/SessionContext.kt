// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 输入框里光标前那段文字的上文取法：只留末尾连续的汉字，遇标点、空格、字母数字就断开。
 */
object SessionContext {

    /** 最多留几个汉字。 */
    const val MAX_CHARS = 16

    /** [before] 里可以直接当联想起点的汉字尾串，没有汉字时返回空串。 */
    fun tailOf(before: CharSequence?, maxChars: Int = MAX_CHARS): String {
        if (before.isNullOrEmpty() || maxChars <= 0) return ""
        var start = before.length
        while (start > 0 && isHan(before[start - 1])) start--
        val tail = before.subSequence(start, before.length).toString()
        return if (tail.length > maxChars) tail.takeLast(maxChars) else tail
    }

    /** 汉字区间，与词库口径一致。 */
    private fun isHan(char: Char): Boolean = char in '一'..'鿿'
}
