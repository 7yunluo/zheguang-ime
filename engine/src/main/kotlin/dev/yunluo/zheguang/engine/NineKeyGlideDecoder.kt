// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AnalyzedGlideTrail
import dev.yunluo.zheguang.core.GlideTrail
import dev.yunluo.zheguang.core.Syllables
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max

/**
 * 九键拼音滑行输入解码器。
 *
 * 在 2..9 八颗数字键构成的音节数字码 Trie 上做束搜索。
 * 由于九键单颗键包含 3~4 个字母，音节内部和跨音节经常出现连续相同数字
 * （如 `zhong`=`94664` 的 `66`、`shi`=`744` 的 `44`、`nong`=`6664` 的 `666`、`women`=`96636` 的 `66`），
 * 解码器在每个轨迹锚点处允许沿 Trie 连续消费 1~3 位相同数字，结合 [SyllableBigram] 与词级词频选出最优数字串。
 */
object NineKeyGlideDecoder {

    /** 默认最多产出的九键数字编码变体数。 */
    const val DEFAULT_LIMIT = 5

    private const val BEAM_WIDTH = 44
    private const val BIGRAM_REF_MAX = 12.0

    private val SINGLE_LETTER_SYLLABLES = setOf("a", "e", "o")

    private val VALID_SYLLABLES: List<String> = Syllables.ALL
        .distinct()
        .filter { it.length >= 2 || it in SINGLE_LETTER_SYLLABLES }

    private class DigitTrieNode {
        val children = IntArray(8) { -1 } // '2'..'9' -> 0..7
        val syllables = ArrayList<String>(4)
        var depth: Int = 0
    }

    private val nodes: List<DigitTrieNode>

    init {
        val list = ArrayList<DigitTrieNode>(512)
        list.add(DigitTrieNode())
        for (syllable in VALID_SYLLABLES) {
            val digits = NineKeySyllables.code(syllable)
            if (digits.isEmpty() || digits.any { it !in '2'..'9' }) continue
            var cur = 0
            for (i in digits.indices) {
                val idx = digits[i] - '2'
                var next = list[cur].children[idx]
                if (next < 0) {
                    next = list.size
                    val created = DigitTrieNode()
                    created.depth = i + 1
                    list.add(created)
                    list[cur].children[idx] = next
                }
                cur = next
            }
            if (syllable !in list[cur].syllables) {
                list[cur].syllables.add(syllable)
            }
        }
        nodes = list
    }

    private data class BeamState(
        val node: Int,
        val digits: String,
        val syllables: List<String>,
        val lastSyllable: String?,
        val cost: Double,
    )

    /**
     * 解码九键滑行轨迹，返回 `2..9` 数字码构成的 [InputVariant] 列表。
     */
    fun decode(
        trail: AnalyzedGlideTrail,
        weightOf: (String) -> Int = { 0 },
        limit: Int = DEFAULT_LIMIT,
    ): List<InputVariant> {
        val anchors = trail.anchors
        if (anchors.isEmpty() || limit <= 0) return emptyList()

        var beam = listOf(
            BeamState(
                node = 0,
                digits = "",
                syllables = emptyList(),
                lastSyllable = null,
                cost = 0.0,
            ),
        )

        for (i in anchors.indices) {
            val anchor = anchors[i]
            val isStart = i == 0
            val isEnd = i == anchors.lastIndex
            val nextStates = HashMap<String, BeamState>(BEAM_WIDTH * 4)

            fun push(state: BeamState) {
                val key = "${state.node}|${state.digits}|${state.lastSyllable.orEmpty()}"
                val prev = nextStates[key]
                if (prev == null || state.cost < prev.cost) {
                    nextStates[key] = state
                }
            }

            for (state in beam) {
                // 1. 中间锚点允许跳过（九键键面大，跨行/跨列必经中间格）
                if (!isStart && !isEnd) {
                    val skipPenalty = if (anchor.corner) {
                        1.75 * anchor.weight
                    } else {
                        0.02
                    }
                    push(state.copy(cost = state.cost + skipPenalty))
                }

                // 2. 消费当前锚点上的候选数字键（允许在同一键上展开 1..3 位相同数字）
                for (hit in anchor.hits) {
                    val d = hit.code
                    val dIdx = d - '2'
                    if (dIdx !in 0..7) continue
                    val hitCost = hit.distance * (if (anchor.corner) 0.85 else 1.05) +
                        (if (anchor.corner) 0.0 else 0.28)

                    consumeSameDigitRun(
                        base = state,
                        d = d,
                        dIdx = dIdx,
                        hitCost = hitCost,
                        isEnd = isEnd,
                        weightOf = weightOf,
                        push = ::push,
                    )
                }
            }

            if (nextStates.isEmpty()) return emptyList()
            beam = nextStates.values
                .sortedBy { it.cost }
                .take(if (isEnd) BEAM_WIDTH * 2 else BEAM_WIDTH)
        }

        val candidates = beam.filter {
            it.digits.isNotEmpty() && (it.node == 0 || it.syllables.isNotEmpty() || anchors.size <= 2)
        }
        if (candidates.isEmpty()) return emptyList()

        data class Ranked(val digits: String, val totalCost: Double)
        val bestByDigits = HashMap<String, Double>(candidates.size)

        for (state in candidates) {
            val skeleton = EnglishGlideDecoder.collapseRepeats(state.digits)
            val centers = idealCenters(skeleton, trail) ?: continue
            val polyErr = GlideTrail.polylineError(trail, centers)
            val idealLen = polylineLength(centers)
            val lenDiff = abs(idealLen - trail.pathLength) / max(trail.pathLength, trail.keyWidth * 1.5f)

            val fullReading = state.syllables.joinToString("")
            val dictWeight = if (fullReading.isNotEmpty()) weightOf(fullReading) else 0
            val dictBonus = if (dictWeight > 0) {
                (ln(1.0 + dictWeight) * 0.22).coerceAtMost(2.6)
            } else {
                0.0
            }
            val meanBigram = if (state.syllables.isNotEmpty()) {
                SyllableBigram.score(state.syllables) / (state.syllables.size + 1).toDouble()
            } else {
                0.0
            }
            val unfinishedPenalty = if (state.node == 0) 0.0 else 0.85
            val polyWeight = if (state.syllables.size >= 3) 0.75 else 1.40
            val totalCost = state.cost * 0.82 +
                polyErr * polyWeight +
                lenDiff * 0.45 +
                unfinishedPenalty -
                meanBigram * 0.26 -
                dictBonus

            val old = bestByDigits[state.digits]
            if (old == null || totalCost < old) {
                bestByDigits[state.digits] = totalCost
            }
        }

        if (bestByDigits.isEmpty()) return emptyList()
        val ranked = bestByDigits.entries
            .map { Ranked(it.key, it.value) }
            .sortedBy { it.totalCost }
        val bestCost = ranked.first().totalCost
        return ranked.take(limit).mapIndexed { idx, item ->
            val relPenalty = if (idx == 0) {
                0.0
            } else {
                (item.totalCost - bestCost).coerceIn(0.25, 4.0)
            }
            InputVariant(item.digits, relPenalty)
        }
    }

