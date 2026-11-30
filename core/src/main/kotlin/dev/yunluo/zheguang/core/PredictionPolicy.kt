// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 联想的触发条件：上屏的是不是整词。
 *
 * 是整词就只接下一个词，不再把它补成以它开头的长词（「你在吃饭」后不出「饭局」）。
 */
object PredictionPolicy {

    /** 这次上屏是不是一个整词（末尾连续两个以上汉字）。 */
    fun endsWithWholeWord(committed: String): Boolean =
        committed.takeLastWhile { it in '一'..'鿿' }.length >= WHOLE_WORD_CHARS

    private const val WHOLE_WORD_CHARS = 2
}
