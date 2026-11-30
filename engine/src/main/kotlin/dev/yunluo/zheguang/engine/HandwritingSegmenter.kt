// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.HandwritingInk
import dev.yunluo.zheguang.core.InkStroke

/**
 * 把一板笔迹切成几个字。
 *
 * 先用「一个字」的先验：整段能认成一个像样的字就当一个字，认不成才找切点；中间有明显停顿的
 * 地方先切开，再逐对判断「是不是一个字被写成了两段」并合回去。
 */
object HandwritingSegmenter {

    /** 一次最多切几个字。 */
    const val MAX_SEGMENTS = 4

    /** 整段当作一个字时，首选概率低于这个值就认为「不止一个字」。 */
    const val SINGLE_CHAR_SCORE = 0.5f

    /** 相邻两笔的横向空隙超过整段高度的这个比例就算换字（两个字并排写时用）。 */
    const val SIDE_GAP_RATIO = 0.35f

    /** 切出来的两段横向重叠超过这个比例就认为还是同一个字（一个字内部笔画本来就重叠）。 */
    const val SEGMENT_OVERLAP_RATIO = 0.15f

    /** 切开后每一半的首选概率至少要这么高，否则宁可当一个字。 */
    const val SPLIT_MIN_SCORE = 0.2f

    /** 合并后首选不低于「两段中较高那个」的这个比例，就把两段合回一个字。 */
    const val MERGE_KEEP_RATIO = 0.8f

    /** 间隔小于这个值一定算同一个字。 */
    const val GAP_JOIN_MS = 250L

    /** 间隔样本太少时用的绝对切分阈值。 */
    const val GAP_SPLIT_FALLBACK_MS = 500L

    /**
     * 切分一板笔迹。
     *
     * [predict] 把一段笔迹认成候选表（按概率从高到低）；返回每段的候选，按书写顺序。
     */
    suspend fun segment(
        strokes: List<InkStroke>,
        pauseMs: Long,
        predict: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
    ): List<List<HandwritingCandidate>> {
        if (strokes.isEmpty()) return emptyList()
        val whole = predict(strokes)
        if (strokes.size == 1) return listOf(whole)
        // 先验：整段能认成一个像样的字就不切，中间有没有停顿都一样 ——
        // 一个写得慢的字，笔画之间本来就会超过停笔时长，而它的两半往往各自也能认成子字
        if (whole.topScore() >= SINGLE_CHAR_SCORE) return listOf(whole)
        val blocks = splitByGap(strokes, pauseMs)
        if (blocks.size == 1) return bestSplit(strokes, predict) ?: listOf(whole)
        return mergeBlocks(blocks, predict)
    }

    /** 按显著停顿把笔迹切成几块；没有显著停顿时返回整段一块。 */
    fun splitByGap(strokes: List<InkStroke>, pauseMs: Long): List<List<InkStroke>> {
        if (strokes.size < 2) return listOf(strokes)
        val gaps = gapsOf(strokes)
        val threshold = splitThreshold(gaps, pauseMs)
        val sideGap = (HandwritingInk.boundsOf(strokes)?.height ?: 0f) * SIDE_GAP_RATIO
        val blocks = ArrayList<List<InkStroke>>()
        var current = ArrayList<InkStroke>()
        var blockRight = Float.NEGATIVE_INFINITY
        for ((index, stroke) in strokes.withIndex()) {
            if (current.isNotEmpty()) {
                val timeBreak = gaps[index - 1] >= threshold
                val spaceBreak = sideGap > 0f && stroke.minX() - blockRight > sideGap
                if (timeBreak || spaceBreak) {
                    blocks += current
                    current = ArrayList()
                    blockRight = Float.NEGATIVE_INFINITY
                }
            }
            current += stroke
            blockRight = maxOf(blockRight, stroke.maxX())
        }
        if (current.isNotEmpty()) blocks += current
        val merged = mergeOverlapping(blocks)
        return if (merged.size > MAX_SEGMENTS) listOf(strokes) else merged
    }

