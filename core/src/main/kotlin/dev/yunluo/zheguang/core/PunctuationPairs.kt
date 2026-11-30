// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 标点自动补全：左半边标点到右半边标点的配对表。 */
object PunctuationPairs {

    /** 左标点到它该补上的右标点，只收方向明确的左半边。 */
    private val closing: Map<Char, Char> = mapOf(
        '(' to ')',
        '（' to '）',
        '[' to ']',
        '【' to '】',
        '〔' to '〕',
        '{' to '}',
        '｛' to '｝',
        '<' to '>',
        '《' to '》',
        '〈' to '〉',
        '「' to '」',
        '『' to '』',
        '‘' to '’',
        '“' to '”',
    )

    /** 右半边标点集合。 */
    private val closingValues: Set<Char> = closing.values.toSet()

    /** 这段文字整个就是一个左标点时给出该补的右标点，否则 null。 */
    fun closingOf(text: String): Char? =
        if (text.length != 1) null else closing[text[0]]

    /** 这段文字整个就是一个右半边标点。 */
    fun isClosing(text: String): Boolean = text.length == 1 && text[0] in closingValues
}
