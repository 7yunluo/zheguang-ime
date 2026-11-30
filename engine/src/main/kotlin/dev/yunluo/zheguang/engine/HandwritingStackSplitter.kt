// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.HandwritingInk
import dev.yunluo.zheguang.core.InkBounds
import dev.yunluo.zheguang.core.InkStroke
import kotlin.math.max
import kotlin.math.min

/** 叠字切分命中：前 [splitAt] 笔独立成一个已完成的字，其余笔画留作当前字。 */
data class StackSplitResult(
    val splitAt: Int,
    val prefixCandidates: List<HandwritingCandidate>,
)

/**
 * 连续叠字输入切分器（纯 Kotlin，可注入假识别器单测）。
 *
 * 目标是在同一块书写区连续写多个字时，尽早识别出「前一个字已写完、后面是叠在上面写的新字」，
 * 同时用五道防误触门禁保住单个汉字不被拆碎：
 * 1. 整段本身像字（[wholeScore] >= 0.35）绝不拆；
 * 2. 前后两段在 X 与 Y 轴上必须有实质性二维重叠（挡掉左右/上下偏旁如「好」「你」「想」「章」）；
 * 3. 前后两段至少各 2 笔（挡掉 `百=一+白`、`千=丿+十`、`旦=日+一`、`太=大+丶`）；
 * 4. 切点处必须有节奏停顿或明显的起笔回跳（连贯顺手写的同一字不拆）；
 * 5. 前半段与后半段各自都像真字，且较低一方仍明显胜过合并整段（外框包小芯还会再抬高门槛，挡掉 `问`/`因`/`困`）。
 */
class HandwritingStackSplitter {

    private data class CandidateCut(
        val cut: Int,
        val priority: Float,
        val nestedEnclosure: Boolean,
        val gapMs: Long,
        val baselineGapMs: Long,
        val pauseSignal: Boolean,
        val jumpSignal: Boolean,
    )

    /** 纯几何与时间预检：当前笔迹里存不存在满足叠写重叠与停顿/回跳条件的候选切点（0ms 零推理）。 */
    fun hasCandidateCuts(strokes: List<InkStroke>): Boolean {
        val usable = strokes.filter { !it.isEmpty }
        if (usable.size < MIN_TOTAL_STROKES) return false
        val wholeBounds = HandwritingInk.boundsOf(usable) ?: return false
        return collectCandidateCuts(usable, wholeBounds).isNotEmpty()
    }

    /**
     * 在当前画板笔迹里寻找可切出的叠字前缀。
     *
     * [wholeScore] 与 [wholeText] 应当由调用方先对整段算好传入，避免重复推理。
     */
    suspend fun findSplit(
        strokes: List<InkStroke>,
        wholeScore: Float,
        wholeText: String = "",
        probe: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
    ): StackSplitResult? {
        val usable = strokes.filter { !it.isEmpty }
        if (usable.size < MIN_TOTAL_STROKES) return null
        if (wholeText.length >= 2) return null
        if (wholeScore >= WHOLE_CHAR_KEEP_SCORE && wholeText.isBlank()) return null

        val wholeBounds = HandwritingInk.boundsOf(usable) ?: return null
        val candidates = collectCandidateCuts(usable, wholeBounds)
        if (candidates.isEmpty()) return null

        var bestCut = -1
        var bestRank = Float.NEGATIVE_INFINITY
        var bestPrefix: List<HandwritingCandidate> = emptyList()

        for (candidate in candidates.take(MAX_CANDIDATE_CUTS)) {
            if (wholeScore >= WHOLE_CHAR_KEEP_SCORE && candidate.nestedEnclosure) continue
            val left = usable.subList(0, candidate.cut)
            val right = usable.subList(candidate.cut, usable.size)

            val leftResult = probe(left)
            val leftScore = topScore(leftResult)
            if (leftScore < MIN_LEFT_SCORE) continue
            val leftText = topText(leftResult)

            // 叠字前半已高分成形且叠入新笔画后整段仍报同一个字、置信度又没涨，说明后半是新字（如 你+好前2笔 仍报 你(0.87)）
            val sameCharOverlay = wholeText.isNotEmpty() &&
                wholeText == leftText &&
                !candidate.nestedEnclosure &&
                leftScore >= SAME_CHAR_MIN_LEFT_SCORE &&
                wholeScore <= leftScore + SAME_CHAR_MAX_GAIN

            if (wholeScore >= WHOLE_CHAR_KEEP_SCORE && !sameCharOverlay) continue

            val rightResult = probe(right)
            val rightScore = topScore(rightResult)

            val earlyCrashSplit = !candidate.nestedEnclosure &&
                leftScore >= EARLY_MIN_LEFT_SCORE &&
                (
                    sameCharOverlay ||
                        (wholeScore < EARLY_WHOLE_CRASH_SCORE &&
                            ((candidate.pauseSignal && candidate.gapMs >= EARLY_MIN_GAP_MS) || candidate.jumpSignal)) ||
                        (wholeScore < EARLY_LONG_PAUSE_WHOLE_CEILING &&
                            wholeScore <= leftScore * EARLY_DROP_RATIO &&
                            candidate.gapMs >= maxOf(EARLY_LONG_PAUSE_MS, (candidate.baselineGapMs * EARLY_LONG_PAUSE_RATIO).toLong()))
                )

            if (!earlyCrashSplit) {
                if (rightScore < MIN_RIGHT_SCORE) continue

                if (candidate.nestedEnclosure) {
                    if (wholeScore >= ENCLOSURE_WHOLE_CEILING) continue
                    if (leftScore < ENCLOSURE_MIN_LEFT_SCORE || rightScore < ENCLOSURE_MIN_RIGHT_SCORE) continue
                }

                val minPart = min(leftScore, rightScore)
                val avgPart = (leftScore + rightScore) * 0.5f
                val requiredMargin = if (wholeScore >= HIGH_WHOLE_THRESHOLD) STRONG_IMPROVEMENT else MIN_IMPROVEMENT
                if (minPart < wholeScore + requiredMargin || avgPart < MIN_AVG_SCORE) continue
            }

            val rank = if (earlyCrashSplit) {
                leftScore * 0.7f + candidate.priority * PRIORITY_WEIGHT
            } else {
                (leftScore + rightScore) * 0.5f + candidate.priority * PRIORITY_WEIGHT
            }
            if (rank > bestRank) {
                bestRank = rank
                bestCut = candidate.cut
                bestPrefix = leftResult
            }
        }

        if (bestCut <= 0) return null
        return StackSplitResult(bestCut, bestPrefix)
    }

