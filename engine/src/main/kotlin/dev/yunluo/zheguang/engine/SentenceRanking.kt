// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.CorrectionStrength
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.SentenceGuessModels

/** 候选栏与面板共用的同步整句调整。保留真实读音供部分选字、退格与学习。 */
object SentenceRanking {
    /** 只提取当前候选中已获准组句的个人词，优先匹配长词，避免传输整份词库。 */
    fun protectedWords(text: String, trusted: Set<String>, dictionary: SentenceLexicon?): Set<String> {
        if (trusted.isEmpty() || text.length < 2) return emptySet()
        if (text in trusted) return setOf(text)
        return buildSet {
            for (length in minOf(8, text.length) downTo 2) {
                for (start in 0..(text.length - length)) {
                    val word = text.substring(start, start + length)
                    if (word in trusted && dictionary?.words?.contains(word) != true) add(word)
                    if (size == 64) return@buildSet
                }
            }
        }
    }

    data class Result(
        val candidates: List<String>,
        val word: String,
        val reading: String,
        val correctedCode: String? = null,
    )

    fun refine(
        candidates: List<String>,
        input: String,
        reading: String,
        dictionary: SentenceLexicon,
        kind: GuessInputKind,
        scheme: DoublePinyinScheme,
        strength: CorrectionStrength,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
        userWords: Set<String> = emptySet(),
        protectedWords: Set<String> = emptySet(),
        repeated: (String, String) -> Boolean = { _, _ -> false },
        traditional: Boolean = false,
        blocked: Set<String> = emptySet(),
    ): Result? {
        val first = candidates.firstOrNull() ?: return null
        if (first.length !in 4..SentenceGuessModels.MAX_CANDIDATE_CHARS ||
            reading.isEmpty() || !first.all(BertVocab::isCommonHan)
        ) return null
        val original = HanVariant.toSimplified(first)
        if (original in dictionary.words || original in userWords || original.length != first.length) return null
        val syllables = reading.split(' ', PreeditText.SEPARATOR[0]).filter(String::isNotEmpty).toMutableList()
        if (syllables.size != first.length) return null
        val encoded = when (kind) {
            GuessInputKind.FULL_PINYIN -> UserWordCode.full(syllables)
            GuessInputKind.DOUBLE_PINYIN -> DoublePinyin.encode(syllables, scheme)
            GuessInputKind.NINE_KEY -> UserWordCode.nineDigits(syllables)
            GuessInputKind.OTHER -> return null
        }
        if (encoded != input || (kind == GuessInputKind.DOUBLE_PINYIN && encoded.length != first.length * 2)) return null
        val locked = SentenceGuessScorer.computeProtectedMask(
            original, protectedWords, dictionary.words::contains, dictionary::weightOf,
        )
        val chars = original.toCharArray()
        val ending = preferredEnding(original, syllables.last(), dictionary)
        if (ending != null && protectedWords.none { original.endsWith(it) }) chars[chars.lastIndex] = ending
        val ratio = when (strength) {
            CorrectionStrength.NEVER -> 0
            CorrectionStrength.CAREFUL -> 200
            CorrectionStrength.STANDARD -> 100
            CorrectionStrength.EAGER -> 20
        }
        val corrected = kind == GuessInputKind.DOUBLE_PINYIN && ratio > 0 &&
            correctRarePair(chars, syllables, input, scheme, ratio, dictionary, locked, userWords, neighbors)
        val refined = String(chars)
        val promote = refined != original
        val candidate = if (promote) refined else {
            learnedAlternative(original, syllables, dictionary, locked, repeated) ?: return null
        }
        val display = if (traditional) HanVariant.toTraditional(candidate) else candidate
        if (display == first || display in blocked || candidate in blocked) return null
        if (!promote && display in candidates) return null
        val ordered = candidates.filterNotTo(ArrayList(candidates.size + 1)) { it == display }
        ordered.add(if (promote) 0 else 1, display)
        return Result(
            ordered, display, syllables.joinToString(PreeditText.SEPARATOR),
            if (corrected) DoublePinyin.encode(syllables, scheme) else null,
        )
    }

