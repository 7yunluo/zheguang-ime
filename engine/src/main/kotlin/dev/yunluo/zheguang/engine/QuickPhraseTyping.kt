// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.PinyinLexicon
import dev.yunluo.zheguang.core.QuickPhrase

/**
 * 打快捷短语的名字出内容：把名字换成当前方案的编码，跟打出来的整串编码比对。
 *
 * 编码口径与用户词一致（[UserWordCode]）：全拼按音节拼起来、双拼按方案编、九键换数字码。
 */
object QuickPhraseTyping {

    /** 候选栏上一条短语最多显示这么多字，超出的截断，上屏仍是完整内容。 */
    private const val MAX_DISPLAY_CHARS = 24

    /** 换行与连续空白压成一个空格。 */
    private val BLANKS = Regex("\\s+")

    /** 一条可打的短语：名字的编码、候选栏上的写法与要上屏的内容。 */
    data class Entry(val code: String, val display: String, val text: String)

    /** 名字按哪种输入方式编成码。 */
    sealed class CodeMode {
        object Full : CodeMode()
        object Nine : CodeMode()
        data class Double(val scheme: DoublePinyinScheme) : CodeMode()
    }

    /** 把短语表编成当前方案的索引；没填名称、名称读不出拼音的那几条跳过。 */
    fun index(phrases: List<QuickPhrase>, mode: CodeMode): List<Entry> =
        phrases.mapNotNull { phrase ->
            if (phrase.text.isEmpty()) return@mapNotNull null
            val code = codeOf(phrase.title, mode) ?: return@mapNotNull null
            Entry(code, displayOf(phrase.text), phrase.text)
        }

    /** 打出来的整串编码正好是某条短语的名字时返回那几条，其余情况为空。 */
    fun match(entries: List<Entry>, input: String): List<Entry> {
        if (entries.isEmpty() || input.isEmpty()) return emptyList()
        val typed = input.filterNot { it == PreeditText.SEPARATOR[0] || it.isWhitespace() }.lowercase()
        if (typed.isEmpty()) return emptyList()
        return entries.filter { it.code == typed }
    }

    /** 候选栏上的写法：换行与连续空白压成一个空格，过长的截断。 */
    fun displayOf(text: String): String {
        val flat = text.replace(BLANKS, " ").trim()
        return if (flat.length <= MAX_DISPLAY_CHARS) flat else flat.take(MAX_DISPLAY_CHARS) + "…"
    }

    /** 名字的编码；名称为空或读不出音时返回 null。 */
    private fun codeOf(title: String, mode: CodeMode): String? {
        val pinyin = pinyinOf(title) ?: return null
        val code = when (mode) {
            CodeMode.Full -> UserWordCode.full(pinyin)
            CodeMode.Nine -> UserWordCode.nineDigits(pinyin)
            is CodeMode.Double -> UserWordCode.double(pinyin, mode.scheme)
        }
        return code.ifEmpty { null }
    }

    /** 名称的拼音串，音节之间用空格分隔：汉字查读音表，ASCII 段原样保留，两样混排也认。 */
    private fun pinyinOf(title: String): String? {
        val builder = StringBuilder()
        var index = 0
        while (index < title.length) {
            // 空白与标点不进编码，名称里夹个逗号照样打得出
            if (!title[index].isLetterOrDigit()) {
                index++
                continue
            }
            val ascii = title[index].isAsciiAlnum()
            var end = index + 1
            while (end < title.length && title[end].isLetterOrDigit() && title[end].isAsciiAlnum() == ascii) {
                end++
            }
            val part = title.substring(index, end)
            val pinyin = if (ascii) part.lowercase() else PinyinLexicon.pinyin(part) ?: return null
            builder.append(' ').append(pinyin)
            index = end
        }
        return builder.toString().trim().ifEmpty { null }
    }

    private fun Char.isAsciiAlnum(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}
