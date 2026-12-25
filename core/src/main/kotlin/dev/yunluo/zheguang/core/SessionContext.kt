// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 输入框里光标前后文本的轻量上/下文取法：
 * - [tailOf] 保留末尾连续汉字（用于连续表查表键，遇任何标点/空格/字母数字断开）；
 * - [clauseTailOf] 跨从句内逗号/顿号保留多从句上下文（遇句末标点截断）；
 * - [rightTailOf] 提取光标右侧紧邻的连续汉字，供句中插入/双向重排使用。
 */
object SessionContext {

    /** 最多留几个汉字。 */
    const val MAX_CHARS = 16

    /** 右侧上下文默认截取字数。 */
    const val MAX_RIGHT_CHARS = 8

    /** [before] 里可以直接当联想起点的汉字尾串，没有汉字时返回空串。 */
    fun tailOf(before: CharSequence?, maxChars: Int = MAX_CHARS): String {
        if (before.isNullOrEmpty() || maxChars <= 0) return ""
        var start = before.length
        while (start > 0 && isHan(before[start - 1])) start--
        val tail = before.subSequence(start, before.length).toString()
        return if (tail.length > maxChars) tail.takeLast(maxChars) else tail
    }

    /**
     * 跨句内逗号/顿号（`，`、`、`）保留多从句上下文，遇句末标点（`。！？；\n.!?;`）截断。
     *
     * [preservePunct] 为真时保留句内 `，`/`、` 以维持语意边界（如「明天不，去北京」不会误拼为「明天不去北京」）。
     */
    fun clauseTailOf(
        before: CharSequence?,
        maxChars: Int = MAX_CHARS,
        preservePunct: Boolean = true,
    ): String {
        if (before.isNullOrEmpty() || maxChars <= 0) return ""
        val sb = StringBuilder(minOf(before.length, maxChars))
        var i = before.length - 1
        var prevWasPunct = false
        while (i >= 0 && sb.length < maxChars) {
            val ch = before[i]
            if (isSentenceStop(ch)) break
            when {
                isHan(ch) -> {
                    sb.append(ch)
                    prevWasPunct = false
                }
                isIntraClausePunct(ch) -> {
                    if (preservePunct && !prevWasPunct) {
                        sb.append(ch)
                        prevWasPunct = true
                    }
                }
                ch.isWhitespace() -> Unit
                else -> break
            }
            i--
        }
        val out = sb.reverse().toString()
        return out.trimStart { isIntraClausePunct(it) }
    }

    /** 光标右侧紧邻的连续汉字片段（用于双向句中插字重排），遇标点或非汉字立即截断。 */
    fun rightTailOf(after: CharSequence?, maxChars: Int = MAX_RIGHT_CHARS): String {
        if (after.isNullOrEmpty() || maxChars <= 0) return ""
        var end = 0
        val limit = minOf(after.length, maxChars)
        while (end < limit && isHan(after[end])) end++
        return if (end == 0) "" else after.subSequence(0, end).toString()
    }

    /** 汉字区间，与词库口径一致。 */
    private fun isHan(char: Char): Boolean = char in '\u4E00'..'\u9FFF'

    private fun isIntraClausePunct(ch: Char): Boolean = ch == '，' || ch == '、' || ch == ','

    private fun isSentenceStop(ch: Char): Boolean =
        ch == '。' || ch == '！' || ch == '？' || ch == '；' ||
            ch == '\n' || ch == '\r' || ch == '.' || ch == '!' || ch == '?' || ch == ';'
}
