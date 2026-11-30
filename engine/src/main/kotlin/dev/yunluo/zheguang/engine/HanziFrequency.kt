// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.util.zip.GZIPInputStream

/**
 * 单字频次表：给手写候选按常用度重排用。
 *
 * 资源 `hanzi_frequency.tsv.gz` 由 `dict/build_hanzi_frequency.py` 从随包拼音词库切出，
 * 每行 `字<TAB>权重`，一个字多个读音时取权重最大的那条。
 */
object HanziFrequency {

    private const val RESOURCE = "/hanzi_frequency.tsv.gz"

    /** 表里没有的字按这个权重算，等于只吃模型概率。 */
    const val DEFAULT_WEIGHT = 20f

    private val table: Map<Char, Float> by lazy { load() }

    /** 表读到了没有；读不到时重排退化成只按模型概率。 */
    val available: Boolean get() = table.isNotEmpty()

    /** 某个字的频次；表里没有给 [DEFAULT_WEIGHT]。 */
    fun weightOf(char: Char): Float = table[char] ?: DEFAULT_WEIGHT

    /** 启动预热：把整张表读进内存。 */
    fun warm() {
        table
    }

    private fun load(): Map<Char, Float> {
        val stream = HanziFrequency::class.java.getResourceAsStream(RESOURCE) ?: return emptyMap()
        return runCatching {
            GZIPInputStream(stream).bufferedReader().useLines { lines ->
                val result = HashMap<Char, Float>(8192)
                for (line in lines) {
                    val tab = line.indexOf('\t')
                    if (tab != 1) continue
                    val weight = line.substring(tab + 1).toFloatOrNull() ?: continue
                    result[line[0]] = weight
                }
                result
            }
        }.getOrDefault(emptyMap())
    }
}