    /**
     * 在最终停笔时把可能攒在一起的多段叠字依次切开（供整批结算兜底）。
     *
     * 如果整段本身已像一个单字，或者只剩一段，直接返回单元素列表。
     */
    suspend fun splitChain(
        strokes: List<InkStroke>,
        firstWholeScore: Float? = null,
        firstWholeText: String = "",
        probe: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
    ): List<List<InkStroke>> {
        val usable = strokes.filter { !it.isEmpty }
        if (usable.size < MIN_TOTAL_STROKES) return if (usable.isEmpty()) emptyList() else listOf(usable)

        val result = ArrayList<List<InkStroke>>()
        var offset = 0
        var first = true
        while (usable.size - offset >= MIN_TOTAL_STROKES) {
            val window = usable.subList(offset, usable.size)
            val whole = if (first && firstWholeScore != null) {
                emptyList()
            } else {
                probe(window)
            }
            val score = if (first && firstWholeScore != null) firstWholeScore else topScore(whole)
            val text = if (first && firstWholeScore != null) firstWholeText else topText(whole)
            first = false

            if (text.length >= 2 || score >= WHOLE_CHAR_KEEP_SCORE) break

            val split = findSplit(window, score, text, probe)
                ?: findPrefixSplit(window, probe)
                ?: break

            result += window.subList(0, split.splitAt).toList()
            offset += split.splitAt
            if (result.size >= MAX_CHAIN_CHARS - 1) break
        }
        if (offset < usable.size) {
            result += usable.subList(offset, usable.size).toList()
        }
        return result
    }

    /** 若末尾攒了 3 个以上叠字导致右半仍像乱码，从左往右按合理前缀长度找第一刀。 */
    private suspend fun findPrefixSplit(
        window: List<InkStroke>,
        probe: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
    ): StackSplitResult? {
        if (window.size < MIN_TOTAL_STROKES + MIN_RIGHT_STROKES) return null
        val wholeBounds = HandwritingInk.boundsOf(window) ?: return null
        val prefixCuts = collectCandidateCuts(window, wholeBounds)
        if (prefixCuts.isEmpty()) return null

        // 只试到足以包含前两字的前缀长度，防止对单字反复探测
        for (end in (MIN_TOTAL_STROKES + 1) until window.size) {
            val sub = window.subList(0, end)
            val subBounds = HandwritingInk.boundsOf(sub) ?: continue
            if (collectCandidateCuts(sub, subBounds).isEmpty()) continue
            val subWhole = probe(sub)
            val split = findSplit(sub, topScore(subWhole), topText(subWhole), probe)
            if (split != null) return split
        }
        return null
    }

