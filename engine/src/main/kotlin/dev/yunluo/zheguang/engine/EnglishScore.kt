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

    /** 各路权重：随包词对最可信，词频兜底，本机学习补个人习惯。 */
    private const val WEIGHT_BIGRAM = 0.55f
    private const val WEIGHT_UNIGRAM = 0.25f
    private const val WEIGHT_LEARNED = 0.15f

    /** 本机词对观察几次算吃满权重。 */
    const val LEARNED_FULL_OBSERVATIONS = 3

    /** 一次最多给几条联想。 */
    const val DEFAULT_LIMIT = 5

    /** 随包词对的分数：log 概率换到 0..1。 */
    fun bigramScore(logProbability: Float): Float =
        ((logProbability - EnglishBigram.LOG_MIN) / -EnglishBigram.LOG_MIN).coerceIn(0f, 1f)

    /** 词频的分数：按对数刻度换到 0..1。 */
    fun unigramScore(frequency: Int, topFrequency: Int): Float {
        if (frequency <= 0 || topFrequency <= 0) return 0f
        return (ln(1 + frequency.toDouble()) / ln(1 + topFrequency.toDouble())).toFloat().coerceIn(0f, 1f)
    }

    /** 本机词对的分数：观察次数线性升到满权重。 */
    fun learnedScore(count: Int): Float =
        if (count <= 0) 0f else (count.toFloat() / LEARNED_FULL_OBSERVATIONS).coerceAtMost(1f)

    /**
     * 合并三路候选。
     *
     * @param bigram 随包词对（词 → log 概率）
     * @param learned 本机词对（词 → 次数）
     * @param frequency 取词频
     */
    fun fuse(
        bigram: List<Pair<String, Float>>,
        learned: List<Pair<String, Int>>,
        frequency: (String) -> Int,
        topFrequency: Int,
        limit: Int = DEFAULT_LIMIT,
    ): List<String> {
        val scores = LinkedHashMap<String, Float>()
        for ((word, logProbability) in bigram) {
            scores[word] = (scores[word] ?: 0f) + WEIGHT_BIGRAM * bigramScore(logProbability)
        }
        for ((word, count) in learned) {
            scores[word] = (scores[word] ?: 0f) + WEIGHT_LEARNED * learnedScore(count)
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
