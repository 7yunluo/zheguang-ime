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
    private val charReadingWeights: Map<Char, Map<String, Int>> = emptyMap(),
    private val polyphoneTwoCharEndings: Set<String> = emptySet(),
) {
    fun weightOf(word: String): Long = weights.getOrNull(words.indexOf(word))?.toLong() ?: 0L

    /** 查询指定读音的词频权重：单字按 `(char, canonicalSyllable)` 返回精确读音权重，多字词回退 `weightOf`。 */
    fun weightOfReading(word: String, pinyin: String): Long {
        if (word.length != 1 || pinyin.isBlank()) return weightOf(word)
        val syllable = Syllables.canonicalFullPinyinSyllable(pinyin.trim().lowercase())
        if (syllable.isEmpty()) return weightOf(word)
        return charReadingWeights[word[0]]?.get(syllable)?.toLong() ?: 0L
    }

    /** 判断单字在指定读音下是否属于多音字次要读音（`readingWeight * 5 < maxWeight`）。 */
    fun isNonDominantReading(ch: Char, syllable: String): Boolean {
        val readings = charReadingWeights[ch] ?: return false
        if (readings.size < 2) return false
        val maxWeight = weightOf(ch.toString())
        if (maxWeight <= 0L) return false
        val canonical = Syllables.canonicalFullPinyinSyllable(syllable.trim().lowercase())
        if (canonical.isEmpty()) return false
        val readingWeight = readings[canonical]?.toLong() ?: 0L
        return readingWeight * 5L < maxWeight
    }

    /** 判断双字词在词典中是否存在且末字恰好读作 [lastSyllable]（区分「淹没@mo」与「还没@mei」）。 */
    fun hasWordEndingWithReading(word: String, lastSyllable: String): Boolean {
        if (word.length != 2 || lastSyllable.isBlank()) return false
        val canonical = Syllables.canonicalFullPinyinSyllable(lastSyllable.trim().lowercase())
        if (canonical.isEmpty()) return false
        val readings = charReadingWeights[word[1]]
        if (readings != null && readings.size > 1) {
            return "$word\t$canonical" in polyphoneTwoCharEndings
        }
        return word in words && hasReading(word[1], canonical)
    }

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
            val charReadingWeights = HashMap<Char, HashMap<String, Int>>(8192)
            val twoCharRaw = ArrayList<Pair<String, String>>(65536)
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
                    val perChar = charReadingWeights.getOrPut(word[0]) { HashMap(2) }
                    val prevWeight = perChar[syllable]
                    if (prevWeight == null || weight > prevWeight) {
                        perChar[syllable] = weight
                    }
                    if (charBest != null) {
                        val prev = charBest[word[0]]
                        if (prev == null || weight > prev.second) charBest[word[0]] = syllable to weight
                    }
                    continue
                }
                val parts = reading.split(' ').filter { it.isNotEmpty() }
                if (parts.size != word.length) continue
                val canonicalParts = parts.map { Syllables.canonicalFullPinyinSyllable(it) }
                if (word.length == 2) {
                    twoCharRaw.add(word to canonicalParts[1])
                }
                val key = canonicalParts.joinToString(" ")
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
            // 仅对末字为多音字的双字词保留「词\t末音节」精确集合，内存占用极小
            val polyphoneTwoCharEndings = HashSet<String>(4096)
            for ((word, lastSyllable) in twoCharRaw) {
                val readings = charReadingWeights[word[1]]
                if (readings != null && readings.size > 1) {
                    polyphoneTwoCharEndings.add("$word\t$lastSyllable")
                }
            }
            twoCharRaw.clear()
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
                charReadingWeights,
                polyphoneTwoCharEndings,
            )
        }
    }
}
