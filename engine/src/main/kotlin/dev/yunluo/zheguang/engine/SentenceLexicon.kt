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
    private val charPinyin: Map<Char, String> = emptyMap(),
    private val wordPinyin: Map<String, String> = emptyMap(),
    private val prefix2ToSuffix2: Map<String, List<String>> = emptyMap(),
) {
    fun weightOf(word: String): Long = weights.getOrNull(words.indexOf(word))?.toLong() ?: 0L
    fun topChars(syllable: String): List<Char> = characters[syllable].orEmpty()
    fun hasReading(ch: Char, syllable: String): Boolean =
        ch in topChars(Syllables.canonicalFullPinyinSyllable(syllable))
    fun homophones(key: String): List<GuessSyllableWord> = phrases[key].orEmpty()
    fun charPinyinOf(ch: Char): String? = charPinyin[ch]
    fun wordPinyinOf(word: String): String? = wordPinyin[word]
    fun fourCharSuffixes(prefix2: String): List<String> = prefix2ToSuffix2[prefix2].orEmpty()
    fun allSyllables(): Set<String> = characters.keys

    companion object {
        fun read(lines: Sequence<String>, prediction: Boolean = false): SentenceLexicon {
            val weights = HashMap<String, Int>(262144)
            val codes = HashMap<String, Int>()
            val chars = HashMap<String, MutableList<Pair<Char, Int>>>()
            val phrases = HashMap<String, MutableList<GuessSyllableWord>>()
            val charBest = if (prediction) HashMap<Char, Pair<String, Int>>(8192) else null
            val wordBest = if (prediction) HashMap<String, Pair<String, Int>>(65536) else null
            val prefix2Raw = if (prediction) HashMap<String, MutableList<Pair<String, Int>>>(8192) else null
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
                    if (charBest != null) {
                        val prev = charBest[word[0]]
                        if (prev == null || weight > prev.second) charBest[word[0]] = syllable to weight
                    }
                    continue
                }
                val parts = reading.split(' ').filter { it.isNotEmpty() }
                if (parts.size != word.length) continue
                val key = parts.joinToString(" ") { Syllables.canonicalFullPinyinSyllable(it) }
                if (prediction) {
                    if (wordBest != null) {
                        val prev = wordBest[word]
                        if (prev == null || weight > prev.second) wordBest[word] = key to weight
                    }
                    if (word.length == 4 && weight >= 200 && prefix2Raw != null) {
                        prefix2Raw.getOrPut(word.substring(0, 2)) { ArrayList(2) }
                            .add(word.substring(2, 4) to weight)
                    }
                    if (word.length > 2 && weight < 300) continue
                } else if (!((word.length == 2 && weight >= 100) || (word.length == 3 && weight >= 200))) continue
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
                val cap = if (key.indexOf(' ') == key.lastIndexOf(' ')) 10 else 4
                val seen = HashSet<String>()
                values.removeAll { !seen.add(it.word) || seen.size > cap }
            }
            val charPyMap = charBest?.mapValues { it.value.first } ?: emptyMap()
            val wordPyMap = wordBest?.mapValues { it.value.first } ?: emptyMap()
            val p2Map = prefix2Raw?.mapValues { (_, vals) ->
                vals.sortedByDescending { it.second }.map { it.first }.distinct().take(8)
            } ?: emptyMap()
            return SentenceLexicon(
                vocabulary,
                CodeWeights.fromBest(codes),
                byIndex,
                topChars,
                phrases,
                charPyMap,
                wordPyMap,
                p2Map,
            )
        }
    }
}
