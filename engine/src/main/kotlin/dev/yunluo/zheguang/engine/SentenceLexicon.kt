// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.Syllables

/** 在读入 Rime 词表时构建。主进程只保留组句所需的常用同音词，预测进程还需低频词和长词。 */
class SentenceLexicon private constructor(
    val words: WordList,
    val codeWeights: CodeWeights,
    private val weights: IntArray,
    private val characters: Map<String, List<Char>>,
    private val phrases: Map<String, List<GuessSyllableWord>>,
) {
    fun weightOf(word: String): Long = weights.getOrNull(words.indexOf(word))?.toLong() ?: 0L
    fun topChars(syllable: String): List<Char> = characters[syllable].orEmpty()
    fun hasReading(ch: Char, syllable: String): Boolean =
        ch in topChars(Syllables.canonicalFullPinyinSyllable(syllable))
    fun homophones(key: String): List<GuessSyllableWord> = phrases[key].orEmpty()

    companion object {
        fun read(lines: Sequence<String>, prediction: Boolean = false): SentenceLexicon {
            val weights = HashMap<String, Int>(262144)
            val codes = HashMap<String, Int>()
            val chars = HashMap<String, MutableList<Pair<Char, Int>>>()
            val phrases = HashMap<String, MutableList<GuessSyllableWord>>()
            var body = false
            for (line in lines) {
                if (!body) {
                    if (line.trim() == "...") body = true
                    continue
                }
                if (line.isEmpty() || line[0] == '#') continue
                val tab = line.indexOf('\t')
                if (tab < 1) continue
                val word = line.substring(0, tab)
                val end = line.indexOf('\t', tab + 1)
                val weight = if (end < 0) 0 else line.substring(end + 1).substringBefore('\t').trim().toIntOrNull() ?: 0
                weights[word] = maxOf(weights[word] ?: 1, weight)
                val reading = line.substring(tab + 1, if (end < 0) line.length else end)
                if (!prediction && weight >= CodeWeights.MIN_WEIGHT) {
                    val code = reading.replace(" ", "")
                    if (code.isNotEmpty() && weight > (codes[code] ?: 0)) codes[code] = weight
                }
                if (word.length > 4 || !word.all(BertVocab::isCommonHan)) continue
                if (word.length == 1) {
                    if (reading.isEmpty() || ' ' in reading) continue
                    val syllable = Syllables.canonicalFullPinyinSyllable(reading)
                    chars.getOrPut(syllable) { ArrayList() }.add(word[0] to weight)
                    continue
                }
                if (prediction) {
                    if (word.length > 2 && weight < 300) continue
                } else if (word.length != 2 || weight < 100) continue
                val parts = reading.split(' ').filter { it.isNotEmpty() }
                if (parts.size != word.length) continue
                val key = parts.joinToString(" ") { Syllables.canonicalFullPinyinSyllable(it) }
                val bucket = phrases.getOrPut(key) { ArrayList(2) }
                bucket.add(GuessSyllableWord(word, weight.toLong()))
            }
            // WordList 原地排好序，复用已有字符串查权重，避免逐词从字符池重新构造。
            val sortedWords = weights.keys.toMutableList()
            val vocabulary = WordList.fromMutableList(sortedWords)
            val byIndex = IntArray(vocabulary.size) { weights.getValue(sortedWords[it]) }
            weights.clear()
            sortedWords.clear()
            val topChars = chars.mapValues { (_, values) ->
                val ordered = values.sortedByDescending { it.second }.map { it.first }.distinct()
                if (prediction) ordered.take(24) else ordered
            }
            for ((key, values) in phrases) {
                values.sortByDescending { it.weight }
                val cap = if (key.indexOf(' ') == key.lastIndexOf(' ')) 6 else 3
                val seen = HashSet<String>()
                values.removeAll { !seen.add(it.word) || seen.size > cap }
            }
            return SentenceLexicon(vocabulary, CodeWeights.fromBest(codes), byIndex, topChars, phrases)
        }
    }
}
