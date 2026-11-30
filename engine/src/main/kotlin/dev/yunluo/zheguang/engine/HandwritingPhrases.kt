// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.PinyinLexicon

/**
 * 多段笔迹的候选拼装：一段一个字，拼成整串。
 *
 * 每段先各自识别，再按「各段候选的组合概率 + 常见词库成词奖励」拼句子，取前几条。
 */
object HandwritingPhrases {

    /** 候选栏最多摆几条整串候选。 */
    const val MAX_PHRASES = 10

    /** 每段参与拼装的候选条数，越大越准也越慢。 */
    const val PER_SEGMENT = 4

    /** 拼出的相邻字在内置词表里能成词时给的对数分奖励。 */
    private const val WORD_BONUS = 0.65

    /**
     * 把每段的候选拼成整串候选。
     *
     * 单段时就是那一段的候选本身；某一段认不出字时整串认不出来，返回空表。
     */
    fun assemble(
        segments: List<List<HandwritingCandidate>>,
        limit: Int = MAX_PHRASES,
    ): List<String> {
        val usable = segments.filter { it.isNotEmpty() }
        if (usable.isEmpty() || usable.size != segments.size) return emptyList()
        if (usable.size == 1) return HandwritingCandidates.assemble(usable[0], limit)
        val cap = limit.coerceAtLeast(1)
        // 每段先按概率取前几条，拼装只在头上这几种里做
        val options = usable.map { segment ->
            HandwritingCandidates.rank(segment)
                .take(PER_SEGMENT)
                .map { it to ln(it.score) }
        }
        if (options.any { it.isEmpty() }) return emptyList()
        var phrases: List<Pair<String, Double>> = options.first().map { (candidate, score) ->
            candidate.text to score
        }
        for (index in 1 until options.size) {
            val next = ArrayList<Pair<String, Double>>(phrases.size * options[index].size)
            for ((text, score) in phrases) {
                for ((candidate, added) in options[index]) {
                    val combined = text + candidate.text
                    val bonus = wordCoherenceBonus(combined)
                    next += combined to (score + added + bonus)
                }
            }
            // 同一条整串只留分数最高的那次组合
            phrases = next
                .sortedByDescending { it.second }
                .distinctBy { it.first }
                .take(cap)
        }
        return phrases.map { it.first }
    }

    /** 末尾 2–4 字能对上内置常见词或词对关联时给予加分，避免同音/形近单字硬拼成生造词。 */
    private fun wordCoherenceBonus(combined: String): Double {
        if (combined.length < 2) return 0.0
        return runCatching {
            val tail2 = combined.takeLast(2)
            val tail3 = if (combined.length >= 3) combined.takeLast(3) else ""
            when {
                tail3.isNotEmpty() && (PinyinLexicon.hasWord(tail3) || AssociationTable.containsWord(tail3)) ->
                    WORD_BONUS * 1.2
                PinyinLexicon.hasWord(tail2) || AssociationTable.containsWord(tail2) ->
                    WORD_BONUS
                AssociationTable.hasAssociation(combined.dropLast(1).takeLast(1), combined.takeLast(1)) ->
                    WORD_BONUS * 0.6
                else -> 0.0
            }
        }.getOrDefault(0.0)
    }

    private fun ln(value: Float): Double =
        if (value <= 0f) Math.log(1e-6) else Math.log(value.toDouble())
}