    private fun collectCandidateCuts(
        strokes: List<InkStroke>,
        wholeBounds: InkBounds,
    ): List<CandidateCut> {
        val n = strokes.size
        val candidates = ArrayList<CandidateCut>()
        val allGaps = LongArray(n - 1) { index ->
            (strokes[index + 1].startTimeMs - strokes[index].endTimeMs).coerceAtLeast(0L)
        }
        val wholeW = wholeBounds.width.coerceAtLeast(1f)
        val wholeH = wholeBounds.height.coerceAtLeast(1f)

        for (cut in MIN_LEFT_STROKES..(n - MIN_RIGHT_STROKES)) {
            val left = strokes.subList(0, cut)
            val right = strokes.subList(cut, n)
            val leftBounds = HandwritingInk.boundsOf(left) ?: continue
            val rightBounds = HandwritingInk.boundsOf(right) ?: continue

            val overlap = overlapMetrics(leftBounds, rightBounds)
            if (overlap.xRatio < MIN_AXIS_OVERLAP ||
                overlap.yRatio < MIN_AXIS_OVERLAP ||
                overlap.containment < MIN_CONTAINMENT
            ) {
                continue
            }

            // 右半的起手前 2 笔自身也必须叠在左半上，防止「左偏旁 + 右偏旁 + 下一字回跳」把右偏旁和下一字混成一团误拆合体字
            val rightHeadEnd = min(n, cut + MIN_RIGHT_STROKES)
            val rightHeadBounds = HandwritingInk.boundsOf(strokes.subList(cut, rightHeadEnd)) ?: continue
            val headOverlap = overlapMetrics(leftBounds, rightHeadBounds)
            if (headOverlap.xRatio < MIN_HEAD_AXIS_OVERLAP || headOverlap.yRatio < MIN_HEAD_AXIS_OVERLAP) {
                continue
            }

            val gap = allGaps[cut - 1]
            val baseline = medianExcluding(allGaps, cut - 1)
            val pauseSignal = gap >= maxOf(MIN_PAUSE_GAP_MS, (baseline * PAUSE_GAP_RATIO).toLong())

            val prevEnd = strokes[cut - 1].points.last()
            val nextStart = strokes[cut].points.first()
            val upJump = (prevEnd.y - nextStart.y) / wholeH
            val leftJump = (prevEnd.x - nextStart.x) / wholeW
            val straightJump = gap >= maxOf(MIN_FAST_GAP_MS, (baseline * JUMP_GAP_RATIO).toLong()) &&
                (upJump >= JUMP_UP_RATIO || (upJump >= DIAG_JUMP_UP_RATIO && leftJump >= DIAG_JUMP_LEFT_RATIO))
            val diagReturn = gap >= maxOf(MIN_DIAG_GAP_MS, (baseline * DIAG_GAP_RATIO).toLong()) &&
                upJump >= STRONG_DIAG_UP_RATIO &&
                leftJump >= STRONG_DIAG_LEFT_RATIO
            val jumpSignal = straightJump || diagReturn

            if (!pauseSignal && !jumpSignal) continue

            val nested = isNestedEnclosure(leftBounds, rightBounds, left.size, wholeW, wholeH)
            if (nested) {
                val strongPause = gap >= maxOf(ENCLOSURE_PAUSE_MS, (baseline * ENCLOSURE_GAP_RATIO).toLong())
                if (!strongPause || right.size < ENCLOSURE_MIN_RIGHT_STROKES) continue
            }

            val gapBonus = (gap.toFloat() / maxOf(baseline, MIN_PAUSE_GAP_MS)).coerceAtMost(2.5f)
            val jumpBonus = (upJump.coerceAtLeast(0f) + leftJump.coerceAtLeast(0f) * 0.5f).coerceAtMost(1.5f)
            val priority = overlap.containment + gapBonus * 0.4f + jumpBonus * 0.4f

            candidates += CandidateCut(
                cut = cut,
                priority = priority,
                nestedEnclosure = nested,
                gapMs = gap,
                baselineGapMs = baseline,
                pauseSignal = pauseSignal,
                jumpSignal = jumpSignal,
            )
        }
        return candidates.sortedByDescending { it.priority }
    }

    private data class OverlapMetrics(
        val xRatio: Float,
        val yRatio: Float,
        val containment: Float,
    )

