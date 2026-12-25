// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.HandwritingInk
import dev.yunluo.zheguang.core.InkStroke

/** 一段切分结果：段起点、笔数与这一段认出来的候选（按概率降序，非空）。 */
data class InkSegment(
    val startStroke: Int,
    val strokeCount: Int,
    val candidates: List<HandwritingCandidate>,
)

/**
 * 叠写（连写）切分：过分割 + 动态规划，段与段之间按「段均分 − 切分惩罚」比较。
 *
 * 单字模型原样用，切分全在应用层做。三种信号压住推理次数：笔之间的停顿、并排写出来的横向空隙，
 * 以及「整段认出来又像个字」——前两个只要有一个成立就往下切，两个都没有才走整段捷径。
 * 每次切分新建一个实例即可（缓存只在这一次调用内复用同一批段）。
 */
class HandwritingChain(
    /** 一次最多切几段。太大的话单字写到一半会被临时切成多段。 */
    private val maxSegments: Int = MAX_SEGMENTS,
    /** 一段最多几笔：与模型输入长度绑定（每笔 8 点，20 笔 160 点，留出连笔余量）。 */
    private val maxStrokesPerSegment: Int = MAX_STROKES_PER_SEGMENT,
    /** 每多切一段扣的分。 */
    private val segmentPenalty: Float = SEGMENT_PENALTY,
    /** 一次切分最多问多少次识别，超了就退回按停顿切块。 */
    private val probeBudget: Int = PROBE_BUDGET,
) {

    /** 一块笔迹；[side] 为真表示它是被横向空隙切出来的（并排写的另一个字）。 */
    private data class Block(val start: Int, val end: Int, val side: Boolean)

    private val cache = HashMap<Int, List<HandwritingCandidate>>()
    private var probes = 0

    /** Beam-K Viterbi 切分假设：同步记录切分区间、文本路径、视觉总分与语言/搭配迁移总分。 */
    private data class BeamHypothesis(
        val text: String,
        val ranges: List<Pair<Int, Int>>,
        val scoreSum: Float,
    )

    /**
     * 切分一板笔迹。
     *
     * [mergedScore] 是整段那一次识别的首选分（预览算过就传进来，省一次推理）。
     * [predict] 给出最终每段的候选；[probe] 只用来给 DP 打分，应当更便宜（只看原序）。
     * [context] 可选左侧上文、个人搭配与神经 LM，用于 Beam-K Viterbi 联合选择最通顺的切分边界。
     */
    suspend fun segment(
        strokes: List<InkStroke>,
        pauseMs: Long,
        mergedScore: Float? = null,
        predict: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
        probe: suspend (List<InkStroke>) -> List<HandwritingCandidate> = predict,
        context: HandwritingContext = HandwritingContext(),
    ): List<InkSegment> {
        val usable = strokes.filter { !it.isEmpty }
        if (usable.isEmpty()) return emptyList()
        cache.clear()
        probes = 0
        if (usable.size == 1) return single(usable, predict)

        val gaps = normalizedGaps(usable, pauseMs)
        val sideBreak = hasSideBreak(usable)
        val wholeScore = mergedScore ?: scoreOf(ask(usable, 0, usable.size, probe))
        val overlapBreak = hasOverlapReturn(usable, gaps, wholeScore)
        // 有停顿、并排横向空隙，或叠写回跳：这不是一个字，别让整段的高分把切分短路掉
        val boundary = hasPauseBoundary(gaps) || sideBreak || overlapBreak

        // 没有换字信号就是写字（手写板一次基本写一个字）：就算整段认得不自信也别切，
        // 切开只会把「你」拼成「仃尔」。切分只认停顿、并排与叠写回跳这三种明确信号。
        if (!boundary) return single(usable, predict)

        val ranges = runCatching {
            enumerate(usable, gaps, boundary, sideBreak || overlapBreak, wholeScore, probe, context)
        }.getOrElse { fail() }
        if (ranges.size <= 1) return single(usable, predict)

        // 每段的最终候选走 predict（可以比 probe 贵，段数不多），不吃 probe 的缓存
        val segments = ranges.map { (start, end) ->
            InkSegment(start, end - start, predict(usable.subList(start, end)))
        }
        return segments.filter { it.candidates.isNotEmpty() }.ifEmpty { single(usable, predict) }
    }

    /** 一整板笔迹当成一个字的候选。 */
    private suspend fun single(
        strokes: List<InkStroke>,
        predict: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
    ): List<InkSegment> = listOf(InkSegment(0, strokes.size, predict(strokes)))

    /** 找出要切成的几个区间；只剩下整段一个区间时说明切不动。 */
    private suspend fun enumerate(
        strokes: List<InkStroke>,
        gaps: List<Long>,
        boundary: Boolean,
        sideBreak: Boolean,
        wholeScore: Float,
        probe: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
        context: HandwritingContext,
    ): List<Pair<Int, Int>> {
        if (boundary) {
            val blocks = blocks(strokes, gaps)
            if (blocks.size >= 2) {
                // 先把每块认一遍，后面合并判断要靠它们的分数
                blocks.forEach { ask(strokes, it.start, it.end, probe) }
                return relax(strokes, blocks, probe) ?: fail()
            }
        }
        return if (strokes.size <= DP_MAX_STROKES) {
            overSplit(strokes, gaps, wholeScore, probe, ignoreWhole = sideBreak, context = context)
        } else {
            fail()
        }
    }

    /**
     * 过分割 + Beam-K Viterbi DP：枚举段长不超过上限的所有区间，
     * 结合「视觉分 + 停顿偏置 + 词典/个人搭配/左侧上文迁移分 + 可选神经 LM 终审」选最优切分。
     */
    private suspend fun overSplit(
        strokes: List<InkStroke>,
        gaps: List<Long>,
        wholeScore: Float,
        probe: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
        ignoreWhole: Boolean,
        context: HandwritingContext = HandwritingContext(),
    ): List<Pair<Int, Int>> {
        val n = strokes.size
        val leftHan = HandwritingCandidates.extractSimplifiedHanTail(context.leftContext, 64)
        val hasLangContext = !context.isEmpty
        val beam = Array(maxSegments + 1) { Array<List<BeamHypothesis>>(n + 1) { emptyList() } }
        beam[0][0] = listOf(BeamHypothesis(text = "", ranges = emptyList(), scoreSum = 0f))

        for (k in 1..maxSegments) {
            for (end in 1..n) {
                val from = maxOf(0, end - maxStrokesPerSegment)
                val candidatesAtCell = ArrayList<BeamHypothesis>()
                for (start in from until end) {
                    val prevBeam = beam[k - 1][start]
                    if (prevBeam.isEmpty()) continue
                    val segCands = ask(strokes, start, end, probe)
                    if (segCands.isEmpty()) continue
                    val gapScore = gapBias(gaps.getOrNull(start) ?: 0L)
                    val topSegs = segCands.take(if (hasLangContext) BEAM_PER_SEG else 1)
                    for (prevHyp in prevBeam) {
                        val history = leftHan + prevHyp.text
                        for (cand in topSegs) {
                            val transitionBonus = if (hasLangContext || prevHyp.text.isNotEmpty()) {
                                (HandwritingPhrases.boundaryTransitionBonus(history, cand.text, context) * BEAM_COHERENCE_SCALE)
                                    .toFloat()
                            } else {
                                0f
                            }
                            val nextScore = prevHyp.scoreSum + cand.score + gapScore + transitionBonus
                            candidatesAtCell.add(
                                BeamHypothesis(
                                    text = prevHyp.text + cand.text,
                                    ranges = prevHyp.ranges + (start to end),
                                    scoreSum = nextScore,
                                ),
                            )
                        }
                    }
                }
                if (candidatesAtCell.isNotEmpty()) {
                    beam[k][end] = candidatesAtCell
                        .sortedByDescending { it.scoreSum }
                        .distinctBy { it.ranges }
                        .take(BEAM_K)
                }
            }
        }

        val finalCandidates = ArrayList<Pair<BeamHypothesis, Float>>()
        for (k in 2..maxSegments) {
            for (hyp in beam[k][n]) {
                val norm = hyp.scoreSum / k - segmentPenalty * (k - 1)
                finalCandidates.add(hyp to norm)
            }
        }
        if (finalCandidates.isEmpty()) return fail()

        // 若注入神经 LM，对前几条切分假设做整串上下文终审加权
        val lmFn = context.lmScorer
        val scoredFinals = if (lmFn != null && finalCandidates.size >= 2) {
            val top = finalCandidates.sortedByDescending { it.second }.take(BEAM_K * 2)
            val texts = top.map { it.first.text }
            val lmScores = if (texts.all { t -> t.isNotEmpty() && (context.inLmVocab == null || context.inLmVocab.invoke(t)) }) {
                runCatching { lmFn(leftHan, texts) }.getOrNull()
            } else {
                null
            }
            if (lmScores != null && lmScores.size == top.size) {
                top.mapIndexed { idx, (hyp, norm) ->
                    val sc = lmScores[idx]
                    val adj = if (sc.isFinite()) norm + BEAM_LM_WEIGHT * sc.coerceAtLeast(-8f) else norm
                    hyp to adj
                }
            } else {
                top
            }
        } else {
            finalCandidates
        }

        val best = scoredFinals.maxByOrNull { it.second } ?: return fail()
        // 切开不如整段（就是把字拆散了）就不切。但并排写出来的例外：两个字的笔迹凑在一起时整段分照样很高
        if (!ignoreWhole && wholeScore > best.second) return fail()
        val ranges = best.first.ranges
        return if (ranges.size >= 2 && ranges.first().first == 0) ranges else fail()
    }

    /** 相邻块是不是其实是一个字被写成了两段：合并后首选分不明显下降就合回去（并排边界不合并）。 */
    private suspend fun relax(
        strokes: List<InkStroke>,
        blocks: List<Block>,
        probe: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
    ): List<Pair<Int, Int>>? {
        var current = blocks
        var index = 0
        while (index < current.size - 1) {
            val left = current[index]
            val right = current[index + 1]
            if (right.side) {
                // 并排写出来的边界就是两个字的证据，别合回去
                index++
                continue
            }
            val merged = ask(strokes, left.start, right.end, probe)
            val parts = maxOf(cachedScore(left.start, left.end), cachedScore(right.start, right.end))
            if (merged.isNotEmpty() && merged.first().score >= parts * MERGE_KEEP_RATIO) {
                current = current.toMutableList().apply {
                    set(index, Block(left.start, right.end, left.side))
                    removeAt(index + 1)
                }
            } else {
                index++
            }
        }
        return current.map { it.start to it.end }.takeIf { it.isNotEmpty() }
    }

    /** 整段一个区间：等于没切成。 */
    private fun fail(): List<Pair<Int, Int>> = listOf(0 to 0)

    /** 按停顿、横向空隙与叠写回跳把笔迹切成几块。 */
    private fun blocks(strokes: List<InkStroke>, gaps: List<Long>): List<Block> {
        val threshold = pauseThreshold(gaps)
        val height = inkHeight(strokes)
        val gapPx = height * SIDE_GAP_RATIO
        // 每块的起点，以及这一块是被空间边界（并排/叠写回跳）切出来的（而不是停顿）
        val starts = ArrayList<Pair<Int, Boolean>>()
        starts += 0 to false
        var right = Float.NEGATIVE_INFINITY
        for (index in strokes.indices) {
            val stroke = strokes[index]
            if (index > 0) {
                val gap = gaps.getOrNull(index) ?: 0L
                val pauseBreak = threshold != null && gap >= threshold
                val sideBreak = right > Float.NEGATIVE_INFINITY && stroke.minX() - right > gapPx
                val overlapBreak = index >= 2 &&
                    gap >= OVERLAP_RETURN_GAP_MS &&
                    strokes[index - 1].meanY() - stroke.meanY() > height * OVERLAP_RETURN_RATIO
                if (pauseBreak || sideBreak || overlapBreak) {
                    starts += index to ((sideBreak || overlapBreak) && !pauseBreak)
                    right = Float.NEGATIVE_INFINITY
                }
            }
            right = maxOf(right, stroke.maxX())
        }
        return starts.mapIndexed { position, (start, side) ->
            Block(start, starts.getOrNull(position + 1)?.first ?: strokes.size, side)
        }
    }

    /** 叠写回跳：前一个字写到底部后，停顿一下又跳回画板上方叠写下一个字，且整段不像单个字。 */
    private fun hasOverlapReturn(
        strokes: List<InkStroke>,
        gaps: List<Long>,
        wholeScore: Float,
    ): Boolean {
        if (strokes.size < 4 || wholeScore >= MERGED_CHAR_MIN_SCORE) return false
        val height = inkHeight(strokes)
        for (index in 2 until strokes.size - 1) {
            val gap = gaps.getOrNull(index) ?: 0L
            if (gap >= OVERLAP_RETURN_GAP_MS &&
                strokes[index - 1].meanY() - strokes[index].meanY() > height * OVERLAP_RETURN_RATIO
            ) {
                return true
            }
        }
        return false
    }

    /** 有没有一段笔迹整体落在前面所有笔迹的右边、中间空出明显一道（并排写的另一个字）。 */
    private fun hasSideBreak(strokes: List<InkStroke>): Boolean {
        val bounds = HandwritingInk.boundsOf(strokes) ?: return false
        val height = bounds.height.coerceAtLeast(1f)
        // 一个字的宽高比通常不到 1.2；并排写两个字才会明显更宽
        if (bounds.width / height < SIDE_WIDTH_RATIO) return false
        val gapPx = height * SIDE_GAP_RATIO
        var right = Float.NEGATIVE_INFINITY
        for (stroke in strokes) {
            if (right > Float.NEGATIVE_INFINITY && stroke.minX() - right > gapPx) return true
            right = maxOf(right, stroke.maxX())
        }
        return false
    }

    private fun inkHeight(strokes: List<InkStroke>): Float =
        (HandwritingInk.boundsOf(strokes)?.height ?: 0f).coerceAtLeast(1f)

    /** 问一次识别，带缓存与预算；预算用完就抛，让调用方退回整段。 */
    private suspend fun ask(
        strokes: List<InkStroke>,
        start: Int,
        end: Int,
        predict: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
    ): List<HandwritingCandidate> {
        val key = start * 1000 + end
        cache[key]?.let { return it }
        if (probes >= probeBudget) throw IllegalStateException("识别预算用完")
        probes++
        val result = predict(strokes.subList(start, end))
        cache[key] = result
        return result
    }

    /** 缓存的段分数，取不到时算 0（只用于「有没有一段认不准」这个判断）。 */
    private fun cachedScore(start: Int, end: Int): Float =
        cache[start * 1000 + end]?.firstOrNull()?.score ?: 0f

    /** 相邻两笔的间隔，按设置里的停笔时长归一到识别器的 500ms 判据上。 */
    private fun normalizedGaps(strokes: List<InkStroke>, pauseMs: Long): List<Long> {
        val scale = pauseMs.coerceAtLeast(1L)
        return (0 until strokes.size).map { index ->
            if (index == 0) {
                0L
            } else {
                val gap = (strokes[index].startTimeMs - strokes[index - 1].endTimeMs).coerceAtLeast(0L)
                gap * GAP_SPLIT_MS / scale
            }
        }
    }

    /** 有没有换字停顿：样本少用绝对值，样本多按中位数的两倍（匀速慢写不会因为字内间隔被拆开）。 */
    private fun hasPauseBoundary(gaps: List<Long>): Boolean = pauseThreshold(gaps) != null

    /** 换字停顿的阈值；判不出换字时给 null。 */
    private fun pauseThreshold(gaps: List<Long>): Long? {
        val inner = gaps.drop(1)
        if (inner.isEmpty()) return null
        val threshold = if (inner.size < 3) {
            GAP_SPLIT_FALLBACK_MS
        } else {
            maxOf(inner.sorted()[inner.size / 2] * 5 / 2, GAP_PAUSE_MIN_MS)
        }
        return threshold.takeIf { inner.any { gap -> gap >= it } }
    }

    /** 笔间间隔对切分的影响：停得久更像换字，连着写更像同一个字。 */
    private fun gapBias(gap: Long): Float = when {
        gap >= GAP_SPLIT_MS -> GAP_SPLIT_BONUS
        gap <= GAP_JOIN_MS -> GAP_JOIN_MALUS
        else -> 0f
    }

    private fun scoreOf(candidates: List<HandwritingCandidate>): Float =
        candidates.firstOrNull { it.text.isNotBlank() }?.score ?: 0f

    private companion object {
        const val MAX_SEGMENTS = 5
        const val MAX_STROKES_PER_SEGMENT = 20
        const val MERGED_CHAR_MIN_SCORE = 0.35f
        const val MERGE_KEEP_RATIO = 0.8f
        const val SEGMENT_PENALTY = 0.02f
        const val GAP_SPLIT_MS = 500L
        const val GAP_JOIN_MS = 150L
        const val GAP_SPLIT_BONUS = 0.15f
        const val GAP_JOIN_MALUS = -0.08f
        const val GAP_SPLIT_FALLBACK_MS = 500L
        const val GAP_PAUSE_MIN_MS = 400L
        /** 整段宽高比超过这个值就认为「写得比一个字宽」，多半是并排两个字。 */
        const val SIDE_WIDTH_RATIO = 1.45f
        /** 相邻两块之间的横向空隙超过整段高度的这个比例算并排。 */
        const val SIDE_GAP_RATIO = 0.22f
        /** 叠写回跳的最小归一间隔与向上跳回高度比例。 */
        const val OVERLAP_RETURN_GAP_MS = 220L
        const val OVERLAP_RETURN_RATIO = 0.38f
        /** 笔数超过这个值就不再枚举切点，直接按停顿切块。 */
        const val DP_MAX_STROKES = 14
        /** 一次切分最多问多少次识别。 */
        const val PROBE_BUDGET = 60
        /** Beam-K Viterbi 宽度与每段保留候选数。 */
        const val BEAM_K = 3
        const val BEAM_PER_SEG = 2
        const val BEAM_COHERENCE_SCALE = 0.08f
        const val BEAM_LM_WEIGHT = 0.03f
    }
}

/** 这一笔最左边的 x。 */
private fun InkStroke.minX(): Float = points.minOf { it.x }

/** 这一笔最右边的 x。 */
private fun InkStroke.maxX(): Float = points.maxOf { it.x }

/** 这一笔的平均 y。 */
private fun InkStroke.meanY(): Float =
    if (points.isEmpty()) 0f else points.sumOf { it.y.toDouble() }.toFloat() / points.size
