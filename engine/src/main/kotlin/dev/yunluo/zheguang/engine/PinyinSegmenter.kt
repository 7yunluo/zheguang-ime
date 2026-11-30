// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables
import kotlin.math.ln
import kotlin.math.min

/** 全拼音节切分器，按音节词频给切分打分。 */
class PinyinSegmenter(
    syllables: Collection<String> = Syllables.ALL,
    weights: Map<String, Double> = emptyMap(),
) {

    /** 一种切分结果。 */
    data class Segmentation(val syllables: List<String>, val score: Double)

    /** 音节边界切分结果：[syllables] 覆盖最长可切前缀，[rest] 是切不动的剩余输入。 */
    data class Split(val syllables: List<String>, val rest: String)

    private val syllableSet: Set<String> = syllables.toHashSet()
    private val maxLength: Int = syllables.maxOfOrNull { it.length } ?: 0
    private val weight: Map<String, Double> = syllables.associateWith { syllable ->
        ln((weights[syllable] ?: 0.0) + 1.0) - 12.5
    }

    /** 切分整个拼音串，无法完整切分时返回 null。 */
    fun segment(input: String): List<String>? =
        segmentAll(input, 1).firstOrNull()?.syllables

    /** 返回得分最高的若干种完整切分。 */
    fun segmentAll(input: String, limit: Int = 8): List<Segmentation> {
        if (input.isEmpty() || limit <= 0) return emptyList()
        val best = Array(input.length + 1) { mutableListOf<Segmentation>() }
        best[0].add(Segmentation(emptyList(), 0.0))
        for (index in 0 until input.length) {
            prune(best[index], limit * 4)
            if (best[index].isEmpty()) continue
            val maxTake = min(maxLength, input.length - index)
            for (length in 1..maxTake) {
                val syllable = input.substring(index, index + length)
                if (syllable !in syllableSet) continue
                val syllableScore = weight[syllable] ?: -20.0
                for (base in best[index]) {
                    best[index + length].add(
                        Segmentation(base.syllables + syllable, base.score + syllableScore),
                    )
                }
            }
        }
        prune(best[input.length], limit)
        return best[input.length]
    }

    /**
     * 按音节边界切分，回溯匹配、优先取长音节；前面匹配错了会退回来重切。
     * [Split.rest] 为空表示整串切满了。
     */
    fun split(input: String): Split {
        val reachable = BooleanArray(input.length + 1)
        reachable[0] = true
        for (index in input.indices) {
            if (!reachable[index]) continue
            for (length in 1..min(maxLength, input.length - index)) {
                if (input.substring(index, index + length) in syllableSet) reachable[index + length] = true
            }
        }
        // 最长可切前缀的末尾位置
        var end = input.length
        while (end > 0 && !reachable[end]) end--
        val can = BooleanArray(end + 1)
        val take = IntArray(end + 1)
        can[end] = true
        for (index in end - 1 downTo 0) {
            for (length in min(maxLength, end - index) downTo 1) {
                if (!can[index + length]) continue
                if (input.substring(index, index + length) !in syllableSet) continue
                can[index] = true
                take[index] = length
                break
            }
        }
        val syllables = ArrayList<String>(4)
        var index = 0
        while (take[index] != 0) {
            val length = take[index]
            syllables.add(input.substring(index, index + length))
            index += length
        }
        return Split(syllables, input.substring(end))
    }

    private fun prune(list: MutableList<Segmentation>, limit: Int) {
        if (list.size <= limit) return
        list.sortWith(
            compareByDescending<Segmentation> { it.score }
                .thenBy { it.syllables.size },
        )
        val seen = HashSet<String>()
        val kept = ArrayList<Segmentation>(limit)
        for (item in list) {
            if (seen.add(item.syllables.joinToString(" "))) {
                kept.add(item)
                if (kept.size == limit) break
            }
        }
        list.clear()
        list.addAll(kept)
    }

    companion object {
        /** 只用音节表、不带词频权重的切分器，供只判音节边界的调用方共用。 */
        internal val DEFAULT = PinyinSegmenter()

        /** 26 键全拼切分器（含 j/q/x/y+v）。 */
        internal val FULL_PINYIN = PinyinSegmenter(Syllables.FULL_PINYIN_ALL)
    }
}
