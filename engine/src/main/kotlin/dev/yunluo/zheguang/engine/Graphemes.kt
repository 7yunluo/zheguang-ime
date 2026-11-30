// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

/** 按「用户眼里的一个字」切分文本，用来决定退格删掉多少。 */
object Graphemes {

    private const val ZWJ = 0x200D
    private const val KEYCAP = 0x20E3
    private const val VARIATION_16 = 0xFE0F
    private const val VARIATION_15 = 0xFE0E

    /**
     * [text] 末尾那个字素簇占几个 UTF-16 字符；空串返回 0。
     *
     * 表情由多个码点组成：🤔 是两个字符，❤️ 是变体选择符拼的，1️⃣ 带键帽，
     * 👨‍👩‍👧 是 ZWJ 串起来的，🇺🇸 是两个区域指示符。按一个字符删会留下半个代理对，
     * 屏幕上就成了问号。
     */
    fun lastClusterLength(text: String): Int = clusterLengthBefore(text, text.length)

    /** 连删英文时一个词最多连着删这么多个字符。 */
    const val MAX_WORD_CHARS = 24

    /**
     * 光标前这段文本按「一个单位」连删 [units] 次要删几个字符。
     *
     * 英文与数字按整词删（词前那一个空格一起吃），其余一个字素簇算一个单位。
     */
    fun deleteCharsForUnits(text: String, units: Int): Int {
        if (text.isEmpty() || units <= 0) return 0
        var end = text.length
        repeat(units) {
            if (end <= 0) return text.length - end
            end -= if (isWordChar(text[end - 1])) wordLengthBefore(text, end) else clusterLengthBefore(text, end)
        }
        return text.length - end
    }

    /** 连删时按整词算的字符：英文字母与数字，中文日文都按一个字算。 */
    private fun isWordChar(char: Char): Boolean =
        char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' ||
            char == '\'' || char == '’' || char == '-' || char == '_'

    /** 光标前一个英文词有多长；带了修饰符的字母整簇算一个词。 */
    private fun wordLengthBefore(text: String, from: Int): Int {
        val cluster = clusterLengthBefore(text, from)
        if (cluster > 1) return cluster
        var index = from
        var taken = 0
        while (index > 0 && taken < MAX_WORD_CHARS && isWordChar(text[index - 1])) {
            index--
            taken++
        }
        if (index > 0 && text[index - 1] == ' ') index--
        return from - index
    }

    /** [from] 之前那个字素簇占几个字符。 */
    private fun clusterLengthBefore(text: String, from: Int): Int {
        var index = skipTrailing(text, from)
        if (index == 0) return from
        val base = text.codePointBefore(index)
        index -= Character.charCount(base)
        // ZWJ 串起来的序列：一个接一个往前吃
        while (index > 0) {
            val joiner = text.codePointBefore(index)
            if (joiner != ZWJ) break
            // ZWJ 前面那个元素也先剥掉它的修饰符
            index = skipTrailing(text, index - Character.charCount(joiner))
            if (index == 0) break
            val previous = text.codePointBefore(index)
            index -= Character.charCount(previous)
        }
        // 两个区域指示符拼成一面旗
        if (isRegionalIndicator(base) && index > 0) {
            val previous = text.codePointBefore(index)
            if (isRegionalIndicator(previous)) index -= Character.charCount(previous)
        }
        return from - index
    }

    /** 从 [from] 往前跳过一串尾随修饰符，返回停下的下标。 */
    private fun skipTrailing(text: String, from: Int): Int {
        var index = from
        while (index > 0) {
            val codePoint = text.codePointBefore(index)
            if (!isTrailing(codePoint)) break
            index -= Character.charCount(codePoint)
        }
        return index
    }

    private fun isTrailing(codePoint: Int): Boolean =
        codePoint == KEYCAP ||
            codePoint == VARIATION_16 ||
            codePoint == VARIATION_15 ||
            codePoint in 0x1F3FB..0x1F3FF ||
            codePoint in 0x0300..0x036F ||
            codePoint in 0xE0020..0xE007F

    private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF
}
