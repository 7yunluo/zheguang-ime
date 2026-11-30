// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 联想多路信号的融合：每路先按自己的最大值归一，再乘权重相加，最后按总分排序。
 *
 * 归一之后不同路的量纲拉平，同一条词在多路里都有支撑时会叠加，而不是谁分高谁说了算。
 */
object PredictionRanker {

    /**
     * 一路联想信号。
     *
     * [weight] 是这一路的权重（按可信度给），[entries] 是「词 → 原始分」，
     * 原始分只需要在路内可比，绝对值不影响结果。
     */
    class Signal(val weight: Double, val entries: List<Pair<String, Double>>)

    /** 把各路信号融合成一条候选列表，取总分最高的 [limit] 条。 */
    fun rank(signals: List<Signal>, limit: Int): List<String> {
        if (limit <= 0) return emptyList()
        val scores = LinkedHashMap<String, Double>()
        for (signal in signals) {
            if (signal.weight <= 0.0 || signal.entries.isEmpty()) continue
            var max = 0.0
            for ((_, score) in signal.entries) if (score > max) max = score
            if (max <= 0.0) continue
            for ((word, score) in signal.entries) {
                if (word.isEmpty() || score <= 0.0) continue
                scores[word] = (scores[word] ?: 0.0) + signal.weight * score / max
            }
        }
        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }
}