    /**
     * 横向重叠的两块并回一段。
     *
     * 一个字内部的笔画本来就互相重叠，只有「后一块整体在前一块右边」才可能是下一个字；
     * 靠这个挡住「一个字被写成丁 + 刃 这种两段」。
     */
    private fun mergeOverlapping(blocks: List<List<InkStroke>>): List<List<InkStroke>> {
        if (blocks.size < 2) return blocks
        val result = ArrayList<List<InkStroke>>()
        var current = ArrayList(blocks.first())
        for (index in 1 until blocks.size) {
            if (horizontallySeparated(current, blocks[index])) {
                result += current
                current = ArrayList(blocks[index])
            } else {
                current += blocks[index]
            }
        }
        result += current
        return result
    }

    /** 后一块是不是整体落在前一块右边（允许一点点重叠）。 */
    private fun horizontallySeparated(left: List<InkStroke>, right: List<InkStroke>): Boolean {
        val leftRight = left.maxOf { stroke -> stroke.maxX() }
        val rightLeft = right.minOf { stroke -> stroke.minX() }
        val leftLeft = left.minOf { stroke -> stroke.minX() }
        val rightRight = right.maxOf { stroke -> stroke.maxX() }
        val overlap = minOf(leftRight, rightRight) - maxOf(leftLeft, rightLeft)
        val narrower = minOf(leftRight - leftLeft, rightRight - rightLeft).coerceAtLeast(1f)
        return overlap < narrower * SEGMENT_OVERLAP_RATIO
    }

    /** 相邻两笔之间的间隔，单位毫秒。 */
    fun gapsOf(strokes: List<InkStroke>): List<Long> =
        (1 until strokes.size).map { index ->
            (strokes[index].startTimeMs - strokes[index - 1].endTimeMs).coerceAtLeast(0L)
        }

    /** 换字停顿时长：样本少时用绝对值，样本多时按中位数的两倍。 */
    private fun splitThreshold(gaps: List<Long>, pauseMs: Long): Long {
        val floor = pauseMs.coerceAtLeast(GAP_JOIN_MS)
        if (gaps.size < 3) return maxOf(GAP_SPLIT_FALLBACK_MS, floor)
        val sorted = gaps.sorted()
        val median = sorted[sorted.size / 2]
        return maxOf(median * 2, GAP_JOIN_MS, floor)
    }

    /** 没有明显停顿时找最好的一个切点，两半都像字才切。 */
    private suspend fun bestSplit(
        strokes: List<InkStroke>,
        predict: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
    ): List<List<HandwritingCandidate>>? {
        val wholeScore = predict(strokes).topScore()
        var best: List<List<HandwritingCandidate>>? = null
        // 切开后的两半都要明显比整段更像字，才认为真的是两个字
        var bestScore = maxOf(SPLIT_MIN_SCORE, wholeScore)
        for (cut in 1 until strokes.size) {
            val leftStrokes = strokes.subList(0, cut)
            val rightStrokes = strokes.subList(cut, strokes.size)
            // 一个字内部的笔画互相重叠，切点两边必须横向错开才可能是两个字
            if (!horizontallySeparated(leftStrokes, rightStrokes)) continue
            val left = predict(leftStrokes)
            val right = predict(rightStrokes)
            val score = minOf(left.topScore(), right.topScore())
            if (score > bestScore) {
                bestScore = score
                best = listOf(left, right)
            }
        }
        return best
    }

    /** 逐对判断相邻两块是不是同一个字被写成了两段，是就合回去。 */
    private suspend fun mergeBlocks(
        blocks: List<List<InkStroke>>,
        predict: suspend (List<InkStroke>) -> List<HandwritingCandidate>,
    ): List<List<HandwritingCandidate>> {
        val groups = ArrayList(blocks)
        val known = ArrayList<List<HandwritingCandidate>>(blocks.size)
        for (block in blocks) known += predict(block)
        var index = 0
        while (index < known.size - 1) {
            val merged = predict(groups[index] + groups[index + 1])
            val parts = maxOf(known[index].topScore(), known[index + 1].topScore())
            if (merged.topScore() >= parts * MERGE_KEEP_RATIO) {
                groups[index] = groups[index] + groups[index + 1]
                groups.removeAt(index + 1)
                known[index] = merged
                known.removeAt(index + 1)
            } else {
                index++
            }
        }
        return known
    }

    private fun List<HandwritingCandidate>.topScore(): Float =
        firstOrNull { it.text.isNotBlank() }?.score ?: 0f
}

/** 这一笔最左边的 x。 */
private fun InkStroke.minX(): Float = points.minOf { it.x }

/** 这一笔最右边的 x。 */
private fun InkStroke.maxX(): Float = points.maxOf { it.x }
