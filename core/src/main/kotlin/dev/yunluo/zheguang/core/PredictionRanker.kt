// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.ln

/** 联想候选来源枚举（用于分层统计、软保护与评测 trace）。 */
enum class PredictionSource {
    PERSONAL,
    RIME,
    CONTINUATION,
    STATIC,
}

/**
 * 联想多路信号的融合：每路先按自己的最大值归一，再乘权重相加，最后按总分排序。
 *
 * 归一之后不同路的量纲拉平，同一条词在多路里都有支撑时会叠加，而不是谁分高谁说了算。
 */
object PredictionRanker {
    /** 联想首屏按五个词计算曝光和异步刷新。 */
    const val VISIBLE_SLOTS = 5
    const val MAX_NEXT_WORDS = 16
    private const val MAX_BATCH_CHARS = 32
    private const val PERSONAL_SOFT_PROTECT_BONUS = 0.25

    data class Candidate(
        val word: String,
        val weight: Double,
        val sources: Set<PredictionSource> = emptySet(),
        val personalBoosted: Boolean = false,
    )

    data class PredictionRerankResult(
        val candidates: List<Candidate>,
        val modelCalled: Boolean,
        val modelResult: String,
        val eligibleCount: Int,
        val topSwapped: Boolean,
    )

    /** 固定空格首选。模型按每字平均对数概率打分，词库融合权重也转到对数域。 */
    fun rerankNextWords(
        context: String,
        candidates: List<Candidate>,
        score: (String, List<String>) -> FloatArray?,
    ): List<Candidate> = rerankNextWordsDetailed(
        context = context,
        candidates = candidates,
        allowTopSwap = false,
        score = score,
    ).candidates

    /** 带门控、个人学习词软保护与结构化 trace 的下一词重排。 */
    fun rerankNextWordsDetailed(
        context: String,
        candidates: List<Candidate>,
        allowTopSwap: Boolean = false,
        topSwapMinModelDelta: Float = 2.2f,
        topSwapCombinedDelta: Double = 0.5,
        score: (String, List<String>) -> FloatArray?,
    ): PredictionRerankResult {
        if (context.isEmpty() || candidates.size < 3) {
            return PredictionRerankResult(candidates, false, "skipped", 0, false)
        }
        val batch = ArrayList<String>(MAX_NEXT_WORDS)
        var chars = 0
        for (candidate in candidates) {
            if (batch.size == MAX_NEXT_WORDS || chars + candidate.word.length > MAX_BATCH_CHARS) break
            val simplified = HanVariant.toSimplified(candidate.word)
            // 下一词联想门控规则 2：候选必须全为有效汉字
            if (simplified.isEmpty() || !simplified.all(BertVocab::isCommonHan)) {
                return PredictionRerankResult(candidates, false, "skipped", batch.size, false)
            }
            batch.add(simplified)
            chars += candidate.word.length
        }
        if (batch.size < 3) {
            return PredictionRerankResult(candidates, false, "skipped", batch.size, false)
        }
        val scores = score(context, batch)
            ?: return PredictionRerankResult(candidates, true, "timeout", batch.size, false)
        if (scores.size != batch.size || scores.any { !it.isFinite() }) {
            return PredictionRerankResult(candidates, true, "invalid", batch.size, false)
        }
        // 短上文的语义线索有限，更多依赖口语搭配。限制极低模型分对已学词的影响。
        val modelWeight = if (context.length <= 2) 0.2 else 0.4
        val combined = DoubleArray(batch.size) { index ->
            val wordBonus = if (batch[index].length > 1) 0.15 else 0.0
            val personalBonus = if (candidates[index].personalBoosted) PERSONAL_SOFT_PROTECT_BONUS else 0.0
            ln(candidates[index].weight) + modelWeight * scores[index].coerceAtLeast(-6f) + wordBonus + personalBonus
        }
        val order = batch.indices.toMutableList()
        var topSwapped = false
        if (allowTopSwap && !candidates[0].personalBoosted) {
            val best = (1..order.lastIndex).maxBy { combined[order[it]] }
            if (scores[best] - scores[0] > topSwapMinModelDelta &&
                combined[best] - combined[0] > topSwapCombinedDelta
            ) {
                order.add(0, order.removeAt(best))
                topSwapped = true
            }
        }
        // 已经展示的联想行只在有明显优势时换位，小分差沿用融合顺序。
        for (slot in 1 until order.lastIndex) {
            val best = (slot..order.lastIndex).maxBy { combined[order[it]] }
            if (combined[order[best]] - combined[order[slot]] > 0.16) {
                order.add(slot, order.removeAt(best))
            }
        }
        // 只有屏外的词换位时，避免刷新整行。
        if ((0 until minOf(VISIBLE_SLOTS, order.size)).all { order[it] == it }) {
            return PredictionRerankResult(candidates, true, "kept", batch.size, false)
        }
        val reordered = order.map { candidates[it] } + candidates.drop(batch.size)
        return PredictionRerankResult(
            candidates = reordered,
            modelCalled = true,
            modelResult = if (topSwapped) "promoted" else "reordered",
            eligibleCount = batch.size,
            topSwapped = topSwapped,
        )
    }

    /**
     * 一路联想信号。
     *
     * [weight] 是这一路的权重（按可信度给），[entries] 是「词 → 原始分」，
     * 原始分只需要在路内可比，绝对值不影响结果。
     */
    class Signal(
        val weight: Double,
        val entries: List<Pair<String, Double>>,
        val source: PredictionSource? = null,
    )

    /** 把各路信号融合成一条候选列表，取总分最高的 [limit] 条。 */
    fun rank(signals: List<Signal>, limit: Int): List<String> =
        rankScored(signals, limit).map { it.word }

    internal fun rankScored(
        signals: List<Signal>,
        limit: Int,
        personalBoosted: ((String) -> Boolean)? = null,
    ): List<Candidate> {
        if (limit <= 0) return emptyList()
        val scores = LinkedHashMap<String, Double>()
        val sourceSets = HashMap<String, MutableSet<PredictionSource>>()
        for (signal in signals) {
            if (signal.weight <= 0.0 || signal.entries.isEmpty()) continue
            var max = 0.0
            for ((_, score) in signal.entries) if (score > max) max = score
            if (max <= 0.0) continue
            for ((word, score) in signal.entries) {
                if (word.isEmpty() || score <= 0.0) continue
                scores[word] = (scores[word] ?: 0.0) + signal.weight * score / max
                if (signal.source != null) {
                    sourceSets.getOrPut(word) { LinkedHashSet(2) }.add(signal.source)
                }
            }
        }
        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { entry ->
                val srcs = sourceSets[entry.key]?.toSet().orEmpty()
                val boosted = PredictionSource.PERSONAL in srcs || (personalBoosted?.invoke(entry.key) == true)
                Candidate(entry.key, entry.value, srcs, boosted)
            }
    }
}
