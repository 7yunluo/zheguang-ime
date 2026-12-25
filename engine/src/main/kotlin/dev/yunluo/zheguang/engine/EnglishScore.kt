// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.math.ln

/**
 * 英文联想的打分：随包词对、词频与本机学习三路加权相加。
 *
 * 三路分数各自先归一化到 0..1 再加权，缺一路就退到另外两路，不会因为一项为 0 把整条候选丢掉。
 */
object EnglishScore {

    /** 各路权重：随包词对、词频、动态个人学习与可选三元语法。 */
    private const val WEIGHT_BIGRAM = 0.55f
    private const val WEIGHT_UNIGRAM = 0.25f
    private const val WEIGHT_TRIGRAM = 0.30f
    private const val WEIGHT_LEARNED_TRIGRAM = 0.25f

    /** 本机学习权重下限与上限：随观察次数平滑从 0.15 升至 0.45。 */
    const val WEIGHT_LEARNED_MIN = 0.15f
    const val WEIGHT_LEARNED_MAX = 0.45f

    /** 本机词对观察几次算吃满 [learnedScore] 归一化分。 */
    const val LEARNED_FULL_OBSERVATIONS = 3

    /** 一次最多给几条联想。 */
    const val DEFAULT_LIMIT = 5

    /** 随包词对/三元组的分数：log 概率换到 0..1。 */
    fun bigramScore(logProbability: Float): Float =
        ((logProbability - EnglishBigram.LOG_MIN) / -EnglishBigram.LOG_MIN).coerceIn(0f, 1f)

    /** 词频的分数：按对数刻度换到 0..1。 */
    fun unigramScore(frequency: Int, topFrequency: Int): Float {
        if (frequency <= 0 || topFrequency <= 0) return 0f
        return (ln(1 + frequency.toDouble()) / ln(1 + topFrequency.toDouble())).toFloat().coerceIn(0f, 1f)
    }

    /** 本机词对的分数：观察次数线性升到满值 1.0。 */
    fun learnedScore(count: Int): Float =
        if (count <= 0) 0f else (count.toFloat() / LEARNED_FULL_OBSERVATIONS).coerceAtMost(1f)

    /**
     * 本机学习动态权重：随观察置信度从 [WEIGHT_LEARNED_MIN]（0.15）平滑抬升至 [WEIGHT_LEARNED_MAX]（0.45），
     * 防止单次偶发误选喧宾夺主，同时让高频个人习惯词对能够超越静态词表。
     */
    fun learnedWeight(count: Int): Float {
        if (count <= 0) return 0f
        val conf = ((count - 1).coerceAtLeast(0).toFloat() / (count + 3f)).coerceIn(0f, 1f)
        return WEIGHT_LEARNED_MIN + (WEIGHT_LEARNED_MAX - WEIGHT_LEARNED_MIN) * conf
    }

    /**
     * 合并多路候选（静态 bigram、本机 bigram、词频、以及可选的静态/本机 trigram）。
     *
     * @param bigram 随包二元词对（词 → log 概率）
     * @param learned 本机二元词对（词 → 次数）
     * @param frequency 取词频
     * @param trigram 可选的三元上下文候选（词 → log 概率）
     * @param learnedTrigram 可选的本机三元上下文候选（词 → 次数）
     */
    fun fuse(
        bigram: List<Pair<String, Float>>,
        learned: List<Pair<String, Int>>,
        frequency: (String) -> Int,
        topFrequency: Int,
        limit: Int = DEFAULT_LIMIT,
        trigram: List<Pair<String, Float>> = emptyList(),
        learnedTrigram: List<Pair<String, Int>> = emptyList(),
    ): List<String> {
        val scores = LinkedHashMap<String, Float>()
        for ((word, logProbability) in bigram) {
            scores[word] = (scores[word] ?: 0f) + WEIGHT_BIGRAM * bigramScore(logProbability)
        }
        for ((word, count) in learned) {
            scores[word] = (scores[word] ?: 0f) + learnedWeight(count) * learnedScore(count)
        }
        for ((word, logProbability) in trigram) {
            scores[word] = (scores[word] ?: 0f) + WEIGHT_TRIGRAM * bigramScore(logProbability)
        }
        for ((word, count) in learnedTrigram) {
            scores[word] = (scores[word] ?: 0f) + WEIGHT_LEARNED_TRIGRAM * learnedScore(count)
        }
        if (scores.isEmpty()) return emptyList()
        // 词频只给已经进候选的词加分，不凭空造新候选
        for (word in scores.keys.toList()) {
            scores[word] = scores.getValue(word) + WEIGHT_UNIGRAM * unigramScore(frequency(word), topFrequency)
        }
        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }
}
