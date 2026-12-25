// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.PinyinLexicon

/** 带真实组合对数分的多字手写候选，供上游重排与校准融合使用。 */
data class ScoredHandwritingPhrase(
    val text: String,
    val score: Double,
)

/**
 * 多段笔迹的候选拼装：一段一个字，拼成整串。
 *
 * 每段先各自识别，再按「各段候选的组合概率 + 常见词库/个人搭配/左侧上文成词奖励 + 可选神经 LM 终审」拼句子。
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
    ): List<String> = assembleScored(segments, HandwritingContext(), limit).map { it.text }

    /** 结合左侧上文、个人搭配与端侧神经 LM 拼装多段手写候选。 */
    fun assemble(
        segments: List<List<HandwritingCandidate>>,
        context: HandwritingContext,
        limit: Int = MAX_PHRASES,
    ): List<String> = assembleScored(segments, context, limit).map { it.text }

    /**
     * 保留真实组合对数分的整串拼装接口（供 PP-OCRv5 多字峰值解码与上下文重排复用）。
     */
    fun assembleScored(
        segments: List<List<HandwritingCandidate>>,
        context: HandwritingContext = HandwritingContext(),
        limit: Int = MAX_PHRASES,
    ): List<ScoredHandwritingPhrase> {
        val usable = segments.filter { it.isNotEmpty() }
        if (usable.isEmpty() || usable.size != segments.size) return emptyList()
        val cap = limit.coerceAtLeast(1)
        if (usable.size == 1) {
            val ranked = HandwritingCandidates.rankWithContext(usable[0], context).take(cap)
            return ranked.map { ScoredHandwritingPhrase(it.text, ln(it.score)) }
        }
        val leftHan = HandwritingCandidates.extractSimplifiedHanTail(context.leftContext, 64)
        // 每段先按概率取前几条，拼装只在头上这几种里做
        val options = usable.mapIndexed { segIdx, segment ->
            val ranked = if (segIdx == 0 && !context.isEmpty) {
                HandwritingCandidates.rankWithContext(segment, context)
            } else {
                HandwritingCandidates.rank(segment)
            }
            ranked.take(PER_SEGMENT).map { it to ln(it.score) }
        }
        if (options.any { it.isEmpty() }) return emptyList()

        var phrases: List<ScoredHandwritingPhrase> = options.first().map { (candidate, visualScore) ->
            val boundary = if (context.isEmpty) {
                0.0
            } else {
                boundaryTransitionBonus(leftHan, candidate.text, context)
            }
            ScoredHandwritingPhrase(candidate.text, visualScore + boundary)
        }

        for (index in 1 until options.size) {
            val next = ArrayList<ScoredHandwritingPhrase>(phrases.size * options[index].size)
            for (prev in phrases) {
                val history = leftHan + HanVariant.toSimplified(prev.text)
                for ((candidate, added) in options[index]) {
                    val combined = prev.text + candidate.text
                    val bonus = wordCoherenceBonus(history + HanVariant.toSimplified(candidate.text)) +
                        HandwritingCandidates.personalBigramBonus(history, candidate.text, context.personalBigram) +
                        HandwritingCandidates.personalWordBonus(history, candidate.text, context.personalWordWeight)
                    next += ScoredHandwritingPhrase(combined, prev.score + added + bonus)
                }
            }
            // 同一条整串只留分数最高的那次组合
            phrases = next
                .sortedByDescending { it.score }
                .distinctBy { it.text }
                .take(cap)
        }

        // 若注入了神经 LM，对前 cap 条纯汉字候选做一次整串上下文终审
        val lmFn = context.lmScorer
        if (lmFn != null && phrases.size >= 2) {
            val lmItems = ArrayList<Pair<Int, String>>(phrases.size)
            for (idx in phrases.indices) {
                val simp = HanVariant.toSimplified(phrases[idx].text)
                if (simp.isNotEmpty() && simp.all(::isHan) &&
                    (context.inLmVocab == null || context.inLmVocab.invoke(simp))
                ) {
                    lmItems.add(idx to simp)
                }
            }
            if (lmItems.size >= 2) {
                val rawScores = runCatching { lmFn(leftHan, lmItems.map { it.second }) }.getOrNull()
                if (rawScores != null && rawScores.size == lmItems.size) {
                    val updated = phrases.toMutableList()
                    for (k in lmItems.indices) {
                        val sc = rawScores[k]
                        if (sc.isFinite()) {
                            val pIdx = lmItems[k].first
                            val orig = updated[pIdx]
                            val bonus = 0.40 * sc.coerceAtLeast(-8f).toDouble() * lmItems[k].second.length
                            updated[pIdx] = orig.copy(score = orig.score + bonus)
                        }
                    }
                    phrases = updated.sortedByDescending { it.score }
                }
            }
        }
        return phrases.take(cap)
    }

    /** 计算左上下文（或前序切分字）到候选 [nextToken] 的词汇/个人搭配迁移奖励，供多段拼装与 Viterbi 切分共用。 */
    internal fun boundaryTransitionBonus(
        leftHan: String,
        nextToken: String,
        context: HandwritingContext,
    ): Double {
        if (nextToken.isEmpty()) return 0.0
        val simpNext = HanVariant.toSimplified(nextToken)
        var bonus = 0.0
        if (leftHan.isNotEmpty() && simpNext.all(::isHan)) {
            bonus += wordCoherenceBonus(leftHan + simpNext)
        }
        bonus += HandwritingCandidates.personalBigramBonus(leftHan, nextToken, context.personalBigram)
        bonus += HandwritingCandidates.personalWordBonus(leftHan, nextToken, context.personalWordWeight)
        bonus += HandwritingCandidates.mixedScriptContinuityBonus(context.leftContext, nextToken)
        return bonus
    }

    /** 末尾 2–4 字能对上内置常见词或词对关联时给予加分，避免同音/形近单字硬拼成生造词。 */
    internal fun wordCoherenceBonus(combined: String): Double {
        if (combined.length < 2) return 0.0
        return runCatching {
            val tail4 = if (combined.length >= 4) combined.takeLast(4) else ""
            val tail3 = if (combined.length >= 3) combined.takeLast(3) else ""
            val tail2 = combined.takeLast(2)
            when {
                tail4.isNotEmpty() && (PinyinLexicon.hasWord(tail4) || AssociationTable.containsWord(tail4)) ->
                    WORD_BONUS * 1.35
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

    private fun isHan(c: Char): Boolean = c in '\u3400'..'\u9FFF' || c in '\uF900'..'\uFAFF'

    private fun ln(value: Float): Double =
        if (value <= 0f) Math.log(1e-6) else Math.log(value.toDouble())
}
