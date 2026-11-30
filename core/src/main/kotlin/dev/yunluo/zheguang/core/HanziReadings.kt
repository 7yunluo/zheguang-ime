// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.zip.GZIPInputStream

/**
 * 单字读音表：带声调的读音，给手写候选标读音、给注音键盘按声调挑候选用。
 *
 * 资源 `hanzi_readings.tsv.gz` 由 `dict/build_hanzi_readings.py` 从随包拼音词库与
 * pinyin-data 切出，每行 `字<TAB>读音1,读音2…`，读音带声调符号、按常用度从高到低排，
 * 多音字全列出来（注释里只取前几条）。
 */
object HanziReadings {

    private const val RESOURCE = "/hanzi_readings.tsv.gz"

    /** 读音之间的分隔符。 */
    private const val READING_SEPARATOR = ','

    /** 候选注释里最多列几个读音。 */
    private const val MAX_COMMENT_READINGS = 3

    private val table: Map<Char, String> by lazy { load() }

    /** 表读到了没有；读不到时注释留空。 */
    val available: Boolean get() = table.isNotEmpty()

    /** 启动预热：把整张表读进内存。 */
    fun warm() {
        table
    }

    /** 某个字的全部读音，按常用度从高到低；表里没有这个字时为空。 */
    fun readingsOf(char: Char): List<String> {
        val line = table[char] ?: return emptyList()
        return line.split(READING_SEPARATOR)
    }

    /**
     * 候选的读音注释：只给单字标，词语不标。
     *
     * 单字最多列 [MAX_COMMENT_READINGS] 个读音（多音字用逗号隔开），外面包半角括号，
     * 形如 `(nǐ)`、`(cháng,zhǎng)`；多字词与表里没有的字都返回空串。
     */
    fun commentOf(text: String): String {
        if (text.length != 1) return ""
        val readings = readingsOf(text[0]).take(MAX_COMMENT_READINGS)
        return if (readings.isEmpty()) "" else "(${readings.joinToString(",")})"
    }

    private fun load(): Map<Char, String> {
        val stream = HanziReadings::class.java.getResourceAsStream(RESOURCE) ?: return emptyMap()
        return runCatching {
            GZIPInputStream(stream).bufferedReader().useLines { lines ->
                val result = HashMap<Char, String>(8192)
                for (line in lines) {
                    val tab = line.indexOf('\t')
                    if (tab != 1) continue
                    result[line[0]] = line.substring(tab + 1)
                }
                result
            }
        }.getOrDefault(emptyMap())
    }
}
