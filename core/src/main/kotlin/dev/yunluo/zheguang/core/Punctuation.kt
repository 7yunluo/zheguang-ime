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
}
