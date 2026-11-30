// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * 汉字繁简互转：词库统一存简体，繁体模式下显示候选时再转回繁体。
 *
 * 资源 `han_t2s.tsv.gz` / `han_s2t.tsv.gz` 由 `dict/build_han_variants.py` 从 OpenCC 1.1.9 生成，
 * 每行 `源<TAB>目标`。转换时最长的词条优先，查不到的字与符号原样留下。
 */
object HanVariant {

    private const val T2S_RESOURCE = "/han_t2s.tsv.gz"

    private const val S2T_RESOURCE = "/han_s2t.tsv.gz"

    /** 一张转换表：单字映射加按长度分组的词条映射。 */
    private class Table(
        val chars: Map<Char, String>,
        val phrases: Map<Int, Map<String, String>>,
    ) {
        /** 词条里最长的字数。 */
        val maxPhraseLength: Int = phrases.keys.maxOrNull() ?: 1

        /** 可能是转换开头的字（按 UTF-16 码元索引，免装箱查询）；整串都不含这些字就不用往下查。 */
        val starts: BooleanArray = BooleanArray(65536).apply {
            for (key in chars.keys) this[key.code] = true
            for (bucket in phrases.values) {
                for (key in bucket.keys) if (key.isNotEmpty()) this[key[0].code] = true
            }
        }
    }

    private val t2s: Table by lazy { load(T2S_RESOURCE) }

    /** 简转繁那份四万多条，开了繁体模式才读，平时不占内存。 */
    private val s2t: Table by lazy { load(S2T_RESOURCE) }

    /** 简→繁表读到了没有；读不到时繁体模式下的用户词只能显示简体。 */
    val traditionalAvailable: Boolean get() = s2t.chars.isNotEmpty()

    /** 预热繁→简表：词库读写都要用。 */
    fun warm() {
        t2s
    }

    /** 预热简→繁表：繁体模式下给候选换字形用。 */
    fun warmTraditional() {
        s2t
    }

    /** 繁体写法转成简体；本来就是简体时原样返回。 */
    fun toSimplified(text: String): String = convert(text, t2s)

    /** 简体写法转成繁体；本来就是繁体时原样返回。 */
    fun toTraditional(text: String): String = convert(text, s2t)

    private fun convert(text: String, table: Table): String {
        if (text.isEmpty()) return text
        val starts = table.starts
        var firstHit = -1
        for (i in 0 until text.length) {
            if (starts[text[i].code]) {
                firstHit = i
                break
            }
        }
        if (firstHit < 0) return text
        val builder = StringBuilder(text.length)
        if (firstHit > 0) builder.append(text, 0, firstHit)
        var index = firstHit
        while (index < text.length) {
            val char = text[index]
            if (!starts[char.code]) {
                builder.append(char)
                index++
                continue
            }
            // 先试最长的词条，对上了整段换掉，对不上再按单字换
            val longest = minOf(table.maxPhraseLength, text.length - index)
            var matched: String? = null
            for (length in longest downTo 2) {
                val hit = table.phrases[length]?.get(text.substring(index, index + length))
                if (hit != null) {
                    matched = hit
                    index += length
                    builder.append(hit)
                    break
                }
            }
            if (matched == null) {
                builder.append(table.chars[char] ?: char)
                index++
            }
        }
        return builder.toString()
    }

    private fun load(resource: String): Table {
        val stream: InputStream = HanVariant::class.java.getResourceAsStream(resource)
            ?: return Table(emptyMap(), emptyMap())
        val chars = HashMap<Char, String>()
        val phrases = HashMap<Int, HashMap<String, String>>()
        stream.use { raw ->
            GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { line ->
                val fields = line.split('\t')
                if (fields.size < 2) return@forEachLine
                val key = fields[0]
                val value = fields[1]
                if (key.isEmpty() || value.isEmpty()) return@forEachLine
                if (key.length == 1) {
                    chars[key[0]] = value
                } else if (key.length > 1) {
                    phrases.getOrPut(key.length) { HashMap() }[key] = value
                }
            }
        }
        return Table(chars, phrases)
    }
}
