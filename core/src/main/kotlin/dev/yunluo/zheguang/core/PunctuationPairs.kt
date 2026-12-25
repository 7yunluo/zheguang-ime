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

    /** 对称引号 / 代码引号（英文与代码模式下按上文安全补全）。 */
    private val symmetricQuotes: Set<Char> = setOf('"', '\'', '`')

    /** 这段文字整个就是一个左标点时给出该补的右标点，否则 null。 */
    fun closingOf(text: String): Char? =
        if (text.length != 1) null else closing[text[0]]

    /**
     * 扩展版左标点配对：在英文/代码模式下也支持对称引号（`"`、`'`、`` ` ``），
     * 并在引号紧跟字母或数字后（如 `don't`、`it's`）自动抑制单引号补全。
     */
    fun closingOf(
        text: String,
        includeSymmetricQuotes: Boolean,
        beforeCursor: String = "",
    ): Char? {
        if (text.length != 1) return null
        val ch = text[0]
        closing[ch]?.let { return it }
        if (!includeSymmetricQuotes || ch !in symmetricQuotes) return null
        val prev = beforeCursor.lastOrNull()
        // 缩写与所有格（don't / it's / users'）不自动补单引号
        if (ch == '\'' && prev != null && (prev.isLetterOrDigit() || prev == '_')) return null
        // 刚闭合或紧跟字母数字/同类引号时不重复补对称引号
        if (prev != null && (prev == ch || prev == '\\')) return null
        if (ch == '"' && prev != null && prev.isLetterOrDigit()) return null
        // 仅当光标前该对称引号成偶数（尚未打开）时才成对补全
        var count = 0
        for (index in beforeCursor.indices) {
            if (beforeCursor[index] == ch && (index == 0 || beforeCursor[index - 1] != '\\')) {
                count++
            }
        }
        return if (count % 2 == 0) ch else null
    }

    /** 这段文字整个就是一个右半边标点。 */
    fun isClosing(text: String): Boolean = text.length == 1 && text[0] in closingValues

    /** 扩展版右标点判定：可选包含对称引号（用于光标跳过已补出的右引号）。 */
    fun isClosing(text: String, includeSymmetricQuotes: Boolean): Boolean =
        text.length == 1 && (text[0] in closingValues || (includeSymmetricQuotes && text[0] in symmetricQuotes))

    /** 某个左半边字符对应的右半边（包含对称引号）。 */
    fun matchingClose(open: Char): Char? = closing[open] ?: if (open in symmetricQuotes) open else null

    /** 光标是否正处在空配对标点中间（如 `（|）`、`“|”`、`(|)`、`"|"`），是则返回该对标点。 */
    fun emptyPairAtCursor(beforeCursor: String, afterCursor: String): Pair<Char, Char>? {
        if (beforeCursor.isEmpty() || afterCursor.isEmpty()) return null
        val open = beforeCursor.last()
        val close = afterCursor.first()
        val expected = matchingClose(open) ?: return null
        return if (close == expected) open to close else null
    }

    /** 光标是否正处在空配对标点中间，退格时可一次连删左右两边。 */
    fun isEmptyPairAtCursor(beforeCursor: String, afterCursor: String): Boolean =
        emptyPairAtCursor(beforeCursor, afterCursor) != null
}
