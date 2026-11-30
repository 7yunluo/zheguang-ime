// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.InkStroke

/**
 * 同一份笔迹的几种笔序写法。
 *
 * 模型是按自然笔顺训练的，倒笔写出来识别率会掉得很厉害；把笔序换几种写法各认一次、再把候选按概率
 * 合起来，倒笔也能出对的字。第一个永远是原序，融合时它不降权。
 */
object HandwritingVariants {

    /**
     * 原序在前，后面依次是：
     * - 整体笔画倒序、单笔反向、全倒序；
     * - 偏旁倒装归位（先写右/下偏旁再写左/上偏旁时，把后写的那块移到前面）；
     * - 倒插笔归位（漏了一笔最后补上时，按空间阅读顺序插回原本的位置）。
     * 与前面重复的自动去重。
     */
    fun of(strokes: List<InkStroke>): List<List<InkStroke>> {
        val usable = strokes.filter { !it.isEmpty }
        if (usable.isEmpty()) return emptyList()
        val variants = ArrayList<List<InkStroke>>()
        variants += usable
        addUnique(variants, usable.reversed())
        addUnique(variants, usable.map(::reversePoints))
        addUnique(variants, usable.reversed().map(::reversePoints))
        if (usable.size >= 3) {
            swapRadicalBlocks(usable)?.let { addUnique(variants, it) }
            restoreInsertedStroke(usable)?.let { addUnique(variants, it) }
        }
        return variants
    }

    /**
     * 偏旁倒装归位：若存在切点 k，使得后半段 [k..n) 的重心明显落在前半段 [0..k) 的左边或上边，
     * 说明用户先写了右/下部件、后写了左/上部件，把两块对调还原成标准笔顺。
     */
    internal fun swapRadicalBlocks(strokes: List<InkStroke>): List<InkStroke>? {
        if (strokes.size < 3) return null
        var bestSplit = -1
        var bestDelta = 0f
        for (k in 1 until strokes.size) {
            val (ax, ay) = centerOf(strokes.subList(0, k))
            val (bx, by) = centerOf(strokes.subList(k, strokes.size))
            val delta = (ax - bx) + 0.8f * (ay - by)
            if (delta > bestDelta) {
                bestDelta = delta
                bestSplit = k
            }
        }
        if (bestSplit < 0) return null
        return strokes.subList(bestSplit, strokes.size) + strokes.subList(0, bestSplit)
    }

    /**
     * 倒插笔归位：最后一笔如果在空间上属于更靠上/靠左的位置（漏写后补），把它插回对应的笔画位置。
     */
    internal fun restoreInsertedStroke(strokes: List<InkStroke>): List<InkStroke>? {
        if (strokes.size < 3) return null
        val last = strokes.last()
        val lastKey = readingKey(last)
        for (pos in 0 until strokes.lastIndex) {
            if (lastKey < readingKey(strokes[pos])) {
                return strokes.subList(0, pos) + listOf(last) + strokes.subList(pos, strokes.lastIndex)
            }
        }
        return null
    }

    private fun centerOf(strokes: List<InkStroke>): Pair<Float, Float> {
        var sumX = 0f
        var sumY = 0f
        var count = 0
        for (stroke in strokes) {
            for (point in stroke.points) {
                sumX += point.x
                sumY += point.y
                count++
            }
        }
        if (count == 0) return 0f to 0f
        return (sumX / count) to (sumY / count)
    }

    private fun readingKey(stroke: InkStroke): Float {
        val pts = stroke.points
        if (pts.isEmpty()) return 0f
        val cx = pts.sumOf { it.x.toDouble() }.toFloat() / pts.size
        val cy = pts.sumOf { it.y.toDouble() }.toFloat() / pts.size
        return cy + 0.7f * cx
    }

    private fun reversePoints(stroke: InkStroke): InkStroke = InkStroke(stroke.points.asReversed())

    private fun addUnique(target: MutableList<List<InkStroke>>, candidate: List<InkStroke>) {
        if (target.any { it == candidate }) return
        target += candidate
    }
}
