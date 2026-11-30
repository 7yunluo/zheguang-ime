// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.InkStroke

/**
 * 一个手写候选：识别出的字与分数。
 *
 * [rare] 为真表示它是生僻字模板补出来的（不是模型字表里的字），分数是「0.5 × 余弦²」，
 * 重排时要单独按规则插进候选，别让它跟着常用度一起被压到后面。
 */
data class HandwritingCandidate(
    val text: String,
    val score: Float,
    val rare: Boolean = false,
    val learned: Boolean = false,
)

/**
 * 手写识别器：一段笔迹换若干候选。
 *
 * 模型没装、ABI 不支持或推理进程没起来时 [isAvailable] 为假，[recognize] 返回空表，
 * 上层据此把候选栏留空而不是上屏空串。
 */
interface HandwritingRecognizer {

    /** 现在能不能识别。 */
    fun isAvailable(): Boolean

    /** 识别一段笔迹。笔画之间已经切好，一次调用只认一个字。 */
    suspend fun recognize(
        strokes: List<InkStroke>,
        topK: Int = DEFAULT_TOP_K,
    ): List<HandwritingCandidate>

    companion object {
        /** 每次识别取多少条候选。 */
        const val DEFAULT_TOP_K = 10
    }
}

/** 把识别结果整理成候选栏用得上的字符串表。 */
object HandwritingCandidates {

    /** 候选栏最多摆几条手写候选。 */
    const val MAX_CANDIDATES = 10

    /** 原序以外的笔序变体在融合时打的折扣。 */
    const val SECONDARY_WEIGHT = 0.6f

    /** 生僻字里比模型第几条更像的排到最前。 */
    const val RARE_AFTER = 3

    /** 最多补几条生僻字。 */
    const val RARE_MAX = 4

    /** 常用度在排序分里的权重。 */
    private const val FREQUENCY_ALPHA = 0.3f

    /** 只有模型概率不低于首选的这个比例的候选才参与常用度重排。 */
    private const val FREQUENCY_CLOSE_RATIO = 0.5f

    /**
     * 丢掉空串、按字去重、按「模型概率 + 常用度」从高到低截断。
     *
     * 只重排概率与首选接近那几条，模型很确定的结果不会被常用度顶掉（生僻同形字因此排不到第一）。
     */
    fun assemble(
        raw: List<HandwritingCandidate>,
        limit: Int = MAX_CANDIDATES,
    ): List<String> = rank(raw).take(limit.coerceAtLeast(1)).map { it.text }

    /**
     * 把几种笔序的识别结果合成一份候选。
     *
     * 同一个字取各变体里最高的分：原序原分、其余乘以 [secondaryWeight]，
     * 所以别的笔序要明显更确信才顶得掉原序的首选。
     */
    fun fuse(
        variances: List<List<HandwritingCandidate>>,
        secondaryWeight: Float = SECONDARY_WEIGHT,
    ): List<HandwritingCandidate> {
        if (variances.isEmpty()) return emptyList()
        val best = LinkedHashMap<String, HandwritingCandidate>()
        variances.forEachIndexed { index, candidates ->
            val weight = if (index == 0) 1f else secondaryWeight
            for (candidate in candidates) {
                if (candidate.text.isBlank()) continue
                val score = candidate.score * weight
                val current = best[candidate.text]
                if (current == null || score > current.score) {
                    best[candidate.text] = candidate.copy(score = score)
                }
            }
        }
        return best.values.sortedByDescending { it.score }
    }

    /** 去空、去重后按「模型概率 + 常用度」排好序，生僻字按模板规则插进去。 */
    fun rank(raw: List<HandwritingCandidate>): List<HandwritingCandidate> {
        val usable = raw
            .filter { it.text.isNotBlank() }
            .sortedByDescending { it.score }
            .distinctBy { it.text }
        if (usable.isEmpty()) return emptyList()
        val learned = usable.filter { it.learned }
        val model = usable.filter { !it.rare && !it.learned }
        val rare = usable.filter { it.rare && !it.learned }
        val ordered = if (model.isEmpty()) {
            emptyList()
        } else {
            val cutoff = model.first().score * FREQUENCY_CLOSE_RATIO
            model.filter { it.score >= cutoff }.sortedByDescending { weighted(it) } +
                model.filter { it.score < cutoff }
        }
        val merged = mergeRare(ordered, rare)
        if (learned.isEmpty()) return merged
        // 用户自己选过的字排最前，分数同样按新序抄模型那串降序分
        val scores = merged.map { it.score }.sortedDescending()
        return (learned + merged).distinctBy { it.text }.mapIndexed { index, candidate ->
            candidate.copy(score = scores.getOrElse(index) { scores.lastOrNull() ?: candidate.score })
        }
    }

    /**
     * 把生僻字插进模型候选里。
     *
     * **只插在模型前 [after] 条之后**，绝不顶掉模型的首选：生僻字的分数是「0.5 × 余弦²」，
     * 和模型概率不是一个尺度，让它在模型不自信（首选只有 0.14）时插到最前，就会把「你」
     * 挤成一个字形相近的异体字。分数按新顺序抄模型那串降序分，保证后续重排与切分判据不被搅乱。
     */
    fun mergeRare(
        model: List<HandwritingCandidate>,
        rare: List<HandwritingCandidate>,
        after: Int = RARE_AFTER,
        max: Int = RARE_MAX,
    ): List<HandwritingCandidate> {
        if (rare.isEmpty()) return model
        val picked = rare.sortedByDescending { it.score }.take(max.coerceAtLeast(1))
        val order = model.take(after) + picked + model.drop(after)
        val scores = model.map { it.score }.sortedDescending()
        return order.distinctBy { it.text }.mapIndexed { index, candidate ->
            candidate.copy(score = scores.getOrElse(index) { scores.lastOrNull() ?: candidate.score })
        }
    }

    /** 排序分：模型概率取对数，再按常用度加权。 */
    private fun weighted(candidate: HandwritingCandidate): Double {
        val probability = candidate.score.coerceAtLeast(1e-6f).toDouble()
        val weight = HanziFrequency.weightOf(candidate.text[0]).coerceAtLeast(1f).toDouble()
        return Math.log(probability) + FREQUENCY_ALPHA * Math.log(weight)
    }
}
