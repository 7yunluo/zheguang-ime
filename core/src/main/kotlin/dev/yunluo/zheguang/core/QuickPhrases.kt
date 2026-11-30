// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 一条快捷短语：名称做列表标签，内容是要上屏的文字。 */
data class QuickPhrase(val title: String, val text: String) {

    /** 列表与面板上显示的名称，没填名称时取内容的第一行。 */
    val label: String
        get() = title.ifBlank { text.lineSequence().firstOrNull()?.trim().orEmpty().take(LABEL_FALLBACK) }

    private companion object {

        /** 没填名称时最多借用内容开头几个字。 */
        const val LABEL_FALLBACK = 10
    }
}

/**
 * 快捷短语的存储编解码与增删改，纯函数。
 *
 * 存在 prefs 里是一个字符串：一行一条，名称与内容用制表符隔开，内容里的换行与反斜杠转义成
 * `\n` 与 `\\`，这样整串都落在 XML 允许的字符范围内。
 */
object QuickPhrases {

    /** 名称与内容之间的分隔符。 */
    private const val FIELD = '\t'

    /** 两条短语之间的分隔符。 */
    private const val ITEM = '\n'

    /** 名称规整成单行，去掉首尾空白。 */
    fun cleanTitle(value: String): String =
        value.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').replace(FIELD, ' ').trim()

    /** 内容保留换行，去掉首尾空白。 */
    fun cleanText(value: String): String =
        value.replace("\r\n", "\n").replace('\r', '\n').trim()

    /** 读回短语列表，空条目与坏行跳过。 */
    fun decode(raw: String): List<QuickPhrase> {
        if (raw.isEmpty()) return emptyList()
        return raw.split(ITEM)
            .mapNotNull { line ->
                val parts = line.split(FIELD, limit = 2)
                val title = unescape(parts.first())
                val text = unescape(parts.getOrElse(1) { "" })
                // 老格式只有一列时整条都算内容
                when {
                    parts.size == 1 && title.isEmpty() -> null
                    parts.size == 1 -> QuickPhrase("", title)
                    text.isEmpty() -> null
                    else -> QuickPhrase(title, text)
                }
            }
    }

    /** 写回一串短语。 */
    fun encode(items: List<QuickPhrase>): String =
        items.map { phrase ->
            escape(cleanTitle(phrase.title)) + FIELD + escape(cleanText(phrase.text))
        }
            .filter { it.substringAfter(FIELD).isNotEmpty() }
            .joinToString(ITEM.toString())

    /** 末尾加一条，内容为空返回 null。 */
    fun add(items: List<QuickPhrase>, title: String, text: String): List<QuickPhrase>? {
        val phrase = QuickPhrase(cleanTitle(title), cleanText(text))
        if (phrase.text.isEmpty()) return null
        return items + phrase
    }

    /** 改第 [index] 条，下标越界或内容为空返回 null。 */
    fun update(items: List<QuickPhrase>, index: Int, title: String, text: String): List<QuickPhrase>? {
        if (index !in items.indices) return null
        val phrase = QuickPhrase(cleanTitle(title), cleanText(text))
        if (phrase.text.isEmpty()) return null
        return items.toMutableList().also { it[index] = phrase }
    }

    /** 删掉第 [index] 条，下标越界返回 null。 */
    fun remove(items: List<QuickPhrase>, index: Int): List<QuickPhrase>? {
        if (index !in items.indices) return null
        return items.filterIndexed { position, _ -> position != index }
    }

    /** 把第 [from] 条挪到第 [to] 条，下标越界或没动返回 null。 */
    fun move(items: List<QuickPhrase>, from: Int, to: Int): List<QuickPhrase>? {
        if (from !in items.indices || to !in items.indices || from == to) return null
        return items.toMutableList().also { it.add(to, it.removeAt(from)) }
    }

    /** 换行、制表符与反斜杠转义成可放进一行的写法。 */
    private fun escape(value: String): String = buildString(value.length) {
        value.forEach { char ->
            when (char) {
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                FIELD -> append("\\t")
                else -> append(char)
            }
        }
    }

    /** 还原 [escape] 写下的转义。 */
    private fun unescape(value: String): String = buildString(value.length) {
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char == '\\' && index + 1 < value.length) {
                when (val next = value[index + 1]) {
                    'n' -> append('\n')
                    't' -> append(FIELD)
                    '\\' -> append('\\')
                    else -> append(next)
                }
                index += 2
            } else {
                append(char)
                index++
            }
        }
    }
}