    private fun preferredEnding(text: String, syllable: String, dict: SentenceLexicon): Char? {
        val common = dict.topChars(syllable).firstOrNull() ?: return null
        val last = text.last()
        if (common == last || dict.weightOf(common.toString()) <= dict.weightOf(last.toString())) return null
        val ending = text.takeLast(3)
        val weight = dict.weightOf(ending.dropLast(1) + common)
        if (weight == 0L || text.takeLast(2) in dict.words) return null
        val knownEnding = weight >= 300 && ending !in dict.words
        val evidence = AssociationTable.candidatesCascading(text.takeLast(4).dropLast(1))
        if (evidence.any { it.first == last.toString() }) return null
        return common.takeIf { knownEnding || evidence.any { it.first == common.toString() } }
    }

    private fun correctRarePair(
        chars: CharArray,
        syllables: MutableList<String>,
        input: String,
        scheme: DoublePinyinScheme,
        ratio: Int,
        dict: SentenceLexicon,
        locked: BooleanArray,
        userWords: Set<String>,
        neighbors: Map<Char, List<Char>>,
    ): Boolean {
        for (i in 1 until chars.lastIndex) {
            if (locked[i - 1] || locked[i]) continue
            val pair = String(chars, i - 1, 2)
            val weight = dict.weightOf(pair)
            if (weight !in 1L..299L || pair in userWords || String(chars, i, 2) in dict.words) continue
            val rightWord = i + 2 < chars.size && dict.weightOf(String(chars, i + 1, 2)) >= 1000
            var bestWeight = maxOf(10_000L, weight * ratio) - 1
            var best: GuessSyllableWord? = null
            var reading = ""
            for (key in neighbors[input[i * 2 + 1]].orEmpty()) {
                val code = input[i * 2].toString() + key
                for (alt in DoublePinyin.syllablesOf(code, scheme)) {
                    val choice = dict.homophones(syllables[i - 1] + " " + alt).firstOrNull() ?: continue
                    if (choice.weight <= bestWeight || choice.word[0] != chars[i - 1] || choice.word == pair) continue
                    if (!rightWord && choice.word + chars[i + 1] !in dict.words) continue
                    best = choice
                    bestWeight = choice.weight
                    reading = alt
                }
            }
            if (best != null) {
                chars[i] = best.word[1]
                syllables[i] = reading
                return true
            }
        }
        return false
    }

    private fun learnedAlternative(
        text: String,
        syllables: List<String>,
        dict: SentenceLexicon,
        locked: BooleanArray,
        repeated: (String, String) -> Boolean,
    ): String? {
        for (i in 1 until text.length) {
            if (locked[i - 1] && locked[i]) continue
            val pair = text.substring(i - 1, i + 1)
            val weight = dict.weightOf(pair)
            if (weight < 300) continue
            val key = syllables[i - 1] + " " + syllables[i]
            for (alt in dict.homophones(key)) {
                if (alt.word == pair || alt.weight * 4 < weight || !repeated(alt.word, key)) continue
                val first = alt.word[0] != pair[0]
                val last = alt.word[1] != pair[1]
                if (first == last || locked[if (first) i - 1 else i]) continue
                return text.replaceRange(i - 1, i + 1, alt.word)
            }
        }
        return null
    }

    /** 只对历史单次误选让位，保留原候选供主动重选。 */
    fun preferCompleteEnding(
        candidates: List<String>,
        dictionary: SentenceLexicon,
        reading: String,
        spellingOf: (String) -> String,
    ): List<String> {
        val first = candidates.firstOrNull() ?: return candidates
        if (first.length < 4 || first in dictionary.words || first.takeLast(2) in dictionary.words) return candidates
        val prefix = first.dropLast(1)
        val better = candidates.firstOrNull {
            it != first && it.length == first.length && it.startsWith(prefix) &&
                spellingOf(it) == reading && dictionary.weightOf(it.takeLast(2)) >= 300 &&
                dictionary.weightOf(it.takeLast(3)) >= 300
        } ?: return candidates
        return CandidateOrder.promote(candidates, listOf(better))
    }
}
