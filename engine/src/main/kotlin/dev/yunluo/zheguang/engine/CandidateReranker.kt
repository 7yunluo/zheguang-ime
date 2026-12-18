// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.SentenceGuessModels
import dev.yunluo.zheguang.core.Syllables

/** 比较覆盖完整编码的同音候选，补词和原候选共用一次打分。 */
object CandidateReranker {
    private fun appendCompletions(
        texts: MutableList<String>,
        limit: Int,
        context: String,
        syllables: List<String>,
        dictionary: SentenceLexicon,
        allowed: (String) -> Boolean,
    ) {
        val original = texts.first()
        fun add(word: String) {
            if (texts.size < limit && word !in texts && allowed(word)) texts.add(word)
        }
        for ((word, _) in AssociationTable.candidatesCascading(HanVariant.toSimplified(context))) {
            if (word.length == original.length && word.indices.all { dictionary.hasReading(word[it], syllables[it]) }) {
                add(word)
            }
        }
        if (texts.size >= limit || original in dictionary.words) return
        val locked = SentenceGuessScorer.computeProtectedMask(original, wordWeight = dictionary::weightOf)
        val alternatives = syllables.map { dictionary.topChars(Syllables.canonicalFullPinyinSyllable(it)) }
        // 按词频逐轮取字。三字以上要求完整组合能在词库中查到。
        for (rank in 0 until 6) {
            for (i in original.indices) {
                if (texts.size >= limit) return
                val ch = alternatives[i].getOrNull(rank) ?: continue
                if (locked[i] || ch == original[i]) continue
                val text = original.replaceRange(i, i + 1, ch.toString())
                if (original.length == 2 || text in dictionary.words) add(text)
            }
        }
    }

    fun rank(
        words: List<String>,
        context: String,
        pinned: Set<String>,
        reading: String,
        spellingOf: (String) -> String,
        dictionary: SentenceLexicon? = null,
        allowed: (String) -> Boolean = { true },
        display: (String) -> String = { it },
        score: (String, List<String>) -> FloatArray?,
    ): List<String> {
        if (words.isEmpty() || reading.isEmpty()) return words
        val length = words.first().length
        if (length !in 1..SentenceGuessModels.MAX_CANDIDATE_CHARS ||
            (length < 3 && context.isEmpty()) || words.first() in pinned
        ) return words

        val limit = (64 / length).coerceIn(2, 8)
        val slots = ArrayList<Int>(limit)
        val texts = ArrayList<String>(limit)
        for (i in 0 until minOf(24, words.size)) {
            val word = words[i]
            if (word in pinned) break
            if (word.length != length || !word.all(BertVocab::isCommonHan) || spellingOf(word) != reading) {
                if (i == 0) return words
                continue
            }
            slots.add(i)
            texts.add(HanVariant.toSimplified(word))
            if (slots.size == limit) break
        }
        if (dictionary != null && context.isNotEmpty() && pinned.isEmpty() && length in 2..6 && slots.size < limit) {
            val syllables = reading.split(PreeditText.SEPARATOR)
            if (syllables.size == length && syllables.none { it.isEmpty() }) {
                appendCompletions(texts, limit, context, syllables, dictionary) {
                    allowed(it) && display(it) !in words
                }
            }
        }
        if (texts.size < 2) return words
        val scores = score(context, texts) ?: return words
        if (scores.size != texts.size || scores.any { !it.isFinite() }) return words
        if (texts.size > slots.size) {
            val best = (slots.size until texts.size).maxBy { scores[it] }
            val original = slots.indices.maxOf { scores[it] }
            if (scores[best] >= -6.5f && (scores[best] - original) * length > 2f) {
                return listOf(display(texts[best])) + words
            }
        }
        // 分数始终按原候选下标读取，只移动同音项。换首选后保留原首选作备选。
        val order = IntArray(slots.size) { it }
        val positions = if (context.isEmpty()) 1 else minOf(3, slots.size - 1)
        var changed = false
        for (pos in 0 until positions) {
            var best = pos
            var lead = if (context.isEmpty()) 1.6f else 0.65f
            val penalty = if (pos == 0 && context.isNotEmpty()) 0.25f else 0.35f
            for (i in pos + 1 until slots.size) {
                val distance = if (pos == 0 && length == 1) minOf(i, 4) else i - pos
                val gain = (scores[order[i]] - scores[order[pos]]) * length - penalty * distance
                if (gain > lead) {
                    lead = gain
                    best = i
                }
            }
            if (best == pos) continue
            val winner = order[best]
            for (i in best downTo pos + 1) order[i] = order[i - 1]
            order[pos] = winner
            changed = true
            if (pos == 0) break
        }
        if (!changed) return words
        val result = words.toMutableList()
        for (i in slots.indices) result[slots[i]] = words[slots[order[i]]]
        // 候选栏可能已经附上一个表情，词条换位后让表情跟着它的原词。
        val emoji = words.indexOfFirst(CandidateOrder::isEmoji)
        if (emoji > 0 && emoji - 1 in slots) {
            val anchor = words[emoji - 1]
            val value = result.removeAt(emoji)
            result.add(result.indexOf(anchor) + 1, value)
        }
        return result
    }
}
