// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.SentenceGuessModels

/** 只移动覆盖完整编码的同音候选。与桌面 rankHomophones 共用相同的分差和位置惩罚。 */
object CandidateReranker {
    fun rank(
        words: List<String>,
        context: String,
        pinned: Set<String>,
        reading: String,
        spellingOf: (String) -> String,
        score: (String, List<String>) -> FloatArray?,
    ): List<String> {
        if (words.size < 2 || reading.isEmpty()) return words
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
        if (slots.size < 2) return words
        val scores = score(context, texts) ?: return words
        if (scores.size != slots.size || scores.any { !it.isFinite() }) return words
        var best = 0
        var lead = if (context.isEmpty()) 1.6f else 1.0f
        for (i in 1 until slots.size) {
            val gain = (scores[i] - scores[0]) * length - 0.35f * i
            if (gain > lead) {
                lead = gain
                best = i
            }
        }
        if (best == 0) return words
        val result = words.toMutableList()
        for (i in best downTo 1) result[slots[i]] = words[slots[i - 1]]
        result[0] = words[slots[best]]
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
