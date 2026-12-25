// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AnalyzedGlideTrail
import dev.yunluo.zheguang.core.GlideTrail
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max

/**
 * 26 键双拼滑行输入解码器（支持小鹤、自然码、微软双拼）。
 *
 * 双拼每个音节固定由「声母键 + 韵母键」两键构成，轨迹拐点与起止点直接对应声韵母锚点，
 * 同时支持同键双击音节（如小鹤 `uu`=shu、`ii`=chi、`vv`=zhui、`aa`=a）、跨音节同键自环与实时滑行半音节前缀。
 */
object DoublePinyinGlideDecoder {

    /** 默认最多产出的双拼编码变体数。 */
    const val DEFAULT_LIMIT = 5

    private const val BEAM_WIDTH = 44
    private const val BIGRAM_REF_MAX = 12.0

    private data class BeamState(
        val pendingInitial: Char?,
        val code: String,
        val syllables: List<String>,
        val lastSyllable: String?,
        val cost: Double,
    )

    /**
     * 解码 26 键双拼滑行轨迹，返回双拼编码变体 [InputVariant] 列表。
     */
    fun decode(
        trail: AnalyzedGlideTrail,
        scheme: DoublePinyinScheme,
        weightOf: (String) -> Int = { 0 },
        limit: Int = DEFAULT_LIMIT,
    ): List<InputVariant> {
        val anchors = trail.anchors
        if (anchors.isEmpty() || limit <= 0) return emptyList()

        var beam = listOf(
            BeamState(
                pendingInitial = null,
                code = "",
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
                val key = "${state.pendingInitial ?: '_'}|${state.code}|${state.lastSyllable.orEmpty()}"
                val prev = nextStates[key]
                if (prev == null || state.cost < prev.cost) {
                    nextStates[key] = state
                }
            }

            for (state in beam) {
                // 1. 中间锚点可跳过（双拼无音节内过渡键，直线路过键跳过代价为 0，强拐点跳过代价高）
                if (!isStart && !isEnd) {
                    val skipPenalty = if (anchor.corner) {
                        1.85 * anchor.weight
                    } else {
                        0.0
                    }
                    push(state.copy(cost = state.cost + skipPenalty))
                }

                // 2. 消费当前锚点的候选键（微软双拼额外允许 `;`）
                for (hit in anchor.hits) {
                    val ch = hit.code
                    if (ch !in 'a'..'z' && !(scheme == DoublePinyinScheme.MICROSOFT && ch == ';')) continue
                    val hitCost = hit.distance * (if (anchor.corner) 0.85 else 1.15) +
                        (if (anchor.corner) 0.0 else 0.90)

                    val initial = state.pendingInitial
                    if (initial == null) {
                        // (2a) 作为新音节的声母键（在终点处允许保留单声母供实时预编辑显示）
                        push(
                            state.copy(
                                pendingInitial = ch,
                                code = state.code + ch,
                                cost = state.cost + hitCost,
                            ),
                        )
                        // (2b) 同键叠击成音节（如小鹤 uu=shu, ii=chi, vv=zhui, aa=a），一个锚点直接完成两键
                        val doubledCode = "$ch$ch"
                        val doubledSyllables = DoublePinyin.syllablesOf(doubledCode, scheme)
                        for (syl in doubledSyllables) {
                            val transCost = syllableTransitionCost(state.syllables, syl, weightOf)
                            val completedCost = state.cost + hitCost + transCost + 0.85
                            push(
                                BeamState(
                                    pendingInitial = null,
                                    code = state.code + doubledCode,
                                    syllables = state.syllables + syl,
                                    lastSyllable = syl,
                                    cost = completedCost,
                                ),
                            )
                        }
                    } else {
                        // (2c) 作为当前音节的韵母键，与 pendingInitial 配对
                        val pairCode = "$initial$ch"
                        val matchedSyllables = DoublePinyin.syllablesOf(pairCode, scheme)
                        for (syl in matchedSyllables) {
                            val transCost = syllableTransitionCost(state.syllables, syl, weightOf)
                            val completedCost = state.cost + hitCost + transCost
                            val completed = BeamState(
                                pendingInitial = null,
                                code = state.code + ch,
                                syllables = state.syllables + syl,
                                lastSyllable = syl,
                                cost = completedCost,
                            )
                            push(completed)

                            // 跨音节同键自环：前音节韵母与后音节声母同键，同一锚点顺带开启下一音节
                            if (!isEnd) {
                                push(
                                    completed.copy(
                                        pendingInitial = ch,
                                        code = completed.code + ch,
                                        cost = completedCost + 0.72,
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            if (nextStates.isEmpty()) return emptyList()
            beam = nextStates.values
                .sortedBy { it.cost }
                .take(if (isEnd) BEAM_WIDTH * 2 else BEAM_WIDTH)
        }

        val candidates = beam.filter {
            it.code.isNotEmpty() && (it.pendingInitial == null || it.syllables.isNotEmpty() || anchors.size == 1)
        }
        if (candidates.isEmpty()) return emptyList()

        data class Ranked(val code: String, val totalCost: Double)
        val bestByCode = HashMap<String, Double>(candidates.size)

        for (state in candidates) {
            val skeleton = EnglishGlideDecoder.collapseRepeats(state.code)
            val centers = idealCenters(skeleton, trail) ?: continue
            val polyErr = GlideTrail.polylineError(trail, centers)
            val idealLen = polylineLength(centers)
            val lenDiff = if (centers.size == 1 && state.code.length > 1) {
                0.25f
            } else {
                abs(idealLen - trail.pathLength) / max(trail.pathLength, trail.keyWidth * 2f)
            }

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
            val unfinishedPenalty = if (state.pendingInitial == null) 0.0 else 0.90
            val polyWeight = if (state.syllables.size >= 3) 0.75 else 1.45
            val totalCost = state.cost * 0.82 +
                polyErr * polyWeight +
                lenDiff * 0.45 +
                unfinishedPenalty -
                meanBigram * 0.26 -
                dictBonus

            val old = bestByCode[state.code]
            if (old == null || totalCost < old) {
                bestByCode[state.code] = totalCost
            }
        }

        if (bestByCode.isEmpty()) return emptyList()
        val ranked = bestByCode.entries
            .map { Ranked(it.key, it.value) }
            .sortedBy { it.totalCost }
        val bestCost = ranked.first().totalCost
        return ranked.take(limit).mapIndexed { idx, item ->
            val relPenalty = if (idx == 0) {
                0.0
            } else {
                (item.totalCost - bestCost).coerceIn(0.25, 4.0)
            }
            InputVariant(item.code, relPenalty)
        }
    }

    private fun syllableTransitionCost(
        prevSyllables: List<String>,
        nextSyllable: String,
        weightOf: (String) -> Int,
    ): Double {
        val lastSyllable = prevSyllables.lastOrNull()
        val bg = SyllableBigram.transition(lastSyllable, nextSyllable)
        val singleTax = if (nextSyllable.length == 1) 1.10 else 0.0
        var phraseBonus = 0.0
        val count = prevSyllables.size
        if (count >= 1) {
            val w2 = weightOf(prevSyllables[count - 1] + nextSyllable)
            if (w2 > 0) phraseBonus = maxOf(phraseBonus, (ln(1.0 + w2) * 0.12).coerceAtMost(1.35))
        }
        if (count >= 2) {
            val w3 = weightOf(prevSyllables[count - 2] + prevSyllables[count - 1] + nextSyllable)
            if (w3 > 0) phraseBonus = maxOf(phraseBonus, (ln(1.0 + w3) * 0.15).coerceAtMost(1.75))
        }
        if (count >= 3) {
            val w4 = weightOf(prevSyllables[count - 3] + prevSyllables[count - 2] + prevSyllables[count - 1] + nextSyllable)
            if (w4 > 0) phraseBonus = maxOf(phraseBonus, (ln(1.0 + w4) * 0.18).coerceAtMost(2.05))
        }
        return (1.50 + singleTax + (BIGRAM_REF_MAX - bg).coerceAtLeast(0.0) * 0.14 - phraseBonus).coerceAtLeast(0.30)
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