    private fun overlapMetrics(a: InkBounds, b: InkBounds): OverlapMetrics {
        val xOverlap = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f)
        val yOverlap = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f)
        val aW = a.width.coerceAtLeast(1f)
        val bW = b.width.coerceAtLeast(1f)
        val aH = a.height.coerceAtLeast(1f)
        val bH = b.height.coerceAtLeast(1f)
        val xRatio = xOverlap / min(aW, bW)
        val yRatio = yOverlap / min(aH, bH)
        val interArea = xOverlap * yOverlap
        val minArea = min(aW * aH, bW * bH).coerceAtLeast(1f)
        return OverlapMetrics(xRatio, yRatio, interArea / minArea)
    }

    /** 右半明显小一圈且完全落进左半内部（像在「门」「口」里面写内芯），提高门槛防误切。 */
    private fun isNestedEnclosure(
        outer: InkBounds,
        inner: InkBounds,
        outerStrokes: Int,
        wholeW: Float,
        wholeH: Float,
    ): Boolean {
        if (outerStrokes > ENCLOSURE_MAX_OUTER_STROKES) return false
        val marginX = wholeW * ENCLOSURE_MARGIN_RATIO
        val marginY = wholeH * ENCLOSURE_MARGIN_RATIO
        val inside = inner.left >= outer.left - marginX &&
            inner.right <= outer.right + marginX &&
            inner.top >= outer.top - marginY &&
            inner.bottom <= outer.bottom + marginY
        if (!inside) return false
        return inner.width < outer.width * ENCLOSURE_SIZE_RATIO &&
            inner.height < outer.height * ENCLOSURE_SIZE_RATIO
    }

    private fun medianExcluding(gaps: LongArray, excludeIndex: Int): Long {
        if (gaps.size <= 1) return 0L
        val others = LongArray(gaps.size - 1)
        var cursor = 0
        for (i in gaps.indices) {
            if (i == excludeIndex) continue
            others[cursor++] = gaps[i]
        }
        others.sort()
        return others[others.size / 2]
    }

    private fun topScore(candidates: List<HandwritingCandidate>): Float =
        candidates.firstOrNull { it.text.isNotBlank() }?.score ?: 0f

    private fun topText(candidates: List<HandwritingCandidate>): String =
        candidates.firstOrNull { it.text.isNotBlank() }?.text.orEmpty()

    companion object {
        const val MIN_LEFT_STROKES = 2
        const val MIN_RIGHT_STROKES = 2
        const val MIN_TOTAL_STROKES = MIN_LEFT_STROKES + MIN_RIGHT_STROKES

        /** 整段首选分不低于这个值时，直接认定为一个完整的字，不拆。 */
        const val WHOLE_CHAR_KEEP_SCORE = 0.62f

        private const val HIGH_WHOLE_THRESHOLD = 0.35f
        private const val MIN_AXIS_OVERLAP = 0.38f
        private const val MIN_HEAD_AXIS_OVERLAP = 0.30f
        private const val MIN_CONTAINMENT = 0.35f

        private const val EARLY_MIN_LEFT_SCORE = 0.65f
        private const val EARLY_WHOLE_CRASH_SCORE = 0.22f
        private const val EARLY_MIN_GAP_MS = 220L
        private const val EARLY_LONG_PAUSE_MS = 340L
        private const val EARLY_LONG_PAUSE_RATIO = 2.1f
        private const val EARLY_LONG_PAUSE_WHOLE_CEILING = 0.42f
        private const val EARLY_DROP_RATIO = 0.50f

        private const val MIN_PAUSE_GAP_MS = 200L
        private const val PAUSE_GAP_RATIO = 1.7f
        private const val MIN_FAST_GAP_MS = 110L
        private const val JUMP_GAP_RATIO = 1.3f
        private const val JUMP_UP_RATIO = 0.35f
        private const val DIAG_JUMP_UP_RATIO = 0.20f
        private const val DIAG_JUMP_LEFT_RATIO = 0.25f
        private const val MIN_DIAG_GAP_MS = 100L
        private const val DIAG_GAP_RATIO = 1.15f
        private const val STRONG_DIAG_UP_RATIO = 0.30f
        private const val STRONG_DIAG_LEFT_RATIO = 0.35f

        private const val SAME_CHAR_MIN_LEFT_SCORE = 0.75f
        private const val SAME_CHAR_MAX_GAIN = 0.05f

        private const val ENCLOSURE_MAX_OUTER_STROKES = 3
        private const val ENCLOSURE_MARGIN_RATIO = 0.05f
        private const val ENCLOSURE_SIZE_RATIO = 0.65f
        private const val ENCLOSURE_PAUSE_MS = 320L
        private const val ENCLOSURE_GAP_RATIO = 2.5f
        private const val ENCLOSURE_MIN_RIGHT_STROKES = 3
        private const val ENCLOSURE_WHOLE_CEILING = 0.15f
        private const val ENCLOSURE_MIN_LEFT_SCORE = 0.65f
        private const val ENCLOSURE_MIN_RIGHT_SCORE = 0.60f

        private const val MIN_LEFT_SCORE = 0.42f
        private const val MIN_RIGHT_SCORE = 0.38f
        private const val MIN_IMPROVEMENT = 0.18f
        private const val STRONG_IMPROVEMENT = 0.22f
        private const val MIN_AVG_SCORE = 0.48f
        private const val PRIORITY_WEIGHT = 0.05f

        private const val MAX_CANDIDATE_CUTS = 3
        private const val MAX_CHAIN_CHARS = 8
    }
}
