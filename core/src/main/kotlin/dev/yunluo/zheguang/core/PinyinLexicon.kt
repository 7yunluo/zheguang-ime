// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * 词库导入用的拼音表。
 *
 * 数据由 `dict/build_pinyin_lexicon.py` 从随包拼音词库生成：常用字的默认读音，
 * 以及与默认读音不同的词级读音（多音字）。
 */
object PinyinLexicon {

    private const val RESOURCE = "/pinyin_lexicon.tsv.gz"

    private class Table(
        val chars: Map<Char, String>,
        val words: Map<String, List<String>>,
        val maxWordLength: Int,
    )

    private val table: Table by lazy {
        val stream = PinyinLexicon::class.java.getResourceAsStream(RESOURCE)
            ?: error("缺少拼音表资源 $RESOURCE")
        stream.use { load(it) }
    }

    /** 多字词 [word] 是否收录在随包拼音词表里。 */
    fun hasWord(word: String): Boolean = word.length >= 2 && table.words.containsKey(word)

    /** 一个词的拼音，音节之间用空格分隔；有字查不到读音时返回 null。 */
    fun pinyin(word: String): String? {
        if (word.isEmpty()) return null
        table.words[word]?.let { return it.joinToString(" ") }
        val result = ArrayList<String>(word.length)
        var index = 0
        while (index < word.length) {
            val maxLength = minOf(table.maxWordLength, word.length - index)
            var matched = 0
            for (length in maxLength downTo 2) {
                val part = word.substring(index, index + length)
                val syllables = table.words[part] ?: continue
                result.addAll(syllables)
                matched = length
                break
            }
            if (matched > 0) {
                index += matched
                continue
            }
            val syllable = table.chars[word[index]] ?: return null
            result.add(syllable)
            index++
        }
        return result.joinToString(" ")
    }

    /** 读取 `字/词<TAB>音节 音节`；单字段行是字，多字段行是词。 */
    private fun load(input: InputStream): Table {
        val chars = HashMap<Char, String>()
        val words = HashMap<String, List<String>>()
        var maxWordLength = 2
        BufferedReader(InputStreamReader(GZIPInputStream(input), Charsets.UTF_8)).useLines { lines ->
            lines.forEach { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val fields = line.split('\t')
                if (fields.size < 2) return@forEach
                val text = fields[0]
                val syllables = fields[1].split(' ').filter { it.isNotEmpty() }
                if (text.isEmpty() || syllables.isEmpty()) return@forEach
                if (text.length == 1) {
                    chars[text[0]] = syllables.first()
                } else {
                    words[text] = syllables
                    maxWordLength = maxOf(maxWordLength, text.length)
                }
            }
        }
        return Table(chars, words, maxWordLength)
    }
}
