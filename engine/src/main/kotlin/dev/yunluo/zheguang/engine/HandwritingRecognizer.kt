// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.InkStroke
import dev.yunluo.zheguang.core.PinyinLexicon
import dev.yunluo.zheguang.core.SessionContext
import kotlin.math.ln

/**
 * 手写候选重排上下文：把光标前上文、个人词对搭配、用户词库与端侧神经语言模型统一注入手写排序。
 *
 * 所有字段均带安全默认值；为空时退回零开销静态字频排序，保证向后兼容。
 */
data class HandwritingContext(
    val leftContext: String = "",
    val personalBigram: ((prev: String, next: String) -> Int)? = null,
    val personalWordWeight: ((word: String) -> Int)? = null,
    val lmScorer: ((context: String, candidates: List<String>) -> FloatArray?)? = null,
    val inLmVocab: ((String) -> Boolean)? = null,
) {
    val isEmpty: Boolean
        get() = leftContext.isEmpty() &&
            personalBigram == null &&
            personalWordWeight == null &&
            lmScorer == null
}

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

    /** 常用度在无上下文排序分里的权重。 */
    private const val FREQUENCY_ALPHA = 0.3f

    /** 有上下文但无神经 LM 时软化静态字频权重，让上文语境压过纯字频偏置（如「子曰」中的「曰」胜过「日」）。 */
    private const val CONTEXT_FREQUENCY_ALPHA = 0.14f

    /** 有神经 LM 打分时进一步弱化静态字频（LM 本身已包含先验，避免双重压制罕见但语境匹配的字）。 */
    private const val CONTEXT_LM_FREQUENCY_ALPHA = 0.06f

    /** 中位常用字权重基准，用于中心化 `ln(weight)`，避免汉字相对 ASCII 候选自带 +1.5 偏置。 */
    private const val MEDIAN_HAN_FREQ_LOG = 6.907755 // ln(1000)

    /** 只有模型概率不低于首选的这个比例的候选才参与无上下文常用度重排。 */
    private const val FREQUENCY_CLOSE_RATIO = 0.5f

    /** 有上下文时允许进入语境重排的视觉概率比门槛（覆盖己/已/巳、未/末、热/熟、大/太等形近字）。 */
    private const val CONTEXT_CLOSE_RATIO = 0.22f

    /**
     * 丢掉空串、按字去重、按「模型概率 + 常用度」从高到低截断。
     *
     * 只重排概率与首选接近那几条，模型很确定的结果不会被常用度顶掉（生僻同形字因此排不到第一）。
     */
    fun assemble(
        raw: List<HandwritingCandidate>,
        limit: Int = MAX_CANDIDATES,
    ): List<String> = rank(raw).take(limit.coerceAtLeast(1)).map { it.text }

    /** 结合左侧上文、个人搭配、用户词库与端侧神经语言模型重排并输出候选串。 */
    fun assembleWithContext(
        raw: List<HandwritingCandidate>,
        context: HandwritingContext = HandwritingContext(),
        limit: Int = MAX_CANDIDATES,
    ): List<String> = rankWithContext(raw, context).take(limit.coerceAtLeast(1)).map { it.text }

    /**
     * 结合 [context]（左上下文 + 个人二元搭配 + 用户词权 + 可选 `lm_step.ort` 批量打分）对单字/整行候选重排。
     *
     * 过滤掉 OOV/非汉字候选再送入 `lmScorer`，避免生僻字模板或数字导致整批 LM 打分返回 null。
     */
    fun rankWithContext(
        raw: List<HandwritingCandidate>,
        context: HandwritingContext = HandwritingContext(),
    ): List<HandwritingCandidate> {
        if (context.isEmpty) return rank(raw)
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
            val topScore = model.first().score
            val cutoff = topScore * CONTEXT_CLOSE_RATIO
            val eligible = model.filter { it.score >= cutoff }
            val tail = model.filter { it.score < cutoff }
            val leftHan = extractSimplifiedHanTail(context.leftContext, 64)

            // 仅把词表内的纯汉字候选批量送给神经 LM，防止生僻字/ASCII 触发整批 unkId 拒答
            val lmScoresByText = HashMap<String, Float>()
            val lmFn = context.lmScorer
            if (lmFn != null && leftHan.isNotEmpty() && eligible.size >= 2) {
                val lmPairs = ArrayList<Pair<String, String>>(eligible.size)
                for (cand in eligible) {
                    val simp = HanVariant.toSimplified(cand.text)
                    if (simp.isNotEmpty() && simp.all(::isHan) &&
                        (context.inLmVocab == null || context.inLmVocab.invoke(simp))
                    ) {
                        lmPairs.add(cand.text to simp)
                    }
                }
                if (lmPairs.size >= 2) {
                    val batch = lmPairs.map { it.second }
                    val rawScores = runCatching { lmFn(leftHan, batch) }.getOrNull()
                    if (rawScores != null && rawScores.size == batch.size) {
                        for (idx in lmPairs.indices) {
                            val sc = rawScores[idx]
                            if (sc.isFinite()) {
                                lmScoresByText[lmPairs[idx].first] = sc
                            }
                        }
                    }
                }
            }

            val lmWeight = if (leftHan.length >= 2) 0.50 else 0.40
            val scoredEligible = eligible.sortedByDescending { cand ->
                contextualScore(
                    candidate = cand,
                    context = context,
                    leftHan = leftHan,
                    lmScore = lmScoresByText[cand.text],
                    lmWeight = lmWeight,
                )
            }
            scoredEligible + tail
        }

        val merged = mergeRare(ordered, rare)
        if (learned.isEmpty()) return merged
        val scores = merged.map { it.score }.sortedDescending()
        return (learned + merged).distinctBy { it.text }.mapIndexed { index, candidate ->
            candidate.copy(score = scores.getOrElse(index) { scores.lastOrNull() ?: candidate.score })
        }
    }

    /** 计算候选 [candidate] 在 [context] 下的融合对数分（视觉概率 + LM + 个人搭配 + 词典连贯 + 混排连续性 + 软字频）。 */
    internal fun contextualScore(
        candidate: HandwritingCandidate,
        context: HandwritingContext,
        leftHan: String = extractSimplifiedHanTail(context.leftContext, 64),
        lmScore: Float? = null,
        lmWeight: Double = if (leftHan.length >= 2) 0.50 else 0.40,
    ): Double {
        val visual = ln(candidate.score.coerceAtLeast(1e-6f).toDouble())
        val text = candidate.text
        val isHanCand = text.isNotEmpty() && text.all(::isHan)
        val hasLm = lmScore != null && lmScore.isFinite()
        val freqTerm = if (isHanCand) {
            val alpha = if (hasLm) CONTEXT_LM_FREQUENCY_ALPHA else CONTEXT_FREQUENCY_ALPHA
            val centeredLog = (ln(HanziFrequency.weightOf(text[0]).coerceAtLeast(1f).toDouble()) - MEDIAN_HAN_FREQ_LOG)
                .coerceIn(-2.5, 2.5)
            alpha * centeredLog
        } else {
            0.0
        }
        val lexTerm = staticBoundaryBonus(leftHan, text)
        val personalBgTerm = personalBigramBonus(leftHan, text, context.personalBigram)
        val personalWordTerm = personalWordBonus(leftHan, text, context.personalWordWeight, context.leftContext)
        val lmTerm = if (lmScore != null && lmScore.isFinite()) {
            lmWeight * lmScore.coerceAtLeast(-8f).toDouble()
        } else {
            0.0
        }
        val scriptTerm = mixedScriptContinuityBonus(context.leftContext, text)
        return visual + freqTerm + lexTerm + personalBgTerm + personalWordTerm + lmTerm + scriptTerm
    }

    internal fun staticBoundaryBonus(leftHan: String, candidate: String): Double {
        if (leftHan.isEmpty() || candidate.isEmpty() || !candidate.all(::isHan)) return 0.0
        val simpCand = HanVariant.toSimplified(candidate)
        return runCatching {
            var bonus = 0.0
            for (tailLen in minOf(3, leftHan.length) downTo 1) {
                val joined = leftHan.takeLast(tailLen) + simpCand
                if (joined.length in 2..4 &&
                    (PinyinLexicon.hasWord(joined) || AssociationTable.containsWord(joined))
                ) {
                    bonus = maxOf(bonus, if (joined.length >= 3) 1.15 else 0.95)
                    break
                }
            }
            if (bonus == 0.0) {
                val prev2 = if (leftHan.length >= 2) leftHan.takeLast(2) else ""
                val prev1 = leftHan.takeLast(1)
                if (prev2.isNotEmpty() && AssociationTable.hasAssociation(prev2, simpCand)) {
                    bonus = 0.65
                } else if (AssociationTable.hasAssociation(prev1, simpCand)) {
                    bonus = 0.50
                }
            }
            bonus
        }.getOrDefault(0.0)
    }

    internal fun personalBigramBonus(
        leftHan: String,
        candidate: String,
        personalBigram: ((prev: String, next: String) -> Int)?,
    ): Double {
        if (personalBigram == null || leftHan.isEmpty() || candidate.isEmpty()) return 0.0
        val simpCand = HanVariant.toSimplified(candidate)
        var best = 0
        if (leftHan.length >= 2) {
            best = maxOf(best, personalBigram(leftHan.takeLast(2), simpCand))
        }
        best = maxOf(best, personalBigram(leftHan.takeLast(1), simpCand))
        return if (best > 0) minOf(1.6, 0.50 * ln(1.0 + best.toDouble())) else 0.0
    }

    internal fun personalWordBonus(
        leftHan: String,
        candidate: String,
        personalWordWeight: ((word: String) -> Int)?,
        rawLeftContext: String = "",
    ): Double {
        if (personalWordWeight == null || candidate.isEmpty()) return 0.0
        val simpCand = HanVariant.toSimplified(candidate)
        var best = personalWordWeight(simpCand)
        if (leftHan.isNotEmpty() && simpCand.all(::isHan)) {
            for (tailLen in minOf(3, leftHan.length) downTo 1) {
                val joined = leftHan.takeLast(tailLen) + simpCand
                best = maxOf(best, personalWordWeight(joined))
            }
        } else if (rawLeftContext.isNotEmpty()) {
            val trimmed = rawLeftContext.trimEnd()
            if (trimmed.isNotEmpty()) {
                for (tailLen in minOf(4, trimmed.length) downTo 1) {
                    val tail = trimmed.takeLast(tailLen)
                    if (tail.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' }) {
                        best = maxOf(best, personalWordWeight(tail + candidate))
                    }
                }
            }
        }
        return if (best > 0) minOf(1.2, 0.35 * ln(1.0 + best.toDouble())) else 0.0
    }

    /** 混排连续性先验：数字/英文后写 1/0/G 优先拉丁数字，中文后写 一/口 优先汉字。 */
    internal fun mixedScriptContinuityBonus(leftContext: String, candidate: String): Double {
        val lastLeft = leftContext.trimEnd().lastOrNull() ?: return 0.0
        val firstCand = candidate.firstOrNull() ?: return 0.0
        val leftIsAsciiAlnum = lastLeft in '0'..'9' || lastLeft in 'A'..'Z' || lastLeft in 'a'..'z'
        val leftIsHan = isHan(lastLeft)
        val candIsAsciiAlnum = firstCand in '0'..'9' || firstCand in 'A'..'Z' || firstCand in 'a'..'z'
        val candIsHan = isHan(firstCand)
        return when {
            leftIsAsciiAlnum && candIsAsciiAlnum -> 0.85
            leftIsAsciiAlnum && candIsHan -> -0.35
            leftIsHan && candIsAsciiAlnum && candidate.length == 1 -> -0.55
            else -> 0.0
        }
    }

    internal fun extractSimplifiedHanTail(leftContext: String, maxChars: Int): String {
        if (leftContext.isEmpty() || maxChars <= 0) return ""
        val tail = SessionContext.tailOf(leftContext, maxChars = maxChars)
        return if (tail.isEmpty()) "" else HanVariant.toSimplified(tail)
    }

    private fun isHan(c: Char): Boolean = c in '\u3400'..'\u9FFF' || c in '\uF900'..'\uFAFF'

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