    private fun syllableTransitionCost(
        lastSyllable: String?,
        nextSyllable: String,
        weightOf: (String) -> Int,
    ): Double {
        val bg = SyllableBigram.transition(lastSyllable, nextSyllable)
        val singleTax = if (nextSyllable.length == 1) 1.25 else 0.0
        val pairBonus = if (lastSyllable != null) {
            val w = weightOf(lastSyllable + nextSyllable)
            if (w > 0) (ln(1.0 + w) * 0.12).coerceAtMost(1.35) else 0.0
        } else {
            0.0
        }
        return (1.50 + singleTax + (BIGRAM_REF_MAX - bg).coerceAtLeast(0.0) * 0.14 - pairBonus).coerceAtLeast(0.45)
    }

    /**
     * 在当前锚点上消费 1~3 个连续相同数字 [d]（覆盖音节内同键与音节边界同键）。
     */
    private fun consumeSameDigitRun(
        base: BeamState,
        d: Char,
        dIdx: Int,
        hitCost: Double,
        isEnd: Boolean,
        weightOf: (String) -> Int,
        push: (BeamState) -> Unit,
    ) {
        var curNode = base.node
        var curDigits = base.digits
        for (rep in 1..3) {
            val nextNode = nodes[curNode].children[dIdx]
            if (nextNode < 0) break
            curNode = nextNode
            curDigits += d
            val repCost = hitCost + (rep - 1) * 0.48

            if (!isEnd || nodes[curNode].depth <= 2) {
                push(
                    base.copy(
                        node = curNode,
                        digits = curDigits,
                        cost = base.cost + repCost,
                    ),
                )
            }

            val syls = nodes[curNode].syllables
            if (syls.isNotEmpty()) {
                for (syl in syls) {
                    val transCost = syllableTransitionCost(base.lastSyllable, syl, weightOf)
                    val completedCost = base.cost + repCost + transCost
                    val completed = BeamState(
                        node = 0,
                        digits = curDigits,
                        syllables = base.syllables + syl,
                        lastSyllable = syl,
                        cost = completedCost,
                    )
                    push(completed)

                    // 跨音节同数字键衔接（如 women = 96 + 636 在 '6' 上前音节收尾同时开启后音节 1~2 位 '6'）
                    if (!isEnd) {
                        var restartNode = 0
                        var restartDigits = curDigits
                        for (restartRep in 1..2) {
                            restartNode = nodes[restartNode].children[dIdx]
                            if (restartNode < 0) break
                            restartDigits += d
                            push(
                                completed.copy(
                                    node = restartNode,
                                    digits = restartDigits,
                                    cost = completedCost + 0.50 * restartRep,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun idealCenters(
        skeleton: String,
        trail: AnalyzedGlideTrail,
    ): List<Pair<Float, Float>>? {
        val result = ArrayList<Pair<Float, Float>>(skeleton.length)
        var refX = trail.points.first().x
        var refY = trail.points.first().y
        for (ch in skeleton) {
            val key = trail.closestKey(ch, refX, refY) ?: return null
            result.add(key.centerX to key.centerY)
            refX = key.centerX
            refY = key.centerY
        }
        return result
    }

    private fun polylineLength(centers: List<Pair<Float, Float>>): Float {
        var sum = 0f
        for (i in 1 until centers.size) {
            sum += hypot(
                centers[i].first - centers[i - 1].first,
                centers[i].second - centers[i - 1].second,
            )
        }
        return sum
    }
}
