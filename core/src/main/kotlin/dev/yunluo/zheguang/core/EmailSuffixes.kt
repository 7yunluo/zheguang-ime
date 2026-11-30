// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 光标前刚打出「@」或「@域名片段」时，给出常用邮箱后缀候选。
 *
 * 只认字符串，不依赖 Android 或会话状态。
 */
object EmailSuffixes {

    /** 最多往回看多少个字符。 */
    const val MAX_SCAN = 64

    val DEFAULT_SUFFIXES: List<String> = listOf(
        "qq.com",
        "163.com",
        "gmail.com",
        "outlook.com",
        "126.com",
        "icloud.com",
        "foxmail.com",
        "hotmail.com",
        "sina.com",
        "yeah.net",
        "139.com",
        "189.cn",
        "yahoo.com",
        "live.com",
        "proton.me",
    )

    data class Match(
        val prefix: String,
        val suffixes: List<String>,
    )

    data class Completion(
        val deleteBefore: Int,
        val insertText: String,
    )

    /**
     * 从光标前文本末尾匹配 `@` 与已输入的域名前缀；没匹配到或已经完整命中某个后缀时返回 null。
     */
    fun match(beforeCursor: String, candidates: List<String> = DEFAULT_SUFFIXES): Match? {
        if (beforeCursor.isEmpty() || candidates.isEmpty()) return null
        var at = beforeCursor.length
        while (at > 0 && isDomainChar(beforeCursor[at - 1])) {
            at--
        }
        if (at == 0 || beforeCursor[at - 1] != '@') return null
        if (at >= 2 && beforeCursor[at - 2] == '@') return null
        val prefix = beforeCursor.substring(at)
        val matched = if (prefix.isEmpty()) {
            candidates
        } else {
            candidates.filter {
                it.startsWith(prefix, ignoreCase = true) && !it.equals(prefix, ignoreCase = true)
            }
        }
        if (matched.isEmpty()) return null
        return Match(prefix = prefix, suffixes = matched)
    }

    /** 选中某条后缀后，按已输入前缀计算还需删掉多少前缀再补全。 */
    fun completion(prefix: String, suffix: String): Completion {
        if (prefix.isEmpty()) return Completion(deleteBefore = 0, insertText = suffix)
        if (suffix.startsWith(prefix)) {
            return Completion(deleteBefore = 0, insertText = suffix.substring(prefix.length))
        }
        return Completion(deleteBefore = prefix.length, insertText = suffix)
    }

    private fun isDomainChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '-'
}
