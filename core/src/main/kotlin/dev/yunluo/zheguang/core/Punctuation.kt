// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 按输入语言转换标点。 */
object Punctuation {

    private val toChinese = mapOf(
        ',' to '，',
        '.' to '。',
        '?' to '？',
        '!' to '！',
        ':' to '：',
        ';' to '；',
        '\'' to '’',
        '"' to '”',
        '(' to '（',
        ')' to '）',
        '[' to '【',
        ']' to '】',
        '<' to '《',
        '>' to '》',
        '~' to '～',
    )

    private val toEnglish = mapOf(
        '，' to ',',
        '。' to '.',
        '？' to '?',
        '！' to '!',
        '：' to ':',
        '；' to ';',
        '、' to ',',
        '…' to '-',
        '—' to '-',
        '‘' to '\'',
        '’' to '\'',
        '“' to '"',
        '”' to '"',
        '（' to '(',
        '）' to ')',
        '【' to '[',
        '】' to ']',
        '《' to '<',
        '》' to '>',
        '〈' to '<',
        '〉' to '>',
        '「' to '"',
        '」' to '"',
        '『' to '\'',
        '』' to '\'',
        '〔' to '[',
        '〕' to ']',
        '～' to '~',
        '￥' to '$',
        '·' to '.',
        '＄' to '$',
        '％' to '%',
        '＃' to '#',
        '＆' to '&',
        '＊' to '*',
        '＋' to '+',
        '－' to '-',
        '＝' to '=',
        '／' to '/',
        '＼' to '\\',
        '｜' to '|',
        '＿' to '_',
        '＠' to '@',
        '＾' to '^',
        '〜' to '~',
        '．' to '.',
    )

    private val toJapanese = toChinese + mapOf(
        ',' to '、',
        '，' to '、',
    )

    /** 中文输入转中文标点，英文输入转英文标点。 */
    fun convert(text: String, chinese: Boolean): String = convert(text, chinese, japanese = false)

    /** 日语输入转日文标点。 */
    fun convert(text: String, chinese: Boolean, japanese: Boolean): String {
        if (text.isEmpty()) return text
        val chineseLike = chinese || japanese
        if (chineseLike && text == "...") return "…"
        if (!chineseLike && text == "…") return "..."
        val value = if (!chineseLike) {
            text.replace("……", "......").replace("…", "...")
        } else {
            text
        }
        val map = when {
            japanese -> toJapanese
            chinese -> toChinese
            else -> toEnglish
        }
        return buildString(value.length) {
            for (char in value) append(map[char] ?: char)
        }
    }

    /**
     * 上下文感知标点转换的便捷入口：保留数字/URL/版本号/代码记号后的半角标点，
     * 并按光标前文本平衡中英文引号，详见 [SmartPunctuation.resolve]。
     */
    fun convertSmart(
        text: String,
        language: PunctLanguage,
        beforeCursor: String = "",
        afterCursor: String = "",
        quoteState: HardwareKeys.QuoteState = HardwareKeys.QuoteState(),
        autoPair: Boolean = false,
        englishAutoPair: Boolean = false,
        hasAutoTrailingSpace: Boolean = false,
    ): SmartPunctResult = SmartPunctuation.resolve(
        raw = text,
        language = language,
        beforeCursor = beforeCursor,
        afterCursor = afterCursor,
        quoteState = quoteState,
        autoPair = autoPair,
        englishAutoPair = englishAutoPair,
        hasAutoTrailingSpace = hasAutoTrailingSpace,
    )
}
